package us.bringardner.parley.core.hub;

/** Turns the bytes that arrived on a connection (after TLS and compression are removed) into messages. */
@FunctionalInterface
public interface HubDecoder {

	/**
	 * @param data the unread bytes; only the first <code>length</code> are valid, and the array is not kept
	 * @param length how many bytes are valid
	 * @return the first frame, or null if the bytes hold only part of one (the hub calls again with more)
	 */
	HubFrame decode(byte[] data, int length);

	/**
	 * How long the longest message can be, in bytes, its header included. A hub keeps up to this much of a message
	 * that isn't complete yet; one that needs more is an error, which closes the connection. The hub never keeps less
	 * than {@link AbstractHubConnection#MAX_BUFFERED}, the default, so only a protocol with longer messages says more.
	 */
	default int getMaxMessageSize() {
		return AbstractHubConnection.MAX_BUFFERED;
	}

	/**
	 * Asked after {@link #decode} returns null: how many bytes, counted from the start of the data, the message needs
	 * before there is any point in calling decode again, or 0 when that isn't known. A decoder whose messages start with
	 * their length answers it, so a long message isn't copied and examined again every time a part of it arrives.
	 */
	default int getBytesNeeded() {
		return 0;
	}
}
