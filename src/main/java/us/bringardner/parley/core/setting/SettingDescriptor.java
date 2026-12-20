package us.bringardner.parley.core.setting;

import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

import us.bringardner.parley.core.util.Durations;

/**
 * Everything there is to say about one setting of an object: its name, what it is for, what kind of
 * value it takes, what it is when nobody has set it, and (so an object can configure itself) how to
 * give the object a new value and how to read the one it has.
 * <p>
 * An object lists its settings in code, one level at a time: each class in a hierarchy adds its own
 * descriptors to the list its super class made (see
 * {@link us.bringardner.parley.core.util.AbstractCoreServer#getSettingDescriptors()}), as fsh's
 * commands are listed. Nothing is read from a file.
 * <p>
 * A descriptor is made with {@link #builder(String, SettingType)}:
 * <pre>
 * SettingDescriptor.builder("backlog", SettingType.WHOLE_NUMBER)
 *     .label("Listen backlog")
 *     .description("How many connections may wait to be accepted.")
 *     .defaultValue("0")
 *     .min(0)
 *     .setter(new Consumer&lt;String&gt;() {
 *         public void accept(String value) {
 *             setBacklog(Integer.parseInt(value));
 *         }
 *     })
 *     .getter(new Supplier&lt;String&gt;() {
 *         public String get() {
 *             return String.valueOf(getBacklog());
 *         }
 *     })
 *     .build()
 * </pre>
 * (A lambda does the same in one line: {@code .setter(value -> setBacklog(Integer.parseInt(value)))}.)
 * <p>
 * The setter and the getter belong to one object. A descriptor therefore comes from a particular
 * object and is only used with it.
 *
 * @since 2.0.0
 */
public class SettingDescriptor {

	private final String key;
	private final SettingType type;
	private final String label;
	private final String description;
	private final String defaultValue;
	private final boolean required;
	private final boolean advanced;
	private final boolean sharable;
	private final boolean restartNeeded;
	private final String section;
	private final List<String> allowed;
	private final Long min;
	private final TimeUnit unit;
	private final Long max;
	private final List<SettingDescriptor> fields;
	private final Consumer<String> setter;
	private final Supplier<String> getter;

	protected SettingDescriptor(Builder b) {
		this.key = b.key;
		this.type = b.type;
		this.label = b.label == null ? b.key : b.label;
		this.description = b.description == null ? "" : b.description;
		this.defaultValue = b.defaultValue;
		this.required = b.required;
		this.advanced = b.advanced;
		this.section = b.section == null ? "" : b.section.trim();
		this.sharable = b.sharable;
		this.restartNeeded = b.restartNeeded;
		this.allowed = Collections.unmodifiableList(new ArrayList<>(b.allowed));
		this.min = b.min;
		this.unit = b.unit;
		this.max = b.max;
		this.fields = Collections.unmodifiableList(new ArrayList<>(b.fields));
		this.setter = b.setter;
		this.getter = b.getter;
	}

	/**
	 * @param key the setting's name without its prefix, such as {@code port}
	 * @param type what kind of value it takes
	 * @return a builder for the descriptor
	 */
	public static Builder builder(String key, SettingType type) {
		return new Builder(key, type);
	}

	/** @return the name without the object's prefix, such as {@code port} */
	public String getKey() {
		return key;
	}

	/**
	 * Gives the same setting under another name, for an object that lists the settings of the objects inside it: a server lists a
	 * listener's {@code backlog} as {@code listener.main.backlog}. Everything but the name is kept, and the setter and getter still
	 * reach the object the descriptor came from, so applying a value changes that object.
	 *
	 * @param newKey the new name, without the prefix of the object that lists it
	 * @return a new descriptor; this one is not changed
	 * @throws IllegalArgumentException if the name is empty
	 * @since 2.0.1
	 */
	public SettingDescriptor withKey(String newKey) {
		Builder b = new Builder(newKey, type);
		b.label = label;
		b.description = description;
		b.defaultValue = defaultValue;
		b.required = required;
		b.advanced = advanced;
		b.sharable = sharable;
		b.restartNeeded = restartNeeded;
		b.section = section;
		b.allowed.addAll(allowed);
		b.min = min;
		b.unit = unit;
		b.max = max;
		b.fields.addAll(fields);
		b.setter = setter;
		b.getter = getter;
		return new SettingDescriptor(b);
	}

	/** @return what kind of value the setting takes */
	public SettingType getType() {
		return type;
	}

	/** @return a short name for a person to read, the key when none was given */
	public String getLabel() {
		return label;
	}

	/** @return what the setting is for, in a sentence or two; empty when none was given */
	public String getDescription() {
		return description;
	}

	/** @return the value when nobody sets it, null when there is none */
	public String getDefaultValue() {
		return defaultValue;
	}

	/** @return true if the object can't work until the setting has a value (a default is a value) */
	public boolean isRequired() {
		return required;
	}

	/** @return true for a setting most people never change, which a screen may hide behind "show more" */
	public boolean isAdvanced() {
		return advanced;
	}

	/**
	 * @return false for a setting that holds one value for each server, such as a port or the name a server gives itself: an
	 *         application that offers several servers one shared value for a setting leaves it out. True unless the server says otherwise.
	 */
	public boolean isSharable() {
		return sharable;
	}

	/**
	 * @return true for a setting that takes effect only when the object is restarted: a new value is accepted and kept, and the object
	 *         goes on with the old one until then. False, the default, for a setting that takes effect at once while the object runs.
	 */
	public boolean isRestartNeeded() {
		return restartNeeded;
	}

	/**
	 * @return the name of the group of settings this one belongs to, such as {@link SettingSections#TLS}, which a screen shows as a heading
	 *         over the settings that share it; empty for a setting that is in no group. A setting of a record has none.
	 */
	public String getSection() {
		return section;
	}

	/** @return the words a {@link SettingType#CHOICE} may be, empty for any other type */
	public List<String> getAllowed() {
		return allowed;
	}

	/** @return what a number without a unit means in a {@link SettingType#TIME_SPAN}, and the unit of its min and max */
	public TimeUnit getUnit() {
		return unit;
	}

	/** @return the smallest a {@link SettingType#WHOLE_NUMBER} or {@link SettingType#TIME_SPAN} may be, null for no limit */
	public Long getMin() {
		return min;
	}

	/** @return the largest a {@link SettingType#WHOLE_NUMBER} or {@link SettingType#TIME_SPAN} may be, null for no limit */
	public Long getMax() {
		return max;
	}

	/** @return the fields of one record for a {@link SettingType#RECORDS} setting, the first being the record's name; empty for any other type */
	public List<SettingDescriptor> getFields() {
		return fields;
	}

	/**
	 * @return the value the object has now, as it would be written in a properties file; null when
	 *         the descriptor has no getter or the object has no value
	 */
	public String currentValue() {
		return getter == null ? null : getter.get();
	}

	/**
	 * Look for a reason a value can't be used. Only the descriptor's own rules are checked: its type,
	 * its range, its allowed words. A rule that involves another setting is left to the object.
	 *
	 * @param value what the setting is to be, null or empty for no value
	 * @return what is wrong with the value, null if nothing is
	 */
	public String check(String value) {
		if( value == null || value.trim().isEmpty() ) {
			if( required && defaultValue == null ) {
				return "needs a value";
			}
			return null;
		}
		String v = value.trim();
		switch (type) {
		case WHOLE_NUMBER:
			try {
				return checkRange(Long.parseLong(v), v);
			} catch (NumberFormatException e) {
				return "\"" + v + "\" is not a whole number";
			}
		case TIME_SPAN:
			try {
				return checkRange(Durations.parse(v, unit), v);
			} catch (IllegalArgumentException e) {
				return e.getMessage();
			}
		case TRUE_FALSE:
			if( !v.equalsIgnoreCase("true") && !v.equalsIgnoreCase("false") ) {
				return "\"" + v + "\" is not true or false";
			}
			return null;
		case CHOICE:
			for(String word : allowed) {
				if( word.equalsIgnoreCase(v) ) {
					return null;
				}
			}
			return "\"" + v + "\" is not one of " + String.join(", ", allowed);
		case RECORDS:
			return checkRecords(v);
		default:
			return null;
		}
	}

	/** a value with no = is an older form that the object reads and checks itself */
	private String checkRecords(String v) {
		if( !Records.isRecords(v) ) {
			return null;
		}
		java.util.List<java.util.Map<String, String>> records;
		try {
			records = Records.parse(v);
		} catch (IllegalArgumentException e) {
			return e.getMessage();
		}
		java.util.Set<String> names = new java.util.HashSet<>();
		java.util.List<String> known = new ArrayList<>();
		for (SettingDescriptor f : fields) {
			known.add(f.getKey());
		}
		int number = 0;
		for (java.util.Map<String, String> record : records) {
			number++;
			String where = "record " + number;
			for (String key : record.keySet()) {
				if( !known.contains(key) ) {
					return where + ": \"" + key + "\" is not one of " + String.join(", ", known);
				}
			}
			String name = record.get(fields.get(0).getKey());
			if( name == null || name.isEmpty() ) {
				return where + ": " + fields.get(0).getKey() + " is needed";
			}
			where = where + " (" + name + ")";
			if( !names.add(name.toLowerCase(java.util.Locale.ROOT)) ) {
				return where + ": the " + fields.get(0).getKey() + " is used twice";
			}
			for (SettingDescriptor f : fields) {
				String value = record.get(f.getKey());
				if( (value == null || value.isEmpty()) && f.isRequired() && f.getDefaultValue() == null ) {
					return where + ": " + f.getKey() + " is needed";
				}
				String problem = f.check(value);
				if( problem != null ) {
					return where + ": " + f.getKey() + " " + problem;
				}
			}
		}
		return null;
	}

	private String checkRange(long number, String shown) {
		if( min != null && number < min ) {
			return shown + " is below the smallest allowed, " + min;
		}
		if( max != null && number > max ) {
			return shown + " is above the largest allowed, " + max;
		}
		return null;
	}

	/**
	 * Give the object a value: check it, then hand it to the setter.
	 *
	 * @param value the value, as it is written in a properties file
	 * @throws IllegalArgumentException if the value can't be used, or the descriptor has no setter
	 */
	public void apply(String value) {
		String problem = check(value);
		if( problem != null ) {
			throw new IllegalArgumentException(key + ": " + problem);
		}
		if( setter == null ) {
			throw new IllegalArgumentException(key + ": this setting can't be set on the object");
		}
		setter.accept(value == null ? null : value.trim());
	}

	@Override
	public String toString() {
		return key + " (" + type + ")";
	}

	/** Makes a {@link SettingDescriptor}. Only the key and the type are needed. */
	public static class Builder {

		private final String key;
		private final SettingType type;
		private String label;
		private String description;
		private String defaultValue;
		private boolean required;
		private boolean advanced;
		private boolean sharable = true;
		private boolean restartNeeded;
		private String section = "";
		private final List<String> allowed = new ArrayList<>();
		private Long min;
		private TimeUnit unit = TimeUnit.MILLISECONDS;
		private Long max;
		private final List<SettingDescriptor> fields = new ArrayList<>();
		private Consumer<String> setter;
		private Supplier<String> getter;

		protected Builder(String key, SettingType type) {
			if( key == null || key.trim().isEmpty() ) {
				throw new IllegalArgumentException("A setting needs a name");
			}
			if( type == null ) {
				throw new IllegalArgumentException("A setting needs a type: " + key);
			}
			this.key = key;
			this.type = type;
		}

		public Builder label(String label) {
			this.label = label;
			return this;
		}

		public Builder description(String description) {
			this.description = description;
			return this;
		}

		public Builder defaultValue(String defaultValue) {
			this.defaultValue = defaultValue;
			return this;
		}

		public Builder required(boolean required) {
			this.required = required;
			return this;
		}

		public Builder advanced(boolean advanced) {
			this.advanced = advanced;
			return this;
		}

		/**
		 * The group of settings this one belongs to, shown as a heading over those that share the name (see
		 * {@link SettingSections} for the names the servers share). Empty, the default, is no group.
		 */
		public Builder section(String section) {
			this.section = section;
			return this;
		}

		/** false when the setting holds one value for each server (see {@link SettingDescriptor#isSharable()}); true is the default */
		public Builder sharable(boolean sharable) {
			this.sharable = sharable;
			return this;
		}

		/** true when a new value takes effect only after the object is restarted (see {@link SettingDescriptor#isRestartNeeded()}); false is the default */
		public Builder restartNeeded(boolean restartNeeded) {
			this.restartNeeded = restartNeeded;
			return this;
		}

		/** The words a {@link SettingType#CHOICE} may be (any case is accepted, as settings are read) */
		public Builder allowed(String... words) {
			Collections.addAll(this.allowed, words);
			return this;
		}

		/**
		 * For a time span: what a number without a unit means, and the unit of min and max. Milliseconds
		 * unless this says otherwise.
		 */
		public Builder unit(TimeUnit unit) {
			this.unit = unit;
			return this;
		}

		public Builder min(long min) {
			this.min = min;
			return this;
		}

		public Builder max(long max) {
			this.max = max;
			return this;
		}

		/**
		 * For a {@link SettingType#RECORDS}: the fields of one record, the first being its name. A field is a
		 * descriptor with no setter or getter; it can't be a list of records itself.
		 */
		public Builder fields(SettingDescriptor... fields) {
			for (SettingDescriptor f : fields) {
				if( f.getType() == SettingType.RECORDS ) {
					throw new IllegalArgumentException("A field of a record can't be a list of records: " + f.getKey());
				}
				this.fields.add(f);
			}
			return this;
		}

		/** What gives the object a new value: it is called with the value as a String */
		public Builder setter(Consumer<String> setter) {
			this.setter = setter;
			return this;
		}

		/** What reads the value the object has now, as a String */
		public Builder getter(Supplier<String> getter) {
			this.getter = getter;
			return this;
		}

		public SettingDescriptor build() {
			if( type == SettingType.RECORDS && fields.isEmpty() ) {
				throw new IllegalArgumentException("A list of records needs the fields of a record: " + key);
			}
			return new SettingDescriptor(this);
		}
	}
}
