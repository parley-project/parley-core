/**
 * <PRE>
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
 *   
 *	@author Tony Bringardner   
 *
 *
 * ~version~V000.01.02-V000.00.01-V000.00.00-
 */
package us.bringardner.parley.core.util;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.security.KeyManagementException;
import java.security.KeyStoreException;
import java.security.NoSuchAlgorithmException;
import java.security.UnrecoverableKeyException;
import java.security.cert.CertificateException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

import javax.net.SocketFactory;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

import us.bringardner.parley.core.NamedExecutors;
import us.bringardner.parley.core.SecureBaseObject;


public class SocketClient extends SecureBaseObject {


	public static final String PROPERTY_SOCKET_TIMEOUT = SocketOptions.PROPERTY_SOCKET_TIMEOUT;

	public static final int DEFAULT_SOCKET_TIMEOUT = SocketOptions.DEFAULT_SOCKET_TIMEOUT;
	public static final String PROPERTY_WRITE_TIMEOUT = SocketOptions.PROPERTY_WRITE_TIMEOUT;
	public static final int DEFAULT_WRITE_TIMEOUT = SocketOptions.DEFAULT_WRITE_TIMEOUT;

	public static final String PROPERTY_SO_LINGER = SocketOptions.PROPERTY_SO_LINGER;

	/**
	 * SO_LINGER is in SECONDS (see Socket.setSoLinger).
	 * This was 60000 (almost 17 hours) which could block Socket.close() for a very long time.
	 */
	public static final int DEFAULT_SO_LINGER = SocketOptions.DEFAULT_SO_LINGER;

	public static final String PROPERTY_IS_SO_LINGER = SocketOptions.PROPERTY_IS_SO_LINGER;

	/**
	 * How long (in milliseconds) {@link #getSocket(String, int)} waits for the connection to be made. The time covers the look up
	 * of the host name and every connection attempt together, see {@link #getSocket(String, int)}.
	 */
	public static final String PROPERTY_CONNECT_TIMEOUT = "connectTimeout";

	/**
	 * 60 seconds. Before this setting existed there was no limit, so an unreachable host
	 * blocked for as long as the operating system kept trying (about 75 seconds on macOS,
	 * several minutes on Linux). 0 means no limit.
	 */
	public static final int DEFAULT_CONNECT_TIMEOUT = 60000;

	/** "true" turns on SO_KEEPALIVE, so a server that disappears is detected. Default false. */
	public static final String PROPERTY_KEEP_ALIVE = SocketOptions.PROPERTY_KEEP_ALIVE;

	/** "true" turns on TCP_NODELAY (no Nagle delay). Default false. */
	public static final String PROPERTY_TCP_NO_DELAY = SocketOptions.PROPERTY_TCP_NO_DELAY;

	/** "false" turns off the host name check for secure connections, see {@link #isVerifyHostname()}. */
	public static final String PROPERTY_VERIFY_HOSTNAME = "verifyHostname";



	//  null means the verifyHostname property has not been read yet
	private volatile Boolean verifyHostname;


	private volatile int connectTimeout=-1;

	//  null means the isSoLinger property has not been read yet

	//  null means the property has not been read yet


	private volatile SocketFactory factory;
	
	public SocketClient() {
		this(false);
	}
	
	public SocketClient(boolean useSSL) {
		setSecure(useSSL);
	}


	/**
	 * When secure, the SSL sockets this factory makes check that the server's certificate
	 * was issued for the host being connected to, unless {@link #isVerifyHostname()} is false.
	 *
	 * @return the SocketFactory that a client should use to connect to a server
	 *
	 * @throws KeyManagementException
	 * @throws CertificateException
	 * @throws FileNotFoundException
	 * @throws KeyStoreException
	 * @throws NoSuchAlgorithmException
	 * @throws UnrecoverableKeyException
	 * @throws IOException
	 */
	public SocketFactory getSocketFactory() throws KeyManagementException, CertificateException, FileNotFoundException, KeyStoreException, NoSuchAlgorithmException, UnrecoverableKeyException, IOException {
		SocketFactory ret = factory;
		if( ret == null ) {
			synchronized(this) {
				ret = factory;
				if( ret == null ) {
					if( isSecure() ) {
						SSLSocketFactory sf = getSSLContext().getSocketFactory();
						ret = isVerifyHostname() ? TlsSockets.hostnameVerifying(sf) : sf;
					} else {
						ret = SocketFactory.getDefault();
					}
					factory = ret;
				}
			}
		}

		//  Return the value read or built here, not the field: setVerifyHostname or resetSecurityContext that
		//  ran after the lock was released could have set the field to null again.
		return ret;
	}

	/**
	 * @return true (the default) if secure connections check that the server's certificate was
	 *  issued for the host name (or address) being connected to. Without this check any certificate
	 *  the trust managers accept is accepted for every host, so a server with any trusted
	 *  certificate could pretend to be another.
	 */
	public boolean isVerifyHostname() {
		Boolean ret = verifyHostname;
		if( ret == null ) {
			ret = getBooleanProperty(propertyName(PROPERTY_VERIFY_HOSTNAME), true);
			verifyHostname = ret;
		}
		return ret;
	}

	/**
	 * Turn the host name check for secure connections on or off. Turn it off only for servers
	 * whose certificate is known not to match the name used to reach them (a test certificate, say).
	 *
	 * @param verifyHostname
	 */
	public synchronized void setVerifyHostname(boolean verifyHostname) {
		this.verifyHostname = verifyHostname;
		//  The factory depends on it
		factory = null;
	}

	/**
	 * Put TLS on a connected socket, as the client (STARTTLS and the like), using this object's
	 * SSLContext and host name check ({@link #isVerifyHostname()}), and do the handshake. Settings
	 * that must be made before the handshake go in an override of {@link #configure(Socket)}, which
	 * is called with the TLS socket first.
	 *
	 * @param plain a connected socket; closing the returned socket closes it too
	 * @param host the host name the connection was made to (for SNI and the host name check)
	 * @return the TLS socket, after the handshake
	 * @throws IOException if the handshake fails (plain is closed) or the SSLContext can't be made
	 */
	public SSLSocket startTls(Socket plain, String host) throws IOException {
		SSLSocket ret = TlsSockets.layer(getSSLContext(), plain, host, true, isVerifyHostname(), true);
		try {
			configure(ret);
			ret.startHandshake();
			return ret;
		} catch (IOException | RuntimeException e) {
			try {
				ret.close();
			} catch (IOException e2) {
			}
			throw e;
		}
	}

	/** The most host name look ups that can wait for the name servers at once, in all the clients of this JVM */
	static final int MAX_LOOKUP_THREADS = 32;

	/** The threads that look up host names for a client that is not given its own (see {@link #setLookupPool}) */
	private static final class Lookups {
		static final ThreadPoolExecutor SHARED = NamedExecutors.cached("ParleyDnsLookup", MAX_LOOKUP_THREADS);
	}

	private static final Pattern IPV4_LITERAL = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");

	private volatile ThreadPoolExecutor lookupPool;

	/** For tests: the threads this client looks up host names on, null for the shared ones */
	void setLookupPool(ThreadPoolExecutor pool) {
		lookupPool = pool;
	}

	/** What makes a socket that is not connected yet */
	private interface SocketSource {
		Socket create() throws IOException;
	}

	/**
	 * Create a socket connected to the host:port and configured with the appropriate timeout values.
	 * <p>
	 * <b>The time.</b> {@link #getConnectTimeout()} limits the whole of connecting: looking up the host name and every connection
	 * attempt together, not each one. When it runs out the call fails with a SocketTimeoutException. A host that is given as an IP
	 * address needs no look up. A name that has several addresses is tried address by address, in the order the look up gives them,
	 * and each attempt gets an equal share of the time that is left, so an address that never answers cannot use all of it. When
	 * every address fails, the first failure (the preferred address's) is thrown with the later ones attached as suppressed exceptions. The look up cannot be
	 * cancelled, so when it times out it carries on in the background until the name servers answer or give up; at most
	 * {@value #MAX_LOOKUP_THREADS} can do that at once, and past that a call fails at once. A connect timeout of 0 means no limit:
	 * the look up runs on the calling thread and each address is tried with no time limit.
	 * <p>
	 * A secure socket has finished its TLS handshake when it is returned, so set TLS options (enabled protocols, say) in
	 * {@link #configure(Socket)}. If anything fails the socket is closed before the exception is thrown.
	 * <p>
	 * A custom {@link #getSocketFactory()} that can't create unconnected sockets is handled too:
	 * when it is an SSLSocketFactory and a connect timeout is set, a plain socket is connected as above
	 * and the factory puts TLS on it. Any other such factory connects with
	 * {@code createSocket(host, port)}, which has no time limit and tries one address (the look up and the connect can take as long as
	 * the operating system allows).
	 *
	 * @param host
	 * @param port
	 * @return a connected socket
	 * @throws KeyManagementException
	 * @throws UnrecoverableKeyException
	 * @throws UnknownHostException
	 * @throws CertificateException
	 * @throws FileNotFoundException
	 * @throws KeyStoreException
	 * @throws NoSuchAlgorithmException
	 * @throws IOException
	 */
	public Socket getSocket(String host,int port) throws KeyManagementException, UnrecoverableKeyException, UnknownHostException, CertificateException, FileNotFoundException, KeyStoreException, NoSuchAlgorithmException, IOException {
		SocketFactory sf = getSocketFactory();
		Socket ret = null;
		try {
			try {
				ret = sf.createSocket();
			} catch (SocketException | UnsupportedOperationException e) {
				//  Some custom factories can't create unconnected sockets
				ret = null;
			}
			int connectTimeout = getConnectTimeout();
			long deadline = connectTimeout > 0 ? System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(connectTimeout) : 0;
			if( ret != null ) {
				InetAddress[] addresses = addressesOf(host, connectTimeout, deadline);
				ret = connectToAny(host, port, addresses, connectTimeout, deadline, ret, sf::createSocket);
			} else if( connectTimeout > 0 && sf instanceof SSLSocketFactory ) {
				//  createSocket(host, port) would connect with no timeout. Connect a plain socket as above
				//  and let the factory put TLS on it (host name check and SNI included,
				//  as the factory does them). Until that works ret is the plain socket, so it is closed
				//  below if anything fails.
				InetAddress[] addresses = addressesOf(host, connectTimeout, deadline);
				ret = connectToAny(host, port, addresses, connectTimeout, deadline, null, Socket::new);
				ret = ((SSLSocketFactory) sf).createSocket(ret, host, port, true);
			} else {
				//  Not a TLS factory (it may route the connection its own way), or no timeout wanted:
				//  only the factory can connect, with no timeout.
				ret = sf.createSocket(host, port);
			}
			configure(ret);
			if( ret instanceof SSLSocket ) {
				//  Do the TLS handshake now (with the socket timeout set by configure) so a bad certificate,
				//  a host name that doesn't match it or a server that doesn't answer fails here, and the
				//  socket is closed below. Before, the handshake waited for the first read or write, so these
				//  failures turned up in the caller's code and the socket was left for the caller to close.
				//  TLS settings (enabled protocols, say) must be made in configure(), before this.
				((SSLSocket) ret).startHandshake();
			}
			return ret;
		} catch (IOException | RuntimeException e) {
			if( ret != null ) {
				try {
					ret.close();
				} catch (IOException e2) {
				}
			}
			throw e;
		}
	}

	/**
	 * Find the addresses of a host name. {@link #getSocket(String, int)} calls this, with the time that is left, unless the host is
	 * an IP address. A subclass can override it to look names up another way. It is called on a helper thread when a connect timeout
	 * is set.
	 *
	 * @param host a host name
	 * @return the addresses of the host, at least one
	 * @throws UnknownHostException if the name cannot be looked up
	 */
	protected InetAddress[] resolve(String host) throws UnknownHostException {
		return InetAddress.getAllByName(host);
	}

	/** @return true if the host is an IP address, which needs no look up */
	private static boolean isLiteral(String host) {
		return host.indexOf(':') >= 0 || IPV4_LITERAL.matcher(host).matches();
	}

	/** The addresses to try, each carrying the host name it was asked for (the TLS host name check and SNI use it) */
	private InetAddress[] addressesOf(String host, int connectTimeout, long deadline) throws IOException {
		InetAddress[] found;
		if( isLiteral(host) ) {
			found = new InetAddress[] { InetAddress.getByName(host) };
		} else if( connectTimeout <= 0 ) {
			found = resolve(host);
		} else {
			found = lookUp(host, connectTimeout, deadline);
		}
		if( found == null || found.length == 0 ) {
			throw new UnknownHostException("No address was found for " + host);
		}
		InetAddress[] ret = new InetAddress[found.length];
		for(int i = 0; i < found.length; i++) {
			InetAddress a = found[i];
			if( a instanceof Inet6Address && ((Inet6Address) a).getScopeId() != 0 ) {
				ret[i] = Inet6Address.getByAddress(host, a.getAddress(), ((Inet6Address) a).getScopeId());
			} else {
				ret[i] = InetAddress.getByAddress(host, a.getAddress());
			}
		}
		return ret;
	}

	/** Look a name up on a helper thread, giving up when the time that is left runs out */
	private InetAddress[] lookUp(String host, int connectTimeout, long deadline) throws IOException {
		long left = deadline - System.nanoTime();
		if( left <= 0 ) {
			throw new SocketTimeoutException("Looking up the host name " + host + " took longer than the connect timeout of " + connectTimeout + " ms");
		}
		ThreadPoolExecutor pool = lookupPool;
		if( pool == null ) {
			pool = Lookups.SHARED;
		}
		Future<InetAddress[]> job;
		try {
			job = pool.submit(() -> resolve(host));
		} catch (RejectedExecutionException e) {
			SocketTimeoutException ex = new SocketTimeoutException("Could not look up the host name " + host
					+ ": the most host name look ups that can wait at once (" + pool.getMaximumPoolSize() + ") are already waiting for the name servers");
			ex.initCause(e);
			throw ex;
		}
		try {
			return job.get(left, TimeUnit.NANOSECONDS);
		} catch (TimeoutException e) {
			job.cancel(true);
			throw new SocketTimeoutException("Looking up the host name " + host + " took longer than the connect timeout of " + connectTimeout + " ms");
		} catch (InterruptedException e) {
			job.cancel(true);
			Thread.currentThread().interrupt();
			InterruptedIOException ex = new InterruptedIOException("Interrupted while looking up the host name " + host);
			ex.initCause(e);
			throw ex;
		} catch (ExecutionException e) {
			Throwable c = e.getCause();
			if( c instanceof UnknownHostException ) {
				//  made on this thread, so the stack trace is of the caller
				UnknownHostException ex = new UnknownHostException(c.getMessage());
				ex.initCause(c);
				throw ex;
			} else if( c instanceof IOException ) {
				throw new IOException("Looking up the host name " + host + " failed: " + c.getMessage(), c);
			} else if( c instanceof RuntimeException ) {
				throw (RuntimeException) c;
			} else if( c instanceof Error ) {
				throw (Error) c;
			}
			throw new IOException("Looking up the host name " + host + " failed", c);
		}
	}

	/**
	 * How long one attempt may take: an equal share of the time that is left.
	 *
	 * @param leftNanos the time left, more than 0
	 * @param attempts how many addresses are still to be tried, 1 or more
	 * @return milliseconds, at least 1 (0 would mean no limit)
	 */
	static int share(long leftNanos, int attempts) {
		long ms = TimeUnit.NANOSECONDS.toMillis(leftNanos) / Math.max(1, attempts);
		return (int) Math.max(1, Math.min(Integer.MAX_VALUE, ms));
	}

	/**
	 * Connect to the first address that answers. Every socket it makes that does not connect is closed.
	 *
	 * @param first a socket that is not connected, to use for the first attempt (null to make one)
	 * @param deadline when to give up (System.nanoTime), 0 for no limit
	 */
	private Socket connectToAny(String host, int port, InetAddress[] addresses, int connectTimeout, long deadline, Socket first, SocketSource source) throws IOException {
		//  The first failure is the one that is thrown (it is the address the look up prefers, and what a caller got before the other
		//  addresses were tried), with the later ones attached to it
		IOException failure = null;
		Socket s = first;
		for(int i = 0; i < addresses.length; i++) {
			int timeout = 0;
			if( deadline != 0 ) {
				long left = deadline - System.nanoTime();
				if( left <= 0 ) {
					closeQuietly(s);
					SocketTimeoutException ex = new SocketTimeoutException("Connecting to " + host + ":" + port + " took longer than the connect timeout of "
							+ connectTimeout + " ms (it covers the host name look up and every address)");
					if( failure == null ) {
						throw ex;
					}
					failure.addSuppressed(ex);
					throw failure;
				}
				timeout = share(left, addresses.length - i);
			}
			try {
				if( s == null ) {
					s = source.create();
				}
				s.connect(new InetSocketAddress(addresses[i], port), timeout);
				return s;
			} catch (IOException e) {
				closeQuietly(s);
				s = null;
				if( failure == null ) {
					failure = e;
				} else {
					failure.addSuppressed(e);
				}
			} catch (RuntimeException e) {
				closeQuietly(s);
				throw e;
			}
		}
		throw failure;
	}

	private static void closeQuietly(Socket s) {
		if( s != null ) {
			try {
				s.close();
			} catch (IOException e) {
			}
		}
	}

	/**
	 * @return how long (in milliseconds) to wait for a connection to be made, host name look up included. 0 means no limit.
	 */
	public int getConnectTimeout() {
		if( connectTimeout < 0 ) {
			synchronized(this) {
				if( connectTimeout < 0 ) {
					connectTimeout = Durations.toIntMillis(getDuration(propertyName(PROPERTY_CONNECT_TIMEOUT), DEFAULT_CONNECT_TIMEOUT));
				}
			}
		}

		return connectTimeout;
	}

	/**
	 * @param value how long (in milliseconds) to wait for a connection to be made, host name look up included. 0 means no limit.
	 */
	public void setConnectTimeout(int value) {
		connectTimeout = value;
	}
	

	@Override
	protected synchronized void resetSecurityContext() {
		super.resetSecurityContext();
		//  The factory was created from the old SSLContext
		factory = null;
	}

	private final SocketOptions options = new SocketOptions(this);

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
	 * or out itself when the write timeout is 0, see {@link SocketOptions#guard(java.net.Socket, java.io.OutputStream)}
	 */
	public java.io.OutputStream guardWrites(java.net.Socket socket, java.io.OutputStream out) {
		return options.guard(socket, out);
	}

	/**
	 * Configure a socket: SoTimeout, SoLinger, KeepAlive and TcpNoDelay are set based on the current settings.
	 */
	public void configure(java.net.Socket socket) throws java.net.SocketException {
		options.configure(socket);
	}
}
