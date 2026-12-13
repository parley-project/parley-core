package us.bringardner.parley.core.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.ConnectException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.core.BaseThread;
import us.bringardner.parley.core.util.AbstractCoreServer;

/**
 * BaseThread.afterRun() runs on the thread, after run() however it ended and before running is cleared;
 * AbstractCoreServer uses it so the listening socket is closed however the server's thread ends.
 * A thread that dies from an Error is given a handler that keeps the Error out of the test output.
 */
public class TestAfterRun {

	private static final long WAIT_SECONDS = 10;

	/** What a thread that dies leaves for the test */
	static class Death implements Thread.UncaughtExceptionHandler {
		final AtomicReference<Throwable> error = new AtomicReference<>();
		final CountDownLatch died = new CountDownLatch(1);

		@Override
		public void uncaughtException(Thread t, Throwable e) {
			error.set(e);
			died.countDown();
		}
	}

	/** A thread whose run() does what the test says */
	static class Worker extends BaseThread {
		final AtomicReference<Thread> runThread = new AtomicReference<>();
		final AtomicReference<Thread> afterThread = new AtomicReference<>();
		final AtomicBoolean runningInAfterRun = new AtomicBoolean();
		final AtomicInteger afterRuns = new AtomicInteger();
		volatile Error runError;
		volatile RuntimeException afterError;

		@Override
		public void run() {
			runThread.set(Thread.currentThread());
			started = running = true;
			if( runError != null ) {
				throw runError;
			}
		}

		@Override
		protected void afterRun() {
			afterRuns.incrementAndGet();
			afterThread.set(Thread.currentThread());
			runningInAfterRun.set(isRunning());
			if( afterError != null ) {
				throw afterError;
			}
		}
	}

	private static void awaitEnd(BaseThread t) throws InterruptedException {
		t.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
		assertFalse(t.isAlive(), "The thread should have ended");
	}

	@Test
	public void testAfterRunRunsOnTheThreadAfterRunReturns() throws Exception {
		Worker w = new Worker();
		w.start();
		awaitEnd(w);

		assertEquals(1, w.afterRuns.get());
		assertSame(w.runThread.get(), w.afterThread.get(), "afterRun runs on the thread that ran run()");
		assertTrue(w.runningInAfterRun.get(), "running is cleared after afterRun, not before");
		assertFalse(w.isRunning());
	}

	@Test
	public void testAfterRunRunsWhenRunThrowsAnErrorAndTheErrorStillEndsTheThread() throws Exception {
		Worker w = new Worker();
		Death death = new Death();
		w.setUncaughtExceptionHandler(death);
		w.runError = new AssertionError("boom");
		w.start();
		assertTrue(death.died.await(WAIT_SECONDS, TimeUnit.SECONDS));
		awaitEnd(w);

		assertEquals(1, w.afterRuns.get());
		assertSame(w.runError, death.error.get(), "The Error that ended run() reaches the handler");
		assertFalse(w.isRunning());
	}

	@Test
	public void testAnExceptionFromAfterRunDoesNotHideWhatRunThrew() throws Exception {
		Worker w = new Worker();
		Death death = new Death();
		w.setUncaughtExceptionHandler(death);
		w.runError = new AssertionError("run failed");
		w.afterError = new IllegalStateException("cleanup failed");
		w.start();
		assertTrue(death.died.await(WAIT_SECONDS, TimeUnit.SECONDS));
		awaitEnd(w);

		assertSame(w.runError, death.error.get());
		assertEquals(1, death.error.get().getSuppressed().length);
		assertSame(w.afterError, death.error.get().getSuppressed()[0]);
		assertFalse(w.isRunning(), "running is cleared even so");
	}

	@Test
	public void testAnExceptionFromAfterRunEndsTheThreadWhenRunReturned() throws Exception {
		Worker w = new Worker();
		Death death = new Death();
		w.setUncaughtExceptionHandler(death);
		w.afterError = new IllegalStateException("cleanup failed");
		w.start();
		assertTrue(death.died.await(WAIT_SECONDS, TimeUnit.SECONDS));
		awaitEnd(w);

		assertSame(w.afterError, death.error.get());
		assertFalse(w.isRunning(), "running is cleared even so");
	}

	@Test
	public void testAThreadThatDiedCanBeStartedAgain() throws Exception {
		Worker w = new Worker();
		Death death = new Death();
		w.setUncaughtExceptionHandler(death);
		w.runError = new AssertionError("boom");
		w.start();
		assertTrue(death.died.await(WAIT_SECONDS, TimeUnit.SECONDS));
		awaitEnd(w);

		w.runError = null;
		w.start();
		awaitEnd(w);
		assertEquals(2, w.afterRuns.get());
	}

	/** A server whose accept loop is the simplest one that works */
	static class Server extends AbstractCoreServer {
		final CountDownLatch listening = new CountDownLatch(1);
		final AtomicInteger port = new AtomicInteger(-1);
		volatile Error dieWith;

		Server() {
			setPort(0);
			setBindAddr(InetAddress.getLoopbackAddress());
			setAcceptTimeout(100);
		}

		@Override
		public void run() {
			try {
				port.set(getServerSocket().getLocalPort());
			} catch (Exception e) {
				return;
			}
			started = running = true;
			listening.countDown();
			if( dieWith != null ) {
				throw dieWith;
			}
			while( !stopping ) {
				try {
					getServerSocket().accept().close();
				} catch (SocketTimeoutException e) {
					// look at stopping again
				} catch (SocketException e) {
					// closed by stop()
				} catch (Exception e) {
					return;
				}
			}
		}
	}

	private static boolean refused(int port) throws Exception {
		try(Socket s = new Socket()) {
			s.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 2000);
			return false;
		} catch (ConnectException e) {
			return true;
		}
	}

	@Test
	public void testTheListeningSocketIsClosedWhenTheServerThreadDiesFromAnError() throws Exception {
		Server server = new Server();
		Death death = new Death();
		server.setUncaughtExceptionHandler(death);
		server.dieWith = new AssertionError("out of threads");
		try {
			server.start();
			assertTrue(server.listening.await(WAIT_SECONDS, TimeUnit.SECONDS));
			assertTrue(death.died.await(WAIT_SECONDS, TimeUnit.SECONDS));
			awaitEnd(server);

			assertSame(server.dieWith, death.error.get());
			assertEquals(-1, server.getLocalPort(), "No open listening socket");
			assertTrue(refused(server.port.get()), "A client is refused, it does not hang");
		} finally {
			server.closeServerSocket();
		}
	}

	@Test
	public void testAServerThatStoppedNormallyHasNoListeningSocket() throws Exception {
		Server server = new Server();
		try {
			server.start();
			assertTrue(server.listening.await(WAIT_SECONDS, TimeUnit.SECONDS));
			int port = server.port.get();
			// the server answers while it runs
			try(Socket s = new Socket(InetAddress.getLoopbackAddress(), port)) {
				assertTrue(s.isConnected());
			}
			assertTrue(server.stop(TimeUnit.SECONDS.toMillis(WAIT_SECONDS), false));

			assertEquals(-1, server.getLocalPort());
			assertTrue(refused(port));
		} finally {
			server.closeServerSocket();
		}
	}

	@Test
	public void testAServerThatDiedFromAnErrorCanBeStartedAgain() throws Exception {
		Server server = new Server();
		Death death = new Death();
		server.setUncaughtExceptionHandler(death);
		server.dieWith = new AssertionError("out of threads");
		try {
			server.start();
			assertTrue(death.died.await(WAIT_SECONDS, TimeUnit.SECONDS));
			awaitEnd(server);

			server.dieWith = null;
			server.start();
			// the first thread released its latch already, so wait for a socket again
			long end = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(WAIT_SECONDS);
			while( server.getLocalPort() < 0 && System.currentTimeMillis() < end ) {
				Thread.sleep(10);
			}
			int port = server.getLocalPort();
			assertTrue(port > 0, "The restarted server listens again");
			try(Socket s = new Socket(InetAddress.getLoopbackAddress(), port)) {
				assertNotNull(s);
			}
			assertTrue(server.stop(TimeUnit.SECONDS.toMillis(WAIT_SECONDS), false));
			assertTrue(refused(port));
		} finally {
			server.closeServerSocket();
		}
	}

	@Test
	public void testAfterRunDoesNotRunWhenRunIsCalledDirectly() {
		Worker w = new Worker();
		w.run();
		assertEquals(0, w.afterRuns.get(), "Only the thread start() makes calls afterRun");
		assertThrows(Error.class, () -> {
			w.runError = new AssertionError("direct");
			w.run();
		});
		assertEquals(0, w.afterRuns.get());
	}
}
