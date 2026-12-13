package us.bringardner.parley.core.util;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import us.bringardner.parley.core.NamedThreadFactory;

/**
 * The one thread that looks at every {@link WriteTimeoutOutputStream} and has the ones whose write has 
 * made no progress for too long close their socket. 
 * <p>
 * The thread is a daemon. It starts when the first stream is made, looks at the streams {@value #TICK_MILLIS} ms apart 
 * (each look is a volatile read per stream), and ends after {@value #DEFAULT_IDLE_TICKS} looks with no stream to look at, 
 * so a JVM with no guarded connection has no watchdog thread. The next stream starts it again.
 *
 * @author Tony Bringardner
 * @since 2.0.1
 */
class WriteWatchdog implements Runnable {

	static final int TICK_MILLIS = 250;
	static final int DEFAULT_IDLE_TICKS = 40;

	private static final WriteWatchdog INSTANCE = new WriteWatchdog();

	static WriteWatchdog get() {
		return INSTANCE;
	}

	private final Set<WriteTimeoutOutputStream> streams = ConcurrentHashMap.newKeySet();
	private final NamedThreadFactory threads = new NamedThreadFactory("parley-write-watchdog");
	private final Object lock = new Object();
	private Thread thread;
	private volatile int idleTicks = DEFAULT_IDLE_TICKS;

	void watch(WriteTimeoutOutputStream stream) {
		streams.add(stream);
		synchronized(lock) {
			if( thread == null ) {
				thread = threads.newThread(this);
				thread.start();
			}
		}
	}

	void unwatch(WriteTimeoutOutputStream stream) {
		streams.remove(stream);
	}

	/** @param ticks how many looks with nothing to look at end the thread (so a test need not wait for ten seconds) */
	void setIdleTicks(int ticks) {
		idleTicks = ticks;
	}

	/** @return true while the watchdog thread is running (for tests) */
	boolean isRunning() {
		synchronized(lock) {
			return thread != null;
		}
	}

	/** @return true if the stream is being looked at (for tests) */
	boolean streamsContain(WriteTimeoutOutputStream stream) {
		return streams.contains(stream);
	}

	/** @return the number of streams being looked at (for tests) */
	int size() {
		return streams.size();
	}

	@Override
	public void run() {
		int idle = 0;
		while( true ) {
			try {
				Thread.sleep(TICK_MILLIS);
			} catch (InterruptedException e) {
				//  nothing asks this thread to stop: it ends by itself when idle
			}
			long now = System.nanoTime();
			for(WriteTimeoutOutputStream s : streams) {
				try {
					if( s.isFinished() ) {
						//  the owner closed the socket and never the stream: nothing is left to watch
						streams.remove(s);
					} else {
						s.check(now);
					}
				} catch (RuntimeException e) {
					//  one stream's trouble must not end the watch of the others
				}
			}
			if( streams.isEmpty() ) {
				if( ++idle >= idleTicks ) {
					synchronized(lock) {
						//  a stream made since the look above is in the set before it asked for a thread
						if( streams.isEmpty() ) {
							thread = null;
							return;
						}
					}
					idle = 0;
				}
			} else {
				idle = 0;
			}
		}
	}
}
