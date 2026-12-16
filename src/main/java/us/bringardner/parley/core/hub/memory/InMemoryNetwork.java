package us.bringardner.parley.core.hub.memory;

import java.io.IOException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The place in-memory hubs meet: listeners register a port here and a connect finds them by port (the host name is
 * recorded but not used, there is only one host). Nothing here touches a real network.
 */
public final class InMemoryNetwork {

	private static final InMemoryNetwork DEFAULT = new InMemoryNetwork();

	private final ConcurrentMap<Integer, InMemoryListener> listeners = new ConcurrentHashMap<>();
	private final AtomicInteger nextPort = new AtomicInteger(49152);

	/** A network of its own, so tests that use it can't see each other. */
	public InMemoryNetwork() {
	}

	/** @return the network hubs made by {@link InMemoryHubProvider} share */
	public static InMemoryNetwork getDefault() {
		return DEFAULT;
	}

	int register(int port, InMemoryListener listener) throws IOException {
		if (port != 0) {
			if (port < 0 || port > 65535) {
				throw new IOException("Bad port: " + port);
			}
			if (listeners.putIfAbsent(port, listener) != null) {
				throw new IOException("Port " + port + " is in use");
			}
			return port;
		}
		for (int i = 0; i < 20000; i++) {
			int p = nextPort.getAndUpdate(v -> v >= 65535 ? 49152 : v + 1);
			if (listeners.putIfAbsent(p, listener) == null) {
				return p;
			}
		}
		throw new IOException("No free port");
	}

	void unregister(int port, InMemoryListener listener) {
		listeners.remove(port, listener);
	}

	InMemoryListener find(int port) {
		return listeners.get(port);
	}

	int ephemeralPort() {
		return nextPort.getAndUpdate(v -> v >= 65535 ? 49152 : v + 1);
	}
}
