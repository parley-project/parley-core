package us.bringardner.parley.core.hub;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.cert.Certificate;

/**
 * The one kind of connection. Differences between connections are properties it reports (secure or not, direction,
 * listener, addresses), not types. Nothing here names a socket, a channel or an engine.
 * <p>
 * A processor may ask for the input stream. While it holds the stream the decoder is not used and onMessage is not
 * called; every byte the hub has read but not yet delivered goes to the stream first, and when the stream is closed
 * the decoder starts again at the next unread byte. Writing bytes and using the output stream may be mixed.
 * A processor that reads the stream inside one of its events holds up that connection's later events until it returns.
 */
public interface HubConnection extends Closeable {

	/** @return a number unique within its hub */
	long getId();

	/** @return the local host (an address text) */
	String getLocalHost();

	int getLocalPort();

	String getRemoteHost();

	int getRemotePort();

	/** @return the listener it came from, or null for an outgoing connection */
	HubListener getListener();

	HubDirection getDirection();

	/** @return false once the connection is closed (locally or by the peer) */
	boolean isOpen();

	// ---- TLS

	/** @return true once the TLS handshake has finished and until TLS is stopped (right after startTls it can still be false on a hub that does a real handshake) */
	boolean isSecure();

	/** @return the TLS protocol, or null if not secure */
	String getTlsProtocol();

	/** @return the TLS cipher suite, or null if not secure */
	String getTlsCipherSuite();

	/** @return the TLS role while secure, otherwise null */
	HubTlsRole getTlsRole();

	/**
	 * @return the host name the client asked for in the TLS handshake (SNI), lower case, or null if the connection is not
	 * secure, is not the server side, or the client sent none. A hub that can't tell says null.
	 */
	default String getTlsServerName() {
		return null;
	}

	/** @return the peer's certificates, or null if not secure or the peer sent none */
	Certificate[] getPeerCertificates();

	/** Start TLS in the role that matches the direction, with a new TLS session. */
	void startTls() throws IOException;

	/**
	 * Start TLS (the upgrade of STARTTLS, or a data connection that must share its control connection's session).
	 *
	 * @param role the role to play, or null for the one that matches the direction
	 * @param resume a secure connection whose TLS session this one must resume, or null for a new session
	 * @throws IOException if there is no TLS profile, the connection is already secure, or resuming is not possible
	 */
	void startTls(HubTlsRole role, HubConnection resume) throws IOException;

	/** Turn TLS off; the connection carries plain bytes again. */
	void stopTls() throws IOException;

	// ---- writing and closing

	/** Send bytes. The hub queues what the peer cannot take yet. */
	void write(byte[] data) throws IOException;

	void write(byte[] data, int offset, int length) throws IOException;

	/**
	 * Send bytes that the caller hands over: the connection may keep the array until they are sent instead of copying
	 * them, so the caller must not change it, or use it again, after this call. For large data built to be sent once;
	 * {@link #write(byte[], int, int)} is the safe call everywhere else.
	 */
	default void writeNoCopy(byte[] data, int offset, int length) throws IOException {
		write(data, offset, length);
	}

	/** @return the bytes accepted by write that have not reached the peer yet */
	long getPendingBytes();

	/** Close now. What was not read is dropped; onClose follows. */
	@Override
	void close();

	/** Send what was written, then close. */
	void closeAfterFlush();

	/**
	 * For the owner's session handling: this connection has had too many failed logins. The processor gets
	 * onTooManyLoginFailures (to send a closing line) and then the connection is closed after what was written is sent.
	 */
	void tooManyLoginFailures();

	// ---- settings

	/** Compress what is written and read from now on. */
	void startCompression() throws IOException;

	boolean isCompressed();

	/**
	 * Slow a peer that sends messages faster than the protocol allows, without losing one (IRC's flood control, RFC 2813
	 * section 5.8, is the model): each message handed to {@link HubProcessor#onMessage} moves a timer on by the penalty, and
	 * while the timer is more than the limit ahead of now the next message waits, and no event but the timers' and the
	 * close is delivered meanwhile. It counts messages, not bytes. A call
	 * replaces the throttle, and a message that is waiting is judged again by the new one.
	 *
	 * @param penaltyMillis how far each message moves the timer on; 0 or less turns the throttle off
	 * @param limitMillis how far ahead of now the timer may run; 0 or more (a burst of limit/penalty messages is not held)
	 * @throws IllegalArgumentException if the limit is negative
	 */
	void setInputThrottle(long penaltyMillis, long limitMillis);

	/** @return the penalty of the message throttle in milliseconds, 0 if there is none */
	long getInputPenalty();

	/** @return the limit of the message throttle in milliseconds, 0 if there is none */
	long getInputLimit();

	/** @param epochMillis when onDeadline fires, or 0 for none */
	void setDeadline(long epochMillis);

	long getDeadline();

	/** @param millis how long without traffic before onIdle fires (and again after each period), or 0 for none */
	/** @return when this connection last had bytes read or written (milliseconds since 1970); idle time is measured from it */
	long getLastActivity();

	void setIdleTimeout(long millis);

	long getIdleTimeout();

	/** Stop delivering messages; bytes that arrive are kept. Other events still fire. */
	void pauseReading();

	void resumeReading();

	boolean isReadingPaused();

	/** @param decoder what turns bytes into messages, or null for byte[] messages of whatever arrived */
	void setDecoder(HubDecoder decoder);

	HubDecoder getDecoder();

	// ---- attributes

	/** @return what the owner or processor stored under the name, or null */
	Object getAttribute(String name);

	/** @param value the value to keep, or null to remove it */
	void setAttribute(String name, Object value);

	// ---- streams

	/**
	 * Take the input stream. Reading it blocks until bytes arrive; it reports the end when the connection is closed and
	 * the bytes are used up. Closing it gives it up.
	 *
	 * @throws IllegalStateException if a processor already holds it
	 */
	InputStream getInputStream();

	/**
	 * How long a read of the input stream waits for bytes before it throws {@link java.net.SocketTimeoutException}, as a
	 * socket's read timeout does. The connection stays usable and the next read can carry on.
	 *
	 * @param millis the longest wait, 0 = wait as long as it takes (the default)
	 */
	void setReadTimeout(long millis);

	/** @return the input stream's read timeout in milliseconds, 0 = none */
	long getReadTimeout();

	/** @return a stream that writes with {@link #write(byte[], int, int)}; closing it closes the connection's output side only by closing the connection */
	OutputStream getOutputStream();
}
