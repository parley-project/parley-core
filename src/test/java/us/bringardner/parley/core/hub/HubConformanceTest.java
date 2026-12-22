package us.bringardner.parley.core.hub;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.ssl.SSLContext;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * What every {@link Hub} must do. A hub implementation runs these by extending this class and saying how to make one:
 * parley-core runs them against its in-memory hub, parley-net against its own. Each test closes its hub and then checks
 * that no thread the hub started is still alive.
 */
public abstract class HubConformanceTest {

	protected static final long WAIT = 10;
	private static final String HOST = "localhost";

	/** @return a new hub with its own listeners and connections, able to connect to its own listeners */
	protected abstract Hub newHub(HubOwner owner);

	private Set<Thread> before;
	private final List<Hub> hubs = new ArrayList<>();

	@BeforeEach
	void rememberThreads() {
		before = new HashSet<>(Thread.getAllStackTraces().keySet());
	}

	@AfterEach
	void closeHubsAndCheckThreads() throws InterruptedException {
		for (Hub h : hubs) {
			h.close();
			assertTrue(h.getConnections().isEmpty(), "connections left open");
			assertTrue(h.getListeners().isEmpty(), "listeners left open");
		}
		long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT);
		List<Thread> leaked;
		do {
			leaked = new ArrayList<>();
			for (Thread t : Thread.getAllStackTraces().keySet()) {
				if (!before.contains(t) && t.isAlive() && !t.getName().startsWith("ForkJoinPool")) {
					leaked.add(t);
				}
			}
			if (!leaked.isEmpty()) {
				Thread.sleep(20);
			}
		} while (!leaked.isEmpty() && System.nanoTime() < end);
		assertTrue(leaked.isEmpty(), "threads left running: " + leaked);
	}

	private Hub hub(HubOwner owner) {
		Hub h = newHub(owner);
		hubs.add(h);
		return h;
	}

	// ---- helpers

	/** Records what happens to one connection. */
	static class Recorder implements HubProcessor {
		final BlockingQueue<String> events = new LinkedBlockingQueue<>();
		final BlockingQueue<Object> messages = new LinkedBlockingQueue<>();
		final CountDownLatch connected = new CountDownLatch(1);
		final CountDownLatch closed = new CountDownLatch(1);
		final AtomicInteger closeCount = new AtomicInteger();
		final AtomicReference<HubConnection> connection = new AtomicReference<>();
		final AtomicReference<Throwable> error = new AtomicReference<>();

		@Override
		public void onConnect(HubConnection c) {
			connection.set(c);
			events.add("connect");
			connected.countDown();
		}

		@Override
		public void onMessage(HubConnection c, Object m) {
			events.add("message");
			messages.add(m);
		}

		@Override
		public void onIdle(HubConnection c) {
			events.add("idle");
		}

		@Override
		public void onDeadline(HubConnection c) {
			events.add("deadline");
		}

		@Override
		public void onError(HubConnection c, Throwable t) {
			error.set(t);
			events.add("error");
		}

		@Override
		public void onClose(HubConnection c) {
			closeCount.incrementAndGet();
			events.add("close");
			closed.countDown();
		}

		String awaitEvent(String name) throws InterruptedException {
			long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT);
			while (System.nanoTime() < end) {
				String e = events.poll(100, TimeUnit.MILLISECONDS);
				if (name.equals(e)) {
					return e;
				}
			}
			throw new AssertionError("Never saw event " + name);
		}

		byte[] nextBytes() throws InterruptedException {
			Object m = messages.poll(WAIT, TimeUnit.SECONDS);
			assertNotNull(m, "no message arrived");
			return (byte[]) m;
		}

		void awaitConnected() throws InterruptedException {
			assertTrue(connected.await(WAIT, TimeUnit.SECONDS), "never connected");
		}

		void awaitClosed() throws InterruptedException {
			assertTrue(closed.await(WAIT, TimeUnit.SECONDS), "never closed");
		}
	}

	/** Hands out a recorder for each connection the factory sees. */
	static class Recorders implements HubProcessorFactory {
		final BlockingQueue<Recorder> made = new LinkedBlockingQueue<>();

		@Override
		public HubProcessor create(HubConnection connection) {
			Recorder r = new Recorder();
			made.add(r);
			return r;
		}

		Recorder next() throws InterruptedException {
			Recorder r = made.poll(WAIT, TimeUnit.SECONDS);
			assertNotNull(r, "no connection arrived");
			return r;
		}
	}

	/** @return the TLS profile the tests give their hubs; a hub that does a real handshake overrides it with one that has keys */
	protected HubTlsProfile tlsProfile() throws Exception {
		final SSLContext context = SSLContext.getDefault();
		return () -> context;
	}

	private HubOwner ownerWithTls() throws Exception {
		final HubTlsProfile profile = tlsProfile();
		return new HubOwner() {
			@Override
			public HubTlsProfile getTlsProfile(HubListener listener) {
				return profile;
			}
		};
	}

	private static HubDecoder lines() {
		return (data, length) -> {
			for (int i = 0; i < length; i++) {
				if (data[i] == '\n') {
					return new HubFrame(new String(data, 0, i, StandardCharsets.UTF_8), i + 1);
				}
			}
			return null;
		};
	}

	private static byte[] bytes(String s) {
		return s.getBytes(StandardCharsets.UTF_8);
	}

	// ---- connecting

	@Test
	void connectDeliversOnConnectToBothSidesWithTheirProperties() throws Exception {
		Hub hub = hub(null);
		Recorders servers = new Recorders();
		Recorders clients = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).name("test").factory(servers));
		assertTrue(l.getPort() > 0);
		assertEquals("test", l.getName());
		assertTrue(l.isOpen());
		assertEquals(1, hub.getListeners().size());

		HubConnection client = hub.connect(HOST, l.getPort(), false, clients);
		Recorder s = servers.next();
		Recorder c = clients.next();
		s.awaitConnected();
		c.awaitConnected();

		HubConnection server = s.connection.get();
		assertEquals(HubDirection.OUTBOUND, client.getDirection());
		assertEquals(HubDirection.INBOUND, server.getDirection());
		assertNull(client.getListener());
		assertEquals(l, server.getListener());
		assertEquals(l.getPort(), client.getRemotePort());
		assertEquals(l.getPort(), server.getLocalPort());
		assertEquals(client.getLocalPort(), server.getRemotePort());
		assertNotEquals(client.getId(), 0);
		assertFalse(client.isSecure());
		assertFalse(server.isSecure());
		assertNull(server.getTlsProtocol());
		assertEquals(1, l.getConnectionCount());
		assertEquals("connect", c.events.peek());
	}

	@Test
	void connectToNothingFails() throws Exception {
		Hub hub = hub(null);
		hub.setDefaultFactory(new Recorders());
		HubListener l = hub.listen(0);
		int port = l.getPort();
		l.close();
		assertThrows(IOException.class, () -> hub.connect(HOST, port));
	}

	@Test
	void listenNeedsAFactory() throws Exception {
		Hub hub = hub(null);
		assertThrows(IllegalStateException.class, () -> hub.listen(0));
		assertThrows(IllegalStateException.class, () -> hub.connect(HOST, 1));
	}

	@Test
	void twoListenersCannotShareAPortAndZeroGivesDifferentPorts() throws Exception {
		Hub hub = hub(null);
		hub.setDefaultFactory(new Recorders());
		HubListener a = hub.listen(0);
		HubListener b = hub.listen(0);
		assertNotEquals(a.getPort(), b.getPort());
		assertThrows(IOException.class, () -> hub.listen(a.getPort()));
		assertEquals(2, hub.getListeners().size());
	}

	@Test
	void theHubsDefaultFactoryIsUsedWhenAListenerHasNone() throws Exception {
		Hub hub = hub(null);
		Recorders servers = new Recorders();
		hub.setDefaultFactory(servers);
		HubListener l = hub.listen(0);
		hub.connect(HOST, l.getPort());
		servers.next().awaitConnected();
	}

	// ---- bytes

	@Test
	void bytesWrittenOnOneSideArriveOnTheOtherAndBack() throws Exception {
		Hub hub = hub(null);
		Recorders servers = new Recorders();
		Recorders clients = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).factory(servers));
		HubConnection client = hub.connect(HOST, l.getPort(), false, clients);
		Recorder s = servers.next();
		Recorder c = clients.next();
		s.awaitConnected();

		client.write(bytes("hello"));
		assertArrayEquals(bytes("hello"), s.nextBytes());
		s.connection.get().write(bytes("world"));
		assertArrayEquals(bytes("world"), c.nextBytes());
		assertEquals(0, client.getPendingBytes());
	}

	@Test
	void aDecoderTurnsBytesIntoFramesAndKeepsAPartialFrame() throws Exception {
		Hub hub = hub(null);
		Recorders servers = new Recorders();
		Recorders clients = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).factory(servers));
		HubConnection client = hub.connect(HOST, l.getPort(), false, clients);
		Recorder s = servers.next();
		s.awaitConnected();
		s.connection.get().setDecoder(lines());
		assertNotNull(s.connection.get().getDecoder());

		client.write(bytes("one\ntw"));
		assertEquals("one", s.messages.poll(WAIT, TimeUnit.SECONDS));
		assertNull(s.messages.poll(200, TimeUnit.MILLISECONDS), "a partial frame must wait");
		client.write(bytes("o\nthree\n"));
		assertEquals("two", s.messages.poll(WAIT, TimeUnit.SECONDS));
		assertEquals("three", s.messages.poll(WAIT, TimeUnit.SECONDS));
	}

	@Test
	void theMessageThrottleHoldsMessagesBackWithoutLosingOne() throws Exception {
		Hub hub = hub(null);
		Recorders servers = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).factory(servers));
		HubConnection client = hub.connect(HOST, l.getPort(), false, new Recorders());
		Recorder s = servers.next();
		s.awaitConnected();
		HubConnection server = s.connection.get();
		server.setDecoder(lines());
		assertEquals(0, server.getInputPenalty());
		assertThrows(IllegalArgumentException.class, () -> server.setInputThrottle(100, -1));
		// each message moves the timer on 300 ms, and a burst of two (the limit of 300) is let through
		server.setInputThrottle(300, 300);
		assertEquals(300, server.getInputPenalty());
		assertEquals(300, server.getInputLimit());
		long start = System.nanoTime();
		client.write(bytes("a\nb\nc\nd\ne\n"));
		for (String expected : new String[] { "a", "b" }) {
			assertEquals(expected, s.messages.poll(WAIT, TimeUnit.SECONDS));
		}
		assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 250, "the burst must not wait");
		assertEquals("c", s.messages.poll(WAIT, TimeUnit.SECONDS));
		assertEquals("d", s.messages.poll(WAIT, TimeUnit.SECONDS));
		assertEquals("e", s.messages.poll(WAIT, TimeUnit.SECONDS));
		long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
		// the third waits for 300 ms of the timer to pass, the fourth for another 300, the fifth for another 300
		assertTrue(ms >= 800, "five messages in " + ms + " ms were not held back");
		assertTrue(ms < 5000, "the held messages were too slow: " + ms + " ms");
		// with no throttle nothing waits
		server.setInputThrottle(0, 0);
		assertEquals(0, server.getInputPenalty());
		client.write(bytes("f\ng\nh\n"));
		assertEquals("f", s.messages.poll(WAIT, TimeUnit.SECONDS));
		assertEquals("g", s.messages.poll(WAIT, TimeUnit.SECONDS));
		assertEquals("h", s.messages.poll(WAIT, TimeUnit.SECONDS));
	}

	@Test
	void aMessageThatWaitsIsLetGoByANewThrottle() throws Exception {
		Hub hub = hub(null);
		Recorders servers = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).factory(servers));
		HubConnection client = hub.connect(HOST, l.getPort(), false, new Recorders());
		Recorder s = servers.next();
		s.awaitConnected();
		HubConnection server = s.connection.get();
		server.setDecoder(lines());
		server.setInputThrottle(60000, 0);
		client.write(bytes("one\ntwo\n"));
		assertEquals("one", s.messages.poll(WAIT, TimeUnit.SECONDS));
		assertNull(s.messages.poll(300, TimeUnit.MILLISECONDS), "the second message must wait a minute");
		server.setInputThrottle(0, 0);
		assertEquals("two", s.messages.poll(WAIT, TimeUnit.SECONDS));
	}

	@Test
	void pausedReadingKeepsBytesUntilResumed() throws Exception {
		Hub hub = hub(null);
		Recorders servers = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).factory(servers));
		HubConnection client = hub.connect(HOST, l.getPort(), false, new Recorders());
		Recorder s = servers.next();
		s.awaitConnected();
		HubConnection server = s.connection.get();
		server.pauseReading();
		assertTrue(server.isReadingPaused());
		client.write(bytes("held"));
		assertNull(s.messages.poll(300, TimeUnit.MILLISECONDS));
		server.resumeReading();
		assertFalse(server.isReadingPaused());
		assertArrayEquals(bytes("held"), s.nextBytes());
	}

	// ---- streams

	@Test
	void theInputStreamGetsBytesThatArrivedBeforeItWasAskedFor() throws Exception {
		Hub hub = hub(null);
		Recorders servers = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).factory(servers));
		HubConnection client = hub.connect(HOST, l.getPort(), false, new Recorders());
		Recorder s = servers.next();
		s.awaitConnected();
		HubConnection server = s.connection.get();
		server.pauseReading();
		client.write(bytes("early"));
		client.write(bytes("-late"));
		InputStream in = server.getInputStream();
		server.resumeReading();
		byte[] got = new byte[10];
		int n = 0;
		while (n < got.length) {
			int r = in.read(got, n, got.length - n);
			assertTrue(r > 0);
			n += r;
		}
		assertEquals("early-late", new String(got, StandardCharsets.UTF_8));
		assertNull(s.messages.poll(200, TimeUnit.MILLISECONDS), "no onMessage while the stream is held");
		in.close();
	}

	@Test
	void whileTheStreamIsHeldNoMessageArrivesAndGivingItUpResumesTheDecoderAtTheNextUnreadByte() throws Exception {
		Hub hub = hub(null);
		Recorders servers = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).factory(servers));
		HubConnection client = hub.connect(HOST, l.getPort(), false, new Recorders());
		Recorder s = servers.next();
		s.awaitConnected();
		HubConnection server = s.connection.get();
		server.setDecoder(lines());

		InputStream in = server.getInputStream();
		assertThrows(IllegalStateException.class, server::getInputStream);
		client.write(bytes("raw1raw2line one\nline two\n"));
		byte[] four = new byte[8];
		readFully(in, four);
		assertEquals("raw1raw2", new String(four, StandardCharsets.UTF_8));
		assertNull(s.messages.poll(200, TimeUnit.MILLISECONDS));
		in.close();

		assertEquals("line one", s.messages.poll(WAIT, TimeUnit.SECONDS));
		assertEquals("line two", s.messages.poll(WAIT, TimeUnit.SECONDS));
		// the stream can be taken again
		InputStream again = server.getInputStream();
		again.close();
	}

	@Test
	void aReadOfTheStreamTimesOutAndTheStreamCarriesOn() throws Exception {
		Hub hub = hub(null);
		Recorders servers = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).factory(servers));
		HubConnection client = hub.connect(HOST, l.getPort(), false, new Recorders());
		Recorder s = servers.next();
		s.awaitConnected();
		HubConnection server = s.connection.get();
		assertEquals(0, server.getReadTimeout());
		assertThrows(IllegalArgumentException.class, () -> server.setReadTimeout(-1));
		try (InputStream in = server.getInputStream()) {
			server.setReadTimeout(100);
			long start = System.nanoTime();
			assertThrows(java.net.SocketTimeoutException.class, in::read);
			assertTrue(System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(80), "it waited");
			assertTrue(server.isOpen());
			client.write(bytes("x"));
			assertEquals('x', in.read());
		}
	}

	@Test
	void readingTheStreamBlocksUntilBytesArriveAndEndsWhenThePeerCloses() throws Exception {
		Hub hub = hub(null);
		Recorders servers = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).factory(servers));
		HubConnection client = hub.connect(HOST, l.getPort(), false, new Recorders());
		Recorder s = servers.next();
		s.awaitConnected();
		InputStream in = s.connection.get().getInputStream();

		AtomicReference<byte[]> read = new AtomicReference<>();
		Thread reader = new Thread(() -> {
			try {
				ByteArrayOutputStream out = new ByteArrayOutputStream();
				byte[] b = new byte[16];
				int r;
				while ((r = in.read(b)) >= 0) {
					out.write(b, 0, r);
				}
				read.set(out.toByteArray());
			} catch (IOException e) {
				read.set(bytes("ERROR " + e));
			}
		}, "conformance-reader");
		reader.start();
		try {
			Thread.sleep(100);
			assertTrue(reader.isAlive(), "the read should be waiting");
			client.write(bytes("abc"));
			client.write(bytes("def"));
			client.closeAfterFlush();
			reader.join(WAIT * 1000);
			assertFalse(reader.isAlive());
			assertEquals("abcdef", new String(read.get(), StandardCharsets.UTF_8));
		} finally {
			in.close();
			reader.join(WAIT * 1000);
		}
		s.awaitClosed();
	}

	@Test
	void theOutputStreamAndWriteCanBeMixed() throws Exception {
		Hub hub = hub(null);
		Recorders servers = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).factory(servers));
		HubConnection client = hub.connect(HOST, l.getPort(), false, new Recorders());
		Recorder s = servers.next();
		s.awaitConnected();
		s.connection.get().setDecoder(lines());
		OutputStream out = client.getOutputStream();
		out.write('a');
		client.write(bytes("b"));
		out.write(bytes("c\n"), 0, 2);
		assertEquals("abc", s.messages.poll(WAIT, TimeUnit.SECONDS));
	}

	// ---- admission

	@Test
	void theListenersOwnLimitAnswersBusyWithTheOwnersReplyThenCloses() throws Exception {
		HubOwner owner = new HubOwner() {
			@Override
			public byte[] getBusyReply(HubListener listener) {
				return bytes("BUSY\n");
			}
		};
		Hub hub = hub(owner);
		Recorders servers = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).maxConnections(1).factory(servers));
		assertEquals(1, l.getMaxConnections());
		hub.connect(HOST, l.getPort(), false, new Recorders());
		servers.next().awaitConnected();

		Recorders clients = new Recorders();
		hub.connect(HOST, l.getPort(), false, clients);
		Recorder refused = clients.next();
		assertArrayEquals(bytes("BUSY\n"), refused.nextBytes());
		refused.awaitClosed();
		assertNull(servers.made.poll(200, TimeUnit.MILLISECONDS), "a refused connection gets no processor on the server");
		assertEquals(1, l.getConnectionCount());
	}

	@Test
	void theOwnerIsAskedAboutEachConnectionAndCanSayBusyBannedOrNotAllowed() throws Exception {
		final AtomicReference<HubAdmission> answer = new AtomicReference<>(HubAdmission.BANNED);
		final List<String> asked = new CopyOnWriteArrayList<>();
		HubOwner owner = new HubOwner() {
			@Override
			public HubAdmission admit(HubListener listener, String remoteHost, int remotePort) {
				asked.add(listener.getName() + " " + (remoteHost != null) + " " + (remotePort > 0));
				return answer.get();
			}

			@Override
			public byte[] getBusyReply(HubListener listener) {
				return bytes("later\n");
			}
		};
		Hub hub = hub(owner);
		Recorders servers = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).name("mail").factory(servers));

		for (HubAdmission a : new HubAdmission[] { HubAdmission.BANNED, HubAdmission.NOT_ALLOWED, HubAdmission.BUSY }) {
			answer.set(a);
			Recorders clients = new Recorders();
			hub.connect(HOST, l.getPort(), false, clients);
			Recorder r = clients.next();
			r.awaitClosed();
			if (a == HubAdmission.BUSY) {
				assertArrayEquals(bytes("later\n"), r.nextBytes());
			} else {
				assertTrue(r.messages.isEmpty(), a + " must close without a reply");
			}
		}
		assertNull(servers.made.poll(200, TimeUnit.MILLISECONDS));
		assertEquals(3, asked.size());
		assertEquals("mail true true", asked.get(0));
		assertEquals(0, l.getConnectionCount());

		answer.set(HubAdmission.ADMITTED);
		hub.connect(HOST, l.getPort(), false, new Recorders());
		servers.next().awaitConnected();
	}

	@Test
	void aClosedConnectionMakesRoomUnderTheLimit() throws Exception {
		Hub hub = hub(null);
		Recorders servers = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).maxConnections(1).factory(servers));
		HubConnection first = hub.connect(HOST, l.getPort(), false, new Recorders());
		Recorder s1 = servers.next();
		s1.awaitConnected();
		first.close();
		s1.awaitClosed();
		waitFor(() -> l.getConnectionCount() == 0);
		hub.connect(HOST, l.getPort(), false, new Recorders());
		servers.next().awaitConnected();
	}

	// ---- listeners

	@Test
	void aClosedListenerAcceptsNothingButKeepsItsConnections() throws Exception {
		Hub hub = hub(null);
		Recorders servers = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).factory(servers));
		HubConnection client = hub.connect(HOST, l.getPort(), false, new Recorders());
		Recorder s = servers.next();
		s.awaitConnected();
		l.close();
		assertFalse(l.isOpen());
		assertTrue(hub.getListeners().isEmpty());
		assertThrows(IOException.class, () -> hub.connect(HOST, l.getPort(), false, new Recorders()));
		assertTrue(client.isOpen());
		client.write(bytes("still"));
		assertArrayEquals(bytes("still"), s.nextBytes());
	}

	@Test
	void aOneShotListenerClosesAfterItsFirstConnection() throws Exception {
		Hub hub = hub(null);
		Recorders servers = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).oneShot(true).factory(servers));
		assertTrue(l.isOneShot());
		hub.connect(HOST, l.getPort(), false, new Recorders());
		servers.next().awaitConnected();
		assertFalse(l.isOpen());
		assertThrows(IOException.class, () -> hub.connect(HOST, l.getPort(), false, new Recorders()));
	}

	@Test
	void aProcessorCanOpenAListenerAndTheConnectionComesBackAsAnOrdinaryOne() throws Exception {
		Hub hub = hub(null);
		final Recorders passive = new Recorders();
		final AtomicReference<HubListener> opened = new AtomicReference<>();
		HubProcessorFactory control = c -> new HubProcessor() {
			@Override
			public void onMessage(HubConnection connection, Object message) {
				try {
					HubListener data = hub.listen(new HubListenerSettings(0).oneShot(true).factory(passive));
					opened.set(data);
					connection.write(bytes(Integer.toString(data.getPort())));
				} catch (IOException e) {
					throw new IllegalStateException(e);
				}
			}
		};
		HubListener l = hub.listen(new HubListenerSettings(0).factory(control));
		Recorders clients = new Recorders();
		HubConnection client = hub.connect(HOST, l.getPort(), false, clients);
		Recorder c = clients.next();
		client.write(bytes("PASV"));
		int port = Integer.parseInt(new String(c.nextBytes(), StandardCharsets.UTF_8));
		assertEquals(opened.get().getPort(), port);

		HubConnection data = hub.connect(HOST, port, false, new Recorders());
		Recorder p = passive.next();
		p.awaitConnected();
		assertEquals(HubDirection.INBOUND, p.connection.get().getDirection());
		assertNotNull(data);
	}

	// ---- closing

	@Test
	void closingOneSideTellsTheOtherAndEachProcessorGetsOnCloseOnce() throws Exception {
		Hub hub = hub(null);
		Recorders servers = new Recorders();
		Recorders clients = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).factory(servers));
		HubConnection client = hub.connect(HOST, l.getPort(), false, clients);
		Recorder s = servers.next();
		Recorder c = clients.next();
		s.awaitConnected();

		client.close();
		client.close();
		c.awaitClosed();
		s.awaitClosed();
		assertEquals(1, c.closeCount.get());
		assertEquals(1, s.closeCount.get());
		assertFalse(client.isOpen());
		assertFalse(s.connection.get().isOpen());
		assertThrows(IOException.class, () -> client.write(bytes("x")));
		assertThrows(IOException.class, () -> s.connection.get().write(bytes("x")));
		waitFor(() -> hub.getConnections().isEmpty());
		assertEquals("close", lastOf(c.events));
	}

	@Test
	void bytesWrittenBeforeACloseAreDeliveredBeforeOnClose() throws Exception {
		Hub hub = hub(null);
		Recorders servers = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).factory(servers));
		HubConnection client = hub.connect(HOST, l.getPort(), false, new Recorders());
		Recorder s = servers.next();
		s.awaitConnected();
		client.write(bytes("last words"));
		client.closeAfterFlush();
		s.awaitClosed();
		assertEquals("connect", s.events.poll());
		assertEquals("message", s.events.poll());
		assertEquals("close", s.events.poll());
		assertArrayEquals(bytes("last words"), (byte[]) s.messages.poll());
	}

	@Test
	void closingTheHubClosesEveryConnectionAndListener() throws Exception {
		Hub hub = hub(null);
		Recorders servers = new Recorders();
		Recorders clients = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).factory(servers));
		hub.connect(HOST, l.getPort(), false, clients);
		hub.connect(HOST, l.getPort(), false, clients);
		Recorder s1 = servers.next();
		Recorder s2 = servers.next();
		Recorder c1 = clients.next();
		Recorder c2 = clients.next();
		s1.awaitConnected();
		s2.awaitConnected();
		hub.close();
		for (Recorder r : new Recorder[] { s1, s2, c1, c2 }) {
			r.awaitClosed();
			assertEquals(1, r.closeCount.get());
		}
		assertFalse(l.isOpen());
		assertThrows(IOException.class, () -> hub.listen(0));
		hub.close();
	}

	// ---- events and settings

	@Test
	void anExceptionFromAnEventGoesToOnError() throws Exception {
		Hub hub = hub(null);
		final Recorder r = new Recorder();
		HubProcessorFactory factory = c -> new HubProcessor() {
			@Override
			public void onMessage(HubConnection connection, Object message) {
				throw new IllegalStateException("boom");
			}

			@Override
			public void onError(HubConnection connection, Throwable error) {
				r.onError(connection, error);
			}

			@Override
			public void onConnect(HubConnection connection) {
				r.onConnect(connection);
			}
		};
		HubListener l = hub.listen(new HubListenerSettings(0).factory(factory));
		HubConnection client = hub.connect(HOST, l.getPort(), false, new Recorders());
		r.awaitConnected();
		client.write(bytes("x"));
		r.awaitEvent("error");
		assertEquals("boom", r.error.get().getMessage());
		assertTrue(r.connection.get().isOpen(), "an error in an event does not close the connection");
	}

	@Test
	void theDeadlineEventFiresOnceAtTheTimeSet() throws Exception {
		Hub hub = hub(null);
		Recorders servers = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).factory(servers));
		hub.connect(HOST, l.getPort(), false, new Recorders());
		Recorder s = servers.next();
		s.awaitConnected();
		HubConnection server = s.connection.get();
		long at = System.currentTimeMillis() + 150;
		server.setDeadline(at);
		assertEquals(at, server.getDeadline());
		s.awaitEvent("deadline");
		assertNull(s.events.poll(400, TimeUnit.MILLISECONDS), "the deadline fires once");
	}

	@Test
	void aDeadlineThatIsReplacedDoesNotFire() throws Exception {
		Hub hub = hub(null);
		Recorders servers = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).factory(servers));
		hub.connect(HOST, l.getPort(), false, new Recorders());
		Recorder s = servers.next();
		s.awaitConnected();
		s.connection.get().setDeadline(System.currentTimeMillis() + 100);
		s.connection.get().setDeadline(0);
		assertEquals("connect", s.events.poll());
		assertNull(s.events.poll(400, TimeUnit.MILLISECONDS));
	}

	@Test
	void theIdleEventFiresWhenNothingHappensAndNotWhileTrafficFlows() throws Exception {
		Hub hub = hub(null);
		Recorders servers = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).factory(servers));
		HubConnection client = hub.connect(HOST, l.getPort(), false, new Recorders());
		Recorder s = servers.next();
		s.awaitConnected();
		HubConnection server = s.connection.get();
		server.setIdleTimeout(300);
		assertEquals(300, server.getIdleTimeout());
		assertEquals("connect", s.events.poll());
		for (int i = 0; i < 6; i++) {
			client.write(bytes("tick"));
			Thread.sleep(100);
		}
		assertFalse(s.events.contains("idle"), "traffic keeps the connection from going idle");
		s.awaitEvent("idle");
		server.setIdleTimeout(0);
	}

	@Test
	void settingsAreKeptAndReported() throws Exception {
		Hub hub = hub(null);
		Recorders servers = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).factory(servers));
		hub.connect(HOST, l.getPort(), false, new Recorders());
		Recorder s = servers.next();
		s.awaitConnected();
		HubConnection c = s.connection.get();
		assertFalse(c.isCompressed());
		c.startCompression();
		assertTrue(c.isCompressed());
		assertNull(c.getAttribute("session"));
		c.setAttribute("session", "s1");
		assertEquals("s1", c.getAttribute("session"));
		c.setAttribute("session", null);
		assertNull(c.getAttribute("session"));
	}

	@Test
	void tooManyLoginFailuresGivesTheProcessorAChanceToSayGoodbyeThenClosesAfterFlush() throws Exception {
		Hub hub = hub(null);
		final Recorders clients = new Recorders();
		HubProcessorFactory server = c -> new HubProcessor() {
			@Override
			public void onTooManyLoginFailures(HubConnection connection) {
				try {
					connection.write(bytes("bye\n"));
				} catch (IOException e) {
					throw new IllegalStateException(e);
				}
			}
		};
		Recorders serverSide = new Recorders();
		final AtomicReference<HubConnection> accepted = new AtomicReference<>();
		HubProcessorFactory capture = c -> {
			accepted.set(c);
			return server.create(c);
		};
		HubListener l = hub.listen(new HubListenerSettings(0).factory(capture));
		hub.connect(HOST, l.getPort(), false, clients);
		Recorder client = clients.next();
		client.awaitConnected();
		waitFor(() -> accepted.get() != null);
		accepted.get().tooManyLoginFailures();
		assertArrayEquals(bytes("bye\n"), client.nextBytes());
		client.awaitClosed();
		assertNotNull(serverSide);
	}

	@Test
	void socketSettingsDefaultToTheCommonCase() {
		HubListenerSettings s = new HubListenerSettings(0);
		assertTrue(s.isReuseAddress());
		assertTrue(s.isTcpNoDelay());
		assertFalse(s.isKeepAlive());
		assertEquals(0, s.getBacklog());
		assertEquals(0, s.getReceiveBufferSize());
		assertEquals(0, s.getSendBufferSize());
		assertEquals(HubListenerSettings.DEFAULT_ACCEPT_ERROR_PAUSE, s.getAcceptErrorPause());
	}

	@Test
	void aListenerWithEverySocketSettingStillCarriesTraffic() throws Exception {
		Hub hub = hub(null);
		Recorders servers = new Recorders();
		Recorders clients = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).factory(servers).backlog(8).reuseAddress(false)
				.receiveBufferSize(65536).sendBufferSize(65536).tcpNoDelay(false).keepAlive(true).acceptErrorPause(50));
		HubConnection c = hub.connect(HOST, l.getPort(), false, clients);
		Recorder s = servers.next();
		s.awaitConnected();
		c.write(bytes("ping"));
		assertArrayEquals(bytes("ping"), s.nextBytes());
	}

	@Test
	void lastActivityMovesWithTraffic() throws Exception {
		Hub hub = hub(null);
		Recorders servers = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).factory(servers));
		HubConnection c = hub.connect(HOST, l.getPort(), false, new Recorders());
		Recorder s = servers.next();
		s.awaitConnected();
		long before = c.getLastActivity();
		Thread.sleep(30);
		c.write(bytes("x"));
		assertTrue(c.getLastActivity() > before);
		assertArrayEquals(bytes("x"), s.nextBytes());
	}

	// ---- TLS

	@Test
	void startTlsMakesTheConnectionSecureWithTheRoleForItsDirectionAndStopTlsUndoesIt() throws Exception {
		Hub hub = hub(ownerWithTls());
		Recorders servers = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).factory(servers));
		HubConnection client = hub.connect(HOST, l.getPort(), false, new Recorders());
		Recorder s = servers.next();
		s.awaitConnected();
		HubConnection server = s.connection.get();

		server.startTls();
		client.startTls();
		client.write(bytes("over tls"));
		assertArrayEquals(bytes("over tls"), s.nextBytes());
		waitFor(() -> server.isSecure() && client.isSecure());
		assertEquals(HubTlsRole.SERVER, server.getTlsRole());
		assertEquals(HubTlsRole.CLIENT, client.getTlsRole());
		assertNotNull(server.getTlsProtocol());
		assertNotNull(server.getTlsCipherSuite());
		assertThrows(IOException.class, server::startTls);

		server.stopTls();
		waitFor(() -> !server.isSecure());
		assertNull(server.getTlsRole());
		assertNull(server.getTlsProtocol());
		assertThrows(IOException.class, server::stopTls);
	}

	@Test
	void startTlsWithoutAProfileFails() throws Exception {
		Hub hub = hub(null);
		Recorders servers = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).factory(servers));
		hub.connect(HOST, l.getPort(), false, new Recorders());
		Recorder s = servers.next();
		s.awaitConnected();
		assertThrows(IOException.class, () -> s.connection.get().startTls());
		assertFalse(s.connection.get().isSecure());
	}

	@Test
	void startTlsCanPlayTheOtherRoleAndResumeASecureConnectionsSession() throws Exception {
		// FTP active mode: the server connects out but plays the TLS server, and the data connection resumes the control session
		Hub hub = hub(ownerWithTls());
		Recorders servers = new Recorders();
		Recorders clients = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).factory(servers));
		HubConnection control = hub.connect(HOST, l.getPort(), false, clients);
		Recorder s = servers.next();
		s.awaitConnected();
		HubConnection controlServer = s.connection.get();
		controlServer.startTls();
		control.startTls();
		waitFor(() -> control.isSecure() && controlServer.isSecure());

		// the data connection: the side that connected plays the TLS server, the side that accepted plays the client
		HubConnection data = hub.connect(HOST, l.getPort(), false, clients);
		Recorder d = servers.next();
		d.awaitConnected();
		HubConnection dataAccepted = d.connection.get();
		data.startTls(HubTlsRole.SERVER, control);
		dataAccepted.startTls(HubTlsRole.CLIENT, controlServer);
		data.write(bytes("data"));
		assertArrayEquals(bytes("data"), d.nextBytes());
		waitFor(() -> data.isSecure() && dataAccepted.isSecure());
		assertEquals(HubTlsRole.SERVER, data.getTlsRole());
		assertEquals(HubTlsRole.CLIENT, dataAccepted.getTlsRole());
		assertEquals(HubDirection.OUTBOUND, data.getDirection());

		// a connection that is not secure has no session to resume
		HubConnection notSecure = hub.connect(HOST, l.getPort(), false, clients);
		servers.next().awaitConnected();
		HubConnection another = hub.connect(HOST, l.getPort(), false, clients);
		servers.next().awaitConnected();
		assertThrows(IOException.class, () -> another.startTls(null, notSecure));
	}

	@Test
	void aSecureListenerStartsTlsBeforeTheFirstByte() throws Exception {
		Hub hub = hub(ownerWithTls());
		Recorders servers = new Recorders();
		HubListener l = hub.listen(new HubListenerSettings(0).secure(true).factory(servers));
		assertTrue(l.isSecure());
		Recorders clients = new Recorders();
		HubConnection client = hub.connect(HOST, l.getPort(), true, clients);
		Recorder s = servers.next();
		s.awaitConnected();
		client.write(bytes("hello"));
		assertArrayEquals(bytes("hello"), s.nextBytes());
		waitFor(() -> client.isSecure() && s.connection.get().isSecure());
		assertEquals(HubTlsRole.SERVER, s.connection.get().getTlsRole());
		assertEquals(HubTlsRole.CLIENT, client.getTlsRole());
	}

	// ---- more than one hub

	@Test
	void concurrentConnectionsAllWork() throws Exception {
		Hub hub = hub(null);
		final int count = 25;
		final CountDownLatch echoed = new CountDownLatch(count);
		HubProcessorFactory echo = c -> new HubProcessor() {
			@Override
			public void onMessage(HubConnection connection, Object message) {
				try {
					connection.write((byte[]) message);
				} catch (IOException e) {
					throw new IllegalStateException(e);
				}
			}
		};
		HubProcessorFactory counting = c -> new HubProcessor() {
			@Override
			public void onMessage(HubConnection connection, Object message) {
				echoed.countDown();
			}
		};
		HubListener l = hub.listen(new HubListenerSettings(0).factory(echo));
		List<HubConnection> all = Collections.synchronizedList(new ArrayList<>());
		for (int i = 0; i < count; i++) {
			all.add(hub.connect(HOST, l.getPort(), false, counting));
		}
		for (HubConnection c : all) {
			c.write(bytes("ping"));
		}
		assertTrue(echoed.await(WAIT, TimeUnit.SECONDS));
		assertEquals(count, l.getConnectionCount());
	}

	// ---- small utilities

	private static void readFully(InputStream in, byte[] b) throws IOException {
		int n = 0;
		while (n < b.length) {
			int r = in.read(b, n, b.length - n);
			if (r < 0) {
				throw new IOException("short");
			}
			n += r;
		}
	}

	private static String lastOf(BlockingQueue<String> q) {
		String last = null;
		for (String s : q) {
			last = s;
		}
		return last;
	}

	protected static void waitFor(java.util.function.BooleanSupplier condition) throws InterruptedException {
		long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT);
		while (!condition.getAsBoolean()) {
			if (System.nanoTime() > end) {
				throw new AssertionError("condition never became true");
			}
			Thread.sleep(10);
		}
	}
}
