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
}
