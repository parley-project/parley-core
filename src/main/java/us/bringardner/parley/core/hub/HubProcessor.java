package us.bringardner.parley.core.hub;

/**
 * The one kind of processor: it receives the events of one connection, one at a time, and may ask the connection
 * for an input stream and an output stream. Every method has a do-nothing default, so a processor overrides what it
 * wants. The hub decides which thread runs an event.
 */
public interface HubProcessor {

	/** The connection is ready. Always the first event. */
	default void onConnect(HubConnection connection) {
	}

	/**
	 * A frame the connection's decoder produced (or, with no decoder, the bytes that arrived as a byte[]).
	 * Not called while the processor holds the input stream.
	 */
	default void onMessage(HubConnection connection, Object message) {
	}

	/** Nothing was read or written for the connection's idle time. */
	default void onIdle(HubConnection connection) {
	}

	/** The connection's deadline passed. */
	default void onDeadline(HubConnection connection) {
	}

	/**
	 * The owner's login time limit passed with nobody logged in: the processor may say goodbye. The owner closes the
	 * connection (after what was written is sent) once this returns.
	 */
	default void onLoginTimeLimit(HubConnection connection) {
	}

	/** The owner's session handling saw too many failed logins; the hub only delivers the event. */
	default void onTooManyLoginFailures(HubConnection connection) {
	}

	/** A problem with the connection, or an exception from one of this processor's other events. */
	default void onError(HubConnection connection, Throwable error) {
	}

	/** The connection closed, however it closed. Always the last event, delivered once. */
	default void onClose(HubConnection connection) {
	}
}
