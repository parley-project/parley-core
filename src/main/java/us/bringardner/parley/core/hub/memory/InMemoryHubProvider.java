package us.bringardner.parley.core.hub.memory;

import us.bringardner.parley.core.hub.Hub;
import us.bringardner.parley.core.hub.HubOwner;
import us.bringardner.parley.core.hub.HubProvider;

/** Offers the in-memory hub through ServiceLoader. Its priority is 0, so any real hub that is installed is picked first. */
public class InMemoryHubProvider implements HubProvider {

	public static final String NAME = "memory";

	@Override
	public String getName() {
		return NAME;
	}

	@Override
	public int getPriority() {
		return 0;
	}

	@Override
	public Hub create(HubOwner owner) {
		return new InMemoryHub(InMemoryNetwork.getDefault(), owner);
	}
}
