/**
 * <PRE>
 *
 * Copyright 2026 <A href="http://bringardner.us/tony">Tony Bringardner</A>
 *
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *       <A href="http://www.apache.org/licenses/LICENSE-2.0">http://www.apache.org/licenses/LICENSE-2.0</A>
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 *  </PRE>
 *
 *
 *	@author Tony Bringardner
 *
 *
 */
package us.bringardner.parley.core.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import us.bringardner.parley.core.NamedExecutors;

/** SocketClient.getSocket: connectTimeout covers the host name look up and every address together. */
public class TestConnectLookup {

	private static final InetAddress LOOPBACK4 = loopback("127.0.0.1");
	private static final InetAddress LOOPBACK6 = loopback("::1");

	private static InetAddress loopback(String text) {
		try {
			return InetAddress.getByName(text); // an IP address: no look up
		} catch (UnknownHostException e) {
			throw new IllegalStateException(e);
		}
	}

	/** A client whose look up is whatever the test says */
	private static class Client extends SocketClient {
		private final Look look;

		Client(Look look) {
			this.look = look;
		}

		@Override
		protected InetAddress[] resolve(String host) throws UnknownHostException {
			return look.up(host);
		}
	}

	private interface Look {
		InetAddress[] up(String host) throws UnknownHostException;
	}

	private ThreadPoolExecutor pool;

	@BeforeEach
	void setUp() {
		pool = NamedExecutors.cached("TestLookup", 4);
	}

	@AfterEach
	void tearDown() throws InterruptedException {
		pool.shutdownNow();
		assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS), "no look up was left running");
	}

	private Client client(Look look, int connectTimeout) {
		Client c = new Client(look);
		c.setConnectTimeout(connectTimeout);
		c.setLookupPool(pool);
		return c;
	}

	// ---------- the look up ----------

	@Test
	void aLookUpThatHangsFailsWithinTheTime() throws Exception {
		CountDownLatch never = new CountDownLatch(1);
		Client c = client(host -> {
			try {
				never.await(30, TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt(); // the caller gave up and cancelled it
			}
			return new InetAddress[] { LOOPBACK4 };
		}, 300);
		long start = System.nanoTime();
		SocketTimeoutException e = assertThrows(SocketTimeoutException.class, () -> c.getSocket("slow.example.test", 9));
		long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
		assertTrue(ms < 5000, "took " + ms + " ms");
		assertTrue(e.getMessage().contains("host name"), e.getMessage());
		assertTrue(e.getMessage().contains("slow.example.test"), e.getMessage());
	}

	@Test
	void anIpAddressIsNeverLookedUp() throws Exception {
		AtomicInteger looked = new AtomicInteger();
		Client c = client(host -> {
			looked.incrementAndGet();
			throw new UnknownHostException(host);
		}, 5000);
		try (ServerSocket ss = new ServerSocket(0, 5, LOOPBACK4)) {
			try (Socket s = c.getSocket("127.0.0.1", ss.getLocalPort())) {
				assertTrue(s.isConnected());
			}
		}
		assertEquals(0, looked.get());
	}

	@Test
	void anUnknownHostIsAnUnknownHostException() {
		Client c = client(host -> {
			throw new UnknownHostException("no such host " + host);
		}, 5000);
		UnknownHostException e = assertThrows(UnknownHostException.class, () -> c.getSocket("nowhere.example.test", 9));
		assertTrue(e.getMessage().contains("nowhere.example.test"), e.getMessage());
	}

	@Test
	void aLookUpThatFindsNothingIsAnUnknownHost() {
		Client c = client(host -> new InetAddress[0], 5000);
		assertThrows(UnknownHostException.class, () -> c.getSocket("empty.example.test", 9));
	}

	@Test
	void withNoTimeTheLookUpRunsOnTheCallingThread() throws Exception {
		AtomicReference<Thread> on = new AtomicReference<>();
		Client c = client(host -> {
			on.set(Thread.currentThread());
			return new InetAddress[] { LOOPBACK4 };
		}, 0);
		try (ServerSocket ss = new ServerSocket(0, 5, LOOPBACK4)) {
			try (Socket s = c.getSocket("plain.example.test", ss.getLocalPort())) {
				assertTrue(s.isConnected());
			}
		}
		assertSame(Thread.currentThread(), on.get());
	}

	@Test
	void withATimeTheLookUpRunsOnAHelperThread() throws Exception {
		AtomicReference<Thread> on = new AtomicReference<>();
		Client c = client(host -> {
			on.set(Thread.currentThread());
			return new InetAddress[] { LOOPBACK4 };
		}, 5000);
		try (ServerSocket ss = new ServerSocket(0, 5, LOOPBACK4)) {
			try (Socket s = c.getSocket("helper.example.test", ss.getLocalPort())) {
				assertTrue(s.isConnected());
			}
		}
		assertTrue(on.get() != Thread.currentThread());
		assertTrue(on.get().getName().startsWith("TestLookup"), on.get().getName());
	}

	@Test
	void whenTooManyLookUpsAreWaitingTheNextCallFailsAtOnce() throws Exception {
		ThreadPoolExecutor one = NamedExecutors.cached("TestLookupOne", 1);
		CountDownLatch release = new CountDownLatch(1);
		Client c = new Client(host -> {
			try {
				release.await(30, TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			return new InetAddress[] { LOOPBACK4 };
		});
		c.setConnectTimeout(20_000);
		c.setLookupPool(one);
		Thread first = NamedExecutors.start("TestFirstCall", () -> {
			try {
				c.getSocket("first.example.test", 9).close();
			} catch (Exception e) {
				// the test ends it by releasing the look up and the port is not open
			}
		});
		try {
			long end = System.currentTimeMillis() + 10_000;
			while (one.getActiveCount() < 1 && System.currentTimeMillis() < end) {
				Thread.sleep(5);
			}
			assertEquals(1, one.getActiveCount());
			long start = System.nanoTime();
			SocketTimeoutException e = assertThrows(SocketTimeoutException.class, () -> c.getSocket("second.example.test", 9));
			assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 5000, "it did not wait");
			assertTrue(e.getMessage().contains("already waiting"), e.getMessage());
		} finally {
			release.countDown();
			first.join(10_000);
			one.shutdownNow();
			assertTrue(one.awaitTermination(10, TimeUnit.SECONDS));
		}
	}

	// ---------- the addresses ----------

	@Test
	void theNextAddressIsTriedWhenTheFirstRefuses() throws Exception {
		// the server listens on IPv4 only, so ::1 is refused (or unreachable): either way the second address must be used
		Client c = client(host -> new InetAddress[] { LOOPBACK6, LOOPBACK4 }, 5000);
		try (ServerSocket ss = new ServerSocket(0, 5, LOOPBACK4)) {
			try (Socket s = c.getSocket("two.example.test", ss.getLocalPort())) {
				assertTrue(s.isConnected());
				assertEquals(LOOPBACK4, s.getInetAddress());
			}
		}
	}

	@Test
	void whenEveryAddressFailsTheFirstFailureIsThrownWithTheLaterOnes() throws Exception {
		int closedPort;
		try (ServerSocket ss = new ServerSocket(0, 5, LOOPBACK4)) {
			closedPort = ss.getLocalPort();
		}
		Client c = client(host -> new InetAddress[] { LOOPBACK6, LOOPBACK4 }, 5000);
		IOException e = assertThrows(IOException.class, () -> c.getSocket("none.example.test", closedPort));
		assertEquals(1, e.getSuppressed().length, "the second address's failure is attached");
	}

	/** A server that never accepts: once its backlog is full a connect to it stalls (on the systems that do that) */
	private static class Stalled implements AutoCloseable {
		final ServerSocket server;
		final java.util.List<Socket> filling = new java.util.ArrayList<>();
		final boolean stalled;

		Stalled() throws IOException {
			server = new ServerSocket(0, 1, LOOPBACK4);
			java.net.InetSocketAddress addr = new java.net.InetSocketAddress(LOOPBACK4, server.getLocalPort());
			boolean stall = false;
			for (int i = 0; i < 50 && !stall; i++) {
				Socket s = new Socket();
				filling.add(s);
				try {
					s.connect(addr, 300);
				} catch (SocketTimeoutException e) {
					stall = true;
				} catch (IOException e) {
					break;
				}
			}
			stalled = stall;
		}

		int port() {
			return server.getLocalPort();
		}

		@Override
		public void close() throws IOException {
			for (Socket s : filling) {
				try {
					s.close();
				} catch (IOException e) {
				}
			}
			server.close();
		}
	}

	@Test
	void aStalledFirstAddressIsStillATimeoutWhenALaterOneIsRefused() throws Exception {
		// what localhost gives on a system with IPv4 and IPv6: the IPv4 address stalls, nothing listens on ::1
		try (Stalled st = new Stalled()) {
			org.junit.jupiter.api.Assumptions.assumeTrue(st.stalled, "This system doesn't stall connections to a full backlog");
			Client c = client(host -> new InetAddress[] { LOOPBACK4, LOOPBACK6 }, 600);
			IOException e = assertThrows(IOException.class, () -> c.getSocket("localhost.example.test", st.port()));
			assertTrue(e instanceof SocketTimeoutException, "the preferred address's failure leads: " + e);
			assertEquals(1, e.getSuppressed().length, "the refusal of the second address is attached");
		}
	}

	@Test
	void aRefusedFirstAddressLeadsWhenALaterOneStalls() throws Exception {
		try (Stalled st = new Stalled()) {
			org.junit.jupiter.api.Assumptions.assumeTrue(st.stalled, "This system doesn't stall connections to a full backlog");
			Client c = client(host -> new InetAddress[] { LOOPBACK6, LOOPBACK4 }, 600);
			IOException e = assertThrows(IOException.class, () -> c.getSocket("localhost.example.test", st.port()));
			assertTrue(!(e instanceof SocketTimeoutException), "the first address's failure leads: " + e);
			assertEquals(1, e.getSuppressed().length);
			assertTrue(e.getSuppressed()[0] instanceof SocketTimeoutException, "the stall is attached: " + e.getSuppressed()[0]);
		}
	}

	@Test
	void theSocketKeepsTheHostNameItWasAskedFor() throws Exception {
		// the TLS host name check and SNI take the name from the address, so it must not become the IP address
		Client c = client(host -> new InetAddress[] { LOOPBACK4 }, 5000);
		try (ServerSocket ss = new ServerSocket(0, 5, LOOPBACK4)) {
			try (Socket s = c.getSocket("named.example.test", ss.getLocalPort())) {
				assertEquals("named.example.test", s.getInetAddress().getHostName());
			}
		}
	}

	// ---------- the time shared between attempts ----------

	@Test
	void eachAttemptGetsAnEqualShareOfTheTimeLeft() {
		assertEquals(20_000, SocketClient.share(TimeUnit.SECONDS.toNanos(60), 3));
		assertEquals(10_000, SocketClient.share(TimeUnit.SECONDS.toNanos(10), 1));
		assertEquals(1, SocketClient.share(TimeUnit.MICROSECONDS.toNanos(500), 2), "never 0, which would mean no limit");
		assertEquals(Integer.MAX_VALUE, SocketClient.share(Long.MAX_VALUE, 1));
	}
}
