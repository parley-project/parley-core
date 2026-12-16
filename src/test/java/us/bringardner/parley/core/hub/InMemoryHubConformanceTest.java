package us.bringardner.parley.core.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.core.hub.memory.InMemoryHub;
import us.bringardner.parley.core.hub.memory.InMemoryHubProvider;
import us.bringardner.parley.core.hub.memory.InMemoryNetwork;

/** The in-memory hub against everything every hub must do, plus what is special to it. */
public class InMemoryHubConformanceTest extends HubConformanceTest {

	@Override
	protected Hub newHub(HubOwner owner) {
		return new InMemoryHub(new InMemoryNetwork(), owner);
	}

	@Test
	void theProviderIsFoundThroughServiceLoader() {
		boolean found = false;
		for (HubProvider p : Hubs.getProviders()) {
			found |= p instanceof InMemoryHubProvider;
		}
		assertTrue(found);
		Hub hub = Hubs.create("memory", null);
		try {
			assertTrue(hub instanceof InMemoryHub);
		} finally {
			hub.close();
		}
	}

	@Test
	void twoHubsOnTheSameNetworkMeetAsClientAndServer() throws Exception {
		InMemoryNetwork net = new InMemoryNetwork();
		Hub server = new InMemoryHub(net, null);
		Hub client = new InMemoryHub(net, null);
		try {
			Recorders servers = new Recorders();
			HubListener l = server.listen(new HubListenerSettings(0).factory(servers));
			Recorders clients = new Recorders();
			HubConnection c = client.connect("localhost", l.getPort(), false, clients);
			Recorder s = servers.next();
			s.awaitConnected();
			c.write("hi".getBytes());
			assertEquals(2, s.nextBytes().length);
			assertEquals(1, server.getConnections().size());
			assertEquals(1, client.getConnections().size());
		} finally {
			client.close();
			server.close();
		}
	}

	@Test
	void speakingPlainToASecureListenerFailsAtOnce() throws Exception {
		final javax.net.ssl.SSLContext context = javax.net.ssl.SSLContext.getDefault();
		Hub hub = newHub(new HubOwner() {
			@Override
			public HubTlsProfile getTlsProfile(HubListener listener) {
				return () -> context;
			}
		});
		try {
			HubListener l = hub.listen(new HubListenerSettings(0).secure(true).factory(new Recorders()));
			org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class,
					() -> hub.connect("localhost", l.getPort(), false, new Recorders()));
		} finally {
			hub.close();
		}
	}

	@Test
	void unknownProviderNameIsRefused() {
		try {
			Hubs.create("nope", null);
			throw new AssertionError("should have failed");
		} catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("nope"));
		}
	}
}
