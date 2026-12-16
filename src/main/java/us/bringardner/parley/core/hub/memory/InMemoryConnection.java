package us.bringardner.parley.core.hub.memory;

import java.io.IOException;
import java.security.cert.Certificate;
import java.util.Arrays;

import us.bringardner.parley.core.hub.AbstractHubConnection;
import us.bringardner.parley.core.hub.HubConnection;
import us.bringardner.parley.core.hub.HubDirection;
import us.bringardner.parley.core.hub.HubOwner;
import us.bringardner.parley.core.hub.HubProcessorFactory;
import us.bringardner.parley.core.hub.HubTlsProfile;
import us.bringardner.parley.core.hub.HubTlsRole;

/**
 * One end of an in-memory connection. Bytes written here are appended to the peer's buffer; everything else (events,
 * decoder, streams, timers) is {@link AbstractHubConnection}.
 */
class InMemoryConnection extends AbstractHubConnection {

	private final InMemoryHub hub;
	private volatile InMemoryConnection peer;

	// guarded by tlsLock
	private final Object tlsLock = new Object();
	private boolean secure;
	private boolean compressed;
	private HubTlsRole role;
	private String tlsProtocol;
	private String tlsCipher;
	private long throttle;

	InMemoryConnection(InMemoryHub hub, InMemoryListener listener, HubDirection direction, String localHost,
			int localPort, String remoteHost, int remotePort) {
		super(hub.nextId(), listener, direction, localHost, localPort, remoteHost, remotePort, hub.getExecutor(),
				hub.getScheduler());
		this.hub = hub;
	}

	void link(InMemoryConnection other) {
		this.peer = other;
	}

	/** Make the processor and start delivering events. */
	void activate(HubProcessorFactory factory) {
		activate(factory.create(this));
	}

	/** Bytes from the peer. */
	void receive(byte[] bytes) {
		received(bytes);
	}

	/** The peer closed. */
	void peerClosed() {
		inputEnded();
	}

	@Override
	protected void sendBytes(byte[] data, int offset, int length) throws IOException {
		InMemoryConnection p = peer;
		if (p == null || p.isClosedLocal()) {
			throw new IOException("Connection closed by peer");
		}
		p.receive(Arrays.copyOfRange(data, offset, offset + length));
	}

	@Override
	protected void closeTransport() {
		InMemoryConnection p = peer;
		if (p != null) {
			p.peerClosed();
		}
	}

	@Override
	protected void enterEvent() {
		hub.enterEvent();
	}

	@Override
	protected void leaveEvent() {
		hub.leaveEvent();
	}

	@Override
	protected void closed() {
		hub.connectionClosed(this);
	}

	// ---- TLS (simulated)

	@Override
	public boolean isSecure() {
		synchronized (tlsLock) {
			return secure;
		}
	}

	@Override
	public String getTlsProtocol() {
		synchronized (tlsLock) {
			return secure ? tlsProtocol : null;
		}
	}

	@Override
	public String getTlsCipherSuite() {
		synchronized (tlsLock) {
			return secure ? tlsCipher : null;
		}
	}

	@Override
	public HubTlsRole getTlsRole() {
		synchronized (tlsLock) {
			return secure ? role : null;
		}
	}

	@Override
	public Certificate[] getPeerCertificates() {
		return null;
	}

	@Override
	public void startTls(HubTlsRole wanted, HubConnection resume) throws IOException {
		if (!isOpen()) {
			throw new IOException("Connection is closed");
		}
		synchronized (tlsLock) {
			if (secure) {
				throw new IOException("Connection is already secure");
			}
		}
		HubOwner owner = hub.getOwner();
		HubTlsProfile profile = owner == null ? null : owner.getTlsProfile(getListener());
		if (profile == null) {
			throw new IOException("No TLS profile");
		}
		if (resume != null && (!(resume instanceof InMemoryConnection) || !resume.isSecure())) {
			throw new IOException("The connection to resume is not secure");
		}
		String[] protocols = profile.getProtocols();
		String[] ciphers = profile.getCipherSuites();
		synchronized (tlsLock) {
			secure = true;
			role = wanted != null ? wanted : getDirection() == HubDirection.OUTBOUND ? HubTlsRole.CLIENT : HubTlsRole.SERVER;
			tlsProtocol = protocols != null && protocols.length > 0 ? protocols[0] : "TLSv1.3";
			tlsCipher = ciphers != null && ciphers.length > 0 ? ciphers[0] : "TLS_AES_256_GCM_SHA384";
		}
	}

	@Override
	public void stopTls() throws IOException {
		synchronized (tlsLock) {
			if (!secure) {
				throw new IOException("Connection is not secure");
			}
			secure = false;
			role = null;
			tlsProtocol = null;
			tlsCipher = null;
		}
	}

	@Override
	public void startCompression() throws IOException {
		if (!isOpen()) {
			throw new IOException("Connection is closed");
		}
		synchronized (tlsLock) {
			compressed = true;
		}
	}

	@Override
	public boolean isCompressed() {
		synchronized (tlsLock) {
			return compressed;
		}
	}

	@Override
	public void setInputThrottle(long bytesPerSecond) {
		if (bytesPerSecond < 0) {
			throw new IllegalArgumentException("bytesPerSecond: " + bytesPerSecond);
		}
		synchronized (tlsLock) {
			throttle = bytesPerSecond;
		}
	}

	@Override
	public long getInputThrottle() {
		synchronized (tlsLock) {
			return throttle;
		}
	}

	@Override
	public long getPendingBytes() {
		return 0;
	}
}
