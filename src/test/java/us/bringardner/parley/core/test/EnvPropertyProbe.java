package us.bringardner.parley.core.test;

import java.util.Properties;

import us.bringardner.parley.core.BaseObject;

/**
 * Run in a JVM of its own by TestEnvironmentProperties (a test can't change its own environment).
 * Prints name=value for each name given, <null> for a name with no value. A setting for
 * parley.test.env.settings is added first, as a server's settings file would.
 */
public class EnvPropertyProbe extends BaseObject {

	public static void main(String[] args) {
		Properties settings = new Properties();
		settings.setProperty("parley.test.env.settings", "fromSettings");
		BaseObject.addSettings(settings);
		EnvPropertyProbe probe = new EnvPropertyProbe();
		for(String name : args) {
			String value = probe.getProperty(name);
			System.out.println(name+"="+(value == null ? "<null>" : value));
		}
	}
}
