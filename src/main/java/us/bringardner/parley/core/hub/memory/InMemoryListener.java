package us.bringardner.parley.core.hub.memory;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import us.bringardner.parley.core.hub.HubListener;
import us.bringardner.parley.core.hub.HubListenerSettings;
import us.bringardner.parley.core.hub.HubProcessorFactory;

class InMemoryListener implements HubListener {

	final InMemoryHub hub;
	private final String name;
	private volatile int port;
	private final String bindAddress;
	private final boolean secure;
	private final int maxConnections;
	private final boolean oneShot;
	final HubProcessorFactory factory;
	private final AtomicInteger count = new AtomicInteger();
	private final AtomicBoolean open = new AtomicBoolean(true);

	InMemoryListener(InMemoryHub hub, HubListenerSettings settings, int port) {
		this.hub = hub;
		this.name = settings.getName();
		this.port = port;
		this.bindAddress = settings.getBindAddress();
		this.secure = settings.isSecure();
		this.maxConnections = settings.getMaxConnections();
		this.oneShot = settings.isOneShot();
		this.factory = settings.getFactory();
	}

	void setPort(int port) {
		this.port = port;
	}

	@Override
	public String getName() {
		return name;
	}

	@Override
	public int getPort() {
		return port;
	}

	@Override
	public String getBindAddress() {
		return bindAddress;
	}

	@Override
	public boolean isSecure() {
		return secure;
	}

	@Override
	public int getMaxConnections() {
		return maxConnections;
	}

	@Override
	public int getConnectionCount() {
		return count.get();
	}

	@Override
	public boolean isOneShot() {
		return oneShot;
	}

	@Override
	public boolean isOpen() {
		return open.get();
	}

	/** Takes a place if the listener is open and under its limit. */
	boolean tryReserve() {
		for (;;) {
			int c = count.get();
			if (maxConnections > 0 && c >= maxConnections) {
				return false;
			}
			if (count.compareAndSet(c, c + 1)) {
				return true;
			}
		}
	}

	void release() {
		count.decrementAndGet();
	}

	@Override
	public void close() {
		if (open.compareAndSet(true, false)) {
			hub.listenerClosed(this);
		}
	}
}
