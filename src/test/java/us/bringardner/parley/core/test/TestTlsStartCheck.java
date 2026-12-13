package us.bringardner.parley.core.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.core.util.AbstractCoreServer;

/**
 * A server that has TLS set up (secure, requireTls, or a key store name or password) must have a usable
 * key store when it starts, so a broken key store is found at start and not on the first connection.
 * A server with no TLS settings starts and just doesn't offer TLS.
 */
public class TestTlsStartCheck {

	private static final String PASSWORD = "changeit";

	static class Server extends AbstractCoreServer {
		@Override
		public void run() {
		}

		List<String> problems() {
			List<String> ret = new ArrayList<>();
			checkSettings(ret);
			return ret;
		}

		Throwable prepare() {
			return prepareToStart();
		}
	}

	@TempDir
	File dir;

	private File keyStore(String password) throws Exception {
		File file = File.createTempFile("tls-start", ".p12", dir);
		KeyStore ks = KeyStore.getInstance("PKCS12");
		ks.load(null, password.toCharArray());
		try(OutputStream out = Files.newOutputStream(file.toPath())) {
			ks.store(out, password.toCharArray());
		}
		return file;
	}

	private Server server(String keyStoreName, String password) {
		Server ret = new Server();
		ret.setPort(0);
		ret.setKeyStoreType("PKCS12");
		if( keyStoreName != null ) {
			ret.setKeyStoreFileName(keyStoreName);
		}
		if( password != null ) {
			ret.setKeyStorePassword(password);
		}
		return ret;
	}

	@Test
	public void testNoTlsSettingsIsNoProblemAndTlsIsNotOffered() {
		Server server = new Server();
		server.setPort(0);
		assertFalse(server.isKeyStoreConfigured());
		assertTrue(server.problems().isEmpty(), "A server with no TLS settings starts: "+server.problems());
		assertFalse(server.isTlsAvailable());
	}

	@Test
	public void testUsableKeyStoreIsNoProblem() throws Exception {
		Server server = server(keyStore(PASSWORD).getAbsolutePath(), PASSWORD);
		assertTrue(server.isKeyStoreConfigured());
		assertNull(server.getTlsProblem());
		assertTrue(server.problems().isEmpty(), "problems: "+server.problems());
		assertTrue(server.isTlsAvailable());
	}

	@Test
	public void testKeyStoreFileThatIsNotThereIsAProblem() {
		String missing = new File(dir, "not-there.p12").getAbsolutePath();
		Server server = server(missing, PASSWORD);
		List<String> problems = server.problems();
		assertEquals(1, problems.size(), problems.toString());
		String p = problems.get(0);
		assertTrue(p.contains("keyStoreName"), p);
		assertTrue(p.contains("not-there.p12"), p);
		assertTrue(p.contains("not found"), p);
		assertFalse(p.contains(PASSWORD), "The password is never shown: "+p);
	}

	@Test
	public void testWrongPasswordIsAProblemThatDoesNotShowThePassword() throws Exception {
		Server server = server(keyStore(PASSWORD).getAbsolutePath(), "not-the-password");
		List<String> problems = server.problems();
		assertEquals(1, problems.size(), problems.toString());
		String p = problems.get(0);
		assertTrue(p.contains("can't be used"), p);
		assertTrue(p.toLowerCase().contains("password"), p);
		assertFalse(p.contains("not-the-password"), "The password is never shown: "+p);
	}

	@Test
	public void testKeyStoreNameWithoutPasswordIsAProblem() throws Exception {
		Server server = server(keyStore(PASSWORD).getAbsolutePath(), null);
		List<String> problems = server.problems();
		assertEquals(1, problems.size(), problems.toString());
		assertTrue(problems.get(0).contains("keyStorePassword"), problems.get(0));
	}

	@Test
	public void testPasswordWithoutKeyStoreNameIsAProblem() {
		Server server = server(null, PASSWORD);
		List<String> problems = server.problems();
		assertEquals(1, problems.size(), problems.toString());
		assertTrue(problems.get(0).contains("keyStoreName"), problems.get(0));
	}

	@Test
	public void testRequireTlsWithoutAKeyStoreIsAProblem() {
		Server server = new Server();
		server.setPort(0);
		server.setRequireTls(true);
		List<String> problems = server.problems();
		assertEquals(1, problems.size(), problems.toString());
		assertTrue(problems.get(0).contains("requireTls"), problems.get(0));
		assertTrue(problems.get(0).contains("no key store is set"), problems.get(0));
	}

	@Test
	public void testSecureServerWithoutAKeyStoreIsAProblem() {
		Server server = new Server();
		server.setPort(0);
		server.setSecure(true);
		List<String> problems = server.problems();
		assertEquals(1, problems.size(), problems.toString());
		assertTrue(problems.get(0).contains("the server is secure"), problems.get(0));
	}

	@Test
	public void testRequireTlsWithAUsableKeyStoreIsNoProblem() throws Exception {
		Server server = server(keyStore(PASSWORD).getAbsolutePath(), PASSWORD);
		server.setRequireTls(true);
		assertTrue(server.problems().isEmpty(), "problems: "+server.problems());
	}

	@Test
	public void testTheProblemIsFoundAgainAfterTheKeyStoreIsFixed() throws Exception {
		File file = new File(dir, "later.p12");
		Server server = server(file.getAbsolutePath(), PASSWORD);
		assertEquals(1, server.problems().size());

		//  the same file name, now there: nothing was cached about the failure
		File made = keyStore(PASSWORD);
		Files.move(made.toPath(), file.toPath());
		server.setKeyStoreFileName(file.getAbsolutePath());
		assertNull(server.getTlsProblem());
		assertTrue(server.problems().isEmpty());
	}

	@Test
	public void testAServerWithABrokenKeyStoreDoesNotStart() throws Exception {
		String missing = new File(dir, "not-there.p12").getAbsolutePath();
		Server server = server(missing, PASSWORD);

		//  the server reports the problem to its log and System.err: silence both for this test
		Logger logger = Logger.getLogger(Server.class.getName());
		Level before = logger.getLevel();
		PrintStream err = System.err;
		ByteArrayOutputStream captured = new ByteArrayOutputStream();
		Throwable result;
		logger.setLevel(Level.OFF);
		try(PrintStream quiet = new PrintStream(captured, true, "UTF-8")) {
			System.setErr(quiet);
			result = server.prepare();
		} finally {
			System.setErr(err);
			logger.setLevel(before);
		}
		assertNotNull(result, "The server must not start");
		assertTrue(result.getMessage().contains("will not start"), result.getMessage());
		assertTrue(result.getMessage().contains("not-there.p12"), result.getMessage());
		assertTrue(captured.toString("UTF-8").contains("not-there.p12"), "The problem is also on System.err");
	}

	@Test
	public void testAServerWithAUsableKeyStoreStarts() throws Exception {
		Server server = server(keyStore(PASSWORD).getAbsolutePath(), PASSWORD);
		assertNull(server.prepare());
	}

	@Test
	public void testNoOpenFilesAreLeftByAFailedCheck() throws IOException {
		//  the key store is read with try-with-resources: the temp dir can be emptied right after a failed check
		File bad = new File(dir, "bad.p12");
		Files.write(bad.toPath(), new byte[] {1, 2, 3});
		Server server = server(bad.getAbsolutePath(), PASSWORD);
		assertFalse(server.problems().isEmpty());
		Files.delete(bad.toPath());
		assertFalse(bad.exists());
	}
}
