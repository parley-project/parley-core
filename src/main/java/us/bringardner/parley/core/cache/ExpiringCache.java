/**
 * <PRE>
 *
 * Copyright 2026 <A href="http://bringardner.us/tony">Tony Bringardner</A>
 *
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *       <A href="http://www.apache.org/licenses/LICENSE-2.0">http://www.apache.org/licenses/LICENSE-2.0</A>
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 *  </PRE>
 *
 *
 *	@author Tony Bringardner
 *
 *
 */
package us.bringardner.parley.core.cache;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/**
 * A bounded cache of answers, each kept for a time of its own.
 * <ul>
 * <li><b>Lifetime.</b> Every answer is kept for the time given when it is put. An answer that has expired is dropped when it is
 * next asked for; nothing runs in the background. A lifetime of zero or less keeps nothing.</li>
 * <li><b>Size.</b> At most {@code maxEntries} answers are kept. When the cache is full the one used least recently goes, and a
 * read counts as a use.</li>
 * <li><b>"There is none" is an answer.</b> A null value is kept like any other, so a name that was looked up and not found is not
 * looked up again until its time runs out. {@link #get(Object)} returns null only when nothing is kept.</li>
 * <li><b>Clear.</b> {@link #clear()} forgets everything and starts a new generation. A caller notes the {@link #generation()}
 * before it asks the source, and gives it back to {@link #put}: an answer that was read before a clear is not kept, so a change
 * made while a read was in flight cannot bring back what the change replaced. {@link #get(Object, long, long, Loader)} does this
 * for the caller.</li>
 * <li><b>Time.</b> {@link System#nanoTime()} unless a clock is given, so a change to the system time does not shift a lifetime.</li>
 * <li><b>Threads.</b> Safe for any number of threads. One lock guards the map and is held only for a single map operation, never
 * while a {@link Loader} runs. Two threads that miss on the same key together both load it, and the later put wins.</li>
 * <li><b>Counts.</b> Hits, misses and evictions are counted inside the lock; see {@link #stats()}.</li>
 * </ul>
 * A failure is never kept: {@link #get(Object, long, long, Loader)} keeps nothing when its loader throws, and a caller that
 * uses {@link #put} keeps only what it chooses to put.
 * <p>
 * The cache holds the object it is given, not a copy; a caller that hands out a collection should put an unmodifiable one.
 *
 * @param <K> the key; it needs {@code equals} and {@code hashCode}, and may not be null
 * @param <V> the answer; null means "there is none"
 */
public class ExpiringCache<K, V> {

	/**
	 * A lifetime that is as long as can be kept (about 146 years). For a cache of the kind that is only bounded in size.
	 */
	public static final long FOREVER_NANOS = Long.MAX_VALUE / 2;

	/** What was kept for a key: the answer, which is null when the source had none */
	public static class Kept<V> {
		private final V value;
		private final long expiresAt;

		private Kept(V value, long expiresAt) {
			this.value = value;
			this.expiresAt = expiresAt;
		}

		/** @return the answer; null when the source had none */
		public V value() {
			return value;
		}
	}

	/**
	 * How an answer is found when the cache does not have it.
	 *
	 * @param <K> the key
	 * @param <V> the answer
	 * @param <X> what it may throw
	 */
	@FunctionalInterface
	public interface Loader<K, V, X extends Exception> {
		/**
		 * @param key what is asked for
		 * @return the answer; null when there is none
		 * @throws X when the source cannot answer; nothing is kept
		 */
		V load(K key) throws X;
	}

	/** What the cache has counted, and its size, at one moment */
	public static class Stats {
		private final long hits;
		private final long misses;
		private final long evictions;
		private final int size;
		private final int maxEntries;

		private Stats(long hits, long misses, long evictions, int size, int maxEntries) {
			this.hits = hits;
			this.misses = misses;
			this.evictions = evictions;
			this.size = size;
			this.maxEntries = maxEntries;
		}

		/** @return how many times {@link ExpiringCache#get(Object)} found an answer, "there is none" included */
		public long hits() {
			return hits;
		}

		/** @return how many times it found nothing: never asked, or expired */
		public long misses() {
			return misses;
		}

		/** @return how many answers were pushed out because the cache was full; expired and cleared ones are not counted */
		public long evictions() {
			return evictions;
		}

		/** @return how many answers are kept, expired ones not yet dropped included */
		public int size() {
			return size;
		}

		/** @return the most answers it keeps */
		public int maxEntries() {
			return maxEntries;
		}

		/** @return hits as a fraction of hits and misses, 0 when nothing was asked */
		public double hitRatio() {
			long asked = hits + misses;
			return asked == 0 ? 0 : (double) hits / asked;
		}

		@Override
		public String toString() {
			return "hits=" + hits + " misses=" + misses + " evictions=" + evictions + " size=" + size + "/" + maxEntries;
		}
	}

	private final int maxEntries;
	private final LongSupplier nanoClock;
	private final Map<K, Kept<V>> entries;
	private long generation;
	private long hits;
	private long misses;
	private long evictions;

	/**
	 * A cache that reads the time from {@link System#nanoTime()}.
	 *
	 * @param maxEntries the most it keeps; 1 or more
	 */
	public ExpiringCache(int maxEntries) {
		this(maxEntries, System::nanoTime);
	}

	/**
	 * @param maxEntries the most it keeps; 1 or more
	 * @param nanoClock the time in nanoseconds, as {@link System#nanoTime()} gives it (a test gives its own)
	 * @throws IllegalArgumentException if maxEntries is less than 1
	 */
	public ExpiringCache(int maxEntries, LongSupplier nanoClock) {
		if (maxEntries < 1) {
			throw new IllegalArgumentException("maxEntries must be at least 1: " + maxEntries);
		}
		this.maxEntries = maxEntries;
		this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
		final int max = maxEntries;
		// access order, so the entry that goes when the cache is full is the one used least recently
		this.entries = new LinkedHashMap<K, Kept<V>>(16, 0.75f, true) {
			private static final long serialVersionUID = 1L;

			@Override
			protected boolean removeEldestEntry(Map.Entry<K, Kept<V>> eldest) {
				if (size() > max) {
					evictions++;
					return true;
				}
				return false;
			}
		};
	}

	/** @return the most answers this keeps */
	public int maxEntries() {
		return maxEntries;
	}

	/**
	 * What is kept for a key. Counts a hit when something is kept (even "there is none") and a miss when nothing is, or it
	 * has expired.
	 *
	 * @param key what was asked
	 * @return what is kept for it, or null when nothing is kept or it has expired
	 * @throws NullPointerException if key is null
	 */
	public synchronized Kept<V> get(K key) {
		Objects.requireNonNull(key, "key");
		Kept<V> kept = entries.get(key);
		if (kept == null) {
			misses++;
			return null;
		}
		if (nanoClock.getAsLong() - kept.expiresAt >= 0) {
			entries.remove(key);
			misses++;
			return null;
		}
		hits++;
		return kept;
	}

	/**
	 * The answer for a key, from the cache when it has one, else from the loader. The loader runs outside the lock. What it
	 * returns is kept for {@code foundNanos}, or for {@code noneNanos} when it is null, unless the cache was cleared while the
	 * loader ran. When the loader throws, nothing is kept and the exception reaches the caller.
	 *
	 * @param key what is asked for
	 * @param foundNanos how long an answer is kept
	 * @param noneNanos how long "there is none" is kept; usually shorter
	 * @param loader finds the answer
	 * @return the answer; null when there is none
	 * @throws X what the loader throws
	 */
	public <X extends Exception> V get(K key, long foundNanos, long noneNanos, Loader<? super K, V, X> loader) throws X {
		return get(key, foundNanos, noneNanos, loader, v -> v == null);
	}

	/**
	 * As {@link #get(Object, long, long, Loader)}, for a source whose "there is none" is not null, such as an empty set.
	 *
	 * @param none says whether an answer is "there is none", and so is kept for {@code noneNanos}
	 */
	public <X extends Exception> V get(K key, long foundNanos, long noneNanos, Loader<? super K, V, X> loader, Predicate<? super V> none)
			throws X {
		Kept<V> kept = get(key);
		if (kept != null) {
			return kept.value();
		}
		long readIn = generation();
		V answer = loader.load(key);
		put(key, answer, none.test(answer) ? noneNanos : foundNanos, readIn);
		return answer;
	}

	/** @return the generation to give to {@link #put} for an answer read now */
	public synchronized long generation() {
		return generation;
	}

	/**
	 * Keep an answer, unless the cache was cleared since the answer was read.
	 *
	 * @param key what was asked
	 * @param value the answer; null for "there is none"
	 * @param timeToLiveNanos how long to keep it; 0 or less keeps nothing, and more than {@link #FOREVER_NANOS} is {@link #FOREVER_NANOS}
	 * @param readInGeneration the {@link #generation()} noted before the source was asked
	 * @throws NullPointerException if key is null
	 */
	public synchronized void put(K key, V value, long timeToLiveNanos, long readInGeneration) {
		Objects.requireNonNull(key, "key");
		if (timeToLiveNanos <= 0 || readInGeneration != generation) {
			return;
		}
		long ttl = Math.min(timeToLiveNanos, FOREVER_NANOS);
		entries.put(key, new Kept<V>(value, nanoClock.getAsLong() + ttl));
	}

	/**
	 * Forget one answer. Does not start a new generation: an answer for this key that is being read now may still be kept.
	 *
	 * @param key what was asked
	 * @throws NullPointerException if key is null
	 */
	public synchronized void remove(K key) {
		Objects.requireNonNull(key, "key");
		entries.remove(key);
	}

	/** Forget everything and start a new generation; answers read before this are not kept */
	public synchronized void clear() {
		generation++;
		entries.clear();
	}

	/** @return how many answers are kept, expired ones not yet dropped included */
	public synchronized int size() {
		return entries.size();
	}

	/** @return the counts so far; they are not reset by {@link #clear()} */
	public synchronized Stats stats() {
		return new Stats(hits, misses, evictions, entries.size(), maxEntries);
	}
}
