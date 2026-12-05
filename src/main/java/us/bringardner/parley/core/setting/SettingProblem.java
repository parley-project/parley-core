package us.bringardner.parley.core.setting;

/**
 * One thing that is wrong with a set of setting values: a message tied to the setting it is about.
 *
 * @since 2.0.0
 */
public class SettingProblem {

	private final String key;
	private final String message;

	/**
	 * @param key the full name of the setting, as it is in a properties file
	 * @param message what is wrong, in words the person setting it can follow
	 */
	public SettingProblem(String key, String message) {
		this.key = key;
		this.message = message;
	}

	/** @return the full name of the setting this is about */
	public String getKey() {
		return key;
	}

	/** @return what is wrong with it */
	public String getMessage() {
		return message;
	}

	@Override
	public String toString() {
		return key + ": " + message;
	}
}
