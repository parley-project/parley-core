package us.bringardner.parley.core.hub;

import java.io.Closeable;
import java.io.IOException;
import java.util.List;

/**
 * Owns every thread, selector, socket and TLS engine of the connections that come from it. No code outside a hub knows
 * how connections are made. A hub listens and connects out; the owner gives it a {@link HubOwner} (admission and TLS
 * profile) and a {@link HubProcessorFactory}.
 */
public interface Hub extends Closeable {

	/** @param owner who the hub asks to admit connections and for a TLS profile, or null for none */
	void setOwner(HubOwner owner);

	HubOwner getOwner();

	/** @param factory used for every listener or connect that has none of its own */
	void setDefaultFactory(HubProcessorFactory factory);

	HubProcessorFactory getDefaultFactory();

	/**
	 * Start listening.
	 *
	 * @throws IOException if the port is in use or the settings can't be used
	 * @throws IllegalStateException if neither the settings nor the hub has a factory
	 */
	HubListener listen(HubListenerSettings settings) throws IOException;

	/** Listen on a port (0 for any free one) with the default factory and no limit. */
	default HubListener listen(int port) throws IOException {
		return listen(new HubListenerSettings(port));
	}

	/**
	 * Connect out.
	 *
	 * @param host a host name or address
	 * @param port the port
	 * @param secure true to start TLS before the first byte
	 * @param factory the factory for the connection, or null for the hub's default
	 * @return the connection; wait for onConnect before using it
	 * @throws IOException if it can't connect
	 */
	/**
	 * Connect to a listener.
	 * @throws java.net.SocketTimeoutException if the time in the settings passed before the connection was made
	 */
	HubConnection connect(HubConnectSettings settings) throws IOException;

	default HubConnection connect(String host, int port, boolean secure, HubProcessorFactory factory) throws IOException {
		return connect(new HubConnectSettings(host, port).secure(secure).factory(factory));
	}

	/** Same as the connect above, giving up when the connection is not made within the time (0 = the hub's own limit). */
	default HubConnection connect(String host, int port, boolean secure, HubProcessorFactory factory, long connectTimeoutMillis)
			throws IOException {
		return connect(new HubConnectSettings(host, port).secure(secure).factory(factory).connectTimeout(connectTimeoutMillis));
	}

	/** Connect out, not secure, with the hub's default factory. */
	default HubConnection connect(String host, int port) throws IOException {
		return connect(host, port, false, null);
	}

	/** @return the open listeners */
	List<HubListener> getListeners();

	/** @return the open connections, of every listener and every connect */
	List<HubConnection> getConnections();

	/** Close every listener and connection (their processors get onClose) and stop every thread the hub started. */
	@Override
	void close();
}
