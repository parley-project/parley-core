package us.bringardner.parley.core.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.ServerSocket;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.core.SecureBaseObject;
import us.bringardner.parley.core.util.AbstractCoreServer;
import us.bringardner.parley.core.util.SocketClient;

/**
 * What a server gets from AbstractCoreServer and SecureBaseObject: the TCP_NODELAY default,
 * SO_REUSEADDR on the listening socket, and the TLS availability and requireTls settings
 * that Server used to carry itself.
 */
public class TestServerSocketAndTls {

	static class Server extends AbstractCoreServer {
		@Override
		public void run() {
		}
	}

	@Test
	public void testTcpNoDelayDefaultsTrueForServerAndFalseForClient() {
		assertTrue(new Server().isTcpNoDelay());
		assertFalse(new SocketClient() {
		}.isTcpNoDelay());
	}

	@Test
	public void testTcpNoDelayCanBeTurnedOff() {
		Server server = new Server();
		server.setTcpNoDelay(false);
		assertFalse(server.isTcpNoDelay());
	}

	@Test
	public void testReuseAddressDefaultsTrueAndIsSetOnTheListeningSocket() throws Exception {
		Server server = new Server();
		server.setPort(0);
		server.setBindAddr(InetAddress.getLoopbackAddress());
		assertTrue(server.isReuseAddress());
		try {
			ServerSocket ss = server.getServerSocket();
			assertTrue(ss.isBound());
			assertTrue(ss.getReuseAddress());
		} finally {
			server.closeServerSocket();
		}
	}

	@Test
	public void testReuseAddressCanBeTurnedOff() throws Exception {
		Server server = new Server();
		server.setPort(0);
		server.setBindAddr(InetAddress.getLoopbackAddress());
		server.setReuseAddress(false);
		try {
			assertFalse(server.getServerSocket().getReuseAddress());
		} finally {
			server.closeServerSocket();
		}
	}

	@Test
	public void testListeningSocketIsNewAfterItIsClosed() throws Exception {
		Server server = new Server();
		server.setPort(0);
		server.setBindAddr(InetAddress.getLoopbackAddress());
		try {
			ServerSocket first = server.getServerSocket();
			server.closeServerSocket();
			assertTrue(first.isClosed());
			ServerSocket second = server.getServerSocket();
			assertNotSame(first, second);
			assertFalse(second.isClosed());
		} finally {
			server.closeServerSocket();
		}
	}

	@Test
	public void testTlsIsNotAvailableWithoutAKeyStore() {
		SecureBaseObject obj = new SecureBaseObject();
		assertFalse(obj.isTlsAvailable());
		//  Same answer, from the cache
		assertFalse(obj.isTlsAvailable());
	}

	@Test
	public void testRequireTlsDefaultsFalseAndCanBeSet() {
		SecureBaseObject obj = new SecureBaseObject();
		assertFalse(obj.isRequireTls());
		obj.setRequireTls(true);
		assertTrue(obj.isRequireTls());
		//  requireTls is a different setting from secure
		assertEquals(false, obj.isSecure());
	}

	@Test
	public void testLocalPortIsMinusOneUntilTheSocketIsOpen() throws Exception {
		Server server = new Server();
		server.setPort(0);
		server.setBindAddr(InetAddress.getLoopbackAddress());
		assertEquals(-1, server.getLocalPort());
		try {
			int port = server.getServerSocket().getLocalPort();
			assertTrue(port > 0);
			assertEquals(port, server.getLocalPort());
		} finally {
			server.closeServerSocket();
		}
		assertEquals(-1, server.getLocalPort());
	}

	@Test
	public void testPlainFactoriesAreTheJvmDefaults() {
		SecureBaseObject obj = new SecureBaseObject();
		assertSame(javax.net.SocketFactory.getDefault(), obj.getSocketFactory(false));
		assertSame(javax.net.ServerSocketFactory.getDefault(), obj.getServerSocketFactory(false));
	}

	@Test
	public void testSecureFactoriesComeFromTheSslContext() {
		SecureBaseObject obj = new SecureBaseObject();
		//  A context needs no key store to be made (a client has none), so these work on a bare object
		assertTrue(obj.getSocketFactory(true) instanceof javax.net.ssl.SSLSocketFactory);
		assertTrue(obj.getServerSocketFactory(true) instanceof javax.net.ssl.SSLServerSocketFactory);
	}
}
