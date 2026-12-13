package us.bringardner.parley.core.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.core.SecureBaseObject;

/**
 * A write to a connection that makes no progress for the write timeout closes the connection, a peer that 
 * keeps reading is never cut off, and the setting turns it off with 0. The peers here are real sockets: one 
 * that never reads, one that reads slowly.
 */
public class TestWriteTimeout {

	private static final long WAIT_SECONDS = 30;

	private final List<AutoCloseable> toClose = new ArrayList<>();
	private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
		Thread t = new Thread(r, "test-write-timeout");
		t.setDaemon(true);
		return t;
	});

	@AfterEach
	public void closeAll() throws Exception {
		pool.shutdownNow();
		for(AutoCloseable c : toClose) {
			try {
				c.close();
			} catch (IOException e) {
				// already closed
			}
		}
		toClose.clear();
		WriteWatchdog.get().setIdleTicks(WriteWatchdog.DEFAULT_IDLE_TICKS);
	}

	private <T extends AutoCloseable> T closeLater(T c) {
		toClose.add(c);
		return c;
	}

	/** A connected pair on the loopback with small buffers, so a few hundred KB fill them: client writes, server end is returned */
	static class Pair {
		Socket client;
		Socket server;
	}

	private Pair pair() throws Exception {
		ServerSocket listener = closeLater(new ServerSocket());
		listener.setReceiveBufferSize(8 * 1024);
		listener.bind(new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
		Pair ret = new Pair();
		Socket client = closeLater(new Socket());
		client.setSendBufferSize(8 * 1024);
		client.connect(new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), listener.getLocalPort()), 5000);
		ret.client = client;
		ret.server = closeLater(listener.accept());
		return ret;
	}

	/** Write until something fails or the total is written */
	private static Callable<Long> writeAll(OutputStream out, long total) {
		return () -> {
			byte[] buffer = new byte[64 * 1024];
			long written = 0;
			while( written < total ) {
				out.write(buffer);
				written += buffer.length;
			}
			out.flush();
			return written;
		};
	}

	@Test
	public void testAPeerThatNeverReadsIsCutOffAfterTheTimeout() throws Exception {
		Pair p = pair();
		WriteTimeoutOutputStream out = new WriteTimeoutOutputStream(p.client, p.client.getOutputStream(), 500);
		long start = System.nanoTime();
		Future<Long> write = pool.submit(writeAll(out, 512L * 1024 * 1024));

		Exception e = assertThrows(Exception.class, () -> write.get(WAIT_SECONDS, TimeUnit.SECONDS));
		long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

		assertTrue(e.getCause() instanceof SocketTimeoutException, String.valueOf(e.getCause()));
		assertTrue(e.getCause().getMessage().contains("500 ms"), e.getCause().getMessage());
		assertNotNull(e.getCause().getCause(), "The failure of the socket is kept as the cause");
		assertTrue(out.isTimedOut());
		assertTrue(p.client.isClosed(), "The socket is closed");
		assertTrue(ms < 10_000, "It took "+ms+" ms");
		//  and what is written after fails as on any closed socket
		assertThrows(IOException.class, () -> out.write(new byte[10]));
	}

	@Test
	public void testAPeerThatReadsSlowlyIsNeverCutOffHoweverLongTheWriteTakes() throws Exception {
		Pair p = pair();
		//  The peer takes 32 KB every 40 ms (under 1 MB/s). The writer writes for 4 times the timeout, whatever the socket
		//  buffers hold (they differ a lot between systems): once they are full each write waits for the peer, and none waits
		//  for as long as the timeout, so the stream must never cut it off.
		AtomicLong read = new AtomicLong();
		pool.submit(() -> {
			try(InputStream in = p.server.getInputStream()) {
				byte[] buffer = new byte[32 * 1024];
				int n;
				while( (n = in.read(buffer)) > 0 ) {
					read.addAndGet(n);
					Thread.sleep(40);
				}
			} catch (Exception e) {
				// the test is over
			}
			return null;
		});
		int timeout = 600;
		WriteTimeoutOutputStream out = new WriteTimeoutOutputStream(p.client, p.client.getOutputStream(), timeout);
		byte[] chunk = new byte[32 * 1024];
		long start = System.nanoTime();
		long end = start + TimeUnit.MILLISECONDS.toNanos(4L * timeout);
		int waited = 0;
		while( System.nanoTime() < end ) {
			long one = System.nanoTime();
			out.write(chunk);
			if( System.nanoTime() - one > TimeUnit.MILLISECONDS.toNanos(20) ) {
				waited++;
			}
		}
		long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

		assertFalse(out.isTimedOut());
		assertFalse(p.client.isClosed());
		assertTrue(ms >= 4L * timeout, "The write went on for much longer than the timeout, "+ms+" ms");
		assertTrue(waited > 0, "The writes did wait for the peer, so the test tried what it means to");
		assertTrue(read.get() > 0, "The peer was reading");
		out.close();
	}

	@Test
	public void testSingleByteWritesAreGuardedToo() throws Exception {
		Pair p = pair();
		WriteTimeoutOutputStream out = new WriteTimeoutOutputStream(p.client, p.client.getOutputStream(), 500);
		Future<Object> write = pool.submit(() -> {
			while( true ) {
				out.write(7);
			}
		});
		Exception e = assertThrows(Exception.class, () -> write.get(WAIT_SECONDS, TimeUnit.SECONDS));
		assertTrue(e.getCause() instanceof SocketTimeoutException, String.valueOf(e.getCause()));
	}

	@Test
	public void testManyStalledConnectionsAreAllCutOff() throws Exception {
		int count = 12;
		List<Future<Long>> writes = new ArrayList<>();
		List<WriteTimeoutOutputStream> streams = new ArrayList<>();
		for(int i = 0; i < count; i++) {
			Pair p = pair();
			WriteTimeoutOutputStream out = new WriteTimeoutOutputStream(p.client, p.client.getOutputStream(), 500);
			streams.add(out);
			writes.add(pool.submit(writeAll(out, 512L * 1024 * 1024)));
		}
		for(Future<Long> f : writes) {
			Exception e = assertThrows(Exception.class, () -> f.get(WAIT_SECONDS, TimeUnit.SECONDS));
			assertTrue(e.getCause() instanceof SocketTimeoutException, String.valueOf(e.getCause()));
		}
		for(WriteTimeoutOutputStream s : streams) {
			assertTrue(s.isTimedOut());
		}
	}

	@Test
	public void testAnotherFailureIsNotMadeIntoATimeout() throws Exception {
		Pair p = pair();
		WriteTimeoutOutputStream out = new WriteTimeoutOutputStream(p.client, p.client.getOutputStream(), 5000);
		p.client.close();
		IOException e = assertThrows(IOException.class, () -> out.write(new byte[100]));
		assertFalse(e instanceof SocketTimeoutException, e.toString());
		assertFalse(out.isTimedOut());
	}

	@Test
	public void testTheTimeoutMustBeMoreThanZero() throws Exception {
		Pair p = pair();
		assertThrows(IllegalArgumentException.class, () -> new WriteTimeoutOutputStream(p.client, p.client.getOutputStream(), 0));
		assertThrows(IllegalArgumentException.class, () -> new WriteTimeoutOutputStream(p.client, p.client.getOutputStream(), -5));
	}

	/** A server with nothing of its own, only the settings AbstractCoreServer has */
	static class Server extends AbstractCoreServer {
		@Override
		public void run() {
		}
	}

	@Test
	public void testTheSettingIs60SecondsByDefaultAndZeroTurnsItOff() throws Exception {
		Pair p = pair();
		OutputStream plain = p.client.getOutputStream();
		Server server = new Server();
		assertEquals(60000, server.getWriteTimeout());
		assertEquals(AbstractCoreServer.DEFAULT_WRITE_TIMEOUT, server.getWriteTimeout());

		OutputStream guarded = server.guardWrites(p.client, plain);
		assertTrue(guarded instanceof WriteTimeoutOutputStream);
		assertEquals(60000, ((WriteTimeoutOutputStream)guarded).getTimeout());

		server.setWriteTimeout(0);
		assertSame(plain, server.guardWrites(p.client, plain), "No limit: the stream is not wrapped");
		server.setWriteTimeout(1500);
		assertEquals(1500, ((WriteTimeoutOutputStream)server.guardWrites(p.client, plain)).getTimeout());
	}

	@Test
	public void testTheSettingComesFromTheSettingsAndIsDescribed() {
		Server server = new Server();
		server.setPropertyPrefix("wt.one");
		Map<String, String> values = new HashMap<>();
		values.put("wt.one.writeTimeout", "2m");
		server.applySettings(values);
		assertEquals(120000, server.getWriteTimeout());

		assertTrue(server.getSettingDescriptors().stream().anyMatch(d -> d.getKey().equals("writeTimeout")));
		assertEquals("1m", server.getSettingDescriptors().stream().filter(d -> d.getKey().equals("writeTimeout")).findFirst().get().getDefaultValue());

		SocketClient client = new SocketClient();
		assertEquals(60000, client.getWriteTimeout());
		client.setWriteTimeout(0);
		assertEquals(0, client.getWriteTimeout());
	}

	@Test
	public void testTheWatchdogThreadEndsWhenThereIsNothingToWatchAndStartsAgain() throws Exception {
		WriteWatchdog watchdog = WriteWatchdog.get();
		watchdog.setIdleTicks(2);
		Pair p = pair();
		WriteTimeoutOutputStream out = new WriteTimeoutOutputStream(p.client, p.client.getOutputStream(), 5000);
		assertTrue(watchdog.isRunning());
		out.close();
		waitFor(() -> !watchdog.isRunning());
		assertFalse(watchdog.isRunning(), "Nothing to watch, no thread");

		Pair p2 = pair();
		WriteTimeoutOutputStream again = new WriteTimeoutOutputStream(p2.client, p2.client.getOutputStream(), 500);
		assertTrue(watchdog.isRunning(), "The next stream starts it again");
		Future<Long> write = pool.submit(writeAll(again, 512L * 1024 * 1024));
		Exception e = assertThrows(Exception.class, () -> write.get(WAIT_SECONDS, TimeUnit.SECONDS));
		assertTrue(e.getCause() instanceof SocketTimeoutException, String.valueOf(e.getCause()));
	}

	@Test
	public void testAStreamWhoseSocketWasClosedWithoutClosingTheStreamIsForgotten() throws Exception {
		WriteWatchdog watchdog = WriteWatchdog.get();
		Pair p = pair();
		WriteTimeoutOutputStream out = new WriteTimeoutOutputStream(p.client, p.client.getOutputStream(), 5000);
		assertTrue(watchdog.size() >= 1);
		p.client.close();
		waitFor(() -> !watchdog.streamsContain(out));
		assertFalse(watchdog.streamsContain(out), "No stream is kept for ever because its owner never closed it");
	}

	private static void waitFor(Callable<Boolean> condition) throws Exception {
		long end = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(WAIT_SECONDS);
		while( !condition.call() && System.currentTimeMillis() < end ) {
			Thread.sleep(25);
		}
	}

	//  --- TLS: closing an SSLSocket another thread is writing to must not hang the watchdog ---

	@TempDir
	File dir;

	private SSLContext serverContext() throws Exception {
		File ks = new File(dir, "wt.p12");
		String keytool = System.getProperty("java.home")+File.separator+"bin"+File.separator+"keytool";
		ProcessBuilder pb = new ProcessBuilder(keytool, "-genkeypair", "-noprompt",
				"-alias", "server", "-dname", "CN=localhost",
				"-keystore", ks.getAbsolutePath(), "-storetype", "PKCS12",
				"-storepass", "changeit", "-keypass", "changeit",
				"-keyalg", "RSA", "-keysize", "2048", "-validity", "2");
		pb.redirectErrorStream(true);
		Process proc = pb.start();
		String out = new String(proc.getInputStream().readAllBytes());
		assertTrue(proc.waitFor(60, TimeUnit.SECONDS), "keytool did not finish");
		assertEquals(0, proc.exitValue(), "keytool failed: "+out);
		SecureBaseObject sbo = new SecureBaseObject();
		sbo.setKeyStoreType("PKCS12");
		sbo.setKeyStoreFileName(ks.getAbsolutePath());
		sbo.setKeyStorePassword("changeit");
		return sbo.getSSLContext();
	}

	private static SSLContext trustAll() throws Exception {
		TrustManager tm = new X509TrustManager() {
			@Override
			public void checkClientTrusted(X509Certificate[] chain, String authType) {
			}

			@Override
			public void checkServerTrusted(X509Certificate[] chain, String authType) {
			}

			@Override
			public X509Certificate[] getAcceptedIssuers() {
				return new X509Certificate[0];
			}
		};
		SSLContext ret = SSLContext.getInstance("TLS");
		ret.init(null, new TrustManager[] {tm}, new SecureRandom());
		return ret;
	}

	@Test
	public void testATlsConnectionToAPeerThatNeverReadsIsCutOffToo() throws Exception {
		SSLServerSocket listener = closeLater((SSLServerSocket)serverContext().getServerSocketFactory().createServerSocket(0, 5, InetAddress.getLoopbackAddress()));
		listener.setReceiveBufferSize(8 * 1024);
		Future<SSLSocket> accepted = pool.submit(() -> {
			SSLSocket s = (SSLSocket)listener.accept();
			s.startHandshake();
			return s;
		});
		SSLSocket client = closeLater((SSLSocket)trustAll().getSocketFactory().createSocket(InetAddress.getLoopbackAddress(), listener.getLocalPort()));
		client.startHandshake();
		closeLater(accepted.get(WAIT_SECONDS, TimeUnit.SECONDS));

		WriteTimeoutOutputStream out = new WriteTimeoutOutputStream(client, client.getOutputStream(), 500);
		Future<Long> write = pool.submit(writeAll(out, 512L * 1024 * 1024));
		Exception e = assertThrows(Exception.class, () -> write.get(WAIT_SECONDS, TimeUnit.SECONDS));
		assertTrue(e.getCause() instanceof SocketTimeoutException, String.valueOf(e.getCause()));
		//  the write fails as the connection is reset, a moment before the secure socket says it is closed
		waitFor(client::isClosed);
		assertTrue(client.isClosed());

		//  and the watchdog still works for the next one
		Pair p = pair();
		WriteTimeoutOutputStream next = new WriteTimeoutOutputStream(p.client, p.client.getOutputStream(), 500);
		Future<Long> second = pool.submit(writeAll(next, 512L * 1024 * 1024));
		Exception e2 = assertThrows(Exception.class, () -> second.get(WAIT_SECONDS, TimeUnit.SECONDS));
		assertTrue(e2.getCause() instanceof SocketTimeoutException, String.valueOf(e2.getCause()));
		assertNotSame(e, e2);
	}
}
