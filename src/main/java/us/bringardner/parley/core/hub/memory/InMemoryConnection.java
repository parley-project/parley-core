package us.bringardner.parley.core.hub.memory;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.security.cert.Certificate;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import us.bringardner.parley.core.hub.HubConnection;
import us.bringardner.parley.core.hub.HubDecoder;
import us.bringardner.parley.core.hub.HubDirection;
import us.bringardner.parley.core.hub.HubFrame;
import us.bringardner.parley.core.hub.HubListener;
import us.bringardner.parley.core.hub.HubOwner;
import us.bringardner.parley.core.hub.HubProcessor;
import us.bringardner.parley.core.hub.HubProcessorFactory;
import us.bringardner.parley.core.hub.HubTlsProfile;
import us.bringardner.parley.core.hub.HubTlsRole;

/**
 * One end of an in-memory connection. Bytes written here are appended to the peer's buffer. Events are delivered one at a
 * time: {@link #next()} picks the next event while holding the lock and the event runs outside it.
 */
class InMemoryConnection implements HubConnection {

	private final InMemoryHub hub;
	private final long id;
	private final InMemoryListener listener;
	private final HubDirection direction;
	private final String localHost;
	private final int localPort;
	private final String remoteHost;
	private final int remotePort;
	private final Map<String, Object> attributes = new ConcurrentHashMap<>();

	private final Object lock = new Object();
	private volatile InMemoryConnection peer;

	// everything below is guarded by lock
	private byte[] buf = new byte[256];
	private int start;
	private int end;
	private boolean closedLocal;
	private boolean peerClosed;
	private boolean activated;
	private boolean connectDelivered;
	private boolean closeDelivered;
	private boolean draining;
	private boolean streamHeld;
	private boolean paused;
	private boolean deadlineDue;
	private boolean idleDue;
	private boolean secure;
	private boolean compressed;
	private HubTlsRole role;
	private String tlsProtocol;
	private String tlsCipher;
	private HubProcessor processor;
	private HubDecoder decoder;
	private long deadline;
	private long idleTimeout;
	private long throttle;
	private long lastActivity = System.currentTimeMillis();
	private ScheduledFuture<?> deadlineFuture;
	private ScheduledFuture<?> idleFuture;

	InMemoryConnection(InMemoryHub hub, InMemoryListener listener, HubDirection direction, String localHost,
			int localPort, String remoteHost, int remotePort) {
		this.hub = hub;
		this.id = hub.nextId();
		this.listener = listener;
		this.direction = direction;
		this.localHost = localHost;
		this.localPort = localPort;
		this.remoteHost = remoteHost;
		this.remotePort = remotePort;
	}

	void link(InMemoryConnection other) {
		this.peer = other;
	}

	/** Make the processor and start delivering events. */
	void activate(HubProcessorFactory factory) {
		HubProcessor p = factory.create(this);
		synchronized (lock) {
			processor = p;
			activated = true;
		}
		signal();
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
			return !closedLocal && !peerClosed;
		}
	}

	// ---- TLS

	@Override
	public boolean isSecure() {
		synchronized (lock) {
			return secure;
		}
	}

	@Override
	public String getTlsProtocol() {
		synchronized (lock) {
			return secure ? tlsProtocol : null;
		}
	}

	@Override
	public String getTlsCipherSuite() {
		synchronized (lock) {
			return secure ? tlsCipher : null;
		}
	}

	@Override
	public HubTlsRole getTlsRole() {
		synchronized (lock) {
			return secure ? role : null;
		}
	}

	@Override
	public Certificate[] getPeerCertificates() {
		return null;
	}

	@Override
	public void startTls() throws IOException {
		startTls(null, null);
	}

	@Override
	public void startTls(HubTlsRole wanted, HubConnection resume) throws IOException {
		synchronized (lock) {
			if (closedLocal || peerClosed) {
				throw new IOException("Connection is closed");
			}
			if (secure) {
				throw new IOException("Connection is already secure");
			}
		}
		HubOwner owner = hub.getOwner();
		HubTlsProfile profile = owner == null ? null : owner.getTlsProfile(listener);
		if (profile == null) {
			throw new IOException("No TLS profile");
		}
		if (resume != null && (!(resume instanceof InMemoryConnection) || !resume.isSecure())) {
			throw new IOException("The connection to resume is not secure");
		}
		String[] protocols = profile.getProtocols();
		String[] ciphers = profile.getCipherSuites();
		synchronized (lock) {
			secure = true;
			role = wanted != null ? wanted : direction == HubDirection.OUTBOUND ? HubTlsRole.CLIENT : HubTlsRole.SERVER;
			tlsProtocol = protocols != null && protocols.length > 0 ? protocols[0] : "TLSv1.3";
			tlsCipher = ciphers != null && ciphers.length > 0 ? ciphers[0] : "TLS_AES_256_GCM_SHA384";
		}
	}

	@Override
	public void stopTls() throws IOException {
		synchronized (lock) {
			if (!secure) {
				throw new IOException("Connection is not secure");
			}
			secure = false;
			role = null;
			tlsProtocol = null;
			tlsCipher = null;
		}
	}

	// ---- writing and closing

	@Override
	public void write(byte[] data) throws IOException {
		write(data, 0, data.length);
	}

	@Override
	public void write(byte[] data, int offset, int length) throws IOException {
		if (offset < 0 || length < 0 || offset > data.length - length) {
			throw new IndexOutOfBoundsException("offset " + offset + " length " + length + " of " + data.length);
		}
		InMemoryConnection p;
		synchronized (lock) {
			if (closedLocal) {
				throw new IOException("Connection is closed");
			}
			p = peer;
			lastActivity = System.currentTimeMillis();
		}
		if (p == null || !p.acceptsBytes()) {
			throw new IOException("Connection closed by peer");
		}
		p.receive(Arrays.copyOfRange(data, offset, offset + length));
	}

	private boolean acceptsBytes() {
		synchronized (lock) {
			return !closedLocal;
		}
	}

	void receive(byte[] bytes) {
		synchronized (lock) {
			if (closedLocal) {
				return;
			}
			if (buf.length - end < bytes.length) {
				int used = end - start;
				byte[] n = new byte[Math.max(buf.length * 2, used + bytes.length)];
				System.arraycopy(buf, start, n, 0, used);
				buf = n;
				start = 0;
				end = used;
			}
			System.arraycopy(bytes, 0, buf, end, bytes.length);
			end += bytes.length;
			lastActivity = System.currentTimeMillis();
			lock.notifyAll();
		}
		signal();
	}

	@Override
	public long getPendingBytes() {
		return 0;
	}

	@Override
	public void close() {
		InMemoryConnection p;
		synchronized (lock) {
			if (closedLocal) {
				return;
			}
			closedLocal = true;
			start = end = 0;
			cancelTimers();
			lock.notifyAll();
			p = peer;
		}
		if (p != null) {
			p.peerClosed();
		}
		signal();
	}

	@Override
	public void closeAfterFlush() {
		// writes reach the peer at once, so there is nothing left to flush
		close();
	}

	void peerClosed() {
		synchronized (lock) {
			peerClosed = true;
			lock.notifyAll();
		}
		signal();
	}

	// ---- settings

	@Override
	public void startCompression() throws IOException {
		synchronized (lock) {
			if (closedLocal || peerClosed) {
				throw new IOException("Connection is closed");
			}
			compressed = true;
		}
	}

	@Override
	public boolean isCompressed() {
		synchronized (lock) {
			return compressed;
		}
	}

	@Override
	public void setInputThrottle(long bytesPerSecond) {
		if (bytesPerSecond < 0) {
			throw new IllegalArgumentException("bytesPerSecond: " + bytesPerSecond);
		}
		synchronized (lock) {
			throttle = bytesPerSecond;
		}
	}

	@Override
	public long getInputThrottle() {
		synchronized (lock) {
			return throttle;
		}
	}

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
			if (closedLocal || peerClosed || idleTimeout != period) {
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
			return hub.getScheduler().schedule(task, delayMillis, TimeUnit.MILLISECONDS);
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
				synchronized (lock) {
					if (given) {
						throw new IOException("Stream closed");
					}
					if (len == 0) {
						return 0;
					}
					while (start == end) {
						if (closedLocal || peerClosed) {
							return -1;
						}
						try {
							lock.wait();
						} catch (InterruptedException e) {
							Thread.currentThread().interrupt();
							throw new InterruptedIOException();
						}
						if (given) {
							throw new IOException("Stream closed");
						}
					}
					int n = Math.min(len, end - start);
					System.arraycopy(buf, start, b, off, n);
					start += n;
					if (start == end) {
						start = end = 0;
					}
					lastActivity = System.currentTimeMillis();
					return n;
				}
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
				InMemoryConnection.this.write(new byte[] { (byte) b });
			}

			@Override
			public void write(byte[] b, int off, int len) throws IOException {
				InMemoryConnection.this.write(b, off, len);
			}
		};
	}

	// ---- event delivery

	private void signal() {
		synchronized (lock) {
			if (draining || closeDelivered) {
				return;
			}
			draining = true;
		}
		hub.execute(this::drain);
	}

	private void drain() {
		hub.enterEvent();
		try {
			for (;;) {
				Runnable event;
				synchronized (lock) {
					event = next();
					if (event == null) {
						draining = false;
						return;
					}
				}
				try {
					event.run();
				} catch (Throwable t) {
					fireError(t);
				}
			}
		} finally {
			hub.leaveEvent();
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
			if (closedLocal || (peerClosed && start == end && !streamHeld)) {
				closeDelivered = true;
				start = end = 0;
				return () -> {
					try {
						p.onClose(this);
					} finally {
						synchronized (lock) {
							cancelTimers();
						}
						hub.connectionClosed(this);
					}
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
			if (streamHeld || paused || end == start) {
				return null;
			}
			HubFrame frame;
			try {
				frame = decode();
			} catch (RuntimeException e) {
				start = end = 0;
				return () -> {
					fireError(e);
					close();
				};
			}
			if (frame == null) {
				if (peerClosed) {
					// the rest can never become a frame
					start = end = 0;
					continue;
				}
				return null;
			}
			final Object message = frame.getMessage();
			return () -> p.onMessage(this, message);
		}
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
			start += frame.getConsumed();
			if (start == end) {
				start = end = 0;
			}
		}
		return frame;
	}

	@Override
	public String toString() {
		return "InMemoryConnection[" + id + " " + direction + " " + localHost + ":" + localPort + " <-> " + remoteHost
				+ ":" + remotePort + "]";
	}
}
