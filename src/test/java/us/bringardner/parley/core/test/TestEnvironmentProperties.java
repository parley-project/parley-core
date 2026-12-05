package us.bringardner.parley.core.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.core.BaseObject;

/**
 * An environment variable gives a setting its value, ahead of a system property, an added setting and
 * a properties file. A JVM can't change its own environment, so each case runs EnvPropertyProbe in a JVM
 * of its own with the variables and system properties it needs.
 */
public class TestEnvironmentProperties {

	@Test
	public void testEnvironmentName() {
		assertEquals("PARLEY_SMTP_PORT", BaseObject.environmentName("parley.smtp.port"));
		//  a name without a dot has no variable
		assertNull(BaseObject.environmentName("port"));
		assertNull(BaseObject.environmentName("name"));
		//  letter case is not split into words
		assertEquals("PARLEY_MAIL_MAXCONNECTIONS", BaseObject.environmentName("parley.mail.maxConnections"));
		//  an underscore already there is left as it is
		assertEquals("PARLEY_SMTP_MAX_CONNECTIONS", BaseObject.environmentName("parley.smtp.max_connections"));
		assertEquals("PARLEY_SMTP_MAX_CONNECTIONS", BaseObject.environmentName("parley.smtp.max.connections"));
		//  the name is not affected by the default locale
		assertEquals("PARLEY_TITLE", BaseObject.environmentName("parley.title"));
	}

	@Test
	public void testEnvironmentOnly() throws Exception {
		Map<String, String> env = new LinkedHashMap<>();
		env.put("PARLEY_TEST_ENV_ONLY", "fromEnv");
		Map<String, String> found = run(env, new String[0], "parley.test.env.only");
		assertEquals("fromEnv", found.get("parley.test.env.only"));
	}

	@Test
	public void testEnvironmentBeatsSystemProperty() throws Exception {
		Map<String, String> env = new LinkedHashMap<>();
		env.put("PARLEY_TEST_ENV_BOTH", "fromEnv");
		Map<String, String> found = run(env, new String[] {"-Dparley.test.env.both=fromProperty"}, "parley.test.env.both");
		assertEquals("fromEnv", found.get("parley.test.env.both"));
	}

	@Test
	public void testEnvironmentBeatsAddedSettings() throws Exception {
		Map<String, String> env = new LinkedHashMap<>();
		env.put("PARLEY_TEST_ENV_SETTINGS", "fromEnv");
		Map<String, String> found = run(env, new String[0], "parley.test.env.settings");
		assertEquals("fromEnv", found.get("parley.test.env.settings"));
	}

	@Test
	public void testSystemPropertyWithoutEnvironment() throws Exception {
		Map<String, String> found = run(new LinkedHashMap<>(), new String[] {"-Dparley.test.env.prop=fromProperty"},
				"parley.test.env.prop", "parley.test.env.settings", "parley.test.env.none");
		assertEquals("fromProperty", found.get("parley.test.env.prop"));
		//  without a variable the added setting is still found
		assertEquals("fromSettings", found.get("parley.test.env.settings"));
		assertEquals("<null>", found.get("parley.test.env.none"));
	}

	@Test
	public void testNameWithoutDotIgnoresEnvironment() throws Exception {
		Map<String, String> env = new LinkedHashMap<>();
		env.put("PARLEYTESTBARE", "fromEnv");
		env.put("PARLEYTESTBARE2", "fromEnv");
		Map<String, String> found = run(env, new String[] {"-DparleyTestBare=fromProperty"}, "parleyTestBare", "parleyTestBare2");
		//  the variable PARLEYTESTBARE is not used for a name with no dot
		assertEquals("fromProperty", found.get("parleyTestBare"));
		assertEquals("<null>", found.get("parleyTestBare2"));
	}

	@Test
	public void testEmptyVariableIsAValue() throws Exception {
		Map<String, String> env = new LinkedHashMap<>();
		env.put("PARLEY_TEST_ENV_EMPTY", "");
		Map<String, String> found = run(env, new String[] {"-Dparley.test.env.empty=fromProperty"}, "parley.test.env.empty");
		assertEquals("", found.get("parley.test.env.empty"));
	}

	private static Map<String, String> run(Map<String, String> env, String[] jvmArgs, String... names) throws IOException, InterruptedException {
		List<String> cmd = new ArrayList<>();
		cmd.add(System.getProperty("java.home")+File.separator+"bin"+File.separator+"java");
		for(String arg : jvmArgs) {
			cmd.add(arg);
		}
		cmd.add("-cp");
		cmd.add(System.getProperty("java.class.path"));
		cmd.add(EnvPropertyProbe.class.getName());
		for(String name : names) {
			cmd.add(name);
		}
		ProcessBuilder builder = new ProcessBuilder(cmd);
		builder.redirectErrorStream(true);
		builder.environment().putAll(env);
		Process process = builder.start();
		Map<String, String> ret = new LinkedHashMap<>();
		try {
			try(BufferedReader in = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
				String line;
				while( (line = in.readLine()) != null ) {
					int idx = line.indexOf('=');
					if( idx > 0 ) {
						ret.put(line.substring(0, idx), line.substring(idx+1));
					}
				}
			}
			if( !process.waitFor(60, TimeUnit.SECONDS) ) {
				throw new IOException("The probe JVM didn't finish");
			}
			assertEquals(0, process.exitValue(), "The probe JVM failed: "+ret);
		} finally {
			process.destroyForcibly();
		}
		return ret;
	}
}
