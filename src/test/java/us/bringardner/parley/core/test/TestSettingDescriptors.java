package us.bringardner.parley.core.test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.core.setting.SettingDescriptor;
import us.bringardner.parley.core.setting.SettingSections;
import us.bringardner.parley.core.setting.SettingProblem;
import us.bringardner.parley.core.setting.SettingType;
import us.bringardner.parley.core.util.AbstractCoreServer;

/**
 * Settings described in code: the descriptor's own checks, and a server that lists its settings
 * one level at a time, validates values against them and configures itself from them. Nothing here
 * starts a server or opens a socket.
 */
public class TestSettingDescriptors {

	/** A server with one setting of its own, added to the ones AbstractCoreServer lists */
	static class OneLevelUp extends AbstractCoreServer {
		private String greeting = "hello";
		private String mode = "fast";
		private String root;

		@Override
		public void run() {
		}

		@Override
		public List<SettingDescriptor> getSettingDescriptors() {
			List<SettingDescriptor> ret = super.getSettingDescriptors();
			ret.add(SettingDescriptor.builder("greeting", SettingType.TEXT)
					.label("Greeting")
					.description("What a client is told when it connects.")
					.defaultValue("hello")
					.setter(value -> greeting = value)
					.getter(() -> greeting)
					.build());
			ret.add(SettingDescriptor.builder("mode", SettingType.CHOICE)
					.label("Mode")
					.defaultValue("fast")
					.allowed("fast", "safe")
					.setter(value -> mode = value)
					.getter(() -> mode)
					.build());
			ret.add(SettingDescriptor.builder("root", SettingType.FILE_PATH)
					.label("Root folder")
					.required(true)
					.setter(value -> root = value)
					.getter(() -> root)
					.build());
			return ret;
		}
	}

	static OneLevelUp server() {
		OneLevelUp ret = new OneLevelUp();
		ret.setPropertyPrefix("test.one");
		return ret;
	}

	private static SettingDescriptor find(List<SettingDescriptor> list, String key) {
		for(SettingDescriptor d : list) {
			if( d.getKey().equals(key) ) {
				return d;
			}
		}
		return null;
	}

	@Test
	public void numbersAreChecked() {
		SettingDescriptor d = SettingDescriptor.builder("size", SettingType.WHOLE_NUMBER).min(1).max(10).build();
		assertNull(d.check("5"));
		assertNull(d.check(null));
		assertTrue(d.check("abc").contains("not a whole number"));
		assertTrue(d.check("0").contains("below"));
		assertTrue(d.check("11").contains("above"));
	}

	@Test
	public void theSocketSettingsAreInTheBaseList() {
		OneLevelUp s = server();
		assertNotNull(find(s.getSettingDescriptors(), "reuseAddress"));
		assertNotNull(find(s.getSettingDescriptors(), "tcpNoDelay"));
		Map<String, String> values = new HashMap<>();
		values.put("test.one.root", "/tmp");
		values.put("test.one.reuseAddress", "false");
		values.put("test.one.tcpNoDelay", "false");
		s.applySettings(values);
		assertFalse(s.isReuseAddress());
		assertFalse(s.isTcpNoDelay());
	}

	@Test
	public void everyCoreSettingIsDescribedAndTheDefaultsMatchTheServer() {
		OneLevelUp s = server();
		String[] keys = { "port", "bindAddress", "allowedClients", "maxConnections", "maxConnectionsPerClient",
				"maxLoginAttempts", "loginTimeLimit", "socketTimeout", "loginFailureDelay", "acceptTimeout", "backlog",
				"keepAlive", "isSoLinger", "soLinger", "reuseAddress", "tcpNoDelay", "requireTls" };
		for (String k : keys) {
			assertNotNull(find(s.getSettingDescriptors(), k), k);
		}
		for (String k : new String[] { "loginFailureDelay", "acceptTimeout", "backlog", "keepAlive", "soLinger",
				"isSoLinger", "reuseAddress", "tcpNoDelay" }) {
			assertTrue(find(s.getSettingDescriptors(), k).isAdvanced(), k);
		}
		for (String k : new String[] { "port", "bindAddress", "allowedClients", "maxConnections",
				"maxConnectionsPerClient", "maxLoginAttempts", "loginTimeLimit", "socketTimeout", "requireTls" }) {
			assertFalse(find(s.getSettingDescriptors(), k).isAdvanced(), k);
		}
		for (SettingDescriptor d : s.getSettingDescriptors()) {
			if (d.getDefaultValue() != null && d.getKey().matches("loginTimeLimit|socketTimeout|loginFailureDelay|acceptTimeout|soLinger|keepAlive|isSoLinger")) {
				assertEquals(d.getDefaultValue(), d.currentValue(), d.getKey());
			}
		}
	}

	@Test
	public void theTimeAndAddressSettingsApplyAndBadOnesChangeNothing() {
		OneLevelUp s = server();
		Map<String, String> values = new HashMap<>();
		values.put("test.one.root", "/tmp");
		values.put("test.one.socketTimeout", "2m");
		values.put("test.one.soLinger", "5");
		values.put("test.one.isSoLinger", "true");
		values.put("test.one.keepAlive", "true");
		values.put("test.one.bindAddress", "127.0.0.1");
		values.put("test.one.allowedClients", "127.0.0.1 10.0.0.0/8");
		s.applySettings(values);
		assertEquals(120000, s.getSocketTimeout());
		assertEquals(5, s.getLingerTime());
		values.put("test.one.soLinger", "10s");
		s.applySettings(values);
		assertEquals(10, s.getLingerTime());
		values.put("test.one.soLinger", "500ms");
		s.applySettings(values);
		assertEquals(1, s.getLingerTime());
		values.put("test.one.soLinger", "5");
		s.applySettings(values);
		Map<String, String> absurd = new HashMap<>(values);
		absurd.put("test.one.soLinger", "601");
		assertFalse(s.validateSettings(absurd).isEmpty());
		absurd.put("test.one.soLinger", "10m");
		assertTrue(s.validateSettings(absurd).isEmpty());
		absurd.put("test.one.soLinger", "1h");
		assertFalse(s.validateSettings(absurd).isEmpty());
		assertTrue(s.isSoLinger());
		assertTrue(s.isKeepAlive());
		assertEquals("127.0.0.1", s.getBindAddr().getHostAddress());

		Map<String, String> bad = new HashMap<>();
		bad.put("test.one.root", "/tmp");
		bad.put("test.one.socketTimeout", "5m");
		bad.put("test.one.allowedClients", "not an address at all ///");
		assertFalse(s.validateSettings(bad).isEmpty());
		assertThrows(IllegalArgumentException.class, () -> s.applySettings(bad));
		assertEquals(120000, s.getSocketTimeout());
	}

	@Test
	public void timeSpansAndTrueFalseAreChecked() {
		SettingDescriptor t = SettingDescriptor.builder("wait", SettingType.TIME_SPAN).min(1000).build();
		assertNull(t.check("30s"));
		assertNull(t.check("5000"));
		assertNotNull(t.check("500ms"));
		assertNotNull(t.check("soon"));
		SettingDescriptor b = SettingDescriptor.builder("on", SettingType.TRUE_FALSE).build();
		assertNull(b.check("true"));
		assertNull(b.check("FALSE"));
		assertNotNull(b.check("yes"));
	}

	@Test
	public void aChoiceIsMatchedInAnyCase() {
		SettingDescriptor d = SettingDescriptor.builder("mode", SettingType.CHOICE).allowed("OFF", "ON", "AUTO").build();
		assertNull(d.check("auto"));
		assertNull(d.check("ON"));
		assertTrue(d.check("sometimes").contains("OFF, ON, AUTO"));
	}

	@Test
	public void aRequiredSettingWithoutADefaultNeedsAValue() {
		SettingDescriptor needs = SettingDescriptor.builder("root", SettingType.FILE_PATH).required(true).build();
		assertEquals("needs a value", needs.check(null));
		assertEquals("needs a value", needs.check("  "));
		assertNull(needs.check("/data"));
		SettingDescriptor hasDefault = SettingDescriptor.builder("root", SettingType.FILE_PATH).required(true).defaultValue("/data").build();
		assertNull(hasDefault.check(null));
	}

	@Test
	public void applyNeedsASetterAndAValidValue() {
		SettingDescriptor none = SettingDescriptor.builder("x", SettingType.TEXT).build();
		assertThrows(IllegalArgumentException.class, () -> none.apply("a"));
		SettingDescriptor number = SettingDescriptor.builder("n", SettingType.WHOLE_NUMBER).setter(v -> { }).build();
		assertThrows(IllegalArgumentException.class, () -> number.apply("many"));
	}

	@Test
	public void eachLevelAddsToTheLevelAbove() {
		List<SettingDescriptor> list = server().getSettingDescriptors();
		assertNotNull(find(list, "port"), "the base class's own");
		assertNotNull(find(list, "greeting"), "the subclass's own");
		Set<String> keys = new HashSet<>();
		for(SettingDescriptor d : list) {
			assertTrue(keys.add(d.getKey()), "listed twice: " + d.getKey());
		}
	}

	@Test
	public void theListIsMadeAgainOnEachCall() {
		OneLevelUp s = server();
		List<SettingDescriptor> first = s.getSettingDescriptors();
		first.clear();
		assertTrue(s.getSettingDescriptors().size() > 3);
	}

	@Test
	public void validateReportsEachProblemByTheSettingsFullName() {
		Map<String, String> values = new HashMap<>();
		values.put("test.one.port", "99999");
		values.put("test.one.mode", "slow");
		values.put("test.one.backlog", "10");
		List<SettingProblem> problems = server().validateSettings(values);
		List<String> keys = new ArrayList<>();
		for(SettingProblem p : problems) {
			keys.add(p.getKey());
		}
		assertTrue(keys.contains("test.one.port"));
		assertTrue(keys.contains("test.one.mode"));
		assertTrue(keys.contains("test.one.root"), "required, no value");
		assertTrue(!keys.contains("test.one.backlog"));
	}

	@Test
	public void theServerConfiguresItselfFromValues() {
		OneLevelUp s = server();
		Map<String, String> values = new HashMap<>();
		values.put("test.one.port", "4321");
		values.put("test.one.backlog", "7");
		values.put("test.one.greeting", "welcome");
		values.put("test.one.root", "/srv");
		s.applySettings(values);
		assertEquals(4321, s.getPort());
		assertEquals(7, s.getBacklog());
		assertEquals("welcome", s.greeting);
		assertEquals("/srv", s.root);
		assertEquals("4321", find(s.getSettingDescriptors(), "port").currentValue());
	}

	@Test
	public void nothingIsChangedWhenOneValueCantBeUsed() {
		OneLevelUp s = server();
		int port = s.getPort();
		Map<String, String> values = new HashMap<>();
		values.put("test.one.port", "4321");
		values.put("test.one.backlog", "lots");
		values.put("test.one.root", "/srv");
		IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> s.applySettings(values));
		assertTrue(e.getMessage().contains("test.one.backlog"));
		assertEquals(port, s.getPort());
	}

	@Test
	public void theDefaultsFileHasEachSettingWithItsDescription() {
		String text = server().defaultSettingsText();
		assertTrue(text.contains("# Greeting: What a client is told when it connects."));
		assertTrue(text.contains("test.one.greeting=hello"));
		assertTrue(text.contains("test.one.port="));
		assertTrue(text.contains("#test.one.root="), "no default: a commented line");
		assertTrue(text.contains("type: whole number"));
		assertTrue(text.contains("advanced"));
	}

	@Test
	public void requireTlsIsASettingThatIsOffByDefault() {
		OneLevelUp s = server();
		assertFalse(s.isRequireTls());
		java.util.Map<String, String> values = new java.util.HashMap<>();
		values.put(s.propertyName("requireTls"), "maybe");
		boolean named = false;
		for (us.bringardner.parley.core.setting.SettingProblem p : s.validateSettings(values)) {
			named |= p.getKey().equals(s.propertyName("requireTls"));
		}
		assertTrue(named);
		values.put(s.propertyName("requireTls"), "true");
		values.put(s.propertyName("root"), "/tmp");
		s.applySettings(values);
		assertTrue(s.isRequireTls());
	}

	@Test
	void aSettingIsSharableUnlessItsServerSaysItHoldsOneValueForEachServer() {
		SettingDescriptor shared = SettingDescriptor.builder("backlog", SettingType.WHOLE_NUMBER).build();
		SettingDescriptor own = SettingDescriptor.builder("port", SettingType.WHOLE_NUMBER).sharable(false).build();
		assertTrue(shared.isSharable(), "true is the default");
		assertFalse(own.isSharable());
	}

	@Test
	void ofTheCoreServersSettingsOnlyThePortIsOneValueForEachServer() {
		List<String> own = new ArrayList<>();
		for (SettingDescriptor d : new OneLevelUp().getSettingDescriptors()) {
			if (!d.isSharable()) {
				own.add(d.getKey());
			}
		}
		assertEquals(List.of(AbstractCoreServer.PROPERTY_PORT), own);
	}

	@Test
	void aSettingBelongsToNoGroupUnlessItsServerSaysSo() {
		assertEquals("", SettingDescriptor.builder("x", SettingType.TEXT).build().getSection());
		assertEquals("", SettingDescriptor.builder("x", SettingType.TEXT).section(null).build().getSection());
		assertEquals("TLS", SettingDescriptor.builder("x", SettingType.TEXT).section(" TLS ").build().getSection());
	}

	@Test
	void everySettingOfTheCoreServersIsInAGroupTheServersShare() {
		List<String> shared = List.of(SettingSections.PORTS, SettingSections.TLS, SettingSections.CONNECTIONS,
				SettingSections.LOGINS, SettingSections.TIMEOUTS, SettingSections.SOCKETS, SettingSections.STORAGE);
		java.util.Set<String> core = new java.util.HashSet<>();
		for (java.lang.reflect.Field f : AbstractCoreServer.class.getFields()) {
			if (f.getName().startsWith("PROPERTY_") && f.getType() == String.class) {
				try {
					core.add((String) f.get(null));
				} catch (IllegalAccessException e) {
					throw new IllegalStateException(e);
				}
			}
		}
		int grouped = 0;
		for (SettingDescriptor d : new OneLevelUp().getSettingDescriptors()) {
			// the test server's own settings (greeting, mode, root ...) are in no group; a setting of AbstractCoreServer is
			if (core.contains(d.getKey())) {
				assertTrue(shared.contains(d.getSection()), d.getKey() + " is in " + d.getSection());
				grouped++;
			}
		}
		assertTrue(grouped >= 15, "the core settings were found: " + grouped);
		java.util.Map<String, String> bySetting = new java.util.HashMap<>();
		for (SettingDescriptor d : new OneLevelUp().getSettingDescriptors()) {
			bySetting.put(d.getKey(), d.getSection());
		}
		assertEquals(SettingSections.PORTS, bySetting.get(AbstractCoreServer.PROPERTY_PORT));
		assertEquals(SettingSections.TLS, bySetting.get(AbstractCoreServer.PROPERTY_REQUIRE_TLS));
		assertEquals(SettingSections.LOGINS, bySetting.get(AbstractCoreServer.PROPERTY_MAX_LOGIN_ATTEMPTS));
	}

	@Test
	public void withKeyRenamesAThatStillReachesTheSameObject() {
		String[] held = { "10" };
		SettingDescriptor d = SettingDescriptor.builder("backlog", SettingType.WHOLE_NUMBER)
				.section(SettingSections.TIMEOUTS)
				.label("Waiting connections")
				.description("How many may wait")
				.defaultValue("10")
				.min(0)
				.advanced(true)
				.setter(v -> held[0] = v)
				.getter(() -> held[0])
				.build();
		SettingDescriptor renamed = d.withKey("listener.main.backlog");

		assertEquals("backlog", d.getKey());
		assertEquals("listener.main.backlog", renamed.getKey());
		assertEquals(d.getType(), renamed.getType());
		assertEquals(d.getLabel(), renamed.getLabel());
		assertEquals(d.getDescription(), renamed.getDescription());
		assertEquals(d.getDefaultValue(), renamed.getDefaultValue());
		assertEquals(d.getSection(), renamed.getSection());
		assertEquals(d.getMin(), renamed.getMin());
		assertTrue(renamed.isAdvanced());
		assertNotNull(renamed.check("-1"), "a rule of the original still holds");

		renamed.apply("25");
		assertEquals("25", held[0], "the original object was changed");
		assertEquals("25", renamed.currentValue());
		assertEquals("25", d.currentValue());
		assertThrows(IllegalArgumentException.class, () -> d.withKey(" "));
	}

	@Test
	public void restartNeededIsFalseUnlessTheSettingSaysSo() {
		SettingDescriptor plain = SettingDescriptor.builder("backlog", SettingType.WHOLE_NUMBER).build();
		assertFalse(plain.isRestartNeeded());

		SettingDescriptor port = SettingDescriptor.builder("port", SettingType.WHOLE_NUMBER).restartNeeded(true).build();
		assertTrue(port.isRestartNeeded());
		assertTrue(port.withKey("listener.main.port").isRestartNeeded(), "a renamed setting still needs a restart");
		assertFalse(plain.withKey("listener.main.backlog").isRestartNeeded());
	}
}
