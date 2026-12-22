package us.bringardner.parley.core.hub;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.security.cert.Certificate;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * A connection stops its transport's reading when its buffer is full and starts it again when the buffer is used up.
 * The two are decided on different threads (the transport's and the reader's) and must reach the transport in the order
 * they were decided, or the transport stays paused for good.
 */
public class TestHubFlowControl {

	/**
	 * A transport whose pauseTransport() is slow: the reader drains the whole buffer while the call is on its way, as
	 * can happen when the thread that brought the bytes loses the processor just then.
	 */
	private static final class SlowToPause extends AbstractHubConnection {

		private volatile boolean paused;
		private volatile boolean resumed;
		private Thread reader;
		private final AtomicReference<Throwable> readerFailure = new AtomicReference<>();

		SlowToPause() {
			super(1, null, HubDirection.OUTBOUND, "here", 1, "there", 2, Runnable::run, null);
		}

		@Override
		protected void pauseTransport() {
			InputStream in = getInputStream();
			reader = new Thread(() -> {
				try (InputStream stream = in) {
					byte[] b = new byte[8192];
					int left = MAX_BUFFERED + 1;
					while (left > 0) {
						left -= stream.read(b);
					}
				} catch (IOException | RuntimeException e) {
					readerFailure.set(e);
				}
			});
			reader.start();
			try {
				reader.join(500); // with the calls in order the reader waits for this one to return
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			paused = true;
		}

		@Override
		protected void resumeTransport() {
			paused = false;
			resumed = true;
		}

		@Override
		protected void sendBytes(byte[] data, int offset, int length) {
		}

		@Override
		protected void closeTransport() {
		}

		@Override
		public boolean isSecure() {
			return false;
		}

		@Override
		public String getTlsProtocol() {
			return null;
		}

		@Override
		public String getTlsCipherSuite() {
			return null;
		}

		@Override
		public HubTlsRole getTlsRole() {
			return null;
		}

		@Override
		public Certificate[] getPeerCertificates() {
			return new Certificate[0];
		}

		@Override
		public void startTls(HubTlsRole role, HubConnection resume) {
		}

		@Override
		public void stopTls() {
		}

		@Override
		public void startCompression() {
		}

		@Override
		public boolean isCompressed() {
			return false;
		}

		@Override
		public long getPendingBytes() {
			return 0;
		}
	}

	@Test
	@Timeout(30)
	public void aResumeDoesNotOvertakeThePauseItAnswers() throws Exception {
		SlowToPause c = new SlowToPause();
		try {
			c.received(new byte[AbstractHubConnection.MAX_BUFFERED + 1]);
			c.reader.join(10_000);
			assertFalse(c.reader.isAlive(), "the reader got everything");
			assertNull(c.readerFailure.get());
			assertTrue(c.resumed, "reading was resumed");
			assertFalse(c.paused, "and stayed resumed: the buffer is empty");
		} finally {
			c.close();
		}
	}
}
