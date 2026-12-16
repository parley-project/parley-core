package us.bringardner.parley.core.hub;

/** Which side of the TLS handshake a connection plays. By default it matches the direction (outbound is the client). */
public enum HubTlsRole {
	CLIENT, SERVER
}
