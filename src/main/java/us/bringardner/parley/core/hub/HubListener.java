package us.bringardner.parley.core.hub;

import java.io.Closeable;

/** The handle of a listener: what a caller gets back from {@link Hub#listen} and can close. */
public interface HubListener extends Closeable {

	/** @return the name, or null for a listener a processor opened */
	String getName();

	/** @return the port the listener is on (never 0, even if 0 was asked for) */
	int getPort();

	/** @return the address it is bound to, or null for all */
	String getBindAddress();

	/** @return true if every connection is secure from its first byte */
	boolean isSecure();

	/** @return the most connections it holds at once, or 0 for no limit */
	int getMaxConnections();

	/** @return how many connections it has accepted that are still open */
	int getConnectionCount();

	/** @return true if it closes after the first connection it admits */
	boolean isOneShot();

	/** @return true until it is closed */
	boolean isOpen();

	/** Stop listening. Connections it already accepted stay open. */
	@Override
	void close();
}
