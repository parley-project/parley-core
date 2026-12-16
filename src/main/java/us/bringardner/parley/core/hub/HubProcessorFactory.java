package us.bringardner.parley.core.hub;

/** Creates the processor for a connection. An owner gives one to the hub as a default and may give another to a listener or a connect. */
@FunctionalInterface
public interface HubProcessorFactory {

	/**
	 * @param connection the new connection (not yet connected: wait for onConnect before using it)
	 * @return the processor for it; never null
	 */
	HubProcessor create(HubConnection connection);
}
