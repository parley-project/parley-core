package us.bringardner.parley.core.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import us.bringardner.parley.core.NamedExecutors;

public class TestNamedExecutors {

	private final List<ExecutorService> made = new ArrayList<ExecutorService>();

	private <T extends ExecutorService> T keep(T e) {
		made.add(e);
		return e;
	}

	@AfterEach
	public void shutDown() throws Exception {
		for (ExecutorService e : made) {
			e.shutdownNow();
			assertTrue(e.awaitTermination(5, TimeUnit.SECONDS));
		}
	}

	private static Thread runOn(ExecutorService e) throws Exception {
		AtomicReference<Thread> t = new AtomicReference<Thread>();
		e.submit(() -> t.set(Thread.currentThread())).get(5, TimeUnit.SECONDS);
		return t.get();
	}

	@Test
	public void aSingleThreadIsNamedAndDaemon() throws Exception {
		Thread t = runOn(keep(NamedExecutors.singleThread("OneThread")));
		assertEquals("OneThread", t.getName());
		assertTrue(t.isDaemon());
	}

	@Test
	public void aSingleThreadRunsInOrder() throws Exception {
		ExecutorService e = keep(NamedExecutors.singleThread("Ordered"));
		List<Integer> seen = Collections.synchronizedList(new ArrayList<Integer>());
		for (int i = 0; i < 50; i++) {
			int n = i;
			e.execute(() -> seen.add(n));
		}
		e.submit(() -> { }).get(5, TimeUnit.SECONDS);
		for (int i = 0; i < 50; i++) {
			assertEquals(i, seen.get(i).intValue());
		}
	}

	@Test
	public void aScheduledThreadRunsOnAPeriod() throws Exception {
		ScheduledExecutorService s = keep(NamedExecutors.singleThreadScheduled("Periodic"));
		CountDownLatch three = new CountDownLatch(3);
		AtomicReference<String> name = new AtomicReference<String>();
		s.scheduleWithFixedDelay(() -> {
			name.set(Thread.currentThread().getName());
			three.countDown();
		}, 10, 10, TimeUnit.MILLISECONDS);
		assertTrue(three.await(5, TimeUnit.SECONDS));
		assertEquals("Periodic", name.get());
	}

	@Test
	public void aCachedPoolMakesThreadsForTasksThatWaitOnEachOther() throws Exception {
		ExecutorService e = keep(NamedExecutors.cached("Cached"));
		CountDownLatch both = new CountDownLatch(2);
		List<String> names = Collections.synchronizedList(new ArrayList<String>());
		for (int i = 0; i < 2; i++) {
			e.execute(() -> {
				names.add(Thread.currentThread().getName());
				both.countDown();
				try {
					both.await(5, TimeUnit.SECONDS);
				} catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
				}
			});
		}
		assertTrue(both.await(5, TimeUnit.SECONDS));
		assertEquals(2, names.stream().distinct().count());
		assertTrue(names.stream().allMatch(n -> n.startsWith("Cached")));
	}

	@Test
	public void aFixedPoolKeepsItsThreads() throws Exception {
		ThreadPoolExecutor e = keep(NamedExecutors.fixed("Fixed", 2));
		assertEquals(2, e.getCorePoolSize());
		assertEquals(2, e.getMaximumPoolSize());
		assertFalse(e.allowsCoreThreadTimeOut());
		assertTrue(runOn(e).getName().startsWith("Fixed"));
		assertEquals(1, NamedExecutors.fixed("Zero", 0).getCorePoolSize());
	}

	@Test
	public void aFixedPoolLetsIdleThreadsGo() throws Exception {
		ThreadPoolExecutor e = keep(NamedExecutors.fixed("Idle", 2, Duration.ofMillis(50)));
		assertTrue(e.allowsCoreThreadTimeOut());
		runOn(e);
		long end = System.currentTimeMillis()+5000;
		while( e.getPoolSize() > 0 && System.currentTimeMillis() < end ) {
			Thread.sleep(20);
		}
		assertEquals(0, e.getPoolSize());
		// and it makes one again for new work
		assertTrue(runOn(e).getName().startsWith("Idle"));
		assertThrows(NullPointerException.class, () -> NamedExecutors.fixed("Null", 1, null));
	}

	@Test
	public void startBeginsAThreadAndNewThreadDoesNot() throws Exception {
		CountDownLatch ran = new CountDownLatch(1);
		AtomicReference<Thread> in = new AtomicReference<Thread>();
		Thread t = NamedExecutors.start("Started", () -> {
			in.set(Thread.currentThread());
			ran.countDown();
		});
		assertTrue(ran.await(5, TimeUnit.SECONDS));
		t.join(5000);
		assertEquals("Started", t.getName());
		assertTrue(t.isDaemon());

		Thread n = NamedExecutors.newThread("NotYet", () -> { });
		assertEquals(Thread.State.NEW, n.getState());
		assertEquals("NotYet", n.getName());
		assertThrows(NullPointerException.class, () -> NamedExecutors.newThread("x", null));
	}

	// ---------- the bounded forms ----------

	/** A task that runs until it is let go; says when it has begun */
	private static Runnable holds(CountDownLatch begun, CountDownLatch go) {
		return () -> {
			begun.countDown();
			try {
				go.await(10, TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		};
	}

	@Test
	public void aBoundedCachedPoolRefusesTheTaskPastItsLimit() throws Exception {
		ThreadPoolExecutor e = keep(NamedExecutors.cached("BoundedCached", 2));
		CountDownLatch begun = new CountDownLatch(2);
		CountDownLatch go = new CountDownLatch(1);
		try {
			e.execute(holds(begun, go));
			e.execute(holds(begun, go));
			assertTrue(begun.await(5, TimeUnit.SECONDS), "both ran at once");
			assertThrows(RejectedExecutionException.class, () -> e.execute(() -> {
			}));
			assertEquals(2, e.getMaximumPoolSize());
			assertEquals(0, e.getQueue().size(), "it has no queue");
		} finally {
			go.countDown();
		}
		// a thread is free again once a task ends
		long end = System.currentTimeMillis() + 5000;
		while (e.getActiveCount() > 0 && System.currentTimeMillis() < end) {
			Thread.sleep(10);
		}
		Thread t = runOn(e);
		assertTrue(t.getName().startsWith("BoundedCached"));
		assertTrue(t.isDaemon());
	}

	@Test
	public void aBoundedFixedPoolRunsQueuesAndThenRefuses() throws Exception {
		ThreadPoolExecutor e = keep(NamedExecutors.fixed("BoundedFixed", 1, Duration.ofSeconds(30), 1));
		CountDownLatch begun = new CountDownLatch(1);
		CountDownLatch go = new CountDownLatch(1);
		List<Integer> order = Collections.synchronizedList(new ArrayList<Integer>());
		try {
			e.execute(() -> {
				holds(begun, go).run();
				order.add(1);
			});
			assertTrue(begun.await(5, TimeUnit.SECONDS));
			e.execute(() -> order.add(2)); // waits in the queue
			assertEquals(1, e.getQueue().size());
			assertThrows(RejectedExecutionException.class, () -> e.execute(() -> order.add(3)));
		} finally {
			go.countDown();
		}
		long end = System.currentTimeMillis() + 5000;
		while (order.size() < 2 && System.currentTimeMillis() < end) {
			Thread.sleep(10);
		}
		assertEquals(List.of(1, 2), order, "the queued task ran after the first, and the refused one never ran");
		assertTrue(e.allowsCoreThreadTimeOut());
		assertTrue(runOn(e).getName().startsWith("BoundedFixed"));
	}

	@Test
	public void aBoundedPoolsRefusalCanBeChanged() throws Exception {
		ThreadPoolExecutor e = keep(NamedExecutors.fixed("Handled", 1, Duration.ofSeconds(30), 1));
		AtomicInteger refused = new AtomicInteger();
		e.setRejectedExecutionHandler((r, ex) -> refused.incrementAndGet());
		CountDownLatch begun = new CountDownLatch(1);
		CountDownLatch go = new CountDownLatch(1);
		try {
			e.execute(holds(begun, go));
			assertTrue(begun.await(5, TimeUnit.SECONDS));
			e.execute(() -> {
			});
			e.execute(() -> {
			}); // full: goes to the handler, nothing is thrown
			assertEquals(1, refused.get());
		} finally {
			go.countDown();
		}
	}

	@Test
	public void theBoundedFormsRefuseBadArguments() {
		assertThrows(IllegalArgumentException.class, () -> NamedExecutors.cached("Bad", 0));
		assertThrows(IllegalArgumentException.class, () -> NamedExecutors.cached("Bad", -1));
		assertThrows(IllegalArgumentException.class, () -> NamedExecutors.fixed("Bad", 0, Duration.ofSeconds(1), 1));
		assertThrows(IllegalArgumentException.class, () -> NamedExecutors.fixed("Bad", 1, Duration.ofSeconds(1), 0));
		assertThrows(NullPointerException.class, () -> NamedExecutors.fixed("Bad", 1, null, 1));
	}

	@Test
	public void theUnboundedFormsStillTakeAnyNumberOfTasks() throws Exception {
		ThreadPoolExecutor fixed = keep(NamedExecutors.fixed("Unbounded", 1));
		CountDownLatch begun = new CountDownLatch(1);
		CountDownLatch go = new CountDownLatch(1);
		try {
			fixed.execute(holds(begun, go));
			assertTrue(begun.await(5, TimeUnit.SECONDS));
			for (int i = 0; i < 1000; i++) {
				fixed.execute(() -> {
				});
			}
			assertEquals(1000, fixed.getQueue().size(), "nothing was refused");
		} finally {
			go.countDown();
		}
		ExecutorService cached = keep(NamedExecutors.cached("UnboundedCached"));
		CountDownLatch all = new CountDownLatch(20);
		CountDownLatch release = new CountDownLatch(1);
		try {
			for (int i = 0; i < 20; i++) {
				cached.execute(holds(all, release));
			}
			assertTrue(all.await(10, TimeUnit.SECONDS), "20 tasks ran at the same time, one thread each");
		} finally {
			release.countDown();
		}
	}
}
