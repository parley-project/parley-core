package us.bringardner.parley.core.hub;

/**
 * What a listener is opened with. A server's configured listeners use all of it; a listener a processor opens
 * needs only a port, whether it is secure, a factory if the default won't do, and perhaps one-shot.
 */
public final class HubListenerSettings {
	private String name;
	private int port;
	private String bindAddress;
	private boolean secure;
	private int maxConnections;
	private boolean oneShot;
	private HubProcessorFactory factory;
	private int backlog;
	private boolean reuseAddress = true;
	private int receiveBufferSize;
	private int sendBufferSize;
	private boolean tcpNoDelay = true;
	private boolean keepAlive;
	private long acceptErrorPause = DEFAULT_ACCEPT_ERROR_PAUSE;

	/** The default of {@link #getAcceptErrorPause()}: one second */
	public static final long DEFAULT_ACCEPT_ERROR_PAUSE = 1000;

	/** @param port the port, or 0 for any free one */
	public HubListenerSettings(int port) {
		this.port = port;
	}

	public int getPort() {
		return port;
	}

	public String getName() {
		return name;
	}

	public HubListenerSettings name(String name) {
		this.name = name;
		return this;
	}

	public String getBindAddress() {
		return bindAddress;
	}

	/** @param bindAddress a host name or address, or null for all */
	public HubListenerSettings bindAddress(String bindAddress) {
		this.bindAddress = bindAddress;
		return this;
	}

	public boolean isSecure() {
		return secure;
	}

	/** @param secure true to start TLS before the first byte */
	public HubListenerSettings secure(boolean secure) {
		this.secure = secure;
		return this;
	}

	public int getMaxConnections() {
		return maxConnections;
	}

	/** @param maxConnections the most at once, or 0 for no limit */
	public HubListenerSettings maxConnections(int maxConnections) {
		if (maxConnections < 0) {
			throw new IllegalArgumentException("maxConnections: " + maxConnections);
		}
		this.maxConnections = maxConnections;
		return this;
	}

	public boolean isOneShot() {
		return oneShot;
	}

	/** @param oneShot true to close the listener after the first connection it admits */
	public HubListenerSettings oneShot(boolean oneShot) {
		this.oneShot = oneShot;
		return this;
	}

	public HubProcessorFactory getFactory() {
		return factory;
	}

	/** @param factory the factory for this listener's connections, or null for the hub's default */
	public HubListenerSettings factory(HubProcessorFactory factory) {
		this.factory = factory;
		return this;
	}

	/** @return the number of connections the system may queue before they are accepted, 0 = the system's default */
	public int getBacklog() {
		return backlog;
	}

	public HubListenerSettings backlog(int backlog) {
		this.backlog = Math.max(0, backlog);
		return this;
	}

	/** @return true if the port can be bound while old connections to it are in TIME_WAIT (default true) */
	public boolean isReuseAddress() {
		return reuseAddress;
	}

	public HubListenerSettings reuseAddress(boolean reuseAddress) {
		this.reuseAddress = reuseAddress;
		return this;
	}

	/** @return SO_RCVBUF in bytes for the connections of this listener, 0 = the system's default */
	public int getReceiveBufferSize() {
		return receiveBufferSize;
	}

	public HubListenerSettings receiveBufferSize(int bytes) {
		this.receiveBufferSize = Math.max(0, bytes);
		return this;
	}

	/** @return SO_SNDBUF in bytes for the connections of this listener, 0 = the system's default */
	public int getSendBufferSize() {
		return sendBufferSize;
	}

	public HubListenerSettings sendBufferSize(int bytes) {
		this.sendBufferSize = Math.max(0, bytes);
		return this;
	}

	/** @return TCP_NODELAY for the connections of this listener (default true) */
	public boolean isTcpNoDelay() {
		return tcpNoDelay;
	}

	public HubListenerSettings tcpNoDelay(boolean tcpNoDelay) {
		this.tcpNoDelay = tcpNoDelay;
		return this;
	}

	/** @return SO_KEEPALIVE for the connections of this listener (default false) */
	public boolean isKeepAlive() {
		return keepAlive;
	}

	public HubListenerSettings keepAlive(boolean keepAlive) {
		this.keepAlive = keepAlive;
		return this;
	}

	/** @return how long the listener stops accepting after an accept fails, in milliseconds (default 1000) */
	public long getAcceptErrorPause() {
		return acceptErrorPause;
	}

	public HubListenerSettings acceptErrorPause(long milliSeconds) {
		this.acceptErrorPause = Math.max(0, milliSeconds);
		return this;
	}
}
