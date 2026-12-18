package us.bringardner.parley.core.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.core.SecureBaseObject;

/**
 * SecureBaseObject.openKeyStore: a subclass can keep key stores somewhere other than the local disk, and every
 * other name is opened as before.
 */
public class TestOpenKeyStoreHook {

	private static final String PASSWORD = "changeit";

	@TempDir
	Path dir;

	/** Keeps the key stores named "kept:NAME" in memory; any other name is left to SecureBaseObject. */
	static class Keeper extends SecureBaseObject {
		byte[] kept;
		int opened;

		@Override
		protected InputStream openKeyStore(String name) throws IOException {
			if( name.startsWith("kept:")) {
				opened++;
				return new ByteArrayInputStream(kept);
			}
			return super.openKeyStore(name);
		}
	}

	private File keytool(String name) throws Exception {
		File ks = dir.resolve(name).toFile();
		String keytool = System.getProperty("java.home")+File.separator+"bin"+File.separator+"keytool";
		ProcessBuilder pb = new ProcessBuilder(keytool, "-genkeypair", "-noprompt",
				"-alias", "server", "-dname", "CN=hook",
				"-keystore", ks.getAbsolutePath(), "-storetype", "PKCS12",
				"-storepass", PASSWORD, "-keypass", PASSWORD,
				"-keyalg", "RSA", "-keysize", "2048", "-validity", "2");
		pb.redirectErrorStream(true);
		Process p = pb.start();
		String out = new String(p.getInputStream().readAllBytes());
		assertTrue(p.waitFor(60, TimeUnit.SECONDS), "keytool did not finish");
		assertEquals(0, p.exitValue(), "keytool failed: "+out);
		return ks;
	}

	@Test
	public void aSubclassOpensANameItRecognisesAndTheDefaultOpensTheRest() throws Exception {
		File ks = keytool("hook.p12");
		Keeper k = new Keeper();
		k.kept = Files.readAllBytes(ks.toPath());

		k.setKeyStoreFileName("kept:one");
		KeyStore fromHook = k.getKeyStore(PASSWORD.toCharArray());
		assertNotNull(fromHook.getKey("server", PASSWORD.toCharArray()), "the hook's bytes were loaded");
		assertEquals(1, k.opened);

		Keeper plain = new Keeper();
		plain.setKeyStoreFileName(ks.getAbsolutePath());
		assertNotNull(plain.getKeyStore(PASSWORD.toCharArray()).getKey("server", PASSWORD.toCharArray()), "a local file is still read");
		assertEquals(0, plain.opened, "the hook was not asked to open it");
	}

	@Test
	public void aNameNoOneRecognisesIsReportedAsBefore() {
		Keeper k = new Keeper();
		k.setKeyStoreFileName(dir.resolve("missing.p12").toString());
		IllegalStateException e = assertThrows(IllegalStateException.class, () -> k.getKeyStore(PASSWORD.toCharArray()));
		assertTrue(e.getMessage().contains("KeyStore file not found"), e.getMessage());
	}
}
