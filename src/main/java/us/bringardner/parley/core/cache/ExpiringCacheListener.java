/**
 * <PRE>
 *
 * Copyright 2026 <A href="http://bringardner.us/tony">Tony Bringardner</A>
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
 */
package us.bringardner.parley.core.cache;

/**
 * Told when an {@link ExpiringCache} lets an answer go, so its owner can clean up what the answer held (close a
 * connection, release a reference). It is made like Swing's {@code MouseListener}: one method for each kind of event, and
 * {@link ExpiringCacheAdapter} implements all of them with empty bodies, so an owner overrides only the events it wants.
 * <p>
 * <b>What is not reported.</b> {@link ExpiringCache#clear()} and {@link ExpiringCache#put} that replaces the answer of a key
 * are not reported: the owner makes those calls itself and can clean up at that point. A failure that was kept for a key
 * (see {@link ExpiringCache#get(Object, long, long, long, ExpiringCache.Loader)}) holds no answer and is not reported.
 * <p>
 * <b>Threads.</b> The cache collects what is going while it holds its lock, lets the lock go, and then calls the listener on
 * the thread that caused the removal, so a slow listener never blocks other users of the cache. An owner that wants to
 * avoid the cost on that thread hands the work to its own executor. The calls for one removal are made in the order the
 * answers went. A listener may call the cache.
 * <p>
 * <b>Failures.</b> A listener that throws a {@link RuntimeException} is logged by the cache (with the cache, the key and the
 * event) and the cache goes on with the other answers.
 *
 * @param <K> the key of the cache
 * @param <V> the answer of the cache
 */
public interface ExpiringCacheListener<K, V> {

	/**
	 * An answer was found to have run out of time. The cache finds out when the key is asked for (or removed), since nothing
	 * runs in the background.
	 *
	 * @param key what was asked
	 * @param value the answer that was kept; null for "there is none"
	 */
	void expired(K key, V value);

	/**
	 * An answer was pushed out because the cache was full.
	 *
	 * @param key what was asked
	 * @param value the answer that was kept; null for "there is none"
	 */
	void evicted(K key, V value);

	/**
	 * An answer was forgotten by {@link ExpiringCache#remove(Object)}. (A key that had already run out of time is reported by
	 * {@link #expired} instead, since that is what happened to its answer.)
	 *
	 * @param key what was asked
	 * @param value the answer that was kept; null for "there is none"
	 */
	void removed(K key, V value);
}
