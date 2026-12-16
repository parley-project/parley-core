package us.bringardner.parley.core.hub;

/**
 * What a hub needs to make an outbound connection: where to, whether it is TLS from the first byte, who processes it,
 * how long to wait, and optionally the local address and port to connect from.
 */
public final class HubConnectSettings {

	private final String host;
	private final int port;
	private boolean secure;
	private HubProcessorFactory factory;
	private long connectTimeout;
	private String localAddress;
	private int localPort;

	/**
	 * @param host the name or address to connect to
	 * @param port the port
	 */
	public HubConnectSettings(String host, int port) {
		if (host == null) {
			throw new IllegalArgumentException("host");
		}
		this.host = host;
		this.port = port;
	}

	public String getHost() {
		return host;
	}

	public int getPort() {
		return port;
	}

	public boolean isSecure() {
		return secure;
	}

	/** @param secure true if the connection is TLS from the first byte */
	public HubConnectSettings secure(boolean secure) {
		this.secure = secure;
		return this;
	}

	/** @return makes the connection's processor, null = the hub's default factory */
	public HubProcessorFactory getFactory() {
		return factory;
	}

	public HubConnectSettings factory(HubProcessorFactory factory) {
		this.factory = factory;
		return this;
	}

	/** @return the most time to take in milliseconds, 0 = the hub's own limit */
	public long getConnectTimeout() {
		return connectTimeout;
	}

	public HubConnectSettings connectTimeout(long milliSeconds) {
		this.connectTimeout = Math.max(0, milliSeconds);
		return this;
	}

	/** @return the local address to connect from, null = the system chooses */
	public String getLocalAddress() {
		return localAddress;
	}

	/** @return the local port to connect from, 0 = the system chooses */
	public int getLocalPort() {
		return localPort;
	}

	/**
	 * Connect from a local address and port. A hub that can't choose its local address ignores this.
	 * @param address the local address, null for the system's choice
	 * @param port the local port, 0 for the system's choice
	 */
	public HubConnectSettings local(String address, int port) {
		this.localAddress = address;
		this.localPort = Math.max(0, port);
		return this;
	}
}
