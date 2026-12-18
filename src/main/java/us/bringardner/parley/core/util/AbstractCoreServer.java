// ~version~V000.01.02-V000.00.01-V000.00.00-
package us.bringardner.parley.core.util;

import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.net.InetAddress;
import java.util.concurrent.TimeUnit;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ServerSocketFactory;
import javax.net.ssl.SSLServerSocket;

import us.bringardner.parley.core.BaseThread;
import us.bringardner.parley.core.setting.SettingDescriptor;
import us.bringardner.parley.core.setting.SettingSections;
import us.bringardner.parley.core.setting.SettingProblem;
import us.bringardner.parley.core.setting.SettingType;


/**
 * <PRE>
 * This class is a general purpose TCP/IP Server.
 * It implements all of the functionality required to accepts connection 
 * requests for both secure and insecure channels and establishes a 
 * framework for managing sessions.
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
 *
 */
public abstract class AbstractCoreServer extends BaseThread  {

	
	public static final int DEFAULT_PORT = 9200;

	public static final String PROPERTY_PORT = "port";

	public static final String PROPERTY_ACCEPT_TIMEOUT = "acceptTimeout";

	public static final int DEFAULT_ACCEPT_TIMEOUT = 60000;

	public static final String PROPERTY_SOCKET_TIMEOUT = SocketOptions.PROPERTY_SOCKET_TIMEOUT;

	public static final int DEFAULT_SOCKET_TIMEOUT = SocketOptions.DEFAULT_SOCKET_TIMEOUT;
	public static final String PROPERTY_WRITE_TIMEOUT = SocketOptions.PROPERTY_WRITE_TIMEOUT;
	public static final int DEFAULT_WRITE_TIMEOUT = SocketOptions.DEFAULT_WRITE_TIMEOUT;

	/** Milliseconds before answering a failed login, which slows down password guessing */
	public static final String PROPERTY_LOGIN_FAILURE_DELAY = "loginFailureDelay";
	public static final int DEFAULT_LOGIN_FAILURE_DELAY = 1000;
	/** Failed logins before the connection is closed */
	public static final String PROPERTY_MAX_LOGIN_ATTEMPTS = "maxLoginAttempts";
	public static final int DEFAULT_MAX_LOGIN_ATTEMPTS = 3;
	/** Milliseconds a connection may take to log in before it is closed, 0 for no limit */
	public static final String PROPERTY_LOGIN_TIME_LIMIT = "loginTimeLimit";
	/**
	 * 2 minutes, the time OpenSSH gives a login. The read timeout restarts with every byte, so only this limit stops a client that
	 * sends a byte now and then from holding a connection without logging in. 0 turns it off.
	 */
	public static final int DEFAULT_LOGIN_TIME_LIMIT = 120000;

	public static final String PROPERTY_BACKLOG = "backlog";

	public static final int DEFAULT_BACKLOG = 0;

	public static final String PROPERTY_SO_LINGER = SocketOptions.PROPERTY_SO_LINGER;

	/**
	 * SO_LINGER is in SECONDS (see Socket.setSoLinger).
	 * This was 60000 (almost 17 hours) which could block Socket.close() for a very long time.
	 */
	public static final int DEFAULT_SO_LINGER = SocketOptions.DEFAULT_SO_LINGER;
	/** The most seconds a close may linger, see {@link SocketOptions#MAX_SO_LINGER}. */
	public static final int MAX_SO_LINGER = SocketOptions.MAX_SO_LINGER;

	public static final String PROPERTY_IS_SO_LINGER = SocketOptions.PROPERTY_IS_SO_LINGER;

	/** Property: the settings file to read, when the server is not given one (see {@link #getSettingsFileProperty()}) */
	public static final String PROPERTY_CONFIG_FILE = "configFile";
	public static final String PROPERTY_BIND_ADDRESS = "bindAddress";

	/** "true" turns on SO_KEEPALIVE for accepted sockets, so a peer that disappears is detected. Default false. */
	public static final String PROPERTY_KEEP_ALIVE = SocketOptions.PROPERTY_KEEP_ALIVE;

	/** "true" turns on TCP_NODELAY (no Nagle delay) for accepted sockets. Default false. */
	public static final String PROPERTY_TCP_NO_DELAY = SocketOptions.PROPERTY_TCP_NO_DELAY;

	/** The most connections {@link #tryAcquireConnection()} allows at once, see {@link #DEFAULT_MAX_CONNECTIONS}. */
	public static final String PROPERTY_MAX_CONNECTIONS = "maxConnections";

	/** 0: no limit. */
	public static final int DEFAULT_MAX_CONNECTIONS = 0;

	/**
	 * The most connections one client address may have open at once, so a single
	 * host can't take every place under {@link #PROPERTY_MAX_CONNECTIONS}.
	 * See {@link #DEFAULT_MAX_CONNECTIONS_PER_CLIENT}.
	 */
	public static final String PROPERTY_MAX_CONNECTIONS_PER_CLIENT = "maxConnectionsPerClient";

	/** 0: no limit per client. */
	public static final int DEFAULT_MAX_CONNECTIONS_PER_CLIENT = 0;

	/**
	 * The client addresses and networks allowed to connect, an {@link AddressMatcher}
	 * list such as {@code "127.0.0.1 10.0.0.0/8 ::1"}. Unset or empty: everyone.
	 * Connections from other addresses are closed as soon as they are accepted.
	 */
	public static final String PROPERTY_ALLOWED_CLIENTS = "allowedClients";

	private volatile ServerSocketFactory factory;
	
	
	//  Set with setPort: wins over the port setting. Otherwise the port is the <prefix>.port
	//  setting, or defaultPort (what a constructor was given) when it isn't set.
	private volatile int port=-1;
	private volatile int defaultPort=DEFAULT_PORT;

	//  Attributes may be accessed by many connection threads at the same time.
	private volatile Map<String, Object> attributes = new ConcurrentHashMap<String, Object>();

	private volatile boolean needClientAuth=false;

	private volatile int acceptTimeout=-1;



	private volatile int loginFailureDelay=-1;

	private volatile int maxLoginAttempts=-1;

	private volatile int loginTimeLimit=-1;

	private volatile int backlog = -1;

	private volatile InetAddress bindAddr;
	//  The bind address may legitimately be null so we need a separate flag to know if the property has been read.
	private volatile boolean bindAddrConfigured = false;

	//  null means the isSoLinger property has not been read yet

	//  null means the property has not been read yet

	private volatile int maxConnections = -1;
	private final AtomicInteger activeConnections = new AtomicInteger();

	private volatile int maxConnectionsPerClient = -1;
	//  Connections open per client address (entries removed when they reach 0)
	private final ConcurrentHashMap<InetAddress, AtomicInteger> perClient = new ConcurrentHashMap<InetAddress, AtomicInteger>();
	//  null: the allowedClients property has not been read yet
	private volatile AddressMatcher allowedClients;

	private volatile ServerSocket serverSocket;
	
	
	
	public AbstractCoreServer(boolean secure) {
		setSecure(secure);
	}

	public AbstractCoreServer(int port, boolean secure) {
		this(port);
		setSecure(secure);
	}

	/** @param port the port to listen on unless the server's {@code <prefix>.port} setting says another */
	public AbstractCoreServer(int port) {
		this();
		setDefaultPort(port);
	}

	public AbstractCoreServer() {
		super();
	}

	
	/**
	 * The socket is created the first time this is called and then reused. If it has been
	 * closed (by {@link #stop()}, {@link #closeServerSocket()} or the run method) a new
	 * one is created, so a server can be stopped and started again.
	 * <p>
	 * While the server thread is stopping (after {@link #stop()} and before the thread ends)
	 * a new socket is not created: this throws a SocketException instead. Before, a run method
	 * that asked for the socket just after stop() was called (a start() followed at once by
	 * stop(), say) opened a new socket that nothing closed, so the port stayed in use after the
	 * server had stopped.
	 *
	 * @return ServerSocket used by this Server
	 *
	 * @throws IOException
	 * @throws SocketException if the server is stopping and the socket has been closed
	 */
	public ServerSocket getServerSocket() throws IOException {
		ServerSocket ret = serverSocket;
		if( ret == null || ret.isClosed() ) {
			synchronized (this) {
				ret = serverSocket;
				if( ret == null || ret.isClosed() ) {
					//  stop() sets stopping before closeServerSocket() takes this lock, so either the socket
					//  created here is closed by stop() or stopping is seen here: never one left open.
					if( stopping && isAlive() ) {
						throw new SocketException("The server is stopping");
					}
					ret = createListeningSocket();
					try {
						ret.setSoTimeout(getAcceptTimeout());
						if( ret instanceof SSLServerSocket ) {
							((SSLServerSocket)ret).setNeedClientAuth(isNeedClientAuth());
						}
					} catch (IOException | RuntimeException e) {
						//  Don't leave the port bound
						try {
							ret.close();
						} catch (IOException e2) {
						}
						throw e;
					}
					serverSocket = ret;
				}
			}
		}

		return ret;
	}

	/**
	 * Create and bind a listening socket. SO_REUSEADDR is set before binding so a restart
	 * doesn't fail while the old port is in TIME_WAIT.
	 */
	private ServerSocket createListeningSocket() throws IOException {
		ServerSocketFactory sf = getServerSocketFactory();
		ServerSocket ret;
		try {
			ret = sf.createServerSocket();
		} catch (SocketException e) {
			//  This factory can't create unbound sockets
			return sf.createServerSocket(getPort(), getBacklog(), getBindAddr());
		}
		try {
			ret.setReuseAddress(isReuseAddress());
			ret.bind(new InetSocketAddress(getBindAddr(), getPort()), getBacklog());
		} catch (IOException | RuntimeException e) {
			try {
				ret.close();
			} catch (IOException e2) {
			}
			throw e;
		}
		return ret;
	}

	/** "true" sets SO_REUSEADDR on the listening socket before it is bound. Default true. */
	public static final String PROPERTY_REUSE_ADDRESS = "reuseAddress";

	private volatile Boolean reuseAddress;

	/**
	 * @return true to set SO_REUSEADDR on the listening socket: the value set, else the
	 * {@value #PROPERTY_REUSE_ADDRESS} property, else true
	 */
	public boolean isReuseAddress() {
		Boolean ret = reuseAddress;
		if( ret == null ) {
			ret = getBooleanProperty(propertyName(PROPERTY_REUSE_ADDRESS), true);
			reuseAddress = ret;
		}
		return ret;
	}

	/** Set SO_REUSEADDR on the listening socket (default true), in place of the property. */
	public void setReuseAddress(boolean reuseAddress) {
		this.reuseAddress = reuseAddress;
	}

	/**
	 * @return the port the server is listening on (useful when the port was 0), or -1 if there is
	 * no open listening socket. This does not create the socket.
	 */
	public int getLocalPort() {
		ServerSocket s = serverSocket;
		return s == null || s.isClosed() ? -1 : s.getLocalPort();
	}

	/**
	 * Close the listening socket, if it is open. A thread blocked in accept() gets a
	 * SocketException at once. Connections that were already accepted are not affected.
	 * The next call to {@link #getServerSocket()} creates a new socket.
	 */
	public void closeServerSocket() {
		ServerSocket s;
		synchronized (this) {
			s = serverSocket;
			serverSocket = null;
		}
		if( s != null ) {
			try {
				s.close();
			} catch (IOException e) {
				// already closed
			}
		}
	}

	/**
	 * However the server's thread ends (stop(), a return, or an Error out of the run method), the
	 * listening socket is closed. Left open, nothing would accept on it: clients would connect and then hang.
	 * It does nothing if the socket is already closed.
	 */
	@Override
	protected void afterRun() {
		closeServerSocket();
	}

	/**
	 * Stop the server. As well as setting {@link #stopping}, this closes the listening
	 * socket so a blocked accept() returns at once (with a SocketException) instead of
	 * waiting for the accept timeout. The run method should check {@link #stopping} when
	 * accept() throws and exit quietly.
	 */
	@Override
	public void stop() {
		super.stop();
		closeServerSocket();
	}

	
	/**
	 * @return the backlog used to create the ServerSocket.
	 * 
	 * @see java.net.ServerSocket   
	 */
	public int getBacklog() {
		if( backlog < 0 ) {
			synchronized(this) {
				if( backlog < 0 ) {
					backlog = getIntProperty(propertyName(PROPERTY_BACKLOG),DEFAULT_BACKLOG);
				}
			}
		}
		
		return backlog;
	}

	/**
	 * set the listen backlog for the server
	 *  
	 * @param backlog
	 * @see java.net.ServerSocket
	 */
	public void setBacklog(int backlog) {
		this.backlog = backlog;
	}

	
	/**
	 * @return the local InetAddress the server will bind to 
	 * @see java.net.ServerSocket 
	 */
	public InetAddress getBindAddr() {
		//  The bind address may be null (all local addresses) so we use a flag to know if the property has been read.
		if( !bindAddrConfigured ) {
			synchronized (this) {
				if( !bindAddrConfigured ) {
					String tmp = getProperty(propertyName(PROPERTY_BIND_ADDRESS));
					if( tmp != null ) {
						try {
							bindAddr = InetAddress.getByName(tmp.trim());
						} catch (UnknownHostException e) {
							logError("Cannot create bindAddress ("+tmp+").",e);
							throw new IllegalStateException(e);
						}
					}
					bindAddrConfigured = true;
				}
			}
		}
		return bindAddr;
	}

	/**
	 * set the local InetAddress the server will bind to
	 * 
	 * @param bindAddr
	 * @see java.net.ServerSocket
	 */
	public void setBindAddr(InetAddress bindAddr) {
		this.bindAddr = bindAddr;
		this.bindAddrConfigured = true;
	}

	/**
	 * 
	 * @param needClientAuth true is client authentication is required on a secure connection.
	 */
	public void setNeedClientAuth(boolean needClientAuth) {
		this.needClientAuth = needClientAuth;
	}

	/**
	 * @return true is client authentication is required on a secure connection.
	 */
	public boolean isNeedClientAuth() {		
		return needClientAuth;
	}


	/**
	 * 
	 * @return the attributes maintained by this server.
	 */
	public Map<String, Object> getAttributes() {
		return attributes;
	}

	/**
	 * @param attributes replace the server attributes.
	 */
	public void setAttributes(Map<String, Object> attributes) {
		this.attributes = attributes;
	}


	
	/**
	 * @return the ServerSocketFactory that this server should use to listen for connections.
	 * 
	 * @throws IOException
	 */
	public ServerSocketFactory getServerSocketFactory() throws IOException {
		ServerSocketFactory ret = factory;
		if( ret == null ) {
			synchronized(this) {
				ret = factory;
				if( ret == null ) {
					ret = isSecure() ? getSSLContext().getServerSocketFactory() : getServerSocketFactory(false);
					factory = ret;
				}
			}
		}
		
		//  Return the value read or built here, not the field: resetSecurityContext that
		//  ran after the lock was released could have set the field to null again.
		return ret;
	}

	/**
	 * @param factory to use when creating the ServerSocket 
	 */
	public synchronized void setServerSocketFactory(ServerSocketFactory factory) {
		this.factory = factory;
	}

	@Override
	protected synchronized void resetSecurityContext() {
		super.resetSecurityContext();
		//  The factory was created from the old SSLContext
		factory = null;
	}


	/**
	 * The Server maintains a set of arbitrary values called attributes.  
	 * Attributes are shared by every connection the server handles (the map is thread safe).
	 * 
	 * @param name
	 * @return the Object associated with the named attribute.
	 */
	public Object getAttribute(String name) {
		return name == null ? null : attributes.get(name);
	}

	/**
	 * The Server maintains a set of arbitrary values called attributes.  
	 * Attributes are shared by every connection the server handles (the map is thread safe).
	 *  
	 * @param name
	 * @param attribute
	 */
	public void setAttribute(String name, Object attribute) {
		if( attribute == null ) {
			//  ConcurrentHashMap does not allow null values, setting null is the same as removing it.
			removeAttribute(name);
		} else {
			attributes.put(name, attribute);
		}
	}

	/**
	 * The Server maintains a set of arbitrary values called attributes.  
	 * Attributes are shared by every connection the server handles (the map is thread safe).
	 * 
	 * @param name
	 * @return the values of the attribute that was removed or null in none existed.
	 */
	public Object removeAttribute(String name) {
		return name == null ? null : attributes.remove(name);
	}

	/**
	 * @return the port that the server should listen on for connection requests.
	 */
	public int getPort() {
		int ret = port;
		return ret >= 0 ? ret : getIntProperty(propertyName(PROPERTY_PORT),defaultPort);
	}

	/**
	 * The port to listen on when neither {@link #setPort(int)} nor the {@code <prefix>.port} setting
	 * says another. The settings are read when the server starts, so this is not looked at before.
	 */
	protected void setDefaultPort(int port) {
		this.defaultPort = port;
	}


	/**
	 * @param port that the server should listen on for connection requests.
	 */
	public void setPort(int port) {
		this.port = port;
	}



	// ------------------------------------------------------------------ settings at start

	/**
	 * The name of this server's settings file in Parley's settings folder (CONF), e.g.
	 * parley-smtp.properties; null (the default) for a server with no default file. The file is read
	 * when the server starts, if it is there. A server runs without one: its settings default in code.
	 */
	protected String getSettingsFileName() {
		return null;
	}

	/**
	 * The name of a settings file in the settings folder that servers of a kind share, e.g.
	 * parley-mail.properties; null (the default) for a server that has none. It is read, if it is there,
	 * before the server's own file, which wins over it.
	 */
	protected String getSharedSettingsFileName() {
		return null;
	}

	/** The folder of the default settings files (Parley's administrator folder: /etc/parley ...) */
	protected String getSettingsFolder() {
		return us.bringardner.parley.plugin.PluginFolders.confDir();
	}

	/**
	 * The setting that names a settings file, which has to be there when it is set. It is
	 * read before the file is, so it comes from the system properties or an earlier file.
	 */
	protected String getSettingsFileProperty() {
		return propertyName(PROPERTY_CONFIG_FILE);
	}

	/**
	 * Called with the settings of the file the server has just read, before they are used: a place to
	 * tell the administrator about a name nothing reads (a misspelling). The default does nothing.
	 *
	 * @param found the settings of the file and of the files it includes, and the file each is in
	 */
	protected void settingsFileRead(us.bringardner.parley.core.SettingsFile found) {
	}

	/**
	 * Called when the server starts, after its settings file was looked for and before the settings
	 * are checked. A server that took values from its settings when it was made takes them again when
	 * a file was read (and not otherwise: what was set in code since it was made stays).
	 *
	 * @param fromFile true if a settings file was read
	 * @throws IOException if a setting names something that can't be used
	 */
	protected void settingsRead(boolean fromFile) throws IOException {
	}

	/**
	 * Add what is wrong with the settings as the server has them (after its file is read) to
	 * problems, one message each, naming the setting. A server that has any problem doesn't start.
	 * The default checks the port, and the key store when TLS is set up: when the server is secure,
	 * {@code requireTls} is on, or a key store name or password is set, the key store has to be usable
	 * (see {@link #getTlsProblem()}). A server with none of those settings just doesn't offer TLS.
	 * A server that overrides this calls super first, so it keeps these checks.
	 */
	protected void checkSettings(java.util.List<String> problems) {
		int p = getPort();
		if( p < 0 || p > 65535 ) {
			problems.add(propertyName(PROPERTY_PORT)+" is "+p+": a port is 0 to 65535");
		}
		if( isSecure() || isRequireTls() || isKeyStoreConfigured() ) {
			String tls = getTlsProblem();
			if( tls != null ) {
				String why = isSecure() ? "the server is secure" : isRequireTls() ? propertyName(PROPERTY_REQUIRE_TLS)+" is on" : "TLS is set up";
				problems.add("TLS can't be used ("+why+"): "+tls);
			}
		}
	}

	// ------------------------------------------------------------------ describing the settings

	/**
	 * The settings of this server, each described in code: its name, what it is for, the kind of value,
	 * the default, and how to give this server a value and how to read the one it has.
	 * <p>
	 * Each class adds its own settings to the list its super class made, so a list is made by
	 * calling {@code super.getSettingDescriptors()} first:
	 * <pre>
	 * public List&lt;SettingDescriptor&gt; getSettingDescriptors() {
	 *     List&lt;SettingDescriptor&gt; ret = super.getSettingDescriptors();
	 *     ret.add(SettingDescriptor.builder("frameTimeout", SettingType.TIME_SPAN)...build());
	 *     return ret;
	 * }
	 * </pre>
	 * The list is made again on each call and holds descriptors that belong to this server, so it is
	 * cheap and a constructor does no work for it. This is only the settings of a server, not the
	 * ones its processors read.
	 *
	 * @return a new list, which the caller may add to
	 */
	public List<SettingDescriptor> getSettingDescriptors() {
		List<SettingDescriptor> ret = new ArrayList<>();
		ret.add(SettingDescriptor.builder(PROPERTY_PORT, SettingType.WHOLE_NUMBER)
				.section(SettingSections.PORTS)
				.label("Port")
				.description("The port the server listens on. 0 lets the system pick one.")
				.defaultValue(String.valueOf(defaultPort))
				.min(0).max(65535)
				.sharable(false)
				.setter(value -> setPort(Integer.parseInt(value)))
				.getter(() -> String.valueOf(getPort()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_BIND_ADDRESS, SettingType.TEXT)
				.section(SettingSections.PORTS)
				.label("Bind address")
				.description("The local address the server listens on, as a host name or IP address. Empty means all of the machine's addresses.")
				.setter(value -> setBindAddr(toAddress(value)))
				.getter(() -> getBindAddr() == null ? null : getBindAddr().getHostAddress())
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_REQUIRE_TLS, SettingType.TRUE_FALSE)
				.section(SettingSections.TLS)
				.label("Require TLS")
				.description("Refuse logins on a connection that is not using TLS, so a password is never sent in the clear. The server needs a key store for clients to be able to use TLS.")
				.defaultValue("false")
				.setter(value -> setRequireTls(Boolean.parseBoolean(value)))
				.getter(() -> String.valueOf(isRequireTls()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_ALLOWED_CLIENTS, SettingType.TEXT)
				.section(SettingSections.CONNECTIONS)
				.label("Allowed clients")
				.description("The client addresses and networks that may connect, separated by spaces, such as 127.0.0.1 10.0.0.0/8 ::1. Empty means everyone.")
				.setter(value -> setAllowedClients(value))
				.getter(() -> getAllowedClients().toString())
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_LOGIN_TIME_LIMIT, SettingType.TIME_SPAN)
				.section(SettingSections.LOGINS)
				.label("Login time limit")
				.description("The most time a connection may take to log in before it is closed. 0 means no limit.")
				.defaultValue(Durations.format(DEFAULT_LOGIN_TIME_LIMIT))
				.min(0)
				.setter(value -> setLoginTimeLimit(Durations.toIntMillis(Durations.parse(value))))
				.getter(() -> Durations.format(getLoginTimeLimit()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_SOCKET_TIMEOUT, SettingType.TIME_SPAN)
				.section(SettingSections.TIMEOUTS)
				.label("Read timeout")
				.description("The most time a read on a connection may wait for data before the connection is closed. 0 means no limit.")
				.defaultValue(Durations.format(DEFAULT_SOCKET_TIMEOUT))
				.min(0)
				.setter(value -> setSocketTimeout(Durations.toIntMillis(Durations.parse(value))))
				.getter(() -> Durations.format(getSocketTimeout()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_WRITE_TIMEOUT, SettingType.TIME_SPAN)
				.section(SettingSections.TIMEOUTS)
				.label("Write timeout")
				.description("The most time a write to a connection may make no progress (the client is not reading) before the connection is closed. 0 means no limit.")
				.defaultValue(Durations.format(DEFAULT_WRITE_TIMEOUT))
				.min(0)
				.setter(value -> setWriteTimeout(Durations.toIntMillis(Durations.parse(value))))
				.getter(() -> Durations.format(getWriteTimeout()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_LOGIN_FAILURE_DELAY, SettingType.TIME_SPAN)
				.section(SettingSections.LOGINS)
				.label("Login failure delay")
				.description("How long to wait before answering a failed login, which slows down password guessing.")
				.defaultValue(Durations.format(DEFAULT_LOGIN_FAILURE_DELAY))
				.min(0)
				.advanced(true)
				.setter(value -> setLoginFailureDelay(Durations.toIntMillis(Durations.parse(value))))
				.getter(() -> Durations.format(getLoginFailureDelay()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_ACCEPT_TIMEOUT, SettingType.TIME_SPAN)
				.section(SettingSections.PORTS)
				.label("Accept timeout")
				.description("How long the server waits for a new connection before it checks whether it should stop.")
				.defaultValue(Durations.format(DEFAULT_ACCEPT_TIMEOUT))
				.min(1)
				.advanced(true)
				.setter(value -> setAcceptTimeout(Durations.toIntMillis(Durations.parse(value))))
				.getter(() -> Durations.format(getAcceptTimeout()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_KEEP_ALIVE, SettingType.TRUE_FALSE)
				.section(SettingSections.SOCKETS)
				.label("Keep alive")
				.description("Have the system probe idle connections, so a client that has disappeared is noticed.")
				.defaultValue("false")
				.advanced(true)
				.setter(value -> setKeepAlive(Boolean.parseBoolean(value)))
				.getter(() -> String.valueOf(isKeepAlive()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_IS_SO_LINGER, SettingType.TRUE_FALSE)
				.section(SettingSections.SOCKETS)
				.label("Linger on close")
				.description("Make closing a connection wait, up to the linger time, for unsent data to be sent.")
				.defaultValue("false")
				.advanced(true)
				.setter(value -> setSoLinger(Boolean.parseBoolean(value)))
				.getter(() -> String.valueOf(isSoLinger()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_SO_LINGER, SettingType.TIME_SPAN)
				.section(SettingSections.SOCKETS)
				.label("Linger time")
				.description("How long closing a connection may wait for unsent data when linger on close is on. A number alone is seconds; 10s and 1m also work. Part of a second counts as a second.")
				.defaultValue(String.valueOf(DEFAULT_SO_LINGER))
				.unit(TimeUnit.SECONDS)
				.min(0)
				.max(MAX_SO_LINGER)
				.advanced(true)
				.setter(value -> setLingerTime(Durations.toInt(Durations.parse(value, TimeUnit.SECONDS))))
				.getter(() -> String.valueOf(getLingerTime()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_REUSE_ADDRESS, SettingType.TRUE_FALSE)
				.section(SettingSections.PORTS)
				.label("Reuse address")
				.description("Let the server bind its port again right after it stopped.")
				.defaultValue("true")
				.advanced(true)
				.setter(value -> setReuseAddress(Boolean.parseBoolean(value)))
				.getter(() -> String.valueOf(isReuseAddress()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_TCP_NO_DELAY, SettingType.TRUE_FALSE)
				.section(SettingSections.SOCKETS)
				.label("TCP no delay")
				.description("Send small packets at once instead of waiting to fill them.")
				.defaultValue("true")
				.advanced(true)
				.setter(value -> setTcpNoDelay(Boolean.parseBoolean(value)))
				.getter(() -> String.valueOf(isTcpNoDelay()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_BACKLOG, SettingType.WHOLE_NUMBER)
				.section(SettingSections.PORTS)
				.label("Listen backlog")
				.description("How many connections may wait to be accepted. 0 uses the system's default.")
				.defaultValue(String.valueOf(DEFAULT_BACKLOG))
				.min(0)
				.advanced(true)
				.setter(value -> setBacklog(Integer.parseInt(value)))
				.getter(() -> String.valueOf(getBacklog()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_MAX_CONNECTIONS, SettingType.WHOLE_NUMBER)
				.section(SettingSections.CONNECTIONS)
				.label("Most connections")
				.description("The most connections open at once on this server. A group of servers that shares the value gives each server that many, not that many between them. 0 means no limit.")
				.defaultValue(String.valueOf(getDefaultMaxConnections()))
				.min(0)
				.setter(value -> setMaxConnections(Integer.parseInt(value)))
				.getter(() -> String.valueOf(getMaxConnections()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_MAX_CONNECTIONS_PER_CLIENT, SettingType.WHOLE_NUMBER)
				.section(SettingSections.CONNECTIONS)
				.label("Most connections per client")
				.description("The most connections open at once from one client address. 0 means no limit.")
				.defaultValue(String.valueOf(DEFAULT_MAX_CONNECTIONS_PER_CLIENT))
				.min(0)
				.setter(value -> setMaxConnectionsPerClient(Integer.parseInt(value)))
				.getter(() -> String.valueOf(getMaxConnectionsPerClient()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_MAX_LOGIN_ATTEMPTS, SettingType.WHOLE_NUMBER)
				.section(SettingSections.LOGINS)
				.label("Most login attempts")
				.description("How many times a client may fail to log in before the connection is closed.")
				.defaultValue(String.valueOf(getDefaultMaxLoginAttempts()))
				.min(1)
				.setter(value -> setMaxLoginAttempts(Integer.parseInt(value)))
				.getter(() -> String.valueOf(getMaxLoginAttempts()))
				.build());
		return ret;
	}

	/** @throws IllegalArgumentException if the text is not a host name or address this machine can resolve */
	private static InetAddress toAddress(String text) {
		try {
			return InetAddress.getByName(text.trim());
		} catch (UnknownHostException e) {
			throw new IllegalArgumentException("not an address: " + text, e);
		}
	}

	/**
	 * Check values for this server's settings against their descriptions, without changing the server.
	 * Only what each description says is checked (its type, range and allowed words, and that a
	 * required setting has a value). A server with rules between settings overrides this, calls
	 * super first and adds its own problems.
	 *
	 * @param values the settings as they are in a properties file, by full name (the prefix and the
	 *               key, such as {@code parley.pop3.port})
	 * @return one problem for each value that can't be used, empty if all can
	 */
	public List<SettingProblem> validateSettings(Map<String, String> values) {
		List<SettingProblem> ret = new ArrayList<>();
		for(SettingDescriptor d : getSettingDescriptors()) {
			String name = propertyName(d.getKey());
			String problem = d.check(values.get(name));
			if( problem != null ) {
				ret.add(new SettingProblem(name, problem));
			}
		}
		// (what a setting's kind can't say: the text of these two has a form of its own)
		String clients = values.get(propertyName(PROPERTY_ALLOWED_CLIENTS));
		if( clients != null && !clients.trim().isEmpty() ) {
			try {
				AddressMatcher.parse(clients);
			} catch (IllegalArgumentException e) {
				ret.add(new SettingProblem(propertyName(PROPERTY_ALLOWED_CLIENTS), e.getMessage()));
			}
		}
		String bind = values.get(propertyName(PROPERTY_BIND_ADDRESS));
		if( bind != null && !bind.trim().isEmpty() ) {
			try {
				toAddress(bind);
			} catch (IllegalArgumentException e) {
				ret.add(new SettingProblem(propertyName(PROPERTY_BIND_ADDRESS), e.getMessage()));
			}
		}
		return ret;
	}

	/**
	 * Configure this server from values: each setting that has one is checked and given to the server
	 * through its description's setter. A setting with no value is left as it is. Nothing is changed
	 * unless every value can be used.
	 *
	 * @param values the settings as they are in a properties file, by full name
	 * @throws IllegalArgumentException with every problem in the message, if a value can't be used
	 */
	public void applySettings(Map<String, String> values) {
		List<SettingProblem> problems = validateSettings(values);
		if( !problems.isEmpty() ) {
			StringBuilder buf = new StringBuilder("The settings can't be used:");
			for(SettingProblem p : problems) {
				buf.append("\n  ").append(p);
			}
			throw new IllegalArgumentException(buf.toString());
		}
		for(SettingDescriptor d : getSettingDescriptors()) {
			String value = values.get(propertyName(d.getKey()));
			if( value != null && !value.trim().isEmpty() ) {
				d.apply(value);
			}
		}
	}

	/**
	 * The text of a properties file with every setting at its default, each with its label and
	 * description in comments, as something to start from. A setting with no default is a commented
	 * line with no value.
	 *
	 * @return the file's text
	 */
	public String defaultSettingsText() {
		StringBuilder buf = new StringBuilder();
		for(SettingDescriptor d : getSettingDescriptors()) {
			String name = propertyName(d.getKey());
			buf.append("# ").append(d.getLabel());
			if( !d.getDescription().isEmpty() ) {
				buf.append(": ").append(d.getDescription());
			}
			buf.append('\n');
			buf.append("# type: ").append(d.getType().name().toLowerCase().replace('_', ' '));
			if( d.isRequired() ) {
				buf.append(", required");
			}
			if( d.isAdvanced() ) {
				buf.append(", advanced");
			}
			buf.append('\n');
			if( d.getDefaultValue() == null ) {
				buf.append('#').append(name).append("=\n");
			} else {
				buf.append(name).append('=').append(d.getDefaultValue()).append('\n');
			}
			buf.append('\n');
		}
		return buf.toString();
	}

	/**
	 * What start does first: read the server's settings file (see {@link #getSettingsFileProperty()}
	 * and {@link #getSettingsFileName()}; settings are added with {@link #addSettings}) and check the settings
	 * ({@link #checkSettings}). Every problem is reported, in the log and on System.err.
	 *
	 * A server that has more to prepare overrides this, calls {@code super.prepareToStart()} first and
	 * returns its problem, if there is one, without going on.
	 *
	 * @return null if the server can start, else why it won't
	 */
	protected Throwable prepareToStart() {
		java.util.List<String> problems = new java.util.ArrayList<>();
		String where = null;
		boolean shared = false;
		try {
			if( getSharedSettingsFileName() != null ) {
				String sharedName = getSettingsFolder()+"/"+getSharedSettingsFileName();
				us.bringardner.parley.core.SettingsFile s = findSettingsFile(sharedName);
				if( s != null ) {
					shared = true;
					settingsFileRead(s);
					addSettings(s.getProperties());
					logInfo("Server "+getName()+" read the shared settings from "+sharedName);
				}
			}
		} catch(IOException | RuntimeException e) {
			problems.add("the shared settings file can't be used: "+e.getMessage());
		}
		try {
			String named = getProperty(getSettingsFileProperty());
			us.bringardner.parley.core.SettingsFile found;
			if( named != null && !named.trim().isEmpty() ) {
				where = named.trim();
				found = readSettingsFile(where);
			} else if( getSettingsFileName() != null ) {
				where = getSettingsFolder()+"/"+getSettingsFileName();
				found = findSettingsFile(where);	// (not there is fine)
			} else {
				found = null;
			}
			if( found != null ) {
				settingsFileRead(found);
				addSettings(found.getProperties());
				logInfo("Server "+getName()+" read its settings from "+where);
			}
			settingsRead(found != null || shared);
		} catch(IOException | RuntimeException e) {
			problems.add("the settings file "+where+" can't be used: "+e.getMessage());
		}
		try {
			checkSettings(problems);
		} catch(RuntimeException e) {
			problems.add("the settings can't be checked: "+e);
		}
		if( problems.isEmpty() ) {
			return null;
		}
		StringBuilder buf = new StringBuilder("Server "+getName()+" will not start, "+problems.size()+(problems.size() == 1 ? " problem:" : " problems:"));
		int n = 0;
		for(String s : problems) {
			buf.append("\n  ").append(++n).append(") ").append(s);
		}
		String msg = buf.toString();
		logError(msg);
		System.err.println(msg);
		return new IllegalStateException(msg);
	}

	/**
	 * Called by processors and/or connections to notify the server that a connection was closed
	 * 
	 * @param connectionObject
	 */
	public void connectionClosed(Object connectionObject) {
		//  Nothing to do is core server
	}

	/**
	 * @return the most connections {@link #tryAcquireConnection()} allows at once, 0 (or less) for no limit,
	 * from the {@value #PROPERTY_MAX_CONNECTIONS} property, else {@link #getDefaultMaxConnections()}
	 */
	public int getMaxConnections() {
		if( maxConnections < 0 ) {
			synchronized(this) {
				if( maxConnections < 0 ) {
					maxConnections = Math.max(0, getIntProperty(propertyName(PROPERTY_MAX_CONNECTIONS), getDefaultMaxConnections()));
				}
			}
		}
		return maxConnections;
	}

	/**
	 * The limit a server has when nothing sets one. A server that costs a thread (or more) for each
	 * connection overrides it with a number above 0, so a flood of connections can't use up the machine
	 * unless the deployer allows it.
	 *
	 * @return {@value #DEFAULT_MAX_CONNECTIONS} (no limit), the default of this class
	 */
	protected int getDefaultMaxConnections() {
		return DEFAULT_MAX_CONNECTIONS;
	}

	/**
	 * @param value the most connections {@link #tryAcquireConnection()} allows at once, 0 for no limit.
	 * Lowering it doesn't close connections already open; new ones are refused until enough have closed.
	 */
	public void setMaxConnections(int value) {
		//  -1 means "read the property", so any negative value is stored as 0 (no limit)
		maxConnections = Math.max(value, 0);
	}

	/**
	 * Reserve a place for a new connection. The server doesn't call this itself; an accept loop that
	 * wants to limit how many connections (and handler threads) it has at once uses it like this:
	 * <pre>
	 *  Socket socket = getServerSocket().accept();
	 *  if( !tryAcquireConnection() ) {
	 *      socket.close();   // too many connections
	 *      continue;
	 *  }
	 *  // start the handler, which calls releaseConnection() in a finally block when it is done
	 * </pre>
	 *
	 * @return true if the connection may go ahead (it must then be released with
	 *  {@link #releaseConnection()}), false if {@link #getMaxConnections()} are already open.
	 */
	public boolean tryAcquireConnection() {
		int max = getMaxConnections();
		while( true ) {
			int current = activeConnections.get();
			if( max > 0 && current >= max ) {
				return false;
			}
			if( activeConnections.compareAndSet(current, current+1) ) {
				return true;
			}
		}
	}

	/**
	 * Give back a place reserved by {@link #tryAcquireConnection()}. Call it exactly once per
	 * successful tryAcquireConnection(); extra calls are ignored (the count never goes below 0).
	 */
	public void releaseConnection() {
		activeConnections.updateAndGet(n -> n > 0 ? n-1 : 0);
	}

	/**
	 * @return how many connections are reserved by {@link #tryAcquireConnection()} and not yet released.
	 */
	public int getActiveConnections() {
		return activeConnections.get();
	}

	// ------------------------------------------------------------------ per client

	/**
	 * @return the most connections one client address may have at once, 0 for no limit
	 * (the {@value #PROPERTY_MAX_CONNECTIONS_PER_CLIENT} property)
	 */
	public int getMaxConnectionsPerClient() {
		if( maxConnectionsPerClient < 0 ) {
			synchronized(this) {
				if( maxConnectionsPerClient < 0 ) {
					maxConnectionsPerClient = Math.max(0, getIntProperty(propertyName(PROPERTY_MAX_CONNECTIONS_PER_CLIENT), DEFAULT_MAX_CONNECTIONS_PER_CLIENT));
				}
			}
		}
		return maxConnectionsPerClient;
	}

	/**
	 * @param value the most connections one client address may have at once, 0 for no limit.
	 * Connections already open are not closed.
	 */
	public void setMaxConnectionsPerClient(int value) {
		maxConnectionsPerClient = Math.max(value, 0);
	}

	/**
	 * @return the client addresses allowed to connect ({@value #PROPERTY_ALLOWED_CLIENTS});
	 *  an empty matcher means everyone
	 */
	public AddressMatcher getAllowedClients() {
		AddressMatcher ret = allowedClients;
		if( ret == null ) {
			synchronized(this) {
				if( allowedClients == null ) {
					String tmp = getProperty(propertyName(PROPERTY_ALLOWED_CLIENTS));
					allowedClients = tmp == null || tmp.trim().isEmpty() ? AddressMatcher.NONE : AddressMatcher.parse(tmp);
				}
				ret = allowedClients;
			}
		}
		return ret;
	}

	/**
	 * @param list addresses and networks allowed to connect, e.g. "127.0.0.1 10.0.0.0/8";
	 *  null or empty for everyone
	 * @throws IllegalArgumentException if the list can't be parsed
	 */
	public void setAllowedClients(String list) {
		allowedClients = list == null || list.trim().isEmpty() ? AddressMatcher.NONE : AddressMatcher.parse(list);
	}

	/**
	 * @return true if a client at this address may connect: {@link #getAllowedClients()} is
	 *  empty or matches it. A null address (not known) is allowed only when the list is empty.
	 */
	public boolean isClientAllowed(InetAddress client) {
		AddressMatcher m = getAllowedClients();
		if( m.isEmpty() ) {
			return true;
		}
		return client != null && m.matches(client);
	}

	/**
	 * Reserve a place for one more connection from this client address, under
	 * {@link #getMaxConnectionsPerClient()}. Release it with {@link #releaseClient(InetAddress)}.
	 * Servers that count all their connections themselves use this with their own limit;
	 * {@link #tryAcquireConnection(InetAddress)} does both.
	 *
	 * @param client the client's address; null is not counted (always allowed)
	 * @return false if this address already has the most connections it may have
	 */
	public boolean tryAcquireClient(InetAddress client) {
		if( client == null ) {
			return true;
		}
		int max = getMaxConnectionsPerClient();
		boolean [] ok = {false};
		perClient.compute(client, (k, n) -> {
			if( n == null ) {
				n = new AtomicInteger();
			}
			if( max <= 0 || n.get() < max ) {
				n.incrementAndGet();
				ok[0] = true;
			}
			return n.get() == 0 ? null : n;
		});
		return ok[0];
	}

	/** Give back a place reserved by {@link #tryAcquireClient(InetAddress)}. */
	public void releaseClient(InetAddress client) {
		if( client == null ) {
			return;
		}
		perClient.computeIfPresent(client, (k, n) -> n.decrementAndGet() <= 0 ? null : n);
	}

	/** @return how many connections this client address has (as reserved by {@link #tryAcquireClient}) */
	public int getClientConnections(InetAddress client) {
		AtomicInteger n = client == null ? null : perClient.get(client);
		return n == null ? 0 : n.get();
	}

	/**
	 * {@link #tryAcquireConnection()} and {@link #tryAcquireClient(InetAddress)} together:
	 * a place under both limits, or neither. Release it with {@link #releaseConnection(InetAddress)}.
	 */
	public boolean tryAcquireConnection(InetAddress client) {
		if( !tryAcquireClient(client) ) {
			return false;
		}
		if( !tryAcquireConnection() ) {
			releaseClient(client);
			return false;
		}
		return true;
	}

	/** Give back a place reserved by {@link #tryAcquireConnection(InetAddress)}. */
	public void releaseConnection(InetAddress client) {
		releaseConnection();
		releaseClient(client);
	}

	
	
	// ------------------------------------------------------------------ login limits
	// The same for every protocol; each server applies them to its own login commands.

	/**
	 * @return milliseconds to wait before answering a failed login (0 = none), from the
	 * {@value #PROPERTY_LOGIN_FAILURE_DELAY} property, else {@link #getDefaultLoginFailureDelay()}
	 */
	public int getLoginFailureDelay() {
		if( loginFailureDelay < 0 ) {
			synchronized(this) {
				if( loginFailureDelay < 0 ) {
					loginFailureDelay = Durations.toIntMillis(getDuration(propertyName(PROPERTY_LOGIN_FAILURE_DELAY), getDefaultLoginFailureDelay()));
				}
			}
		}
		return loginFailureDelay;
	}

	/**
	 * @param milliSeconds delay before answering a failed login (0 = none)
	 * @throws IllegalArgumentException if negative
	 */
	public void setLoginFailureDelay(int milliSeconds) {
		if( milliSeconds < 0 ) {
			throw new IllegalArgumentException("loginFailureDelay must be >= 0");
		}
		loginFailureDelay = milliSeconds;
	}

	/**
	 * @return {@value #DEFAULT_LOGIN_FAILURE_DELAY}; a server whose clients fail logins as part
	 * of normal use (SSH clients trying each of their keys) uses less
	 */
	protected int getDefaultLoginFailureDelay() {
		return DEFAULT_LOGIN_FAILURE_DELAY;
	}

	/**
	 * @return failed logins before the connection is closed, from the
	 * {@value #PROPERTY_MAX_LOGIN_ATTEMPTS} property, else {@link #getDefaultMaxLoginAttempts()}
	 */
	public int getMaxLoginAttempts() {
		if( maxLoginAttempts < 0 ) {
			synchronized(this) {
				if( maxLoginAttempts < 0 ) {
					maxLoginAttempts = Math.max(1, getIntProperty(propertyName(PROPERTY_MAX_LOGIN_ATTEMPTS), getDefaultMaxLoginAttempts()));
				}
			}
		}
		return maxLoginAttempts;
	}

	/**
	 * @param attempts failed logins before the connection is closed
	 * @throws IllegalArgumentException if less than 1
	 */
	public void setMaxLoginAttempts(int attempts) {
		if( attempts < 1 ) {
			throw new IllegalArgumentException("maxLoginAttempts must be >= 1");
		}
		maxLoginAttempts = attempts;
	}

	/**
	 * @return {@value #DEFAULT_MAX_LOGIN_ATTEMPTS}
	 */
	protected int getDefaultMaxLoginAttempts() {
		return DEFAULT_MAX_LOGIN_ATTEMPTS;
	}

	/**
	 * @param failures failed logins on a connection so far
	 * @return true if the connection should be closed
	 */
	public boolean isTooManyLoginFailures(int failures) {
		return failures >= getMaxLoginAttempts();
	}

	/**
	 * @return milliseconds a connection may take to log in (0 = no limit), from the
	 * {@value #PROPERTY_LOGIN_TIME_LIMIT} property, else {@link #getDefaultLoginTimeLimit()}
	 */
	public int getLoginTimeLimit() {
		if( loginTimeLimit < 0 ) {
			synchronized(this) {
				if( loginTimeLimit < 0 ) {
					loginTimeLimit = Durations.toIntMillis(getDuration(propertyName(PROPERTY_LOGIN_TIME_LIMIT), getDefaultLoginTimeLimit()));
				}
			}
		}
		return loginTimeLimit;
	}

	/**
	 * @param milliSeconds time a connection may take to log in (0 = no limit)
	 * @throws IllegalArgumentException if negative
	 */
	public void setLoginTimeLimit(int milliSeconds) {
		if( milliSeconds < 0 ) {
			throw new IllegalArgumentException("loginTimeLimit must be >= 0");
		}
		loginTimeLimit = milliSeconds;
	}

	/**
	 * @return {@value #DEFAULT_LOGIN_TIME_LIMIT} ms (0 would be no limit)
	 */
	protected int getDefaultLoginTimeLimit() {
		return DEFAULT_LOGIN_TIME_LIMIT;
	}

	/**
	 * Set the timeout value used for the accept call
	 * @param value
	 */
	public void setAcceptTimeout(int value) {
		acceptTimeout = value;
	}
	
	/**
	 * @return the timeout value for ServerSocket.accept
	 * @see ServerSocket#accept()
	 */
	public int getAcceptTimeout() {
		if( acceptTimeout < 0 ) {
			synchronized(this) {
				if(acceptTimeout < 0 ) {
					acceptTimeout = Durations.toIntMillis(getDuration(propertyName(PROPERTY_ACCEPT_TIMEOUT), DEFAULT_ACCEPT_TIMEOUT));
				}
			}
		}
		
		return acceptTimeout;
	}

	
	

	//  A server turns TCP_NODELAY on unless told otherwise; a client does not.
	private final SocketOptions options = new SocketOptions(this, true);

	// ------------------------------------------------------------------ socket options (see SocketOptions)

	public int getLingerTime() {
		return options.getLingerTime();
	}

	public void setLingerTime(int lingerTime) {
		options.setLingerTime(lingerTime);
	}

	public boolean isSoLinger() {
		return options.isSoLinger();
	}

	public void setSoLinger(boolean isLinger) {
		options.setSoLinger(isLinger);
	}

	public boolean isKeepAlive() {
		return options.isKeepAlive();
	}

	public void setKeepAlive(boolean keepAlive) {
		options.setKeepAlive(keepAlive);
	}

	public boolean isTcpNoDelay() {
		return options.isTcpNoDelay();
	}

	public void setTcpNoDelay(boolean tcpNoDelay) {
		options.setTcpNoDelay(tcpNoDelay);
	}

	public int getSocketTimeout() {
		return options.getSocketTimeout();
	}

	public void setSocketTimeout(int value) {
		options.setSocketTimeout(value);
	}

	/** @return the write timeout (ms), 0 for none, see {@link SocketOptions#getWriteTimeout()} */
	public int getWriteTimeout() {
		return options.getWriteTimeout();
	}

	public void setWriteTimeout(int value) {
		options.setWriteTimeout(value);
	}

	/**
	 * @return out wrapped to close the connection when a write makes no progress for {@link #getWriteTimeout()}, 
	 * or out itself when the write timeout is 0, see {@link SocketOptions#guard(Socket, OutputStream)}
	 */
	public OutputStream guardWrites(Socket socket, OutputStream out) {
		return options.guard(socket, out);
	}

	/**
	 * Configure a socket: SoTimeout, SoLinger, KeepAlive and TcpNoDelay are set based on the current settings.
	 */
	public void configure(java.net.Socket socket) throws java.net.SocketException {
		options.configure(socket);
	}
}
