package us.bringardner.parley.core.hub;

/**
 * The owner's answer when the hub asks whether to take a connection that was just accepted.
 * The hub carries the answer out, including writing the busy reply.
 */
public enum HubAdmission {
	/** Take the connection: it gets a processor. */
	ADMITTED,
	/** Too many connections right now: write the busy reply, then close. */
	BUSY,
	/** The client is banned: close without a reply. */
	BANNED,
	/** The client may not use this listener: close without a reply. */
	NOT_ALLOWED
}
