package us.bringardner.parley.core.util;

import java.io.OutputStream;
import java.net.Socket;
import java.util.concurrent.TimeUnit;
import java.net.SocketException;

import us.bringardner.parley.core.BaseObject;

/**
 * The socket settings a server applies to accepted sockets and a client to the sockets it opens:
 * read timeout, write timeout, SO_LINGER, SO_KEEPALIVE and TCP_NODELAY. Each is read from the owner's properties
 * the first time it is needed, unless it was set.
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
 */
public final class SocketOptions {

	public static final String PROPERTY_SOCKET_TIMEOUT = "socketTimeout";
	public static final int DEFAULT_SOCKET_TIMEOUT = 60000;

	/**
	 * How long a write may make no progress before the connection is closed (see {@link WriteTimeoutOutputStream}),
	 * a duration whose bare number is milliseconds. 0 turns the protection off.
	 */
	public static final String PROPERTY_WRITE_TIMEOUT = "writeTimeout";
	public static final int DEFAULT_WRITE_TIMEOUT = 60000;

	public static final String PROPERTY_SO_LINGER = "soLinger";
	/**
	 * The setting is a duration whose bare number is SECONDS, the unit Socket.setSoLinger takes (10, 10s
	 * and 500ms are 10, 10 and 1). This default is in seconds.
	 * This was 60000 (almost 17 hours) which could block Socket.close() for a very long time.
	 */
	public static final int DEFAULT_SO_LINGER = 10;
	/** The most seconds a close may linger: a longer wait is a mistake (it was once 60000), so it is refused. */
	public static final int MAX_SO_LINGER = 600;
	public static final String PROPERTY_IS_SO_LINGER = "isSoLinger";

	/** "true" turns on SO_KEEPALIVE, so a peer that disappears is detected. Default false. */
	public static final String PROPERTY_KEEP_ALIVE = "keepAlive";

	/** "true" turns on TCP_NODELAY (no Nagle delay). Default false. */
	public static final String PROPERTY_TCP_NO_DELAY = "tcpNoDelay";

	private final BaseObject properties;

	private volatile int lingerTime = -1;
	private volatile int socketTimeout = -1;
	private volatile int writeTimeout = -1;
	//  null means the property has not been read yet
	private volatile Boolean soLinger;
	private volatile Boolean keepAlive;
	private volatile Boolean tcpNoDelay;

	private final boolean defaultTcpNoDelay;

	/** @param properties where the settings that were not set are read from */
	public SocketOptions(BaseObject properties) {
		this(properties, false);
	}

	/**
	 * @param properties where the settings that were not set are read from
	 * @param defaultTcpNoDelay the value of tcpNoDelay when neither a value nor the property is set
	 */
	public SocketOptions(BaseObject properties, boolean defaultTcpNoDelay) {
		this.properties = properties;
		this.defaultTcpNoDelay = defaultTcpNoDelay;
	}

	/**
	 * Set SoTimeout, SoLinger, KeepAlive and TcpNoDelay on a socket, based on the current settings.
	 */
	public void configure(Socket socket) throws SocketException {
		socket.setSoTimeout(getSocketTimeout());
		if (isSoLinger()) {
			socket.setSoLinger(true, getLingerTime());
		}
		if (isKeepAlive()) {
			socket.setKeepAlive(true);
		}
		if (isTcpNoDelay()) {
			socket.setTcpNoDelay(true);
		}
	}

	/** The time (seconds) to linger on a Socket.close(), see {@link Socket#setSoLinger(boolean, int)}. */
	public int getLingerTime() {
		if (lingerTime < 0) {
			synchronized (this) {
				if (lingerTime < 0) {
					//  a number alone is seconds, as Socket.setSoLinger takes them; 10s and 1m also work
					long seconds = properties.getDuration(properties.propertyName(PROPERTY_SO_LINGER), DEFAULT_SO_LINGER, TimeUnit.SECONDS);
					if( seconds > MAX_SO_LINGER ) {
						//  not the logger: properties are read while loggers are being created
						System.err.println("Invalid "+PROPERTY_SO_LINGER+" in "+properties.getClass().getName()+": "+seconds+" seconds is more than "+MAX_SO_LINGER+". Using "+DEFAULT_SO_LINGER);
						seconds = DEFAULT_SO_LINGER;
					}
					lingerTime = Durations.toInt(seconds);
				}
			}
		}
		return lingerTime;
	}

	public void setLingerTime(int lingerTime) {
		this.lingerTime = lingerTime;
	}

	/** True if SO_LINGER should be enabled (default false). */
	public boolean isSoLinger() {
		Boolean ret = soLinger;
		if (ret == null) {
			ret = properties.getBooleanProperty(properties.propertyName(PROPERTY_IS_SO_LINGER), false);
			soLinger = ret;
		}
		return ret;
	}

	public void setSoLinger(boolean soLinger) {
		this.soLinger = soLinger;
	}

	/** True if SO_KEEPALIVE should be enabled (default false). */
	public boolean isKeepAlive() {
		Boolean ret = keepAlive;
		if (ret == null) {
			ret = properties.getBooleanProperty(properties.propertyName(PROPERTY_KEEP_ALIVE), false);
			keepAlive = ret;
		}
		return ret;
	}

	public void setKeepAlive(boolean keepAlive) {
		this.keepAlive = keepAlive;
	}

	/**
	 * True if TCP_NODELAY should be enabled (default false for a client, true for a server). Turning it on avoids a delay (often
	 * about 40ms) on small writes in request/response protocols.
	 */
	public boolean isTcpNoDelay() {
		Boolean ret = tcpNoDelay;
		if (ret == null) {
			ret = properties.getBooleanProperty(properties.propertyName(PROPERTY_TCP_NO_DELAY), defaultTcpNoDelay);
			tcpNoDelay = ret;
		}
		return ret;
	}

	public void setTcpNoDelay(boolean tcpNoDelay) {
		this.tcpNoDelay = tcpNoDelay;
	}

	/**
	 * The read timeout (ms) for sockets: how long a read, or an accept, may wait for data. It does not 
	 * limit a write: a Java socket has no write timeout, see {@link #getWriteTimeout()}. 0 is no limit.
	 */
	public int getSocketTimeout() {
		if (socketTimeout < 0) {
			synchronized (this) {
				if (socketTimeout < 0) {
					socketTimeout = Durations.toIntMillis(properties.getDuration(properties.propertyName(PROPERTY_SOCKET_TIMEOUT), DEFAULT_SOCKET_TIMEOUT));
				}
			}
		}
		return socketTimeout;
	}

	public void setSocketTimeout(int value) {
		socketTimeout = value;
	}

	/**
	 * The write timeout (ms): how long a write to a connection may make no progress before the connection is 
	 * closed. A Java socket has no write timeout (setSoTimeout covers reads only), so a peer that stops reading holds 
	 * the writing thread until TCP gives up, which can be hours. Writes are limited only through 
	 * {@link #guard(Socket, OutputStream)}. 0 is no limit.
	 */
	public int getWriteTimeout() {
		if (writeTimeout < 0) {
			synchronized (this) {
				if (writeTimeout < 0) {
					writeTimeout = Durations.toIntMillis(properties.getDuration(properties.propertyName(PROPERTY_WRITE_TIMEOUT), DEFAULT_WRITE_TIMEOUT));
				}
			}
		}
		return writeTimeout;
	}

	public void setWriteTimeout(int value) {
		writeTimeout = value;
	}

	/**
	 * @param socket the socket the stream writes to
	 * @param out the socket's output stream
	 * @return out wrapped so that a write that makes no progress for {@link #getWriteTimeout()} closes the socket and 
	 * fails with a SocketTimeoutException, or out itself if the write timeout is 0.
	 */
	public OutputStream guard(Socket socket, OutputStream out) {
		int timeout = getWriteTimeout();
		return timeout > 0 ? new WriteTimeoutOutputStream(socket, out, timeout) : out;
	}
}
