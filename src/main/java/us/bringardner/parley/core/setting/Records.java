package us.bringardner.parley.core.setting;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The value of a {@link SettingType#RECORDS} setting: {@code name=a,host=x;name=b,host=y}. Records are separated by
 * a semicolon, the fields of a record are name=value separated by commas, and a value may not hold a comma, a
 * semicolon or a line break. A value with no {@code =} is not in this form (an object may still read an older one).
 *
 * @since 2.0.0
 */
public final class Records {

	private Records() {
	}

	/** @return true if the value is in the form of records, false for empty text or an older form with no = */
	public static boolean isRecords(String value) {
		return value != null && value.indexOf('=') >= 0;
	}

	/**
	 * @param value the setting
	 * @return its records, each a map of the fields it gives in the order given; empty for no value
	 * @throws IllegalArgumentException if a field is not name=value or is given twice in one record
	 */
	public static List<Map<String, String>> parse(String value) {
		List<Map<String, String>> ret = new ArrayList<>();
		if( value == null || value.trim().isEmpty() ) {
			return ret;
		}
		int number = 0;
		for (String record : value.split(";", -1)) {
			if( record.trim().isEmpty() ) {
				continue;
			}
			number++;
			Map<String, String> fields = new LinkedHashMap<>();
			for (String field : record.split(",", -1)) {
				int eq = field.indexOf('=');
				if( eq < 0 ) {
					throw new IllegalArgumentException("record " + number + ": \"" + field.trim() + "\" is not name=value");
				}
				String key = field.substring(0, eq).trim();
				if( key.isEmpty() ) {
					throw new IllegalArgumentException("record " + number + ": \"" + field.trim() + "\" has no field name");
				}
				if( fields.put(key, field.substring(eq + 1).trim()) != null ) {
					throw new IllegalArgumentException("record " + number + ": " + key + " is given twice");
				}
			}
			ret.add(fields);
		}
		return ret;
	}

	/**
	 * @param records the records; a field with no value is left out
	 * @return the setting
	 * @throws IllegalArgumentException if a name or value holds a comma, a semicolon, an equals sign in a name, or a line break
	 */
	public static String format(List<Map<String, String>> records) {
		StringBuilder ret = new StringBuilder();
		for (Map<String, String> record : records) {
			StringBuilder one = new StringBuilder();
			for (Map.Entry<String, String> f : record.entrySet()) {
				String key = f.getKey() == null ? "" : f.getKey().trim();
				String value = f.getValue() == null ? "" : f.getValue().trim();
				if( value.isEmpty() ) {
					continue;
				}
				if( key.isEmpty() || key.matches(".*[,;=\\r\\n].*") ) {
					throw new IllegalArgumentException("\"" + key + "\" can't be the name of a field");
				}
				if( value.matches("(?s).*[,;\\r\\n].*") ) {
					throw new IllegalArgumentException(key + " can't hold a comma, a semicolon or a line break");
				}
				if( one.length() > 0 ) {
					one.append(',');
				}
				one.append(key).append('=').append(value);
			}
			if( one.length() == 0 ) {
				continue;
			}
			if( ret.length() > 0 ) {
				ret.append(';');
			}
			ret.append(one);
		}
		return ret.toString();
	}
}
