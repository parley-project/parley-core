package us.bringardner.parley.core.setting;

/**
 * The kind of value a setting holds. Every value is a String, as it is in a properties file, so
 * the type only says how the String is to be read. The admin uses it to pick a field to show, and
 * {@link SettingDescriptor#check(String)} uses it to find a value that can't be read.
 *
 * @since 2.0.0
 */
public enum SettingType {

	/** A whole number, such as a port or a size in bytes */
	WHOLE_NUMBER,

	/** The word true or the word false */
	TRUE_FALSE,

	/** A length of time such as 250ms, 30s, 5m, 1h or 5d (see {@link us.bringardner.parley.core.util.Durations}) */
	TIME_SPAN,

	/** One of a list of words, given by {@link SettingDescriptor#getAllowed()} */
	CHOICE,

	/** The path of a file or folder, which may be on any file system */
	FILE_PATH,

	/** A secret such as a password. Only a reference to a credential store is ever saved */
	SECRET,

	/** Several values separated by commas */
	LIST,

	/** Any text */
	TEXT,

	/**
	 * A list of records for a setting that comes in repeating groups, such as the servers a server may link to.
	 * The descriptor gives the fields of one record ({@link SettingDescriptor#getFields()}); the value is
	 * written as {@code name=a,host=x;name=b,host=y}: records separated by a semicolon, fields as
	 * name=value separated by commas. The first field is the record's name and is unique. See {@link Records}.
	 */
	RECORDS
}
