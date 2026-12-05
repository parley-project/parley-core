package us.bringardner.parley.core.util;

import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Parley's durations: a whole number with a unit, {@code ms}, {@code s}, {@code m}, {@code h} or
 * {@code d} ({@code 250ms}, {@code 30s}, {@code 5m}, {@code 1h}, {@code 5d}). A number without a unit
 * is milliseconds, unless the setting that reads it says otherwise ({@link #parse(String, TimeUnit)}).
 * The unit's case doesn't matter, and a space may come before it. A list is
 * separated by commas ({@code 1m,5m,15m,1h}).
 * <p>
 * Every Parley setting that is a length of time is read this way, so no setting has its unit in
 * its name.
 *
 * @since 2.0.0
 */
public final class Durations {

	private static final long SECOND = 1000L;
	private static final long MINUTE = 60 * SECOND;
	private static final long HOUR = 60 * MINUTE;
	private static final long DAY = 24 * HOUR;

	private Durations() {
	}

	/**
	 * @param value a duration ({@code 30s}), or a number of milliseconds
	 * @return the duration in milliseconds
	 * @throws IllegalArgumentException when value isn't a duration (empty, negative, not a whole
	 *                                  number, an unknown unit, or too long for a long)
	 */
	public static long parse(String value) {
		return parse(value, TimeUnit.MILLISECONDS);
	}

	/**
	 * For a setting whose own unit is not milliseconds, such as one that is handed on to an API that
	 * takes seconds. A number without a unit is in <em>that setting's</em> unit, {@code bareUnit}; a
	 * number with a unit means what it says. Use {@link #parse(String)} when milliseconds is right,
	 * which it is for almost every setting.
	 *
	 * @param value    a duration ({@code 30s}), or a number of {@code bareUnit}
	 * @param bareUnit the unit of a number without one, and of the result: milliseconds, seconds,
	 *                 minutes, hours or days
	 * @return the duration in {@code bareUnit}; a part of a unit counts as a whole one, so 500ms is 1
	 *         second
	 * @throws IllegalArgumentException when value isn't a duration (see {@link #parse(String)}), or
	 *                                  bareUnit is finer than a millisecond
	 */
	public static long parse(String value, TimeUnit bareUnit) {
		long bare = unitMillis(bareUnit);
		if( value == null ) {
			throw new IllegalArgumentException("No duration given");
		}
		String v = value.trim();
		int end = 0;
		while( end < v.length() && Character.isDigit(v.charAt(end)) ) {
			end++;
		}
		if( end == 0 ) {
			throw new IllegalArgumentException("Not a duration: \"" + value + "\" (a whole number with ms, s, m, h or d, e.g. 30s)");
		}
		String unit = v.substring(end).trim().toLowerCase(Locale.ROOT);
		long scale;
		switch (unit) {
		case "": scale = bare; break;
		case "ms": scale = 1; break;
		case "s": scale = SECOND; break;
		case "m": scale = MINUTE; break;
		case "h": scale = HOUR; break;
		case "d": scale = DAY; break;
		default:
			throw new IllegalArgumentException("Unknown unit in duration \"" + value + "\" (use ms, s, m, h or d)");
		}
		try {
			long millis = Math.multiplyExact(Long.parseLong(v.substring(0, end)), scale);
			return bare == 1 ? millis : (millis + bare - 1) / bare;
		} catch (NumberFormatException | ArithmeticException e) {
			throw new IllegalArgumentException("Duration too long: \"" + value + "\"");
		}
	}

	private static long unitMillis(TimeUnit unit) {
		switch (unit) {
		case MILLISECONDS: return 1;
		case SECONDS: return SECOND;
		case MINUTES: return MINUTE;
		case HOURS: return HOUR;
		case DAYS: return DAY;
		default:
			throw new IllegalArgumentException("A setting's unit can't be finer than a millisecond: " + unit);
		}
	}

	/**
	 * @param value durations separated by commas ({@code 1m,5m,15m})
	 * @return each in milliseconds, in the order given
	 * @throws IllegalArgumentException when one of them isn't a duration, or the list is empty
	 */
	public static long[] parseList(String value) {
		if( value == null || value.trim().isEmpty() ) {
			throw new IllegalArgumentException("No durations given");
		}
		String[] parts = value.split(",");
		long[] ret = new long[parts.length];
		for(int i = 0; i < parts.length; i++) {
			ret[i] = parse(parts[i]);
		}
		return ret;
	}

	/**
	 * The shortest way to write a duration exactly: {@code 5d}, {@code 90m}, {@code 1500ms}.
	 *
	 * @param millis a duration in milliseconds, 0 or more
	 * @return it with the largest unit that divides it
	 */
	public static String format(long millis) {
		if( millis < 0 ) {
			throw new IllegalArgumentException("A duration can't be negative: " + millis);
		}
		if( millis == 0 ) {
			return "0";
		}
		if( millis % DAY == 0 ) {
			return millis / DAY + "d";
		}
		if( millis % HOUR == 0 ) {
			return millis / HOUR + "h";
		}
		if( millis % MINUTE == 0 ) {
			return millis / MINUTE + "m";
		}
		if( millis % SECOND == 0 ) {
			return millis / SECOND + "s";
		}
		return millis + "ms";
	}

	/**
	 * @param millis durations in milliseconds
	 * @return them as {@link #format(long)} writes them, separated by commas
	 */
	public static String formatList(long... millis) {
		StringBuilder ret = new StringBuilder();
		for(long m : millis) {
			if( ret.length() > 0 ) {
				ret.append(',');
			}
			ret.append(format(m));
		}
		return ret.toString();
	}

	/**
	 * A count in any unit as an int, for APIs that take one: negative is 0 and too large is Integer.MAX_VALUE.
	 * It does not look at the unit, so use it for seconds as well as milliseconds.
	 */
	public static int toInt(long count) {
		return (int) Math.min(Integer.MAX_VALUE, Math.max(0, count));
	}

	/** A duration in milliseconds as an int (for APIs that take one), at most Integer.MAX_VALUE. Same as {@link #toInt(long)}. */
	public static int toIntMillis(long millis) {
		return (int) Math.min(Integer.MAX_VALUE, Math.max(0, millis));
	}
}
