package us.bringardner.parley.core.hub;

import javax.net.ssl.SSLContext;

/**
 * What the owner of a hub supplies so the hub can do TLS: the keys and trust come from the SSLContext
 * (SecureBaseObject makes it and reloads it), the rest narrows what the hub offers.
 * Servers never touch an engine or a socket: the hub builds them from this.
 */
public interface HubTlsProfile {

	/** @return the context that holds the keys and trust; never null */
	SSLContext getSslContext();

	/** @return the protocols to offer, or null for the context's defaults */
	default String[] getProtocols() {
		return null;
	}

	/** @return the cipher suites to offer, or null for the context's defaults */
	default String[] getCipherSuites() {
		return null;
	}

	/** @return true if a client-role connection checks that the server's certificate is for the host it connected to */
	default boolean isHostnameVerified() {
		return true;
	}

	/** @return true if a server-role connection must be given a client certificate */
	default boolean isClientAuthRequired() {
		return false;
	}

	/** @return true if a server-role connection asks for a client certificate but goes on without one */
	default boolean isClientAuthWanted() {
		return false;
	}
}
