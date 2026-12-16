package us.bringardner.parley.core.hub;

/**
 * What a hub asks of whoever owns it (a server, a client, an application). Every method has a default, so an
 * owner answers only what it cares about.
 */
public interface HubOwner {

	/**
	 * Asked once for every connection a listener accepts, after the hub has checked the listener's own limit.
	 *
	 * @param listener the listener that accepted it
	 * @param remoteHost the client's host
	 * @param remotePort the client's port
	 * @return what to do with the connection
	 */
	default HubAdmission admit(HubListener listener, String remoteHost, int remotePort) {
		return HubAdmission.ADMITTED;
	}

	/**
	 * @param listener the listener that answered {@link HubAdmission#BUSY}, or whose limit was reached
	 * @return the bytes to write to the client before closing; empty for none
	 */
	default byte[] getBusyReply(HubListener listener) {
		return new byte[0];
	}

	/**
	 * @param listener the listener a connection came from, or null for an outgoing connection
	 * @return the profile to use for TLS, or null if this owner has none (TLS then fails)
	 */
	default HubTlsProfile getTlsProfile(HubListener listener) {
		return null;
	}
}
