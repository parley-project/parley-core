package us.bringardner.parley.core.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.cert.X509Certificate;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import us.bringardner.parley.core.SecureBaseObject;
import us.bringardner.parley.core.util.AbstractCoreServer;

/**
 * SecureBaseObject.reloadKeyStore(): a renewed certificate is offered to new connections on a listening
 * secure server without it being restarted, and a reload that fails changes nothing.
 * The certificates are real (keytool) and the checks are real TLS handshakes with a client
 * that accepts any certificate and reports which one it was given.
 */
public class TestReloadKeyStore {

	private static final String PASSWORD = "changeit";
	private static final long WAIT_SECONDS = 20;

	private static File dir;
	private static File storeOne;
	private static File storeTwo;
	private static File storeOtherPassword;

	private final List<AutoCloseable> toClose = new ArrayList<>();

	@BeforeAll
	public static void setUp() throws Exception {
		dir = Files.createTempDirectory("parley-reload").toFile();
		storeOne = keytool("one.p12", "CN=one", PASSWORD);
		storeTwo = keytool("two.p12", "CN=two", PASSWORD);
		storeOtherPassword = keytool("other-password.p12", "CN=three", "different");
	}

	private static File keytool(String name, String dname, String password) throws Exception {
		File ks = new File(dir, name);
		String keytool = System.getProperty("java.home")+File.separator+"bin"+File.separator+"keytool";
		ProcessBuilder pb = new ProcessBuilder(keytool, "-genkeypair", "-noprompt",
				"-alias", "server", "-dname", dname,
				"-keystore", ks.getAbsolutePath(), "-storetype", "PKCS12",
				"-storepass", password, "-keypass", password,
				"-keyalg", "RSA", "-keysize", "2048", "-validity", "2");
		pb.redirectErrorStream(true);
		Process p = pb.start();
		String out = new String(p.getInputStream().readAllBytes());
		assertTrue(p.waitFor(60, TimeUnit.SECONDS), "keytool did not finish");
		assertEquals(0, p.exitValue(), "keytool failed: "+out);
		return ks;
	}

	@AfterEach
	public void closeAll() throws Exception {
		for(AutoCloseable c : toClose) {
			c.close();
		}
		toClose.clear();
	}

	/** The key store a test changes: the live file starts as a copy of the one given */
	private File live(File from) throws IOException {
		File ret = File.createTempFile("live", ".p12", dir);
		put(ret, from);
		return ret;
	}

	/** Replace the file in one step, as a renewal tool would, so nobody sees it half written */
	private static void put(File live, File from) throws IOException {
		File tmp = new File(live.getPath()+".new");
		Files.copy(from.toPath(), tmp.toPath(), StandardCopyOption.REPLACE_EXISTING);
		Files.move(tmp.toPath(), live.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
	}

	/** A secure server that completes the handshake of every connection and closes it */
	static class Server extends AbstractCoreServer {
		volatile boolean ready;

		Server(File keyStore) {
			setPort(0);
			setBindAddr(InetAddress.getLoopbackAddress());
			setAcceptTimeout(100);
			setSecure(true);
			setKeyStoreType("PKCS12");
			setKeyStoreFileName(keyStore.getAbsolutePath());
			setKeyStorePassword(PASSWORD);
		}

		@Override
		public void run() {
			ServerSocket ss;
			try {
				ss = getServerSocket();
			} catch (Exception e) {
				return;
			}
			started = running = true;
			ready = true;
			while( !stopping ) {
				try(SSLSocket s = (SSLSocket)ss.accept()) {
					s.startHandshake();
				} catch (java.net.SocketTimeoutException e) {
					// look at stopping again
				} catch (Exception e) {
					// a client that gave up, or the socket was closed by stop()
				}
			}
		}
	}

	private Server start(File keyStore) throws Exception {
		Server server = new Server(keyStore);
		toClose.add(() -> {
			server.stop(TimeUnit.SECONDS.toMillis(WAIT_SECONDS), false);
			server.closeServerSocket();
		});
		server.start();
		long end = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(WAIT_SECONDS);
		while( !server.ready && System.currentTimeMillis() < end ) {
			Thread.sleep(10);
		}
		assertTrue(server.ready, "The server should be listening");
		return server;
	}

	private static SSLContext trustAll() throws Exception {
		TrustManager tm = new X509TrustManager() {
			@Override
			public void checkClientTrusted(X509Certificate[] chain, String authType) {
			}

			@Override
			public void checkServerTrusted(X509Certificate[] chain, String authType) {
			}

			@Override
			public X509Certificate[] getAcceptedIssuers() {
				return new X509Certificate[0];
			}
		};
		SSLContext ret = SSLContext.getInstance("TLS");
		ret.init(null, new TrustManager[] {tm}, new SecureRandom());
		return ret;
	}

	/** Connect, finish the handshake and return the name the server's certificate was made for */
	private static String certificateName(SSLContext client, int port) throws Exception {
		try(SSLSocket s = (SSLSocket)client.getSocketFactory().createSocket()) {
			s.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 5000);
			s.setSoTimeout(5000);
			s.startHandshake();
			X509Certificate cert = (X509Certificate)s.getSession().getPeerCertificates()[0];
			return cert.getSubjectX500Principal().getName();
		}
	}

	/** Run something that logs a warning without it showing in the test output; returns what it logged to System.err */
	private static <T> T quiet(SecureBaseObject who, Callable<T> what) throws Exception {
		Logger logger = Logger.getLogger(who.getClass().getName());
		Level before = logger.getLevel();
		PrintStream err = System.err;
		ByteArrayOutputStream captured = new ByteArrayOutputStream();
		logger.setLevel(Level.OFF);
		try(PrintStream q = new PrintStream(captured, true, "UTF-8")) {
			System.setErr(q);
			return what.call();
		} finally {
			System.setErr(err);
			logger.setLevel(before);
		}
	}

	/** Reload with the INFO line the reload logs kept out of the test output */
	private static boolean reload(SecureBaseObject who) throws Exception {
		return quiet(who, who::reloadKeyStore);
	}

	@Test
	public void testARunningSecureServerOffersTheRenewedCertificateWithoutRestarting() throws Exception {
		File live = live(storeOne);
		Server server = start(live);
		int port = server.getLocalPort();
		ServerSocket listener = server.getServerSocket();
		SSLContext client = trustAll();

		assertEquals("CN=one", certificateName(client, port));

		put(live, storeTwo);
		assertEquals("CN=one", certificateName(client, port), "Nothing changes until the reload is asked for");

		assertTrue(reload(server), "The certificate is a different one");

		assertEquals("CN=two", certificateName(client, port));
		assertEquals(port, server.getLocalPort(), "The same port");
		assertTrue(server.isAlive());
		assertFalse(listener.isClosed(), "The listening socket is the one that was open");
		assertTrue(listener == server.getServerSocket());
	}

	@Test
	public void testAReloadThatFailsKeepsTheKeysInUseAndSaysWhy() throws Exception {
		File live = live(storeOne);
		Server server = start(live);
		int port = server.getLocalPort();
		SSLContext client = trustAll();
		assertEquals("CN=one", certificateName(client, port));

		Files.write(live.toPath(), new byte[] {1, 2, 3, 4});
		IOException e = assertThrows(IOException.class, () -> quiet(server, () -> {
			server.reloadKeyStore();
			return null;
		}));
		assertTrue(e.getMessage().contains("was not reloaded"), e.getMessage());
		assertTrue(e.getMessage().contains(live.getAbsolutePath()), e.getMessage());
		assertNotNull(e.getCause());

		assertEquals("CN=one", certificateName(client, port), "The old keys are still used");

		//  and a good file is taken once it is there
		put(live, storeTwo);
		assertTrue(reload(server), "The certificate is a different one");
		assertEquals("CN=two", certificateName(client, port));
	}

	@Test
	public void testAKeyStoreWithAnotherPasswordKeepsTheKeysAndHintsAtThePassword() throws Exception {
		File live = live(storeOne);
		Server server = start(live);
		int port = server.getLocalPort();
		SSLContext client = trustAll();

		put(live, storeOtherPassword);
		IOException e = assertThrows(IOException.class, () -> quiet(server, () -> {
			server.reloadKeyStore();
			return null;
		}));
		assertTrue(e.getMessage().contains(server.propertyName(SecureBaseObject.PROPERTY_PASS_PHRASE)), e.getMessage());
		assertFalse(e.getMessage().contains(PASSWORD), "The password is never in the message");
		assertEquals("CN=one", certificateName(client, port));
	}

	@Test
	public void testAKeyStoreWithNoKeysIsNotTaken() throws Exception {
		File live = live(storeOne);
		Server server = start(live);
		int port = server.getLocalPort();
		SSLContext client = trustAll();

		File empty = new File(dir, "empty.p12");
		java.security.KeyStore ks = java.security.KeyStore.getInstance("PKCS12");
		ks.load(null, PASSWORD.toCharArray());
		try(java.io.OutputStream out = Files.newOutputStream(empty.toPath())) {
			ks.store(out, PASSWORD.toCharArray());
		}
		put(live, empty);

		IOException e = assertThrows(IOException.class, () -> quiet(server, () -> {
			server.reloadKeyStore();
			return null;
		}));
		assertTrue(e.getMessage().contains("no keys"), e.getMessage());
		assertEquals("CN=one", certificateName(client, port));
	}

	@Test
	public void testAMissingFileKeepsTheKeys() throws Exception {
		File live = live(storeOne);
		Server server = start(live);
		int port = server.getLocalPort();
		SSLContext client = trustAll();

		Files.delete(live.toPath());
		assertThrows(IOException.class, () -> quiet(server, () -> {
			server.reloadKeyStore();
			return null;
		}));
		assertEquals("CN=one", certificateName(client, port));
	}

	@Test
	public void testConnectionsWhileReloadingAllFinishWithOneOfTheCertificates() throws Exception {
		File live = live(storeOne);
		Server server = start(live);
		int port = server.getLocalPort();
		SSLContext client = trustAll();

		ExecutorService pool = Executors.newFixedThreadPool(4);
		try {
			List<Future<String>> results = new ArrayList<>();
			for(int t = 0; t < 4; t++) {
				results.add(pool.submit(() -> {
					String last = null;
					for(int i = 0; i < 15; i++) {
						last = certificateName(client, port);
						if( !last.equals("CN=one") && !last.equals("CN=two") ) {
							return last;
						}
					}
					return "ok";
				}));
			}
			for(int i = 0; i < 6; i++) {
				put(live, i % 2 == 0 ? storeTwo : storeOne);
				reload(server);
			}
			for(Future<String> f : results) {
				assertEquals("ok", f.get(WAIT_SECONDS, TimeUnit.SECONDS));
			}
		} finally {
			pool.shutdownNow();
		}
		//  the last reload put storeOne (i == 5) back
		assertEquals("CN=one", certificateName(client, port));
	}

	@Test
	public void testReloadBeforeAnyKeysWereReadBuildsThemFromTheFile() throws Exception {
		File live = live(storeOne);
		SecureBaseObject sbo = new SecureBaseObject();
		sbo.setKeyStoreType("PKCS12");
		sbo.setKeyStoreFileName(live.getAbsolutePath());
		sbo.setKeyStorePassword(PASSWORD);

		assertTrue(reload(sbo), "Nothing was in use before, so the keys are new");
		assertTrue(sbo.isTlsAvailable());
		assertNotNull(sbo.getSSLContext());
		assertNull(sbo.getTlsProblem());
	}

	@Test
	public void testTlsThatWasNotAvailableIsAfterTheFileAppearsAndIsReloaded() throws Exception {
		File live = new File(dir, "late.p12");
		SecureBaseObject sbo = new SecureBaseObject();
		sbo.setKeyStoreType("PKCS12");
		sbo.setKeyStoreFileName(live.getAbsolutePath());
		sbo.setKeyStorePassword(PASSWORD);
		assertFalse(quiet(sbo, () -> sbo.isTlsAvailable()));

		assertThrows(IOException.class, () -> quiet(sbo, () -> {
			sbo.reloadKeyStore();
			return null;
		}));

		put(live, storeOne);
		reload(sbo);
		assertTrue(sbo.isTlsAvailable());
		assertNotNull(sbo.getSSLContext());
	}

	@Test
	public void testReloadingTheSameCertificatesSaysNothingChanged() throws Exception {
		File live = live(storeOne);
		Server server = start(live);
		int port = server.getLocalPort();
		SSLContext client = trustAll();

		//  the file is replaced by a copy of itself, as a renewal tool that renewed nothing would
		put(live, storeOne);
		assertFalse(reload(server), "Same aliases, same certificates");
		assertEquals("CN=one", certificateName(client, port));

		put(live, storeTwo);
		assertTrue(reload(server));
		assertFalse(reload(server), "The second reload of the same file changes nothing");
		put(live, storeOne);
		assertTrue(reload(server), "Back to the first one is a change too");
		assertEquals("CN=one", certificateName(client, port));
	}

	@Test
	public void testThereIsNothingToReloadWithoutAKeyStore() {
		SecureBaseObject sbo = new SecureBaseObject();
		IllegalStateException e = assertThrows(IllegalStateException.class, sbo::reloadKeyStore);
		assertTrue(e.getMessage().contains("nothing to reload"), e.getMessage());
	}

	@Test
	public void testThereIsNothingToReloadWhenTheApplicationSuppliedTheKeys() throws Exception {
		File live = live(storeOne);
		SecureBaseObject from = new SecureBaseObject();
		from.setKeyStoreType("PKCS12");
		from.setKeyStoreFileName(live.getAbsolutePath());
		from.setKeyStorePassword(PASSWORD);
		KeyManager[] keys = from.getKeyManagers();

		SecureBaseObject sbo = new SecureBaseObject();
		sbo.setKeyStoreType("PKCS12");
		sbo.setKeyStoreFileName(live.getAbsolutePath());
		sbo.setKeyStorePassword(PASSWORD);
		sbo.setKeyManagers(keys);
		assertThrows(IllegalStateException.class, sbo::reloadKeyStore);

		SecureBaseObject withContext = new SecureBaseObject();
		withContext.setKeyStoreType("PKCS12");
		withContext.setKeyStoreFileName(live.getAbsolutePath());
		withContext.setKeyStorePassword(PASSWORD);
		withContext.setSSLContext(from.getSSLContext());
		assertThrows(IllegalStateException.class, withContext::reloadKeyStore);
	}

	@Test
	public void testChangingTheKeyStoreSettingsStillWorksAfterAReload() throws Exception {
		File one = live(storeOne);
		File two = live(storeTwo);
		Server server = start(one);
		int port = server.getLocalPort();
		SSLContext client = trustAll();
		reload(server);
		assertEquals("CN=one", certificateName(client, port));

		//  pointing the object at another file is a change of settings: the next SSLContext uses it
		server.setKeyStoreFileName(two.getAbsolutePath());
		assertEquals("CN=two", certificateNameOf(server));
	}

	/** The certificate an SSLContext the object makes now would use for a server */
	private static String certificateNameOf(SecureBaseObject sbo) throws Exception {
		javax.net.ssl.X509KeyManager km = (javax.net.ssl.X509KeyManager)sbo.getKeyManagers()[0];
		String alias = km.chooseServerAlias("RSA", null, null);
		assertNotNull(alias);
		return km.getCertificateChain(alias)[0].getSubjectX500Principal().getName();
	}
}
