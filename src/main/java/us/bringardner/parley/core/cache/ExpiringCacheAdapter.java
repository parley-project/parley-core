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
 * An {@link ExpiringCacheListener} whose methods do nothing: extend it and override the events you want.
 *
 * @param <K> the key of the cache
 * @param <V> the answer of the cache
 */
public class ExpiringCacheAdapter<K, V> implements ExpiringCacheListener<K, V> {

	@Override
	public void expired(K key, V value) {
	}

	@Override
	public void evicted(K key, V value) {
	}

	@Override
	public void removed(K key, V value) {
	}
}
