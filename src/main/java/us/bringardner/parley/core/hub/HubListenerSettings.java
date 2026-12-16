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
}
