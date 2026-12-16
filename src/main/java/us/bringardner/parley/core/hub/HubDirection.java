package us.bringardner.parley.core.hub;

/** Which side started a connection. */
public enum HubDirection {
	/** Accepted from a listener. */
	INBOUND,
	/** Started with {@link Hub#connect}. */
	OUTBOUND
}
