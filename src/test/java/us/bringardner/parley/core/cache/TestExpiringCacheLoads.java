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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** ExpiringCache: one load per key at a time, what the waiting threads get, and how long a failure is kept. */
public class TestExpiringCacheLoads {

	private static final long SECOND = TimeUnit.SECONDS.toNanos(1);

	private final AtomicLong now = new AtomicLong(1_000);
	private ExpiringCache<String, String> cache;
	private ExecutorService pool;

	@BeforeEach
	void setUp() {
		cache = new ExpiringCache<>(10, now::get);
		pool = Executors.newCachedThreadPool();
	}

	@AfterEach
	void tearDown() throws InterruptedException {
		pool.shutdownNow();
		assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS), "no thread was left running");
	}

	/** Waits until every thread is parked (in the loader, or waiting for the one that is) */
	private static void waitUntilParked(List<Thread> threads) throws InterruptedException {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (true) {
			boolean all = !threads.isEmpty();
			for (Thread t : threads) {
				Thread.State s = t.getState();
				if (s != Thread.State.WAITING && s != Thread.State.TIMED_WAITING) {
					all = false;
				}
			}
			if (all) {
				return;
			}
			assertTrue(System.nanoTime() < deadline, "the threads did not park: " + threads);
			Thread.sleep(2);
		}
	}

	// ---------- one load per key ----------

	@Test
	void manyThreadsOnOneKeyCauseOneLoad() throws Exception {
		int threads = 50;
		AtomicInteger loads = new AtomicInteger();
		CountDownLatch release = new CountDownLatch(1);
		List<Thread> started = new CopyOnWriteArrayList<>();
		ExpiringCache.Loader<String, String, InterruptedException> loader = k -> {
			loads.incrementAndGet();
			release.await(10, TimeUnit.SECONDS);
			return "answer";
		};
		List<Future<String>> results = new ArrayList<>();
		for (int i = 0; i < threads; i++) {
			results.add(pool.submit(() -> {
				started.add(Thread.currentThread());
				return cache.get("a", 10 * SECOND, SECOND, loader);
			}));
		}
		while (started.size() < threads) {
			Thread.sleep(2);
		}
		waitUntilParked(started); // one is in the loader, the other 49 wait for it
		release.countDown();
		for (Future<String> f : results) {
			assertEquals("answer", f.get(10, TimeUnit.SECONDS));
		}
		assertEquals(1, loads.get(), "the source was asked once");
		assertEquals("answer", cache.get("a").value());
	}

	@Test
	void differentKeysLoadAtTheSameTime() throws Exception {
		CountDownLatch bothIn = new CountDownLatch(2);
		ExpiringCache.Loader<String, String, InterruptedException> loader = k -> {
			bothIn.countDown();
			// if the keys were loaded one after the other the second could never get in
			assertTrue(bothIn.await(10, TimeUnit.SECONDS), "the other key did not load at the same time");
			return k.toUpperCase();
		};
		Future<String> a = pool.submit(() -> cache.get("a", 10 * SECOND, SECOND, loader));
		Future<String> b = pool.submit(() -> cache.get("b", 10 * SECOND, SECOND, loader));
		assertEquals("A", a.get(15, TimeUnit.SECONDS));
		assertEquals("B", b.get(15, TimeUnit.SECONDS));
	}

	@Test
	void theThreadsThatWaitedAreCountedAsMisses() throws Exception {
		CountDownLatch release = new CountDownLatch(1);
		List<Thread> started = new CopyOnWriteArrayList<>();
		ExpiringCache.Loader<String, String, InterruptedException> loader = k -> {
			release.await(10, TimeUnit.SECONDS);
			return "v";
		};
		List<Future<String>> results = new ArrayList<>();
		for (int i = 0; i < 3; i++) {
			results.add(pool.submit(() -> {
				started.add(Thread.currentThread());
				return cache.get("a", 10 * SECOND, SECOND, loader);
			}));
		}
		while (started.size() < 3) {
			Thread.sleep(2);
		}
		waitUntilParked(started);
		release.countDown();
		for (Future<String> f : results) {
			f.get(10, TimeUnit.SECONDS);
		}
		assertEquals(3, cache.stats().misses());
		assertEquals(0, cache.stats().hits());
		cache.get("a", 10 * SECOND, SECOND, loader);
		assertEquals(1, cache.stats().hits());
	}

	// ---------- failures that are shared ----------

	@Test
	void whenTheLoadFailsTheWaitingThreadsGetTheSameFailure() throws Exception {
		AtomicInteger loads = new AtomicInteger();
		CountDownLatch release = new CountDownLatch(1);
		List<Thread> started = new CopyOnWriteArrayList<>();
		IOException down = new IOException("the source is down");
		ExpiringCache.Loader<String, String, Exception> loader = k -> {
			loads.incrementAndGet();
			release.await(10, TimeUnit.SECONDS);
			throw down;
		};
		List<Future<String>> results = new ArrayList<>();
		for (int i = 0; i < 10; i++) {
			results.add(pool.submit(() -> {
				started.add(Thread.currentThread());
				return cache.get("a", 10 * SECOND, SECOND, loader);
			}));
		}
		while (started.size() < 10) {
			Thread.sleep(2);
		}
		waitUntilParked(started);
		release.countDown();
		for (Future<String> f : results) {
			ExecutionException e = assertThrows(ExecutionException.class, () -> f.get(10, TimeUnit.SECONDS));
			assertSame(down, e.getCause());
		}
		assertEquals(1, loads.get(), "one load, one failure, shared");
		assertEquals(0, cache.size(), "with no failure lifetime nothing was kept");
		// the next caller after the failure asks the source again
		assertThrows(IOException.class, () -> cache.get("a", 10 * SECOND, SECOND, k -> {
			loads.incrementAndGet();
			throw new IOException("still down");
		}));
		assertEquals(2, loads.get());
	}

	@Test
	void aRuntimeFailureIsSharedToo() throws Exception {
		AtomicInteger loads = new AtomicInteger();
		IllegalStateException boom = new IllegalStateException("boom");
		ExpiringCache.Loader<String, String, RuntimeException> loader = k -> {
			loads.incrementAndGet();
			throw boom;
		};
		assertSame(boom, assertThrows(IllegalStateException.class, () -> cache.get("a", 10 * SECOND, SECOND, loader)));
		assertSame(boom, assertThrows(IllegalStateException.class, () -> cache.get("a", 10 * SECOND, SECOND, 5 * SECOND, loader)));
		assertSame(boom, assertThrows(IllegalStateException.class, () -> cache.get("a", 10 * SECOND, SECOND, 5 * SECOND, loader)));
		assertEquals(2, loads.get(), "the second failure was kept for the third call");
	}

	// ---------- how long a failure is kept ----------

	@Test
	void aFailureIsKeptForItsLifetimeAndThenTheSourceIsAskedAgain() throws Exception {
		AtomicInteger loads = new AtomicInteger();
		AtomicBoolean up = new AtomicBoolean();
		ExpiringCache.Loader<String, String, IOException> loader = k -> {
			loads.incrementAndGet();
			if (!up.get()) {
				throw new IOException("down " + loads.get());
			}
			return "back";
		};
		IOException first = assertThrows(IOException.class, () -> cache.get("a", 10 * SECOND, SECOND, 5 * SECOND, loader));
		up.set(true); // the source recovers, but the failure is still kept
		now.addAndGet(4 * SECOND);
		IOException again = assertThrows(IOException.class, () -> cache.get("a", 10 * SECOND, SECOND, 5 * SECOND, loader));
		assertSame(first, again, "the same exception object, no source call");
		assertEquals(1, loads.get());
		assertEquals(1, cache.stats().hits(), "an exception served from the cache is a hit");

		now.addAndGet(SECOND); // its time is up
		assertEquals("back", cache.get("a", 10 * SECOND, SECOND, 5 * SECOND, loader));
		assertEquals(2, loads.get());
		assertEquals("back", cache.get("a", 10 * SECOND, SECOND, 5 * SECOND, loader), "now the answer is kept");
		assertEquals(2, loads.get());
	}

	@Test
	void aFailureLifetimeOfZeroKeepsNothing() throws Exception {
		AtomicInteger loads = new AtomicInteger();
		ExpiringCache.Loader<String, String, IOException> loader = k -> {
			loads.incrementAndGet();
			throw new IOException("down");
		};
		for (int i = 0; i < 3; i++) {
			assertThrows(IOException.class, () -> cache.get("a", 10 * SECOND, SECOND, 0, loader));
		}
		assertThrows(IOException.class, () -> cache.get("a", 10 * SECOND, SECOND, -1, loader));
		assertEquals(4, loads.get());
		assertEquals(0, cache.size());
	}

	@Test
	void aKeptFailureIsNotAnAnswerForAPlainGet() throws Exception {
		assertThrows(IOException.class, () -> cache.get("a", 10 * SECOND, SECOND, 5 * SECOND, k -> {
			throw new IOException("down");
		}));
		assertEquals(1, cache.size());
		assertNull(cache.get("a"), "a failure is not \"there is none\" and not an answer");
	}

	@Test
	void anErrorIsNotKept() {
		AtomicInteger loads = new AtomicInteger();
		ExpiringCache.Loader<String, String, RuntimeException> loader = k -> {
			loads.incrementAndGet();
			throw new AssertionError("an error");
		};
		assertThrows(AssertionError.class, () -> cache.get("a", 10 * SECOND, SECOND, 5 * SECOND, loader));
		assertThrows(AssertionError.class, () -> cache.get("a", 10 * SECOND, SECOND, 5 * SECOND, loader));
		assertEquals(2, loads.get());
		assertEquals(0, cache.size());
	}

	@Test
	void aFailureWhileTheCacheWasClearedIsNotKept() {
		AtomicInteger loads = new AtomicInteger();
		ExpiringCache.Loader<String, String, IOException> loader = k -> {
			loads.incrementAndGet();
			cache.clear(); // a change lands while the load is on its way
			throw new IOException("down");
		};
		assertThrows(IOException.class, () -> cache.get("a", 10 * SECOND, SECOND, 5 * SECOND, loader));
		assertThrows(IOException.class, () -> cache.get("a", 10 * SECOND, SECOND, 5 * SECOND, loader));
		assertEquals(2, loads.get());
	}

	// ---------- interrupts ----------

	@Test
	void whenTheLoadingThreadIsInterruptedAWaiterLoadsTheKey() throws Exception {
		AtomicInteger loads = new AtomicInteger();
		ExpiringCache.Loader<String, String, InterruptedException> loader = k -> {
			if (loads.incrementAndGet() == 1) {
				new CountDownLatch(1).await(); // the first load is stuck until it is interrupted
			}
			return "second";
		};
		AtomicReference<Thread> leaderThread = new AtomicReference<>();
		AtomicReference<Thread> waiterThread = new AtomicReference<>();
		Future<String> leader = pool.submit(() -> {
			leaderThread.set(Thread.currentThread());
			return cache.get("a", 10 * SECOND, SECOND, loader);
		});
		while (leaderThread.get() == null || leaderThread.get().getState() != Thread.State.WAITING) {
			Thread.sleep(2);
		}
		Future<String> waiter = pool.submit(() -> {
			waiterThread.set(Thread.currentThread());
			return cache.get("a", 10 * SECOND, SECOND, loader);
		});
		while (waiterThread.get() == null || waiterThread.get().getState() != Thread.State.WAITING) {
			Thread.sleep(2);
		}
		leaderThread.get().interrupt();
		ExecutionException e = assertThrows(ExecutionException.class, () -> leader.get(10, TimeUnit.SECONDS));
		assertTrue(e.getCause() instanceof InterruptedException, "the interrupted thread gets its own interrupt");
		assertEquals("second", waiter.get(10, TimeUnit.SECONDS), "the waiter did not inherit it, it loaded the key");
		assertEquals(2, loads.get());
		assertEquals("second", cache.get("a").value());
	}

	@Test
	void anInterruptedWaiterStopsWaitingAndLoadsForItself() throws Exception {
		AtomicInteger loads = new AtomicInteger();
		CountDownLatch release = new CountDownLatch(1);
		ExpiringCache.Loader<String, String, InterruptedException> loader = k -> {
			if (loads.incrementAndGet() == 1) {
				release.await(10, TimeUnit.SECONDS);
				return "slow";
			}
			return "alone";
		};
		AtomicReference<Thread> leaderThread = new AtomicReference<>();
		AtomicReference<Thread> waiterThread = new AtomicReference<>();
		AtomicBoolean flagSet = new AtomicBoolean();
		Future<String> leader = pool.submit(() -> {
			leaderThread.set(Thread.currentThread());
			return cache.get("a", 10 * SECOND, SECOND, loader);
		});
		while (leaderThread.get() == null || leaderThread.get().getState() != Thread.State.TIMED_WAITING) {
			Thread.sleep(2);
		}
		Future<String> waiter = pool.submit(() -> {
			waiterThread.set(Thread.currentThread());
			String v = cache.get("a", 10 * SECOND, SECOND, loader);
			flagSet.set(Thread.currentThread().isInterrupted());
			return v;
		});
		while (waiterThread.get() == null || waiterThread.get().getState() != Thread.State.WAITING) {
			Thread.sleep(2);
		}
		waiterThread.get().interrupt();
		assertEquals("alone", waiter.get(10, TimeUnit.SECONDS));
		assertTrue(flagSet.get(), "the interrupt was not swallowed");
		release.countDown();
		assertEquals("slow", leader.get(10, TimeUnit.SECONDS), "the loading thread was not affected");
		assertEquals(2, loads.get());
	}

	// ---------- clear while loading ----------

	@Test
	void theWaitersGetTheAnswerThatWasReadEvenIfTheCacheWasCleared() throws Exception {
		CountDownLatch release = new CountDownLatch(1);
		List<Thread> started = new CopyOnWriteArrayList<>();
		AtomicInteger loads = new AtomicInteger();
		ExpiringCache.Loader<String, String, InterruptedException> loader = k -> {
			loads.incrementAndGet();
			release.await(10, TimeUnit.SECONDS);
			return "old";
		};
		List<Future<String>> results = new ArrayList<>();
		for (int i = 0; i < 4; i++) {
			results.add(pool.submit(() -> {
				started.add(Thread.currentThread());
				return cache.get("a", 10 * SECOND, SECOND, loader);
			}));
		}
		while (started.size() < 4) {
			Thread.sleep(2);
		}
		waitUntilParked(started);
		cache.clear();
		release.countDown();
		for (Future<String> f : results) {
			assertEquals("old", f.get(10, TimeUnit.SECONDS));
		}
		assertEquals(1, loads.get());
		assertNull(cache.get("a"), "the answer was read before the clear, so it was not kept");
	}
}
