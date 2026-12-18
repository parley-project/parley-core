// ~version~V000.01.03
package us.bringardner.parley.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.UnrecoverableKeyException;
import java.security.cert.CertificateException;

import javax.net.ServerSocketFactory;
import javax.net.SocketFactory;
import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;

/**
 * <PRE>
 * This class can be used to implement both clients and servers that 
 * support secure connections. 
 * 
 * When isSecure() returns false the getSSLContext()
 * method is not called and none of the attributes (fields) are required.
 * 
 * When isSecure() returns true;
 * 	A Server will typically required most if not all of the attributes to
 * 		be properly configured.
 * 
 *  A Client typically requires only the protocol to be properly configured.
 * 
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
 *	@author Tony Bringardner   
 *
 *
 */
public class SecureBaseObject extends BaseObject {
	public static final String PROPERTY_KEY_STORE_NAME = "keyStoreName";
	public static final String PROPERTY_PASS_PHRASE = "keyStorePassword";
	public static final String PROPERTY_KEY_STORE_TYPE = "keyStoreType";
	public static final String PROPERTY_ALGORITHM = "algorithm";
	public static final String PROPERTY_PROTOCOL = "protocol";
	public static final String PROPERTY_SECURE = "secure";
	public static final String PROTOCOL_TLS = "TLS";	
	/**
	 * System property that forces a TLS version (for example TLSv1.2) because some clients
	 * don't support TLSv1.3. parley-core doesn't read it; the Parley protocol libraries do.
	 */
	public static final String PROPERTY_FORCE_TLS_VERSION = "parley.core.forceTlsVersion";

	/**
	 * The protocols to enable when the {@value #PROPERTY_FORCE_TLS_VERSION} system property is set.
	 *
	 * @return the one forced version, or null if none is forced
	 */
	public static String[] getForcedTlsProtocols() {
		String force = System.getProperty(PROPERTY_FORCE_TLS_VERSION);
		if( force == null || force.trim().isEmpty() ) {
			return null;
		}
		return new String[] {force.trim()};
	}

	private static volatile TrustManager [] defaultTrustManagers = null;


	public static TrustManager[] getDefaultTrustManagers() {
		return defaultTrustManagers;
	}

	public static void setDefaultTrustManagers(TrustManager[] defaultTrustManagers) {
		SecureBaseObject.defaultTrustManagers = defaultTrustManagers;
	}

	/**
	 * File name of the KeyStore
	 */
	private volatile String keyStoreFileName;
	/**
	 * Example JKS,PKCS12
	 */
	private volatile String keyStoreType;

	/**
	 * Example SunX509
	 */
	private volatile String algorithm;

	/**
	 * Example TLS,SSL
	 */
	private volatile String protocol;

	private volatile String keyStorePassword;
	//  true once the keyStorePassword / keyStoreName properties have been looked up, so a value that isn't
	//  set is not looked up (and logged) again on every call
	private volatile boolean keyStorePasswordRead;
	private volatile boolean keyStoreFileNameRead;

	//  null means "not configured yet", the 'secure' property is read the first time isSecure() is called.
	private volatile Boolean secure;

	private volatile KeyStore keyStore;

	private volatile TrustManager[] trustManagers = getDefaultTrustManagers();
	private volatile KeyManager[] keyManagers;
	private volatile SecureRandom secureRandom;
	private volatile KeyManagerFactory keyManagerFactory;
	private volatile SSLContext sslContext;
	//  true when setSSLContext gave the SSLContext, so it doesn't come from the key store
	private volatile boolean sslContextSupplied;
	//  the wrapper this object made around the key store's keys: key managers that are not it came from the application
	private volatile ReloadableKeyManager ownKeyManager;

	/**
	 * @return true if Object represent a secure connection.  Otherwise, false.
	 */
	public boolean isSecure() {		
		Boolean ret = secure;
		if( ret == null ) {
			ret = getBooleanProperty(propertyName(PROPERTY_SECURE), false);
			secure = ret;
		}
		return ret;
	}

	/**
	 * Set true if Object represent a secure connection.  Otherwise, false.
	 * @param secure
	 */
	public synchronized void setSecure(boolean secure) {
		this.secure = secure;
		resetSecurityContext();
	}

	/**
	 * Called when any part of the security configuration changes so that objects 
	 * built from the old configuration (the SSLContext, socket factories) are re-created on next use.
	 * Subclasses that cache objects built from the SSLContext should override this 
	 * (and call super.resetSecurityContext()).
	 */
	protected synchronized void resetSecurityContext() {
		sslContext = null;
		sslContextSupplied = false;
		//  Whether TLS can be offered depends on the key store, so it is worked out again
		tlsAvailable = null;
	}

	//  null means "not worked out yet"
	private volatile Boolean tlsAvailable;
	/** Property: refuse logins on a connection that isn't using TLS (true or false, default false) */
	public static final String PROPERTY_REQUIRE_TLS = "requireTls";
	//  null until set, or until the requireTls property is read the first time it is asked
	private volatile Boolean requireTls;

	/**
	 * True if a TLS context can be created, so STARTTLS / STLS / AUTH TLS can be offered. A key
	 * store must be configured: without keys a TLS handshake can only fail. The answer is cached
	 * until the security configuration changes.
	 * <p>
	 * This is not the same as {@link #isSecure()}: a secure object uses TLS from the first byte,
	 * while this says a plain connection could be upgraded.
	 */
	public boolean isTlsAvailable() {
		Boolean ret = tlsAvailable;
		if (ret == null) {
			String problem = getTlsProblem();
			ret = problem == null;
			if( !ret ) {
				if( isKeyStoreConfigured() ) {
					//  Something was set up and doesn't work: that is for the administrator to see
					logWarn("TLS is not available: " + problem);
				} else {
					logDebug("TLS is not available: " + problem);
				}
			}
			tlsAvailable = ret;
		}
		return ret;
	}

	/**
	 * True if the key store name or password is set, that is, someone set up TLS keys (they may not work,
	 * see {@link #getTlsProblem()}). False when neither is set: this object just has no TLS keys.
	 */
	public boolean isKeyStoreConfigured() {
		return getKeyStoreFileName() != null || getKeyStorePassword() != null;
	}

	/**
	 * Why TLS can't be offered, or null if it can: the key store is read and the SSL context is made, as
	 * {@link #isTlsAvailable()} needs them. The answer is worked out each time and not cached, and it
	 * does not change what {@link #isTlsAvailable()} has cached. It names the settings to look at and
	 * the cause (a file that isn't there, a wrong password ...), and never shows the password.
	 * <p>
	 * A server that has TLS settings calls it when it starts, so a key store that can't be used is found
	 * then and not on the first connection.
	 *
	 * @return the problem in a sentence, null if TLS is available
	 * @since 2.0.1
	 */
	public String getTlsProblem() {
		String nameSetting = propertyName(PROPERTY_KEY_STORE_NAME);
		String passwordSetting = propertyName(PROPERTY_PASS_PHRASE);
		try {
			if( getKeyStorePassword() == null ) {
				return getKeyStoreFileName() == null
						? "no key store is set (" + nameSetting + " and " + passwordSetting + ")"
						: "the key store password is not set (" + passwordSetting + ")";
			}
			KeyManager[] km = getKeyManagers();
			if( km == null || km.length == 0 ) {
				return "the key store has no keys (" + nameSetting + ")";
			}
			if( getSSLContext() == null ) {
				return "no SSL context could be made";
			}
			return null;
		} catch (Exception e) {
			String why = describe(e);
			//  The JDK words a wrong password in different ways ("password was incorrect", "integrity check failed")
			String hint = isWrongPassword(e) ? " (is " + passwordSetting + " right?)" : "";
			return "the key store (" + nameSetting + "=" + getKeyStoreFileName() + ") can't be used: " + why + hint;
		}
	}

	private static boolean isWrongPassword(Throwable e) {
		for(Throwable t = e; t != null; t = t.getCause()) {
			String m = String.valueOf(t.getMessage()).toLowerCase();
			if( t instanceof java.security.UnrecoverableKeyException || m.contains("password") || m.contains("integrity") || m.contains("tampered") ) {
				return true;
			}
			if( t.getCause() == t ) {
				break;
			}
		}
		return false;
	}

	/** The messages of an exception and its causes, each once, the most specific last */
	private static String describe(Throwable e) {
		StringBuilder ret = new StringBuilder();
		String last = null;
		for(Throwable t = e; t != null; t = t.getCause()) {
			String m = t.getMessage();
			if( m == null || m.isEmpty() ) {
				m = t.getClass().getSimpleName();
			}
			if( !m.equals(last) && !(last != null && last.contains(m)) ) {
				if( ret.length() > 0 ) {
					ret.append(": ");
				}
				ret.append(m);
				last = m;
			}
			if( t.getCause() == t ) {
				break;
			}
		}
		return ret.toString();
	}

	/**
	 * @return true if logins must be refused on a connection that is not using TLS: the value set,
	 * else the {@value #PROPERTY_REQUIRE_TLS} property, else false.
	 */
	public boolean isRequireTls() {
		Boolean ret = requireTls;
		if (ret == null) {
			ret = getBooleanProperty(propertyName(PROPERTY_REQUIRE_TLS), false);
			requireTls = ret;
		}
		return ret;
	}

	/** Refuse logins on a connection that isn't using TLS. */
	public void setRequireTls(boolean requireTls) {
		this.requireTls = requireTls;
	}


	/**
	 * @param secure true for a factory made from this object's SSL context, false for the JVM's plain one
	 * @return a factory for sockets that connect out
	 * @throws IllegalStateException if a secure factory is requested and the SSL context can't be created
	 */
	public SocketFactory getSocketFactory(boolean secure) {
		if (secure) {
			try {
				return getSSLContext().getSocketFactory();
			} catch (Exception e) {
				throw new IllegalStateException("Can't create SSL socket factory for "+getPropertyPrefix()+": "+e.getMessage(), e);
			}
		}
		return SocketFactory.getDefault();
	}

	/**
	 * Like {@link #getSocketFactory(boolean)} for listening sockets. The flag need not be this object's
	 * {@link #isSecure()}: FTP, for one, encrypts a data connection that the control connection didn't ask for.
	 *
	 * @throws IllegalStateException if a secure factory is requested and the SSL context can't be created
	 */
	public ServerSocketFactory getServerSocketFactory(boolean secure) {
		if (secure) {
			try {
				return getSSLContext().getServerSocketFactory();
			} catch (Exception e) {
				throw new IllegalStateException("Can't create SSL server socket factory for "+getPropertyPrefix()+": "+e.getMessage(), e);
			}
		}
		return ServerSocketFactory.getDefault();
	}

	/**
	 * @return An SSLContext initialized based on the current configuration. 
	 * A properly configured SSLContext may be used for both client and server
	 * secure connections. 
	 *  
	 * @throws IOException if the SSLContext can't be created (the cause has the details).
	 */
	public SSLContext getSSLContext() throws IOException {

		SSLContext ret = sslContext;
		if( ret == null ) {
			synchronized(this) {
				ret = sslContext;
				if( ret == null ) {
					SSLContext tmp;
					try {
						tmp = SSLContext.getInstance(getProtocol());
						tmp.init(getKeyManagers(), getTrustManagers() , getSecureRandom());
						sslContext = ret = tmp;

					} catch (GeneralSecurityException | IOException | RuntimeException e) {
						//  Not Throwable: an Error (OutOfMemoryError, say) must not be turned into an IOException
						throw new IOException(e);
					}
				}
			}
		}

		//  Return the value read or built here, not the field: a setter (or resetSecurityContext) that
		//  ran after the lock was released could have set the field to null again.
		return ret;

	}

	/**
	 * Set the SSLContext used by this Object to create secure connections.
	 * 
	 * @param context
	 */
	public synchronized void setSSLContext(SSLContext context) {
		resetSecurityContext();
		this.sslContext = context;
		sslContextSupplied = context != null;
	}



	/**
	 * @return the SecureRandom used to initialize the SSLContext (may be null).
	 */
	public SecureRandom getSecureRandom() {
		return secureRandom;
	}

	/**
	 * Set the SecureRandom used to initialize the SSLContext (may be null).
	 * @param secureRandom
	 */
	public synchronized void setSecureRandom(SecureRandom secureRandom) {
		this.secureRandom = secureRandom;
		resetSecurityContext();
	}


	/**
	 * Set the KeyManager[]  used to initialize the SSLContext.
	 * 
	 * @param keyManagers
	 */
	public synchronized void setKeyManagers(KeyManager[] keyManagers) {
		this.keyManagers = keyManagers;
		resetSecurityContext();
	}


	/**
	 * @return the KeyManager[]  used to initialize the SSLContext.
	 * 
	 * @throws KeyStoreException
	 * @throws NoSuchAlgorithmException
	 * @throws UnrecoverableKeyException
	 * @throws CertificateException
	 * @throws IOException
	 */
	public KeyManager[] getKeyManagers() throws KeyStoreException, NoSuchAlgorithmException, UnrecoverableKeyException, CertificateException, IOException {

		KeyManager[] ret = keyManagers;
		if( ret == null ) {
			synchronized(this) {
				ret = keyManagers;
				if( ret == null ) {
					char[] passphrase = null;
					String tmp = getKeyStorePassword();

					if( tmp != null ) {
						passphrase = tmp.toCharArray();	
						try {
							KeyStore ks = getKeyStore(passphrase); 
							ret = buildKeyManagers(ks, passphrase);
							if( ret.length == 1 ) {
								ownKeyManager = (ReloadableKeyManager)ret[0];
							}
							keyManagers = ret;
						} finally {
							//  The KeyStore and KeyManagerFactory keep what they need (the factory copies the
							//  password), so don't leave another copy of the password in memory.
							java.util.Arrays.fill(passphrase, '\0');
						}
					} else {
						logDebug("No password defined. No KeyManagers availible (may be okay for a clinet).");
					}
				}
			}
		}

		//  Return the value read or built here, not the field: a setter (or resetSecurityContext) that
		//  ran after the lock was released could have set the field to null again.
		return ret;
	}

	/**
	 * Key managers for the key store, behind a {@link ReloadableKeyManager} so {@link #reloadKeyStore()} can
	 * change the keys without a new SSLContext.
	 */
	private KeyManager[] buildKeyManagers(KeyStore ks, char[] passphrase) throws KeyStoreException, NoSuchAlgorithmException, UnrecoverableKeyException {
		KeyManagerFactory kmf = getKeyManagerFactory() ;		
		kmf.init(ks, passphrase);
		KeyManager[] found = kmf.getKeyManagers();
		//  No keys is reported as no key managers (see getTlsProblem), not hidden behind the wrapper
		if( found == null || found.length == 0 ) {
			return new KeyManager[0];
		}
		return new KeyManager[] { new ReloadableKeyManager(found) };
	}

	/**
	 * Read the key store again and use its keys from the next handshake on. A server that is listening
	 * with TLS (secure) offers the new certificate to each new connection without being restarted, and
	 * a connection already open keeps what it negotiated.
	 * <p>
	 * If the key store can't be read (the file is gone or half written, the password is wrong, it has no keys) 
	 * nothing changes: the keys already in use stay in use, the cause is logged at WARN and an IOException 
	 * with the cause is thrown, so whoever asked knows. 
	 * <p>
	 * Nothing calls this by itself: the caller knows when a certificate was renewed.
	 * <p>
	 * A normal return means the keys read from the key store are the ones in use now. It is logged at INFO
	 * (and the result says) whether they differ from the ones used before.
	 * 
	 * @return true if the keys now in use differ from the ones used before (an alias or a certificate chain 
	 * is not the same, or there were no keys before). false is not a failure: the key store was read and has the same 
	 * certificates, so nothing changed (a failure is an exception).
	 * @throws IOException if the key store couldn't be used (the cause has the details)
	 * @throws IllegalStateException if there is nothing to reload: the key store name or password is not set, or 
	 * the key managers or the SSLContext were given with setKeyManagers or setSSLContext, so they don't come from 
	 * the key store 
	 * @since 2.0.1
	 */
	public boolean reloadKeyStore() throws IOException {
		synchronized(this) {
			KeyManager[] current = keyManagers;
			boolean built = current != null && current.length > 0;
			if( sslContextSupplied || (built && !(current.length == 1 && current[0] == ownKeyManager)) ) {
				throw new IllegalStateException("There is nothing to reload: the SSLContext or key managers were set by the application, they don't come from the key store.");
			}
			String password = getKeyStorePassword();
			if( getKeyStoreFileName() == null || password == null ) {
				throw new IllegalStateException("There is nothing to reload: no key store is set (" 
						+ propertyName(PROPERTY_KEY_STORE_NAME) + " and " + propertyName(PROPERTY_PASS_PHRASE) + ").");
			}

			char[] passphrase = password.toCharArray();
			boolean changed;
			try {
				if( !built ) {
					//  Nothing with keys in use yet: build it from the file as it is now. A failure leaves 
					//  things as they were, with nothing built.
					keyStore = null;
					keyManagers = null;
					KeyManager[] km = getKeyManagers();
					if( km == null || km.length == 0 ) {
						throw new IOException("The key store has no keys.");
					}
					//  An SSLContext made without keys must be made again
					resetSecurityContext();
					changed = true;
				} else {
					KeyStore ks = loadKeyStore(passphrase);
					KeyManager[] km = buildKeyManagers(ks, passphrase);
					ReloadableKeyManager old = (ReloadableKeyManager)current[0];
					ReloadableKeyManager fresh = km.length == 0 ? null : (ReloadableKeyManager)km[0];
					if( (fresh == null || !fresh.hasKeys()) && old.hasKeys() ) {
						//  Most likely the wrong file, or one that is half done: keep what works
						throw new IOException("The key store has no keys.");
					}
					changed = fresh != null && !fresh.fingerprint().equals(old.fingerprint());
					if( fresh != null ) {
						old.replace(fresh);
					}
					keyStore = ks;
				}
				//  Whether TLS can be offered was worked out from the old file
				tlsAvailable = null;
				logInfo("The key store (" + propertyName(PROPERTY_KEY_STORE_NAME) + "=" + getKeyStoreFileName() + ") was reloaded: " 
						+ (changed ? "the keys are different, the new ones are used from the next handshake." : "the keys are the same as before."));
				return changed;
			} catch (GeneralSecurityException | IOException | RuntimeException e) {
				String why = describe(e);
				String hint = isWrongPassword(e) ? " (is " + propertyName(PROPERTY_PASS_PHRASE) + " right?)" : "";
				String msg = "The key store (" + propertyName(PROPERTY_KEY_STORE_NAME) + "=" + getKeyStoreFileName() + ") was not reloaded, the keys in use stay: " + why + hint;
				logWarn(msg);
				throw new IOException(msg, e);
			} finally {
				java.util.Arrays.fill(passphrase, '\0');
			}
		}
	}

	/**
	 * @return the KeyManagerFactory used to generate the KeyManagers and initialize the SSLContext.
	 * 
	 * @throws NoSuchAlgorithmException
	 */
	public KeyManagerFactory getKeyManagerFactory() throws NoSuchAlgorithmException {
		KeyManagerFactory ret = keyManagerFactory;
		if( ret == null ) {
			synchronized(this) {
				ret = keyManagerFactory;
				if( ret == null ) {
					keyManagerFactory = ret = KeyManagerFactory.getInstance(getAlgorithm()) ;
				}
			}
		}

		//  Return the value read or built here, not the field: a setter (or resetSecurityContext) that
		//  ran after the lock was released could have set the field to null again.
		return ret;
	}


	/**
	 * Set the KeyManagerFactory used to generate the KeyManagers and initialize the SSLContext.
	 * @param keyManagerFactory
	 */
	public synchronized void setKeyManagerFactory(KeyManagerFactory keyManagerFactory) {
		this.keyManagerFactory = keyManagerFactory;
	}

	/**
	 * Open the key store the settings name. This is the hook for a subclass that keeps key stores somewhere else (a
	 * file system other than the local disk): override it to open a name it recognises and let this method open the rest.
	 * <p>
	 * Here the name is a class path resource, else a file on the local disk.
	 *
	 * @param name the {@value #PROPERTY_KEY_STORE_NAME} setting
	 * @return the key store's bytes; the caller closes it
	 * @throws IOException if it can't be opened
	 * @throws IllegalStateException if there is no such file
	 */
	protected InputStream openKeyStore(String name) throws IOException {
		/*
		 * If you run a bug detector this will show up as a bug...
		 * Calling this.getClass().getResource(...) could give results other than expected if this class is extended by a class in another package
		 * In this case we want that behavior.  It allows a property file to be replaced or overwritten by the extending class. 
		 */
		//  See if it's available as a resource
		InputStream resource = getClass().getResourceAsStream(name);
		if( resource == null ) {
			File f = new File(name);

			if( f.exists() == false) {
				throw new IllegalStateException("KeyStore file not found ("+f+")");
			}

			resource = new FileInputStream(f);			
		}
		return resource;
	}

	/**
	 * Read the key store the settings name (see {@link #openKeyStore(String)}), without caching it.
	 * 
	 * @param passphrase used to load the KeyStore
	 * @return a new KeyStore
	 * @throws IOException if it can't be read (a wrong password too)
	 */
	private KeyStore loadKeyStore(char[] passphrase) throws IOException, KeyStoreException, NoSuchAlgorithmException, CertificateException {
		KeyStore ks = KeyStore.getInstance(getKeyStoreType());

		String keyStoreFileName = getKeyStoreFileName();

		if( keyStoreFileName == null ) {
			throw new IllegalStateException("Keystore file location is not defined.  Set the '"+PROPERTY_KEY_STORE_NAME+"' property.");
		}

		InputStream resource = openKeyStore(keyStoreFileName);

		//  try-with-resources so the stream is closed even if load fails (bad password, corrupt file)
		try(InputStream in = resource) {
			ks.load(in, passphrase);
		}
		return ks;
	}


	/**
	 * @param passphrase used to load the KeyStore (only the first time, the KeyStore is cached).
	 * @return the KeyStore used to initialize the SSLContext.
	 * 
	 * @throws IOException if the KeyStore can't be loaded (the cause has the details).
	 */
	public KeyStore getKeyStore(char[] passphrase) throws IOException {


		KeyStore ret = keyStore;
		if( ret == null ) {
			synchronized(this) {
				ret = keyStore;
				if( ret == null ) {

					try {
						KeyStore ks = loadKeyStore(passphrase);
						keyStore = ret = ks;
					} catch ( KeyStoreException | NoSuchAlgorithmException | CertificateException e) {
						throw new IOException(e);
					}

				}
			}
		}

		//  Return the value read or built here, not the field: a setter (or resetSecurityContext) that
		//  ran after the lock was released could have set the field to null again.
		return ret;
	}


	/**
	 * @return the password to initialize the KeyStore 'and' the KeyManagerFactory.
	 */
	public String getKeyStorePassword() {

		if( !keyStorePasswordRead ) {
			synchronized (this) {
				if( !keyStorePasswordRead ) {
					if( keyStorePassword == null ) {
						keyStorePassword = getProperty(propertyName(PROPERTY_PASS_PHRASE));
						//  Never log the password itself
						logDebug(PROPERTY_PASS_PHRASE+(keyStorePassword == null ? " is not defined":" is defined"));
					}
					keyStorePasswordRead = true;
				}
			}
		}

		return keyStorePassword;
	}


	/**
	 * Set the password used to initialize the KeyStore 'and' the KeyManagerFactory
	 * 
	 * @param keyStorePassword
	 */
	public synchronized void setKeyStorePassword(String keyStorePassword) {
		this.keyStorePassword = keyStorePassword;
		//  null: look the property up again, as before
		keyStorePasswordRead = keyStorePassword != null;
		keyStore = null;
		keyManagers = null;
		resetSecurityContext();
	}

	/**
	 * @return the name of the KeyStore file.
	 */
	public String getKeyStoreFileName() {
		if( !keyStoreFileNameRead ) {
			synchronized (this) {
				if( !keyStoreFileNameRead ) {
					if( keyStoreFileName == null ) {
						keyStoreFileName = getProperty(propertyName(PROPERTY_KEY_STORE_NAME));	
						logDebug(PROPERTY_KEY_STORE_NAME+"="+keyStoreFileName);
					}
					keyStoreFileNameRead = true;
				}
			}
		}

		return keyStoreFileName;
	}



	/**
	 * @return the KeyStore type Example JKS,PKCS12.
	 * Defaults to the JVM default type (KeyStore.getDefaultType(), PKCS12 since Java 9).
	 */
	public String getKeyStoreType() {
		if( keyStoreType == null ) {
			synchronized (this) {
				if( keyStoreType == null ) {
					keyStoreType = getProperty(propertyName(PROPERTY_KEY_STORE_TYPE), KeyStore.getDefaultType());
					logDebug(PROPERTY_KEY_STORE_TYPE+"="+keyStoreType);
				}
			}
		}
		return keyStoreType;
	}

	/**
	 * @return the currently configured key manager algorithm (Example SunX509).
	 * Defaults to the JVM default algorithm (KeyManagerFactory.getDefaultAlgorithm()).
	 */
	public String getAlgorithm() {
		if( algorithm == null ) {
			synchronized (this) {
				if( algorithm == null ) {
					algorithm = getProperty(propertyName(PROPERTY_ALGORITHM), KeyManagerFactory.getDefaultAlgorithm());
					logDebug(PROPERTY_ALGORITHM+"="+algorithm);
				}
			}
		}

		return algorithm;
	}

	/**
	 * @return the protocol used to create the SSLContext.  Example TLS,SSL.
	 * 
	 */
	public String getProtocol() {
		if( protocol == null ) {
			synchronized (this) {
				if( protocol == null ) {
					protocol = getProperty(propertyName(PROPERTY_PROTOCOL),PROTOCOL_TLS);
					logDebug(PROPERTY_PROTOCOL+"="+protocol);
				}
			}
		}
		return protocol;
	}



	/**
	 * Set the KeyStore file name.
	 * 
	 * @param keyStore
	 */
	public synchronized void setKeyStoreFileName(String keyStore) {
		this.keyStoreFileName = keyStore;
		//  null: look the property up again, as before
		keyStoreFileNameRead = keyStore != null;
		this.keyStore = null;
		keyManagers = null;
		resetSecurityContext();
	}

	/**
	 * Set the KeyStore type (Example JKS,PKCS12)
	 * 
	 * @param keyStoreType
	 */
	public synchronized void setKeyStoreType(String keyStoreType) {
		this.keyStoreType = keyStoreType;
		keyStore = null;
		keyManagers = null;
		resetSecurityContext();
	}

	/**
	 * 
	 * @param algorithm (Example SunX509)
	 */
	public synchronized void setAlgorithm(String algorithm) {
		this.algorithm = algorithm;
		keyManagerFactory = null;
		keyManagers = null;
		resetSecurityContext();
	}

	/**
	 * Set the protocol (Example: SSL, TSL)
	 * 
	 * @param protocol
	 */
	public synchronized void setProtocol(String protocol) {
		this.protocol = protocol;
		// the context is based on the protocol so if it's already created we'll need to reset it.
		resetSecurityContext();
	}

	/**
	 * @return TrustManager[] to use with secure connection or null (default TrustManagers will be used).
	 */
	public TrustManager[] getTrustManagers() {
		return trustManagers;
	}

	/**
	 * Set the TrustManager[] to use with secure connection or null (default TrustManagers will be used).
	 * 
	 * @param mgr
	 */
	public synchronized void setTrustManagers(TrustManager[] mgr) {
		trustManagers = mgr;
		resetSecurityContext();
	}


}
