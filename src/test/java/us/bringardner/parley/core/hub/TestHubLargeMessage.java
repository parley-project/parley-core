package us.bringardner.parley.core.hub;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.security.cert.Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Messages longer than what a connection buffers ahead */
@Timeout(30)
public class TestHubLargeMessage {

	private static final int CHUNK = 16 * 1024;

	/** A 4 byte length, then that many bytes */
	private static class Lengths implements HubDecoder {
		final int max;
		int needed;
		int calls;

		Lengths(int max) {
			this.max = max;
		}

		@Override
		public HubFrame decode(byte[] data, int length) {
			calls++;
			needed = 0;
			if (length < 4) {
				return null;
			}
			int size = 4 + ByteBuffer.wrap(data).getInt();
			if (length < size) {
				needed = size;
				return null;
			}
			return new HubFrame(Arrays.copyOfRange(data, 4, size), size);
		}

		@Override
		public int getMaxMessageSize() {
			return max;
		}

		@Override
		public int getBytesNeeded() {
			return needed;
		}
	}

	/** A connection whose transport only records whether it is paused; events run on the calling thread */
	private static final class Connection extends AbstractHubConnection {
		boolean paused;
		boolean closed;
		byte[] sent;
		final List<Object> messages = new ArrayList<>();
		final List<Throwable> errors = new ArrayList<>();

		Connection(HubDecoder decoder) {
			super(1, null, HubDirection.OUTBOUND, "here", 1, "there", 2, Runnable::run, null);
			activate(new HubProcessor() {
				@Override
				public void onConnect(HubConnection c) {
					c.setDecoder(decoder);
				}

				@Override
				public void onMessage(HubConnection c, Object message) {
					messages.add(message);
				}

				@Override
				public void onError(HubConnection c, Throwable error) {
					errors.add(error);
				}
			});
		}

		/** As a transport does: a chunk at a time, and only while it isn't paused */
		void send(byte[] data, int chunk) {
			for (int at = 0; at < data.length && !closed; at += chunk) {
				assertFalse(paused, "paused after " + at + " of " + data.length + " bytes");
				received(Arrays.copyOfRange(data, at, Math.min(data.length, at + chunk)));
			}
		}

		@Override
		protected void pauseTransport() {
			paused = true;
		}

		@Override
		protected void resumeTransport() {
			paused = false;
		}

		@Override
		protected void sendBytes(byte[] data, int offset, int length) {
			sent = data.clone();
		}

		@Override
		protected void sendOwnedBytes(byte[] data, int offset, int length) {
			sent = data;
		}

		@Override
		protected void closeTransport() {
			closed = true;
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

	private static byte[] body(int size) {
		byte[] ret = new byte[size];
		new Random(size).nextBytes(ret);
		return ret;
	}

	private static byte[] message(byte[] body) {
		return ByteBuffer.allocate(4 + body.length).putInt(body.length).put(body).array();
	}

	@Test
	public void aLongMessageArrivesWholeAndIsOnlyLookedAtTwice() {
		Lengths decoder = new Lengths(2 * 1024 * 1024);
		Connection c = new Connection(decoder);
		try {
			byte[] body = body(1024 * 1024);
			c.send(message(body), CHUNK);
			assertEquals(1, c.messages.size());
			assertArrayEquals(body, (byte[]) c.messages.get(0));
			assertEquals(2, decoder.calls, "once for the length, once when it was all there");
			assertFalse(c.paused);
		} finally {
			c.close();
		}
	}

	@Test
	public void aTransportPausedByABigReadIsResumedForTheRest() {
		Connection c = new Connection(new Lengths(2 * 1024 * 1024));
		try {
			byte[] all = message(body(1024 * 1024));
			c.send(Arrays.copyOf(all, 600 * 1024), 600 * 1024);
			c.send(Arrays.copyOfRange(all, 600 * 1024, all.length), CHUNK);
			assertEquals(1, c.messages.size());
		} finally {
			c.close();
		}
	}

	@Test
	public void aLengthOverTheMaximumClosesTheConnectionAtOnce() {
		Connection c = new Connection(new Lengths(512 * 1024));
		try {
			c.send(Arrays.copyOf(message(body(1024 * 1024)), CHUNK), CHUNK);
			assertEquals(1, c.errors.size());
			assertTrue(c.closed);
		} finally {
			c.close();
		}
	}

	@Test
	public void aDecoderThatSaysNothingIsClosedAtTheDefaultAndNotLeftWaiting() {
		Connection c = new Connection((data, length) -> null);
		try {
			c.send(new byte[1024 * 1024], CHUNK);
			assertEquals(1, c.errors.size());
			assertTrue(c.closed);
		} finally {
			c.close();
		}
	}

	@Test
	public void afterALongMessageTheUsualLimitAppliesAgain() {
		Connection c = new Connection(new Lengths(2 * 1024 * 1024));
		try {
			c.send(message(body(1024 * 1024)), CHUNK);
			c.pauseReading();
			c.received(new byte[AbstractHubConnection.MAX_BUFFERED + 1]);
			assertTrue(c.paused);
		} finally {
			c.close();
		}
	}

	@Test
	public void onlyWriteNoCopyGivesTheTransportTheCallersArray() throws Exception {
		Connection c = new Connection((data, length) -> null);
		byte[] data = body(100);
		try {
			c.write(data, 0, data.length);
			assertNotSame(data, c.sent);
			c.writeNoCopy(data, 0, data.length);
			assertSame(data, c.sent);
		} finally {
			c.close();
		}
		assertThrows(IOException.class, () -> c.writeNoCopy(data, 0, data.length));
	}
}
