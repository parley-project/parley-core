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

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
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
 * while a {@link Loader} runs.</li>
 * <li><b>One load per key.</b> When several threads miss on the same key together through
 * {@link #get(Object, long, long, Loader)} (or its other forms), the first runs the loader and the others wait for its answer, so
 * the source is asked once. They get the same answer, or the same exception if the loader throws. Different keys load in parallel.
 * A thread that is interrupted while it waits stops waiting and loads the key itself, and when the thread that was loading is
 * interrupted, the waiters do not inherit that: one of them loads the key again.</li>
 * <li><b>Counts.</b> Hits, misses and evictions are counted inside the lock; see {@link #stats()}. An exception that is served from
 * the cache is a hit.</li>
 * <li><b>Failures.</b> A failure is not kept unless the caller asks: {@link #get(Object, long, long, Loader)} keeps nothing when
 * its loader throws, so the next caller asks the source again. A caller that gives a {@code failureNanos}, as in
 * {@link #get(Object, long, long, long, Loader)}, has the exception kept for that long, and until it expires every caller for the
 * key gets that same exception object (with its original stack trace) and the source is not asked. Only an {@link Exception} is kept;
 * an {@link Error} and an {@link InterruptedException} are not. A caller that uses {@link #put} keeps only what it chooses to put.</li>
 * <li><b>Leaving.</b> An owner that must clean up after an answer gives the cache an {@link ExpiringCacheListener}, which is told
 * when an answer expires, is evicted or is removed with {@link #remove(Object)}, on the thread that caused it and after the lock
 * is let go. {@link #clear()} and a {@link #put} over an existing answer are not reported.</li>
 * </ul>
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
		private final Exception failure;

		private Kept(V value, long expiresAt, Exception failure) {
			this.value = value;
			this.expiresAt = expiresAt;
			this.failure = failure;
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

	/** A load that is running, and what the threads that wait for it get */
	private static final class Flight<V> {
		private boolean done;
		private boolean retry;
		private V value;
		private Throwable failure;
	}

	private final int maxEntries;
	private final LongSupplier nanoClock;
	private final Map<K, Kept<V>> entries;
	private final Map<K, Flight<V>> loading = new HashMap<>();
	private long generation;
	private long hits;
	private long misses;
	private long evictions;
	private final ExpiringCacheListener<K, V> listener;
	// answers that left while the lock was held, to be reported once it is let go; guarded by this
	private List<Leaving<K, V>> leaving = new ArrayList<>();

	private enum Why {
		EXPIRED, EVICTED, REMOVED
	}

	/** An answer that has left and is to be reported to the listener */
	private static final class Leaving<K, V> {
		private final Why why;
		private final K key;
		private final V value;

		private Leaving(Why why, K key, V value) {
			this.why = why;
			this.key = key;
			this.value = value;
		}
	}

	/**
	 * A cache that reads the time from {@link System#nanoTime()}.
	 *
	 * @param maxEntries the most it keeps; 1 or more
	 */
	public ExpiringCache(int maxEntries) {
		this(maxEntries, System::nanoTime, null);
	}

	/**
	 * @param maxEntries the most it keeps; 1 or more
	 * @param nanoClock the time in nanoseconds, as {@link System#nanoTime()} gives it (a test gives its own)
	 * @throws IllegalArgumentException if maxEntries is less than 1
	 */
	public ExpiringCache(int maxEntries, LongSupplier nanoClock) {
		this(maxEntries, nanoClock, null);
	}

	/**
	 * @param maxEntries the most it keeps; 1 or more
	 * @param nanoClock the time in nanoseconds, as {@link System#nanoTime()} gives it (a test gives its own)
	 * @param listener told when an answer expires, is evicted or is removed; null for none (to use the system clock, give
	 * {@code System::nanoTime})
	 * @throws IllegalArgumentException if maxEntries is less than 1
	 */
	public ExpiringCache(int maxEntries, LongSupplier nanoClock, ExpiringCacheListener<K, V> listener) {
		if (maxEntries < 1) {
			throw new IllegalArgumentException("maxEntries must be at least 1: " + maxEntries);
		}
		this.maxEntries = maxEntries;
		this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
		this.listener = listener;
		final int max = maxEntries;
		// access order, so the entry that goes when the cache is full is the one used least recently
		this.entries = new LinkedHashMap<K, Kept<V>>(16, 0.75f, true) {
			private static final long serialVersionUID = 1L;

			@Override
			protected boolean removeEldestEntry(Map.Entry<K, Kept<V>> eldest) {
				if (size() > max) {
					evictions++;
					leave(Why.EVICTED, eldest.getKey(), eldest.getValue());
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
	public Kept<V> get(K key) {
		Kept<V> kept;
		List<Leaving<K, V>> gone;
		synchronized (this) {
			kept = lookup(key, false);
			gone = takeLeaving();
		}
		report(gone);
		return kept;
	}

	/** Notes that an answer is leaving, to be reported when the lock is let go; a kept failure holds no answer and is not noted */
	private void leave(Why why, K key, Kept<V> kept) {
		if (listener != null && kept.failure == null) {
			leaving.add(new Leaving<>(why, key, kept.value));
		}
	}

	/** @return what has left since the last call, in order; only called with the lock held */
	private List<Leaving<K, V>> takeLeaving() {
		if (leaving.isEmpty()) {
			return Collections.emptyList();
		}
		List<Leaving<K, V>> ret = leaving;
		leaving = new ArrayList<>();
		return ret;
	}

	/** Tells the listener what has left; the lock is not held */
	private void report(List<Leaving<K, V>> gone) {
		for (Leaving<K, V> l : gone) {
			try {
				switch (l.why) {
				case EXPIRED:
					listener.expired(l.key, l.value);
					break;
				case EVICTED:
					listener.evicted(l.key, l.value);
					break;
				default:
					listener.removed(l.key, l.value);
					break;
				}
			} catch (RuntimeException e) {
				System.getLogger(ExpiringCache.class.getName()).log(System.Logger.Level.WARNING,
						"The listener of " + this + " failed for " + l.why + " of the key " + l.key, e);
			}
		}
	}

	/**
	 * What is kept for a key, counted. A kept failure is an answer only when the caller asks for failures.
	 */
	private synchronized Kept<V> lookup(K key, boolean withFailures) {
		Objects.requireNonNull(key, "key");
		Kept<V> kept = entries.get(key);
		if (kept == null) {
			misses++;
			return null;
		}
		if (nanoClock.getAsLong() - kept.expiresAt >= 0) {
			entries.remove(key);
			leave(Why.EXPIRED, key, kept);
			misses++;
			return null;
		}
		if (kept.failure != null && !withFailures) {
			misses++;
			return null;
		}
		hits++;
		return kept;
	}

	/**
	 * The answer for a key, from the cache when it has one, else from the loader. The loader runs outside the lock, and when
	 * several threads ask for the same key together only one of them runs it (see the class description). What it returns is
	 * kept for {@code foundNanos}, or for {@code noneNanos} when it is null, unless the cache was cleared while the loader ran.
	 * When the loader throws, nothing is kept and the exception reaches the caller, and the threads that waited for it.
	 *
	 * @param key what is asked for
	 * @param foundNanos how long an answer is kept
	 * @param noneNanos how long "there is none" is kept; usually shorter
	 * @param loader finds the answer
	 * @return the answer; null when there is none
	 * @throws X what the loader throws
	 */
	public <X extends Exception> V get(K key, long foundNanos, long noneNanos, Loader<? super K, V, X> loader) throws X {
		return get(key, foundNanos, noneNanos, 0, loader, v -> v == null);
	}

	/**
	 * As {@link #get(Object, long, long, Loader)}, for a source whose "there is none" is not null, such as an empty set.
	 *
	 * @param none says whether an answer is "there is none", and so is kept for {@code noneNanos}
	 */
	public <X extends Exception> V get(K key, long foundNanos, long noneNanos, Loader<? super K, V, X> loader, Predicate<? super V> none)
			throws X {
		return get(key, foundNanos, noneNanos, 0, loader, none);
	}

	/**
	 * As {@link #get(Object, long, long, Loader)}, and when the loader throws an {@link Exception} the exception is kept for
	 * {@code failureNanos}: until then every caller for the key gets that same exception object at once, and the source is not
	 * asked. For a source that is down, so that callers do not each wait out its timeout. An {@link Error}, an
	 * {@link InterruptedException}, or a failure while the cache was cleared is not kept.
	 *
	 * @param failureNanos how long a failure is kept; 0 or less keeps none
	 */
	public <X extends Exception> V get(K key, long foundNanos, long noneNanos, long failureNanos, Loader<? super K, V, X> loader) throws X {
		return get(key, foundNanos, noneNanos, failureNanos, loader, v -> v == null);
	}

	/**
	 * As {@link #get(Object, long, long, long, Loader)}, with the predicate of
	 * {@link #get(Object, long, long, Loader, Predicate)}.
	 */
	public <X extends Exception> V get(K key, long foundNanos, long noneNanos, long failureNanos, Loader<? super K, V, X> loader,
			Predicate<? super V> none) throws X {
		while (true) {
			Flight<V> flight = null;
			boolean leader = false;
			long readIn = 0;
			Kept<V> kept;
			List<Leaving<K, V>> gone;
			synchronized (this) {
				kept = lookup(key, true);
				if (kept == null) {
					flight = loading.get(key);
					if (flight == null) {
						flight = new Flight<>();
						loading.put(key, flight);
						leader = true;
						readIn = generation;
					}
				}
				gone = takeLeaving();
			}
			// an answer that was found to have expired is reported before the load, with the lock let go
			report(gone);
			if (kept != null) {
				if (kept.failure != null) {
					throw ExpiringCache.<X>sneaky(kept.failure);
				}
				return kept.value;
			}
			if (leader) {
				return lead(key, flight, readIn, foundNanos, noneNanos, failureNanos, loader, none);
			}
			if (!await(flight)) {
				// interrupted while waiting: stop waiting and ask the source ourselves
				long alone = generation();
				V answer = loader.load(key);
				put(key, answer, none.test(answer) ? noneNanos : foundNanos, alone);
				return answer;
			}
			if (flight.retry) {
				continue; // the thread that was loading was interrupted: one of us loads it now
			}
			if (flight.failure != null) {
				throw ExpiringCache.<X>sneaky(flight.failure);
			}
			return flight.value;
		}
	}

	/** Runs the load for a key on behalf of every thread that is waiting for it */
	private <X extends Exception> V lead(K key, Flight<V> flight, long readIn, long foundNanos, long noneNanos, long failureNanos,
			Loader<? super K, V, X> loader, Predicate<? super V> none) throws X {
		V answer = null;
		Throwable failure = null;
		boolean retry = false;
		try {
			answer = loader.load(key);
			put(key, answer, none.test(answer) ? noneNanos : foundNanos, readIn);
		} catch (Throwable t) {
			failure = t;
			retry = t instanceof InterruptedException;
			if (t instanceof Exception && !retry) {
				putFailure(key, (Exception) t, failureNanos, readIn);
			}
		} finally {
			// the answer or failure is kept before the load is taken off the list, so a thread that arrives now finds it
			synchronized (this) {
				loading.remove(key, flight);
			}
			synchronized (flight) {
				flight.value = answer;
				flight.failure = failure;
				flight.retry = retry;
				flight.done = true;
				flight.notifyAll();
			}
		}
		if (failure != null) {
			throw ExpiringCache.<X>sneaky(failure);
		}
		return answer;
	}

	/**
	 * Waits for a load to finish.
	 *
	 * @return false when this thread was interrupted first (its interrupt is left set)
	 */
	private static boolean await(Flight<?> flight) {
		synchronized (flight) {
			while (!flight.done) {
				try {
					flight.wait();
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					return false;
				}
			}
		}
		return true;
	}

	/** Throws what a loader threw, as the type its caller declared (the loader could throw nothing else) */
	@SuppressWarnings("unchecked")
	private static <X extends Throwable> X sneaky(Throwable t) throws X {
		throw (X) t;
	}

	private void putFailure(K key, Exception failure, long failureNanos, long readInGeneration) {
		List<Leaving<K, V>> gone;
		synchronized (this) {
			if (failureNanos <= 0 || readInGeneration != generation) {
				return;
			}
			long ttl = Math.min(failureNanos, FOREVER_NANOS);
			entries.put(key, new Kept<V>(null, nanoClock.getAsLong() + ttl, failure));
			gone = takeLeaving();
		}
		report(gone);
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
	public void put(K key, V value, long timeToLiveNanos, long readInGeneration) {
		Objects.requireNonNull(key, "key");
		List<Leaving<K, V>> gone;
		synchronized (this) {
			if (timeToLiveNanos <= 0 || readInGeneration != generation) {
				return;
			}
			long ttl = Math.min(timeToLiveNanos, FOREVER_NANOS);
			entries.put(key, new Kept<V>(value, nanoClock.getAsLong() + ttl, null));
			gone = takeLeaving();
		}
		report(gone);
	}

	/**
	 * Forget one answer. Does not start a new generation: an answer for this key that is being read now may still be kept. The
	 * listener is told {@link ExpiringCacheListener#removed}, or {@link ExpiringCacheListener#expired} when the answer had already
	 * run out of time.
	 *
	 * @param key what was asked
	 * @throws NullPointerException if key is null
	 */
	public void remove(K key) {
		Objects.requireNonNull(key, "key");
		List<Leaving<K, V>> gone;
		synchronized (this) {
			Kept<V> kept = entries.remove(key);
			if (kept != null) {
				leave(nanoClock.getAsLong() - kept.expiresAt >= 0 ? Why.EXPIRED : Why.REMOVED, key, kept);
			}
			gone = takeLeaving();
		}
		report(gone);
	}

	/** Forget everything and start a new generation; answers read before this are not kept. The listener is not told. */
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
