package us.bringardner.parley.core.hub.memory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import us.bringardner.parley.core.NamedExecutors;
import us.bringardner.parley.core.hub.Hub;
import us.bringardner.parley.core.hub.HubAdmission;
import us.bringardner.parley.core.hub.HubConnectSettings;
import us.bringardner.parley.core.hub.HubConnection;
import us.bringardner.parley.core.hub.HubDirection;
import us.bringardner.parley.core.hub.HubListener;
import us.bringardner.parley.core.hub.HubListenerSettings;
import us.bringardner.parley.core.hub.HubOwner;
import us.bringardner.parley.core.hub.HubProcessorFactory;

/**
 * A hub that connects listeners and clients through memory: no sockets, no channels, nothing from java.net. A client and
 * a server (or two tests) meet on an {@link InMemoryNetwork}; bytes written on one connection arrive on its peer.
 * <p>
 * TLS is simulated: starting TLS needs a profile from the owner, as a real hub does, and then the connection reports
 * itself secure with its role, but no bytes are encrypted. Compression and the input throttle are recorded and
 * reported but change nothing, since nothing here is slow or large.
 * <p>
 * Every connection's events are delivered one at a time on a thread of the hub's pool.
 */
public class InMemoryHub implements Hub {

	private static final int CLOSE_WAIT_SECONDS = 10;

	private final InMemoryNetwork network;
	private volatile HubOwner owner;
	private volatile HubProcessorFactory defaultFactory;
	private final List<InMemoryListener> listeners = new CopyOnWriteArrayList<>();
	private final Set<InMemoryConnection> connections = ConcurrentHashMap.newKeySet();
	private final AtomicLong ids = new AtomicLong();
	private final AtomicBoolean closed = new AtomicBoolean();
	private final ExecutorService executor;
	private final ScheduledExecutorService scheduler;
	private final Object closeLock = new Object();
	/** true on a thread that is running one of this hub's events */
	private final ThreadLocal<Boolean> inEvent = new ThreadLocal<>();

	/**
	 * @param network where this hub's listeners register and its connects look
	 * @param owner who is asked to admit connections and for a TLS profile, or null
	 */
	public InMemoryHub(InMemoryNetwork network, HubOwner owner) {
		this.network = network;
		this.owner = owner;
		this.executor = NamedExecutors.cached("InMemoryHub");
		this.scheduler = NamedExecutors.singleThreadScheduled("InMemoryHub-timer");
	}

	public InMemoryHub(HubOwner owner) {
		this(InMemoryNetwork.getDefault(), owner);
	}

	@Override
	public void setOwner(HubOwner owner) {
		this.owner = owner;
	}

	@Override
	public HubOwner getOwner() {
		return owner;
	}

	@Override
	public void setDefaultFactory(HubProcessorFactory factory) {
		this.defaultFactory = factory;
	}

	@Override
	public HubProcessorFactory getDefaultFactory() {
		return defaultFactory;
	}

	boolean isOpen() {
		return !closed.get();
	}

	private void checkOpen() throws IOException {
		if (closed.get()) {
			throw new IOException("Hub is closed");
		}
	}

	@Override
	public HubListener listen(HubListenerSettings settings) throws IOException {
		checkOpen();
		if (settings.getFactory() == null && defaultFactory == null) {
			throw new IllegalStateException("No processor factory for the listener or the hub");
		}
		InMemoryListener l = new InMemoryListener(this, settings, 0);
		l.setPort(network.register(settings.getPort(), l));
		listeners.add(l);
		if (closed.get()) {
			l.close();
			throw new IOException("Hub is closed");
		}
		return l;
	}

	void listenerClosed(InMemoryListener l) {
		network.unregister(l.getPort(), l);
		listeners.remove(l);
	}

	@Override
	public HubConnection connect(HubConnectSettings settings) throws IOException {
		String host = settings.getHost();
		int port = settings.getPort();
		boolean secure = settings.isSecure();
		HubProcessorFactory factory = settings.getFactory();
		checkOpen();
		HubProcessorFactory clientFactory = factory != null ? factory : defaultFactory;
		if (clientFactory == null) {
			throw new IllegalStateException("No processor factory for the connect or the hub");
		}
		InMemoryListener l = network.find(port);
		if (l == null || !l.isOpen() || !l.hub.isOpen()) {
			throw new IOException("Connection refused: " + host + ":" + port);
		}
		if (secure != l.isSecure()) {
			throw new IOException("TLS handshake failed: secure=" + secure + " but the listener's secure=" + l.isSecure());
		}
		InMemoryHub server = l.hub;
		String clientHost = "127.0.0.1";
		int clientPort = network.ephemeralPort();

		InMemoryConnection client = new InMemoryConnection(this, null, HubDirection.OUTBOUND, clientHost, clientPort,
				host, port);
		HubOwner serverOwner = server.owner;

		HubAdmission answer;
		if (!l.tryReserve()) {
			answer = HubAdmission.BUSY;
		} else {
			answer = serverOwner == null ? HubAdmission.ADMITTED : serverOwner.admit(l, clientHost, clientPort);
			if (answer == null) {
				answer = HubAdmission.NOT_ALLOWED;
			}
			if (answer != HubAdmission.ADMITTED) {
				l.release();
			}
		}
		if (answer != HubAdmission.ADMITTED) {
			byte[] reply = answer == HubAdmission.BUSY && serverOwner != null ? serverOwner.getBusyReply(l) : null;
			return rejected(client, clientFactory, reply);
		}

		HubProcessorFactory serverFactory = l.factory != null ? l.factory : server.defaultFactory;
		if (serverFactory == null) {
			l.release();
			if (serverOwner != null) {
				serverOwner.admissionRevoked(l, clientHost, clientPort);
			}
			return rejected(client, clientFactory, null);
		}
		InMemoryConnection accepted = new InMemoryConnection(server, l, HubDirection.INBOUND, "127.0.0.1", port,
				clientHost, clientPort);
		client.link(accepted);
		accepted.link(client);
		if (secure) {
			try {
				client.startTls();
				accepted.startTls();
			} catch (IOException e) {
				l.release();
				if (serverOwner != null) {
					serverOwner.admissionRevoked(l, clientHost, clientPort);
				}
				throw new IOException("TLS handshake failed: " + e.getMessage(), e);
			}
		}
		connections.add(client);
		server.connections.add(accepted);
		if (l.isOneShot()) {
			l.close();
		}
		accepted.activate(serverFactory);
		client.activate(clientFactory);
		return client;
	}

	/** The client of a connection that was refused still gets what a refused client gets: the reply, if any, then a close. */
	private HubConnection rejected(InMemoryConnection client, HubProcessorFactory factory, byte[] reply) {
		connections.add(client);
		client.activate(factory);
		if (reply != null && reply.length > 0) {
			client.receive(reply);
		}
		client.peerClosed();
		return client;
	}

	@Override
	public List<HubListener> getListeners() {
		return new ArrayList<HubListener>(listeners);
	}

	@Override
	public List<HubConnection> getConnections() {
		return new ArrayList<HubConnection>(connections);
	}

	// ---- used by the connections

	void execute(Runnable task) {
		try {
			executor.execute(task);
		} catch (RejectedExecutionException e) {
			// the hub is gone: finish the work here so nothing is left open
			task.run();
		}
	}

	java.util.concurrent.Executor getExecutor() {
		return this::execute;
	}

	ScheduledExecutorService getScheduler() {
		return scheduler;
	}

	long nextId() {
		return ids.incrementAndGet();
	}

	void enterEvent() {
		inEvent.set(Boolean.TRUE);
	}

	void leaveEvent() {
		inEvent.remove();
	}

	void connectionClosed(InMemoryConnection c) {
		connections.remove(c);
		if (c.getListener() instanceof InMemoryListener) {
			((InMemoryListener) c.getListener()).release();
		}
		synchronized (closeLock) {
			closeLock.notifyAll();
		}
	}

	@Override
	public void close() {
		if (!closed.compareAndSet(false, true)) {
			return;
		}
		for (InMemoryListener l : new ArrayList<>(listeners)) {
			l.close();
		}
		for (InMemoryConnection c : new ArrayList<>(connections)) {
			c.close();
		}
		boolean onEventThread = inEvent.get() != null;
		if (!onEventThread) {
			long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(CLOSE_WAIT_SECONDS);
			synchronized (closeLock) {
				while (!connections.isEmpty()) {
					long left = end - System.nanoTime();
					if (left <= 0) {
						break;
					}
					try {
						TimeUnit.NANOSECONDS.timedWait(closeLock, left);
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
						break;
					}
				}
			}
		}
		scheduler.shutdownNow();
		executor.shutdown();
		if (!onEventThread) {
			try {
				executor.awaitTermination(CLOSE_WAIT_SECONDS, TimeUnit.SECONDS);
				scheduler.awaitTermination(CLOSE_WAIT_SECONDS, TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
	}
}
