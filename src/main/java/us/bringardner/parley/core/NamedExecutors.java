package us.bringardner.parley.core;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * <PRE>
 * The executors and threads Parley code needs, each made with a {@link NamedThreadFactory}: the threads are named (they
 * show up by name in a thread dump) and are daemon threads (they don't keep the JVM running). Code in Parley makes its
 * threads here, or with a NamedThreadFactory or a {@link BaseThread}, and not with new Thread(...) or
 * the bare java.util.concurrent.Executors.
 *
 * ExecutorService one = NamedExecutors.singleThread("NfsCallbacks");     thread "NfsCallbacks"
 * ExecutorService many = NamedExecutors.cached("NfsConnection");        threads "NfsConnection", "NfsConnection-2", ...
 * NamedExecutors.start("Acceptor", () -&gt; accept());                    a thread that has begun
 *
 * The caller shuts down what it makes. For threads that aren't daemon threads, or that are virtual threads, make the
 * executor with NamedThreadFactory directly.
 *
 * Copyright 1998-2026 <A href="http://bringardner.us/tony">Tony Bringardner</A>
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
 *  @author Tony Bringardner
 *  @since 2.0.0
 */
public final class NamedExecutors {

	private NamedExecutors() {
	}

	/**
	 * @param name the thread's name
	 * @return an executor of one thread: its tasks run one at a time, in the order they were given
	 */
	public static ExecutorService singleThread(String name) {
		return Executors.newSingleThreadExecutor(new NamedThreadFactory(name));
	}

	/**
	 * @param name the thread's name
	 * @return an executor of one thread that also runs tasks later and on a period
	 */
	public static ScheduledExecutorService singleThreadScheduled(String name) {
		return Executors.newSingleThreadScheduledExecutor(new NamedThreadFactory(name));
	}

	/**
	 * @param name the threads' name, then name-2, name-3 ...
	 * @return an executor that makes a thread for a task when none is free and lets one go after 60 seconds idle. <b>It has no
	 *         limit</b>: a burst of tasks makes a thread for each, so work that arrives from outside (connections, requests) should
	 *         use {@link #cached(String, int)}
	 */
	public static ExecutorService cached(String name) {
		return Executors.newCachedThreadPool(new NamedThreadFactory(name));
	}

	/**
	 * @param name the threads' name, then name-2, name-3 ...
	 * @param threads how many threads run tasks; the others wait in a queue
	 * @return an executor of that many threads, which stay until it is shut down. <b>Its queue has no limit</b>: tasks that arrive
	 *         faster than they finish wait for ever and use memory without end, so work that arrives from outside should use
	 *         {@link #fixed(String, int, Duration, int)}
	 */
	public static ThreadPoolExecutor fixed(String name, int threads) {
		int n = Math.max(1, threads);
		return new ThreadPoolExecutor(n, n, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<Runnable>(), new NamedThreadFactory(name));
	}

	/**
	 * @param name the threads' name, then name-2, name-3 ...
	 * @param threads how many threads run tasks at most; the others wait in a queue
	 * @param idle how long a thread with nothing to do lives before it ends (new ones are made when there is work)
	 * @return an executor of that many threads, whose idle threads end. <b>Its queue has no limit</b>; see
	 *         {@link #fixed(String, int, Duration, int)} for one that has
	 */
	public static ThreadPoolExecutor fixed(String name, int threads, Duration idle) {
		ThreadPoolExecutor ret = fixed(name, threads);
		ret.setKeepAliveTime(Math.max(1, Objects.requireNonNull(idle, "idle").toMillis()), TimeUnit.MILLISECONDS);
		ret.allowCoreThreadTimeOut(true);
		return ret;
	}

	/**
	 * A cached executor that has a limit: it makes a thread for a task when none is free, up to {@code maxThreads}, and lets one go
	 * after 60 seconds idle. It has no queue, so a task that arrives when {@code maxThreads} threads are busy is refused. The
	 * executor throws {@link RejectedExecutionException} to the thread that submits it; the caller decides what to do (a server
	 * can close the connection with a "busy" reply). {@link ThreadPoolExecutor#setRejectedExecutionHandler} changes that.
	 *
	 * @param name the threads' name, then name-2, name-3 ...
	 * @param maxThreads the most threads that run at once; 1 or more
	 * @return an executor of at most that many threads
	 * @throws IllegalArgumentException if maxThreads is less than 1
	 */
	public static ThreadPoolExecutor cached(String name, int maxThreads) {
		if (maxThreads < 1) {
			throw new IllegalArgumentException("maxThreads must be at least 1: " + maxThreads);
		}
		return new ThreadPoolExecutor(0, maxThreads, 60, TimeUnit.SECONDS, new SynchronousQueue<Runnable>(), new NamedThreadFactory(name));
	}

	/**
	 * A fixed executor whose queue has a limit: at most {@code threads} tasks run and at most {@code maxQueued} wait, and a task
	 * that arrives when both are full is refused. The executor throws {@link RejectedExecutionException} to the thread that submits
	 * it; the caller decides what to do. {@link ThreadPoolExecutor#setRejectedExecutionHandler} changes that.
	 *
	 * @param name the threads' name, then name-2, name-3 ...
	 * @param threads how many threads run tasks; 1 or more
	 * @param idle how long a thread with nothing to do lives before it ends (new ones are made when there is work)
	 * @param maxQueued how many tasks wait for a thread; 1 or more
	 * @return an executor of that many threads, with room for that many waiting tasks
	 * @throws IllegalArgumentException if threads or maxQueued is less than 1
	 * @throws NullPointerException if idle is null
	 */
	public static ThreadPoolExecutor fixed(String name, int threads, Duration idle, int maxQueued) {
		if (threads < 1) {
			throw new IllegalArgumentException("threads must be at least 1: " + threads);
		}
		if (maxQueued < 1) {
			throw new IllegalArgumentException("maxQueued must be at least 1: " + maxQueued);
		}
		long keepAlive = Math.max(1, Objects.requireNonNull(idle, "idle").toMillis());
		ThreadPoolExecutor ret = new ThreadPoolExecutor(threads, threads, keepAlive, TimeUnit.MILLISECONDS,
				new LinkedBlockingQueue<Runnable>(maxQueued), new NamedThreadFactory(name));
		ret.allowCoreThreadTimeOut(true);
		return ret;
	}

	/**
	 * @param name the thread's name
	 * @param task what it runs
	 * @return a new daemon thread that has not begun
	 */
	public static Thread newThread(String name, Runnable task) {
		return new NamedThreadFactory(name).newThread(Objects.requireNonNull(task, "task"));
	}

	/**
	 * @param name the thread's name
	 * @param task what it runs
	 * @return a new daemon thread that has begun
	 */
	public static Thread start(String name, Runnable task) {
		Thread ret = newThread(name, task);
		ret.start();
		return ret;
	}
}
