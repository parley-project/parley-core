package us.bringardner.parley.core.hub;

/**
 * Lets a hub implementation be found with {@link java.util.ServiceLoader}: a module lists its provider in
 * <code>META-INF/services/us.bringardner.parley.core.hub.HubProvider</code>. See {@link Hubs}.
 */
public interface HubProvider {

	/** @return the name callers can ask for, for example "memory" or "channel" */
	String getName();

	/** @return which provider {@link Hubs#create(HubOwner)} picks when none is named: the highest wins */
	int getPriority();

	/** @return a new hub that has its own listeners and connections */
	Hub create(HubOwner owner);
}
