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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** ExpiringCacheListener: what is reported, what is not, the thread and the lock, and a listener that fails. */
public class TestExpiringCacheListener {

	private static final long SECOND = TimeUnit.SECONDS.toNanos(1);

	private final AtomicLong now = new AtomicLong(1_000);
	private final List<String> events = Collections.synchronizedList(new ArrayList<>());
	private ExpiringCache<String, String> cache;

	private class Recorder extends ExpiringCacheAdapter<String, String> {
		@Override
		public void expired(String key, String value) {
			events.add("expired " + key + "=" + value);
		}

		@Override
		public void evicted(String key, String value) {
			events.add("evicted " + key + "=" + value);
		}

		@Override
		public void removed(String key, String value) {
			events.add("removed " + key + "=" + value);
		}
	}

	@BeforeEach
	void setUp() {
		cache = new ExpiringCache<>(3, now::get, new Recorder());
	}

	private void put(String key, String value, long seconds) {
		cache.put(key, value, seconds * SECOND, cache.generation());
	}

	@Test
	void anExpiredAnswerIsReportedWhenItIsFoundOut() {
		put("a", "one", 10);
		now.addAndGet(10 * SECOND);
		assertTrue(events.isEmpty(), "nothing runs in the background");
		assertNull(cache.get("a"));
		assertEquals(List.of("expired a=one"), events);
		assertNull(cache.get("a"));
		assertEquals(1, events.size(), "reported once");
	}

	@Test
	void anExpiredNoneAnswerIsReportedWithNull() {
		put("missing", null, 1);
		now.addAndGet(2 * SECOND);
		cache.get("missing");
		assertEquals(List.of("expired missing=null"), events);
	}

	@Test
	void theLeastRecentlyUsedIsReportedAsEvicted() {
		put("a", "1", 100);
		put("b", "2", 100);
		put("c", "3", 100);
		cache.get("a"); // a is used, so b is the oldest
		put("d", "4", 100);
		assertEquals(List.of("evicted b=2"), events);
		put("e", "5", 100);
		assertEquals(List.of("evicted b=2", "evicted c=3"), events);
	}

	@Test
	void removeReportsRemovedOnlyForAKeptAnswer() {
		put("a", "1", 100);
		cache.remove("a");
		cache.remove("a");
		cache.remove("never");
		assertEquals(List.of("removed a=1"), events);
	}

	@Test
	void removingAnAnswerThatHadExpiredReportsExpired() {
		put("a", "1", 1);
		now.addAndGet(2 * SECOND);
		cache.remove("a");
		assertEquals(List.of("expired a=1"), events);
	}

	@Test
	void clearAndPuttingOverAnAnswerAreNotReported() {
		put("a", "1", 100);
		put("a", "2", 100);
		put("b", "3", 100);
		cache.clear();
		assertTrue(events.isEmpty(), events.toString());
		assertEquals(0, cache.size());
	}

	@Test
	void aKeptFailureIsNotReported() throws Exception {
		ExpiringCache<String, String> c = new ExpiringCache<>(1, now::get, new Recorder());
		try {
			c.get("bad", SECOND, SECOND, 5 * SECOND, k -> {
				throw new java.io.IOException("down");
			});
		} catch (java.io.IOException expected) {
		}
		assertEquals(1, c.size());
		now.addAndGet(6 * SECOND);
		assertNull(c.get("bad"));
		c.get("other", SECOND, SECOND, k -> "x");
		c.get("another", SECOND, SECOND, k -> "y"); // pushes "other" out, a real answer
		assertEquals(List.of("evicted other=x"), events);
	}

	@Test
	void anExpiredAnswerIsReportedBeforeTheLoaderRuns() throws Exception {
		put("a", "old", 1);
		now.addAndGet(2 * SECOND);
		String got = cache.get("a", 10 * SECOND, SECOND, k -> {
			events.add("load " + k);
			return "new";
		});
		assertEquals("new", got);
		assertEquals(List.of("expired a=old", "load a"), events);
	}

	@Test
	void theListenerIsCalledWithoutTheLockAndMayUseTheCache() {
		AtomicInteger calls = new AtomicInteger();
		// a listener that checks the lock and calls the cache
		ExpiringCache<String, String>[] holder = new ExpiringCache[1];
		holder[0] = new ExpiringCache<>(1, now::get, new ExpiringCacheAdapter<String, String>() {
			@Override
			public void evicted(String key, String value) {
				calls.incrementAndGet();
				assertFalse(Thread.holdsLock(holder[0]), "the lock is let go before the listener is called");
				holder[0].put("again", "back", SECOND, holder[0].generation());
				assertEquals(1, holder[0].size());
			}
		});
		holder[0].put("a", "1", 10 * SECOND, holder[0].generation());
		holder[0].put("b", "2", 10 * SECOND, holder[0].generation());
		// a was evicted by b; the listener put "again", which evicted b and was reported to the listener too
		assertEquals(2, calls.get());
		assertEquals(1, holder[0].size());
		assertEquals("back", holder[0].get("again").value());
	}

	@Test
	void theListenerRunsOnTheThreadThatCausedTheRemoval() throws Exception {
		List<Thread> threads = Collections.synchronizedList(new ArrayList<>());
		ExpiringCache<String, String> c = new ExpiringCache<>(1, now::get, new ExpiringCacheAdapter<String, String>() {
			@Override
			public void evicted(String key, String value) {
				threads.add(Thread.currentThread());
			}
		});
		c.put("a", "1", 10 * SECOND, c.generation());
		Thread[] t = new Thread[1];
		Thread th = new Thread(() -> {
			t[0] = Thread.currentThread();
			c.put("b", "2", 10 * SECOND, c.generation());
		});
		th.start();
		th.join();
		assertEquals(List.of(t[0]), threads);
	}

	@Test
	void aListenerThatThrowsDoesNotStopTheCache() {
		ExpiringCache<String, String> c = new ExpiringCache<>(1, now::get, new ExpiringCacheAdapter<String, String>() {
			@Override
			public void evicted(String key, String value) {
				events.add("evicted " + key);
				throw new IllegalStateException("the listener failed (expected by the test)");
			}
		});
		c.put("a", "1", 10 * SECOND, c.generation());
		c.put("b", "2", 10 * SECOND, c.generation());
		c.put("c", "3", 10 * SECOND, c.generation());
		assertEquals(List.of("evicted a", "evicted b"), events);
		assertEquals("3", c.get("c").value());
		assertEquals(1, c.size());
	}

	@Test
	void anAdapterReportsNothingUntilAMethodIsOverridden() {
		ExpiringCache<String, String> c = new ExpiringCache<>(1, now::get, new ExpiringCacheAdapter<>());
		c.put("a", "1", 10 * SECOND, c.generation());
		c.put("b", "2", 10 * SECOND, c.generation());
		c.remove("b");
		assertEquals(0, c.size());
	}

	@Test
	void aCacheWithNoListenerWorksAsBefore() {
		ExpiringCache<String, String> c = new ExpiringCache<>(1, now::get);
		c.put("a", "1", 10 * SECOND, c.generation());
		c.put("b", "2", 10 * SECOND, c.generation());
		assertNull(c.get("a"));
		assertEquals("2", c.get("b").value());
		ExpiringCache<String, String> d = new ExpiringCache<>(1);
		d.put("a", "1", 10 * SECOND, d.generation());
		assertEquals("1", d.get("a").value());
	}

	@Test
	void everyAnswerThatGoesIsReportedOnceWhenManyThreadsPut() throws Exception {
		AtomicInteger evicted = new AtomicInteger();
		ExpiringCache<String, String> c = new ExpiringCache<>(10, now::get, new ExpiringCacheAdapter<String, String>() {
			@Override
			public void evicted(String key, String value) {
				evicted.incrementAndGet();
			}
		});
		int threads = 4;
		int each = 2000;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Future<?>> all = new ArrayList<>();
			for (int t = 0; t < threads; t++) {
				final int id = t;
				all.add(pool.submit(() -> {
					for (int i = 0; i < each; i++) {
						c.put("k" + id + "-" + i, "v", 1000 * SECOND, c.generation());
					}
				}));
			}
			for (Future<?> f : all) {
				f.get(60, TimeUnit.SECONDS);
			}
		} finally {
			pool.shutdownNow();
			assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
		}
		assertEquals(threads * each - c.size(), evicted.get());
		assertEquals(evicted.get(), c.stats().evictions());
	}
}
