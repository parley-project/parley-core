package us.bringardner.parley.core.hub;

import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;

/** The front door: finds the installed {@link HubProvider}s and makes hubs. */
public final class Hubs {

	private Hubs() {
	}

	/** @return the installed providers, highest priority first */
	public static List<HubProvider> getProviders() {
		List<HubProvider> ret = new ArrayList<>();
		for (HubProvider p : ServiceLoader.load(HubProvider.class, Hubs.class.getClassLoader())) {
			ret.add(p);
		}
		ret.sort((a, b) -> Integer.compare(b.getPriority(), a.getPriority()));
		return ret;
	}

	/**
	 * @param owner the hub's owner, or null
	 * @return a hub from the provider with the highest priority
	 * @throws IllegalStateException if none is installed
	 */
	public static Hub create(HubOwner owner) {
		List<HubProvider> all = getProviders();
		if (all.isEmpty()) {
			throw new IllegalStateException("No HubProvider is installed");
		}
		return all.get(0).create(owner);
	}

	/**
	 * @param name a provider's name
	 * @param owner the hub's owner, or null
	 * @return a hub from that provider
	 * @throws IllegalArgumentException if no provider has that name
	 */
	public static Hub create(String name, HubOwner owner) {
		for (HubProvider p : getProviders()) {
			if (p.getName().equals(name)) {
				return p.create(owner);
			}
		}
		throw new IllegalArgumentException("No HubProvider named " + name);
	}
}
