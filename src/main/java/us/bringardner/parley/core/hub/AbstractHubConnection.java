package us.bringardner.parley.core.hub;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.SocketTimeoutException;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Everything a {@link HubConnection} does that does not depend on how bytes travel: the buffer of bytes that arrived, the
 * decoder, the input and output streams, the one-at-a-time delivery of events, the idle and deadline timers, pausing
 * and attributes. A hub implementation extends it and supplies the transport (memory, sockets, channels, ...) and TLS,
 * so every hub behaves the same way, which is what {@link HubProcessor} and the conformance tests rely on.
 * <p>
 * What a subclass does:
 * <ol>
 * <li>calls {@link #received(byte[])} for every byte that arrives (TLS and compression already removed),
 * {@link #inputEnded()} when nothing more will arrive and {@link #failed(Throwable)} for a transport error;</li>
 * <li>calls {@link #activate(HubProcessor)} once the connection is ready for events;</li>
 * <li>implements {@link #sendBytes}, {@link #closeTransport()} and what is left of {@link HubConnection}: TLS,
 * compression, the throttle and the pending byte count.</li>
 * </ol>
 * Events are delivered one at a time per connection, on a thread of the executor given to the constructor. A subclass
 * that can fill the buffer faster than a processor drains it gets {@link #pauseTransport()} and
 * {@link #resumeTransport()} calls so it can stop reading.
 */
public abstract class AbstractHubConnection implements HubConnection {

	/** Bytes kept for a processor that is not reading (a held stream, paused reading) before the transport is asked to stop reading. */
	public static final int MAX_BUFFERED = 256 * 1024;

	private final long id;
	private final HubListener listener;
	private final HubDirection direction;
	private final String localHost;
	private final int localPort;
	private final String remoteHost;
	private final int remotePort;
	private final Executor executor;
	private final ScheduledExecutorService scheduler;
	private final Map<String, Object> attributes = new ConcurrentHashMap<>();

	private final Object lock = new Object();
	private final Object flowLock = new Object();

	// everything below is guarded by lock
	private byte[] buf = new byte[256];
	private int start;
	private int end;
	private boolean closedLocal;
	private boolean closingAfterFlush;
	private boolean inputEnded;
	private boolean activated;
	private boolean connectDelivered;
	private boolean closeDelivered;
	private boolean draining;
	private boolean streamHeld;
	private long readTimeout;
	private boolean paused;
	private boolean transportPaused;
	private boolean deadlineDue;
	private boolean idleDue;
	private boolean tooManyDue;
	private HubProcessor processor;
	private HubDecoder decoder;
	private long deadline;
	private long idleTimeout;
	private long lastActivity = System.currentTimeMillis();
	private volatile long lastIo = lastActivity;
	private ScheduledFuture<?> deadlineFuture;
	private ScheduledFuture<?> idleFuture;
	// the message throttle (null: none); a message it made wait is kept in heldMessage until its time comes
	private MessageThrottle messageThrottle;
	private boolean messageHeld;
	// the decoder has part of a message: how many bytes it may hold while waiting for the rest, and how many it asked for
	private boolean incomplete;
	private int messageLimit;
	private int needed;
	private Object heldMessage;
	private ScheduledFuture<?> throttleFuture;
	private Throwable failure;

	/**
	 * @param id a number unique within the hub
	 * @param listener the listener it came from, null for an outgoing connection
	 * @param direction which side started it
	 * @param executor runs the events, one connection's events one at a time
	 * @param scheduler runs the idle and deadline timers
	 */
	protected AbstractHubConnection(long id, HubListener listener, HubDirection direction, String localHost, int localPort,
			String remoteHost, int remotePort, Executor executor, ScheduledExecutorService scheduler) {
		this.id = id;
		this.listener = listener;
		this.direction = direction;
		this.localHost = localHost;
		this.localPort = localPort;
		this.remoteHost = remoteHost;
		this.remotePort = remotePort;
		this.executor = executor;
		this.scheduler = scheduler;
	}

	// ---- what the transport tells this class

	/** Make the processor current and start delivering events. */
	protected final void activate(HubProcessor p) {
		synchronized (lock) {
			processor = p;
			activated = true;
		}
		signal();
	}

	/** Bytes arrived (TLS and compression removed). */
	protected final void received(byte[] bytes) {
		synchronized (lock) {
			if (closedLocal) {
				return;
			}
			if (buf.length - end < bytes.length) {
				int used = end - start;
				// the room at the front is used again; grow only when it is mostly full, so bytes aren't moved for every read
				byte[] n = used + bytes.length <= buf.length / 2 ? buf
						: new byte[Math.max(buf.length * 2, used + bytes.length)];
				System.arraycopy(buf, start, n, 0, used);
				buf = n;
				start = 0;
				end = used;
			}
			System.arraycopy(bytes, 0, buf, end, bytes.length);
			end += bytes.length;
			lastActivity = lastIo = System.currentTimeMillis();
			lock.notifyAll();
		}
		checkFlow();
		signal();
	}

	/**
	 * Take the bytes that arrived and nothing has read yet, leaving none. For a transport that starts TLS:
	 * bytes that arrived after the exchange that asked for TLS can be the peer's first TLS records.
	 *
	 * @return the bytes, in the order they arrived; empty if there are none
	 */
	protected final byte[] takeUnreadInput() {
		byte[] ret;
		synchronized (lock) {
			ret = Arrays.copyOfRange(buf, start, end);
			start = end = 0;
			forgetPartial();
		}
		checkFlow();
		return ret;
	}

	/** Nothing more will arrive: the peer closed, or the transport did. */
	protected final void inputEnded() {
		synchronized (lock) {
			inputEnded = true;
			lock.notifyAll();
		}
		signal();
	}

	/** The transport had a problem. The processor gets onError; the connection stays as it is unless the transport closes it. */
	protected final void failed(Throwable error) {
		synchronized (lock) {
			if (closeDelivered) {
				return;
			}
			failure = error;
		}
		signal();
	}

	/** @return true once {@link #close()} was called, or the connection is closing after its output is sent */
	protected final boolean isClosedLocal() {
		synchronized (lock) {
			return closedLocal || closingAfterFlush;
		}
	}

	/** @return true once the peer (or the transport) ended the input */
	protected final boolean isInputEnded() {
		synchronized (lock) {
			return inputEnded;
		}
	}

	// ---- what a subclass supplies

	/** Send bytes to the peer (TLS and compression added if they are on). Throw if that can't be done. */
	protected abstract void sendBytes(byte[] data, int offset, int length) throws IOException;

	/**
	 * {@link #sendBytes} for an array that is now the connection's ({@link #writeNoCopy}): a transport that would copy
	 * it to keep it doesn't have to. Default: {@link #sendBytes}.
	 */
	protected void sendOwnedBytes(byte[] data, int offset, int length) throws IOException {
		sendBytes(data, offset, length);
	}

	/** Close the transport; called once, from {@link #close()}. The subclass later tells the peer's side whatever it needs to. */
	protected abstract void closeTransport();

	/** Send what is queued, then close; called once. The default closes at once, right for a transport that queues nothing. */
	protected void flushThenClose() {
		close();
	}

	/** Stop reading from the transport: {@link #MAX_BUFFERED} bytes are waiting. Default: nothing. */
	protected void pauseTransport() {
	}

	/** Read from the transport again: the buffer is used up enough. Default: nothing. */
	protected void resumeTransport() {
	}

	/** Called on the event thread when this thread starts delivering events. Default: nothing. */
	protected void enterEvent() {
	}

	/** Called on the event thread when it has no more events. Default: nothing. */
	protected void leaveEvent() {
	}

	/** Called after the processor's onClose, however it ended: the hub forgets the connection here. Default: nothing. */
	protected void closed() {
	}

	// ---- properties

	@Override
	public long getId() {
		return id;
	}

	@Override
	public String getLocalHost() {
		return localHost;
	}

	@Override
	public int getLocalPort() {
		return localPort;
	}

	@Override
	public String getRemoteHost() {
		return remoteHost;
	}

	@Override
	public int getRemotePort() {
		return remotePort;
	}

	@Override
	public HubListener getListener() {
		return listener;
	}

	@Override
	public HubDirection getDirection() {
		return direction;
	}

	@Override
	public boolean isOpen() {
		synchronized (lock) {
			return !closedLocal && !closingAfterFlush && !inputEnded;
		}
	}

	@Override
	public void startTls() throws IOException {
		startTls(null, null);
	}

	// ---- writing and closing

	@Override
	public void write(byte[] data) throws IOException {
		write(data, 0, data.length);
	}

	@Override
	public void write(byte[] data, int offset, int length) throws IOException {
		beforeWrite(data, offset, length);
		sendBytes(data, offset, length);
	}

	@Override
	public void writeNoCopy(byte[] data, int offset, int length) throws IOException {
		beforeWrite(data, offset, length);
		sendOwnedBytes(data, offset, length);
	}

	private void beforeWrite(byte[] data, int offset, int length) throws IOException {
		if (offset < 0 || length < 0 || offset > data.length - length) {
			throw new IndexOutOfBoundsException("offset " + offset + " length " + length + " of " + data.length);
		}
		synchronized (lock) {
			if (closedLocal || closingAfterFlush) {
				throw new IOException("Connection is closed");
			}
			lastActivity = lastIo = System.currentTimeMillis();
		}
	}

	@Override
	public void close() {
		synchronized (lock) {
			if (closedLocal) {
				return;
			}
			closedLocal = true;
			start = end = 0;
			cancelTimers();
			lock.notifyAll();
		}
		closeTransport();
		signal();
	}

	@Override
	public void closeAfterFlush() {
		synchronized (lock) {
			if (closedLocal || closingAfterFlush) {
				return;
			}
			closingAfterFlush = true;
		}
		flushThenClose();
	}

	@Override
	public void tooManyLoginFailures() {
		synchronized (lock) {
			if (closedLocal || closeDelivered) {
				return;
			}
			tooManyDue = true;
		}
		signal();
	}

	// ---- settings

	@Override
	public void setDeadline(long epochMillis) {
		synchronized (lock) {
			deadline = epochMillis;
			deadlineDue = false;
			if (deadlineFuture != null) {
				deadlineFuture.cancel(false);
				deadlineFuture = null;
			}
			if (epochMillis > 0 && !closedLocal) {
				long delay = Math.max(0, epochMillis - System.currentTimeMillis());
				deadlineFuture = schedule(() -> {
					synchronized (lock) {
						if (deadline == epochMillis && !closedLocal) {
							deadlineDue = true;
						}
					}
					signal();
				}, delay);
			}
		}
	}

	@Override
	public long getDeadline() {
		synchronized (lock) {
			return deadline;
		}
	}

	@Override
	public long getLastActivity() {
		return lastIo;
	}

	@Override
	public void setIdleTimeout(long millis) {
		if (millis < 0) {
			throw new IllegalArgumentException("millis: " + millis);
		}
		synchronized (lock) {
			idleTimeout = millis;
			idleDue = false;
			if (idleFuture != null) {
				idleFuture.cancel(false);
				idleFuture = null;
			}
			lastActivity = System.currentTimeMillis();
			if (millis > 0 && !closedLocal) {
				idleFuture = schedule(() -> idleCheck(millis), millis);
			}
		}
	}

	private void idleCheck(long period) {
		synchronized (lock) {
			if (closedLocal || inputEnded || idleTimeout != period) {
				return;
			}
			long now = System.currentTimeMillis();
			long quiet = now - lastActivity;
			long next;
			if (quiet >= period) {
				idleDue = true;
				lastActivity = now;
				next = period;
			} else {
				next = period - quiet;
			}
			idleFuture = schedule(() -> idleCheck(period), Math.max(1, next));
		}
		signal();
	}

	private ScheduledFuture<?> schedule(Runnable task, long delayMillis) {
		try {
			return scheduler.schedule(task, delayMillis, TimeUnit.MILLISECONDS);
		} catch (RejectedExecutionException e) {
			return null;
		}
	}

	@Override
	public long getIdleTimeout() {
		synchronized (lock) {
			return idleTimeout;
		}
	}

	private void cancelTimers() {
		if (deadlineFuture != null) {
			deadlineFuture.cancel(false);
			deadlineFuture = null;
		}
		if (idleFuture != null) {
			idleFuture.cancel(false);
			idleFuture = null;
		}
		if (throttleFuture != null) {
			throttleFuture.cancel(false);
			throttleFuture = null;
		}
	}

	@Override
	public void setInputThrottle(long penaltyMillis, long limitMillis) {
		if (limitMillis < 0) {
			throw new IllegalArgumentException("limitMillis: " + limitMillis);
		}
		synchronized (lock) {
			messageThrottle = penaltyMillis > 0 ? new MessageThrottle(penaltyMillis, limitMillis) : null;
			if (throttleFuture != null) {
				throttleFuture.cancel(false);
				throttleFuture = null;
			}
		}
		// a message that is waiting is judged again
		signal();
	}

	@Override
	public long getInputPenalty() {
		synchronized (lock) {
			return messageThrottle == null ? 0 : messageThrottle.getPenalty();
		}
	}

	@Override
	public long getInputLimit() {
		synchronized (lock) {
			return messageThrottle == null ? 0 : messageThrottle.getLimit();
		}
	}

	@Override
	public void pauseReading() {
		synchronized (lock) {
			paused = true;
		}
	}

	@Override
	public void resumeReading() {
		synchronized (lock) {
			paused = false;
		}
		signal();
	}

	@Override
	public boolean isReadingPaused() {
		synchronized (lock) {
			return paused;
		}
	}

	@Override
	public void setDecoder(HubDecoder decoder) {
		synchronized (lock) {
			this.decoder = decoder;
			forgetPartial();
		}
		signal();
	}

	@Override
	public HubDecoder getDecoder() {
		synchronized (lock) {
			return decoder;
		}
	}

	@Override
	public Object getAttribute(String name) {
		return attributes.get(name);
	}

	@Override
	public void setAttribute(String name, Object value) {
		if (value == null) {
			attributes.remove(name);
		} else {
			attributes.put(name, value);
		}
	}

	// ---- streams

	@Override
	public void setReadTimeout(long millis) {
		if (millis < 0) {
			throw new IllegalArgumentException("millis: " + millis);
		}
		synchronized (lock) {
			readTimeout = millis;
		}
	}

	@Override
	public long getReadTimeout() {
		synchronized (lock) {
			return readTimeout;
		}
	}

	@Override
	public InputStream getInputStream() {
		synchronized (lock) {
			if (streamHeld) {
				throw new IllegalStateException("The input stream is already held");
			}
			streamHeld = true;
		}
		return new InputStream() {
			private boolean given;

			@Override
			public int read() throws IOException {
				byte[] one = new byte[1];
				int n = read(one, 0, 1);
				return n < 0 ? -1 : one[0] & 0xff;
			}

			@Override
			public int read(byte[] b, int off, int len) throws IOException {
				if (off < 0 || len < 0 || off > b.length - len) {
					throw new IndexOutOfBoundsException();
				}
				int n;
				synchronized (lock) {
					if (given) {
						throw new IOException("Stream closed");
					}
					if (len == 0) {
						return 0;
					}
					long until = readTimeout > 0 ? System.currentTimeMillis() + readTimeout : 0;
					while (start == end) {
						if (closedLocal || inputEnded) {
							return -1;
						}
						long wait = until == 0 ? 0 : until - System.currentTimeMillis();
						if (until != 0 && wait <= 0) {
							throw new SocketTimeoutException("Read timed out");
						}
						try {
							lock.wait(wait);
						} catch (InterruptedException e) {
							Thread.currentThread().interrupt();
							throw new InterruptedIOException();
						}
						if (given) {
							throw new IOException("Stream closed");
						}
					}
					n = Math.min(len, end - start);
					System.arraycopy(buf, start, b, off, n);
					start += n;
					forgetPartial();
					if (start == end) {
						start = end = 0;
					}
					lastActivity = lastIo = System.currentTimeMillis();
				}
				checkFlow();
				return n;
			}

			@Override
			public int available() {
				synchronized (lock) {
					return given ? 0 : end - start;
				}
			}

			@Override
			public void close() {
				synchronized (lock) {
					if (given) {
						return;
					}
					given = true;
					streamHeld = false;
					lock.notifyAll();
				}
				signal();
			}
		};
	}

	@Override
	public OutputStream getOutputStream() {
		return new OutputStream() {
			@Override
			public void write(int b) throws IOException {
				AbstractHubConnection.this.write(new byte[] { (byte) b });
			}

			@Override
			public void write(byte[] b, int off, int len) throws IOException {
				AbstractHubConnection.this.write(b, off, len);
			}
		};
	}

	/** Let the transport read again once the buffer has gone down. */
	private void checkFlow() {
		synchronized (flowLock) {
			boolean stop = false;
			boolean go = false;
			synchronized (lock) {
				int waiting = end - start;
				// part of a message can't get smaller until the rest arrives, so it may be as long as a message can be
				boolean wanted = incomplete && !streamHeld;
				int limit = wanted ? messageLimit : MAX_BUFFERED;
				if (!transportPaused && waiting > limit) {
					transportPaused = true;
					stop = true;
				} else if (transportPaused && (waiting < MAX_BUFFERED / 2 || wanted && waiting < limit)) {
					transportPaused = false;
					go = true;
				}
			}
			if (stop) {
				pauseTransport();
			}
			if (go) {
				resumeTransport();
			}
		}
	}

	// ---- event delivery

	private void signal() {
		synchronized (lock) {
			if (draining || closeDelivered) {
				return;
			}
			draining = true;
		}
		try {
			executor.execute(this::drain);
		} catch (RejectedExecutionException e) {
			// the hub is gone: finish the work here so nothing is left open
			drain();
		}
	}

	private void drain() {
		enterEvent();
		try {
			for (;;) {
				Runnable event;
				synchronized (lock) {
					event = next();
					if (event == null) {
						draining = false;
					}
				}
				if (event == null) {
					// the decoder may just have found that it needs more than a paused transport would bring
					checkFlow();
					return;
				}
				try {
					event.run();
				} catch (Throwable t) {
					fireError(t);
				}
				checkFlow();
			}
		} finally {
			leaveEvent();
		}
	}

	private void fireError(Throwable t) {
		HubProcessor p;
		synchronized (lock) {
			p = processor;
		}
		try {
			p.onError(this, t);
		} catch (Throwable ignored) {
			// nobody left to tell
		}
	}

	/** Picks the next event. Called with the lock held. */
	private Runnable next() {
		if (!activated) {
			return null;
		}
		final HubProcessor p = processor;
		if (!connectDelivered) {
			connectDelivered = true;
			return () -> p.onConnect(this);
		}
		if (closeDelivered) {
			return null;
		}
		for (;;) {
			if (failure != null) {
				final Throwable t = failure;
				failure = null;
				return () -> fireError(t);
			}
			if (closedLocal || (inputEnded && start == end && !streamHeld && !messageHeld)) {
				closeDelivered = true;
				start = end = 0;
				return () -> {
					try {
						p.onClose(this);
					} finally {
						synchronized (lock) {
							cancelTimers();
						}
						closed();
					}
				};
			}
			if (tooManyDue) {
				tooManyDue = false;
				return () -> {
					p.onTooManyLoginFailures(this);
					closeAfterFlush();
				};
			}
			if (deadlineDue) {
				deadlineDue = false;
				return () -> p.onDeadline(this);
			}
			if (idleDue) {
				idleDue = false;
				return () -> p.onIdle(this);
			}
			if (streamHeld || paused) {
				return null;
			}
			final Object message;
			if (messageHeld) {
				message = heldMessage;
			} else {
				if (end == start || needed > end - start && !inputEnded) {
					return null;
				}
				HubFrame frame;
				try {
					frame = decode();
					if (frame == null && !inputEnded) {
						waitForRest();
					}
				} catch (RuntimeException e) {
					start = end = 0;
					return () -> {
						fireError(e);
						close();
					};
				}
				if (frame == null) {
					if (inputEnded) {
						// the rest can never become a frame
						start = end = 0;
						continue;
					}
					return null;
				}
				message = frame.getMessage();
			}
			MessageThrottle t = messageThrottle;
			if (t != null) {
				long wait = t.admit(System.currentTimeMillis());
				if (wait > 0) {
					// the message waits, and the next is not decoded until it has gone
					messageHeld = true;
					heldMessage = message;
					if (throttleFuture == null) {
						throttleFuture = schedule(() -> {
							synchronized (lock) {
								throttleFuture = null;
							}
							signal();
						}, wait);
					}
					return null;
				}
			}
			messageHeld = false;
			heldMessage = null;
			return () -> p.onMessage(this, message);
		}
	}

	/** The decoder has only part of a message. Called with the lock held. */
	private void waitForRest() {
		incomplete = true;
		messageLimit = Math.max(MAX_BUFFERED, decoder.getMaxMessageSize());
		needed = decoder.getBytesNeeded();
		if (needed > messageLimit || end - start >= messageLimit) {
			throw new UncheckedIOException(
					new IOException("A message is longer than the decoder's maximum of " + messageLimit + " bytes"));
		}
	}

	private void forgetPartial() {
		incomplete = false;
		needed = 0;
	}

	private HubFrame decode() {
		int length = end - start;
		HubFrame frame;
		if (decoder == null) {
			frame = new HubFrame(Arrays.copyOfRange(buf, start, end), length);
		} else {
			byte[] copy = Arrays.copyOfRange(buf, start, end);
			frame = decoder.decode(copy, length);
			if (frame != null && frame.getConsumed() > length) {
				throw new IllegalStateException("The decoder used " + frame.getConsumed() + " of " + length + " bytes");
			}
		}
		if (frame != null) {
			forgetPartial();
			start += frame.getConsumed();
			if (start == end) {
				start = end = 0;
			}
		}
		return frame;
	}

	@Override
	public String toString() {
		return getClass().getSimpleName() + "[" + id + " " + direction + " " + localHost + ":" + localPort + " <-> "
				+ remoteHost + ":" + remotePort + "]";
	}
}
