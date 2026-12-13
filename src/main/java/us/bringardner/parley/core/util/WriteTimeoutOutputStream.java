package us.bringardner.parley.core.util;

import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.Objects;

import us.bringardner.parley.core.NamedThreadFactory;

/**
 * An output stream for a socket that closes the socket when a write makes no progress for too long.
 * <p>
 * A Java socket has no write timeout: setSoTimeout covers reads and accepts only, so a peer that stops
 * reading leaves the writing thread blocked until TCP gives up, which can be hours. This stream writes in
 * chunks of {@link #CHUNK_SIZE} bytes and a {@link WriteWatchdog} closes the socket when one chunk is not
 * accepted within the timeout. The timeout is for progress and not for the whole write: a slow peer that keeps 
 * reading is never cut off, however long a large write takes.
 * <p>
 * The write that was blocked then fails with a {@link SocketTimeoutException}, the socket is closed, and so are 
 * the writes after it (they fail as on any closed socket).
 * 
 * <PRE>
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
 * @author Tony Bringardner
 * @since 2.0.1
 */
public class WriteTimeoutOutputStream extends OutputStream {

	/** The most bytes handed to the socket in one write, so one timeout limits what one chunk may take */
	public static final int CHUNK_SIZE = 16 * 1024;

	private final Socket socket;
	private final OutputStream out;
	private final long timeoutNanos;
	private final int timeoutMillis;

	//  nanoTime() when the write now in progress started, 0 when none is. Written by the writing thread and 
	//  read by the watchdog.
	private volatile long started;
	private volatile boolean timedOut;
	private volatile boolean closed;

	/**
	 * @param socket closed when a write makes no progress for timeoutMillis
	 * @param out the socket's output stream, written to
	 * @param timeoutMillis more than 0, the most time one chunk of {@link #CHUNK_SIZE} bytes may take to be accepted
	 */
	public WriteTimeoutOutputStream(Socket socket, OutputStream out, int timeoutMillis) {
		if( timeoutMillis <= 0 ) {
			throw new IllegalArgumentException("The write timeout must be more than 0 (not "+timeoutMillis+"), to have none don't wrap the stream");
		}
		this.socket = Objects.requireNonNull(socket, "socket is required");
		this.out = Objects.requireNonNull(out, "out is required");
		this.timeoutMillis = timeoutMillis;
		this.timeoutNanos = timeoutMillis * 1_000_000L;
		WriteWatchdog.get().watch(this);
	}

	/** @return the most time (ms) a chunk may take to be accepted */
	public int getTimeout() {
		return timeoutMillis;
	}

	/** @return true if the socket was closed because a write made no progress for too long */
	public boolean isTimedOut() {
		return timedOut;
	}

	@Override
	public void write(int b) throws IOException {
		started = System.nanoTime();
		try {
			out.write(b);
		} catch (IOException e) {
			throw translate(e);
		} finally {
			started = 0;
		}
	}

	@Override
	public void write(byte[] b, int off, int len) throws IOException {
		Objects.checkFromIndexSize(off, len, b.length);
		while( len > 0 ) {
			int n = Math.min(len, CHUNK_SIZE);
			started = System.nanoTime();
			try {
				out.write(b, off, n);
			} catch (IOException e) {
				throw translate(e);
			} finally {
				started = 0;
			}
			off += n;
			len -= n;
		}
	}

	@Override
	public void flush() throws IOException {
		started = System.nanoTime();
		try {
			out.flush();
		} catch (IOException e) {
			throw translate(e);
		} finally {
			started = 0;
		}
	}

	@Override
	public void close() throws IOException {
		closed = true;
		WriteWatchdog.get().unwatch(this);
		out.close();
	}

	/** The failure of a write the watchdog ended says why; any other failure is the caller's as it was. */
	private IOException translate(IOException e) {
		if( timedOut ) {
			SocketTimeoutException ret = new SocketTimeoutException("Write timed out after "+timeoutMillis+" ms: the peer is not reading");
			ret.initCause(e);
			return ret;
		}
		return e;
	}

	/** @return true when this stream is done with: closed, or its socket is */
	boolean isFinished() {
		return closed || socket.isClosed();
	}

	/**
	 * Called by the watchdog: close the socket if the write in progress has made no progress for the timeout.
	 * 
	 * @param now System.nanoTime()
	 */
	void check(long now) {
		long s = started;
		if( !timedOut && s != 0 && now - s > timeoutNanos ) {
			timedOut = true;
			//  Not on the watchdog's thread: closing can wait (see abandon), and the watchdog has other streams to look at.
			CLOSERS.newThread(this::abandon).start();
		}
	}

	private static final NamedThreadFactory CLOSERS = NamedThreadFactory.numbered("parley-write-timeout-close");

	/**
	 * Close the socket of a peer that is not reading, without waiting for what can't be delivered.
	 * <p>
	 * A secure socket's close first sends a close_notify alert, which needs the lock the blocked write holds, so
	 * a plain close() would wait for the write it is meant to end. With SO_LINGER set to 0 the JDK does not wait for 
	 * that lock: it closes the connection at once (the TCP reset a stalled peer deserves) and the blocked write fails.
	 */
	private void abandon() {
		try {
			socket.setSoLinger(true, 0);
		} catch (IOException | RuntimeException e) {
			//  closed already, or can't be set: close it anyway
		}
		try {
			socket.close();
		} catch (IOException | RuntimeException e) {
			//  already closed, or can't be: the blocked write fails when it is
		}
	}
}
