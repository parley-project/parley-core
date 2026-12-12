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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** ExpiringCache: lifetimes, "none" as an answer, the least recently used going, generations, the read helper, the counts, and many threads. */
public class TestExpiringCache {

	private static final long SECOND = TimeUnit.SECONDS.toNanos(1);

	private final AtomicLong now = new AtomicLong(1_000);
	private ExpiringCache<String, String> cache;

	@BeforeEach
	void setUp() {
		cache = new ExpiringCache<>(3, now::get);
	}

	// ---------- keeping ----------

	@Test
	void anAnswerLivesForItsTimeAndThenIsGone() {
		cache.put("a", "one", 10 * SECOND, cache.generation());
		now.addAndGet(9 * SECOND);
		assertEquals("one", cache.get("a").value());
		now.addAndGet(SECOND);
		assertNull(cache.get("a"), "at its time to live it has expired");
		assertEquals(0, cache.size(), "an expired answer is dropped when it is found out");
	}

	@Test
	void eachAnswerHasItsOwnTimeToLive() {
		cache.put("short", "s", SECOND, cache.generation());
		cache.put("long", "l", 10 * SECOND, cache.generation());
		now.addAndGet(2 * SECOND);
		assertNull(cache.get("short"));
		assertNotNull(cache.get("long"));
	}

	@Test
	void noAnswerIsAnAnswerToo() {
		cache.put("missing", null, SECOND, cache.generation());
		ExpiringCache.Kept<String> kept = cache.get("missing");
		assertNotNull(kept, "that there is none was kept");
		assertNull(kept.value());
		assertNull(cache.get("never asked"), "what was never kept is not there");
	}

	@Test
	void aTimeToLiveOfZeroKeepsNothing() {
		cache.put("a", "one", 0, cache.generation());
		cache.put("b", "two", -5, cache.generation());
		assertEquals(0, cache.size());
	}

	@Test
	void aVeryLongTimeToLiveDoesNotWrapAround() {
		cache.put("a", "one", Long.MAX_VALUE, cache.generation());
		cache.put("b", "two", ExpiringCache.FOREVER_NANOS, cache.generation());
		now.addAndGet(3_600 * SECOND);
		assertEquals("one", cache.get("a").value());
		assertEquals("two", cache.get("b").value());
	}

	@Test
	void theTimeStillWorksWhenTheClockWrapsAround() {
		now.set(Long.MAX_VALUE - SECOND);
		cache.put("a", "one", 10 * SECOND, cache.generation());
		now.addAndGet(5 * SECOND); // past Long.MAX_VALUE: the clock is now negative
		assertEquals("one", cache.get("a").value());
		now.addAndGet(5 * SECOND);
		assertNull(cache.get("a"));
	}

	@Test
	void theLeastRecentlyUsedGoesWhenFull() {
		long g = cache.generation();
		cache.put("a", "1", 100 * SECOND, g);
		cache.put("b", "2", 100 * SECOND, g);
		cache.put("c", "3", 100 * SECOND, g);
		assertNotNull(cache.get("a"), "a was used, so b is now the one used least recently");
		cache.put("d", "4", 100 * SECOND, g);
		assertEquals(3, cache.size());
		assertNull(cache.get("b"));
		assertNotNull(cache.get("a"));
		assertNotNull(cache.get("c"));
		assertNotNull(cache.get("d"));
	}

	@Test
	void removeForgetsOneAnswer() {
		long g = cache.generation();
		cache.put("a", "1", 100 * SECOND, g);
		cache.put("b", "2", 100 * SECOND, g);
		cache.remove("a");
		cache.remove("never kept");
		assertNull(cache.get("a"));
		assertNotNull(cache.get("b"));
		assertEquals(g, cache.generation(), "remove does not start a new generation");
	}

	@Test
	void clearForgetsEverything() {
		cache.put("a", "1", 100 * SECOND, cache.generation());
		cache.clear();
		assertNull(cache.get("a"));
		assertEquals(0, cache.size());
	}

	@Test
	void anAnswerReadBeforeAClearIsNotKept() {
		long readBefore = cache.generation();
		cache.clear();
		cache.put("a", "old", 100 * SECOND, readBefore);
		assertNull(cache.get("a"), "it was read before the change that the clear stands for");
		cache.put("a", "new", 100 * SECOND, cache.generation());
		assertEquals("new", cache.get("a").value());
	}

	@Test
	void itNeedsRoomForOneAnswerAndAClock() {
		assertThrows(IllegalArgumentException.class, () -> new ExpiringCache<String, String>(0));
		assertThrows(IllegalArgumentException.class, () -> new ExpiringCache<String, String>(0, now::get));
		assertThrows(NullPointerException.class, () -> new ExpiringCache<String, String>(1, null));
	}

	@Test
	void aNullKeyIsRefused() {
		assertThrows(NullPointerException.class, () -> cache.get(null));
		assertThrows(NullPointerException.class, () -> cache.put(null, "x", SECOND, 0));
		assertThrows(NullPointerException.class, () -> cache.remove(null));
	}

	@Test
	void theSystemClockIsTheDefault() {
		ExpiringCache<String, String> real = new ExpiringCache<>(2);
		real.put("a", "one", 60 * SECOND, real.generation());
		assertEquals("one", real.get("a").value());
		assertEquals(2, real.maxEntries());
	}

	// ---------- the read helper ----------

	@Test
	void theLoaderIsAskedOnceForAKeptAnswer() throws Exception {
		AtomicInteger loads = new AtomicInteger();
		ExpiringCache.Loader<String, String, RuntimeException> loader = k -> {
			loads.incrementAndGet();
			return k + "!";
		};
		assertEquals("a!", cache.get("a", 10 * SECOND, SECOND, loader));
		assertEquals("a!", cache.get("a", 10 * SECOND, SECOND, loader));
		assertEquals(1, loads.get());
		now.addAndGet(10 * SECOND);
		assertEquals("a!", cache.get("a", 10 * SECOND, SECOND, loader));
		assertEquals(2, loads.get(), "asked again when it expired");
	}

	@Test
	void noAnswerIsKeptForTheShorterTime() throws Exception {
		AtomicInteger loads = new AtomicInteger();
		ExpiringCache.Loader<String, String, RuntimeException> loader = k -> {
			loads.incrementAndGet();
			return null;
		};
		assertNull(cache.get("x", 10 * SECOND, SECOND, loader));
		assertNull(cache.get("x", 10 * SECOND, SECOND, loader));
		assertEquals(1, loads.get());
		now.addAndGet(SECOND);
		assertNull(cache.get("x", 10 * SECOND, SECOND, loader));
		assertEquals(2, loads.get());
	}

	@Test
	void theCallerSaysWhatCountsAsNone() throws Exception {
		ExpiringCache<String, Set<String>> sets = new ExpiringCache<>(3, now::get);
		AtomicInteger loads = new AtomicInteger();
		ExpiringCache.Loader<String, Set<String>, RuntimeException> loader = k -> {
			loads.incrementAndGet();
			return Collections.emptySet();
		};
		sets.get("g", 10 * SECOND, SECOND, loader, Set::isEmpty);
		now.addAndGet(SECOND);
		sets.get("g", 10 * SECOND, SECOND, loader, Set::isEmpty);
		assertEquals(2, loads.get(), "an empty set was kept for the short time");
		sets.get("g", 10 * SECOND, SECOND, loader, s -> false);
		sets.get("g", 10 * SECOND, SECOND, loader, s -> false);
		assertEquals(2, loads.get(), "the second call found the answer kept by the first");
	}

	@Test
	void aFailureIsNotKeptAndReachesTheCaller() {
		ExpiringCache.Loader<String, String, IOException> failing = k -> {
			throw new IOException("down");
		};
		assertThrows(IOException.class, () -> cache.get("a", 10 * SECOND, SECOND, failing));
		assertEquals(0, cache.size());
		ExpiringCache.Loader<String, String, IOException> working = k -> "ok";
		assertDoesNotThrowAndEquals("ok", () -> cache.get("a", 10 * SECOND, SECOND, working));
	}

	private static <T> void assertDoesNotThrowAndEquals(T expected, Callable<T> call) {
		try {
			assertEquals(expected, call.call());
		} catch (Exception e) {
			throw new AssertionError(e);
		}
	}

	@Test
	void anAnswerReadWhileTheCacheWasClearedIsNotKept() throws Exception {
		AtomicInteger loads = new AtomicInteger();
		ExpiringCache.Loader<String, String, RuntimeException> loader = k -> {
			if (loads.incrementAndGet() == 1) {
				cache.clear(); // a change lands while the answer is on its way back
			}
			return "v" + loads.get();
		};
		assertEquals("v1", cache.get("a", 10 * SECOND, SECOND, loader));
		assertEquals("v2", cache.get("a", 10 * SECOND, SECOND, loader), "the first answer was older than the change");
		assertEquals("v2", cache.get("a", 10 * SECOND, SECOND, loader));
		assertEquals(2, loads.get());
	}

	@Test
	void theLoaderRunsOutsideTheLock() throws Exception {
		CountDownLatch inLoader = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			Future<String> slow = pool.submit(() -> cache.get("slow", 10 * SECOND, SECOND, k -> {
				inLoader.countDown();
				release.await(10, TimeUnit.SECONDS);
				return "done";
			}));
			assertTrue(inLoader.await(10, TimeUnit.SECONDS));
			// another thread must not wait for the slow loader
			Future<ExpiringCache.Kept<String>> other = pool.submit(() -> cache.get("other"));
			assertNull(other.get(5, TimeUnit.SECONDS));
			release.countDown();
			assertEquals("done", slow.get(10, TimeUnit.SECONDS));
		} finally {
			release.countDown();
			pool.shutdownNow();
			assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
		}
	}

	// ---------- the counts ----------

	@Test
	void theCountsSayWhatHappened() {
		ExpiringCache.Stats none = cache.stats();
		assertEquals(0, none.hits());
		assertEquals(0, none.misses());
		assertEquals(0, none.evictions());
		assertEquals(0.0, none.hitRatio());
		assertEquals(3, none.maxEntries());

		long g = cache.generation();
		cache.get("a"); // miss: never asked
		cache.put("a", "1", 10 * SECOND, g);
		cache.put("n", null, 10 * SECOND, g);
		cache.get("a"); // hit
		cache.get("n"); // hit: "there is none" was kept
		now.addAndGet(10 * SECOND);
		cache.get("a"); // miss: expired
		ExpiringCache.Stats s = cache.stats();
		assertEquals(2, s.hits());
		assertEquals(2, s.misses());
		assertEquals(0, s.evictions(), "an expired answer is not an eviction");
		assertEquals(0.5, s.hitRatio());
	}

	@Test
	void evictionsAreCountedAndClearAndRemoveAreNot() {
		long g = cache.generation();
		for (int i = 0; i < 5; i++) {
			cache.put("k" + i, "v", 100 * SECOND, g);
		}
		assertEquals(2, cache.stats().evictions());
		assertEquals(3, cache.stats().size());
		cache.remove("k4");
		cache.clear();
		assertEquals(2, cache.stats().evictions());
		assertEquals(0, cache.stats().size());
		assertTrue(cache.stats().toString().contains("evictions=2"));
	}

	@Test
	void theReadHelperCountsOneHitOrOneMiss() throws Exception {
		ExpiringCache.Loader<String, String, RuntimeException> loader = k -> "v";
		cache.get("a", 10 * SECOND, SECOND, loader);
		cache.get("a", 10 * SECOND, SECOND, loader);
		ExpiringCache.Stats s = cache.stats();
		assertEquals(1, s.hits());
		assertEquals(1, s.misses());
	}

	// ---------- many threads ----------

	@Test
	void manyThreadsAtOnceStayWithinTheLimit() throws Exception {
		ExpiringCache<Integer, Integer> shared = new ExpiringCache<>(50);
		ExecutorService pool = Executors.newFixedThreadPool(8);
		try {
			List<Callable<Boolean>> jobs = new ArrayList<>();
			for (int t = 0; t < 8; t++) {
				final int seed = t;
				jobs.add(() -> {
					for (int i = 0; i < 20_000; i++) {
						int key = (i * 31 + seed) % 200;
						Integer got = shared.get(key, 10 * SECOND, SECOND, k -> k);
						if (got == null || got != key) {
							return false;
						}
						if (i % 5_000 == 0 && seed == 0) {
							shared.clear();
						}
					}
					return true;
				});
			}
			for (Future<Boolean> f : pool.invokeAll(jobs)) {
				assertTrue(f.get(), "an answer was found under another key");
			}
			assertTrue(shared.size() <= 50, "never more than the limit: " + shared.size());
			ExpiringCache.Stats s = shared.stats();
			assertEquals(8L * 20_000, s.hits() + s.misses(), "every read was counted once");
			assertEquals(shared.maxEntries(), s.maxEntries());
		} finally {
			pool.shutdownNow();
			assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
		}
	}
}
