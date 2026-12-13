package us.bringardner.parley.core;

import java.net.Socket;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.net.ssl.X509KeyManager;

/**
 * A key manager that asks another one for the keys on each handshake, and can be given another one to ask.
 * An SSLContext made with it keeps working when the key store is read again (see
 * {@link SecureBaseObject#reloadKeyStore()}): a listening socket made from the SSLContext offers the new
 * certificate to the next connection without being closed and opened again.
 * <p>
 * A handshake has the key manager choose an alias and then ask for that alias's chain and key. If the
 * keys are replaced in between, the alias is looked up in the keys that were just replaced when the new ones
 * don't have it, so that handshake still finishes. 
 */
class ReloadableKeyManager extends X509ExtendedKeyManager {

	private volatile X509KeyManager current;
	private volatile X509KeyManager previous;

	/**
	 * @param managers what a KeyManagerFactory made, the first X509KeyManager is used
	 * @throws IllegalArgumentException if there isn't one
	 */
	ReloadableKeyManager(KeyManager[] managers) {
		current = firstX509(managers);
	}

	private static X509KeyManager firstX509(KeyManager[] managers) {
		if( managers != null ) {
			for(KeyManager m : managers) {
				if( m instanceof X509KeyManager ) {
					return (X509KeyManager)m;
				}
			}
		}
		throw new IllegalArgumentException("There is no X509KeyManager");
	}

	/** Use the keys of another one from now on */
	void replace(ReloadableKeyManager other) {
		previous = current;
		current = other.current;
	}

	/** @return true if the keys have at least one alias of any key type */
	boolean hasKeys() {
		X509KeyManager m = current;
		for(String type : new String[] {"RSA", "EC", "DSA", "RSASSA-PSS", "EdDSA", "Ed25519", "Ed448"}) {
			String[] aliases = m.getServerAliases(type, null);
			if( aliases != null && aliases.length > 0 ) {
				return true;
			}
		}
		return false;
	}

	@Override
	public String[] getClientAliases(String keyType, Principal[] issuers) {
		return current.getClientAliases(keyType, issuers);
	}

	@Override
	public String chooseClientAlias(String[] keyType, Principal[] issuers, Socket socket) {
		return current.chooseClientAlias(keyType, issuers, socket);
	}

	@Override
	public String[] getServerAliases(String keyType, Principal[] issuers) {
		return current.getServerAliases(keyType, issuers);
	}

	@Override
	public String chooseServerAlias(String keyType, Principal[] issuers, Socket socket) {
		return current.chooseServerAlias(keyType, issuers, socket);
	}

	@Override
	public String chooseEngineClientAlias(String[] keyType, Principal[] issuers, SSLEngine engine) {
		X509KeyManager m = current;
		return m instanceof X509ExtendedKeyManager 
				? ((X509ExtendedKeyManager)m).chooseEngineClientAlias(keyType, issuers, engine)
				: m.chooseClientAlias(keyType, issuers, null);
	}

	@Override
	public String chooseEngineServerAlias(String keyType, Principal[] issuers, SSLEngine engine) {
		X509KeyManager m = current;
		return m instanceof X509ExtendedKeyManager 
				? ((X509ExtendedKeyManager)m).chooseEngineServerAlias(keyType, issuers, engine)
				: m.chooseServerAlias(keyType, issuers, null);
	}

	@Override
	public X509Certificate[] getCertificateChain(String alias) {
		X509Certificate[] ret = current.getCertificateChain(alias);
		if( ret == null ) {
			X509KeyManager old = previous;
			if( old != null ) {
				ret = old.getCertificateChain(alias);
			}
		}
		return ret;
	}

	@Override
	public PrivateKey getPrivateKey(String alias) {
		PrivateKey ret = current.getPrivateKey(alias);
		if( ret == null ) {
			X509KeyManager old = previous;
			if( old != null ) {
				ret = old.getPrivateKey(alias);
			}
		}
		return ret;
	}
}
