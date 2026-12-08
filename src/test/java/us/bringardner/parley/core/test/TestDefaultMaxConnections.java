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
package us.bringardner.parley.core.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.core.setting.SettingDescriptor;
import us.bringardner.parley.core.util.AbstractCoreServer;

/** A server can give the connection limit its own default: the hook, the property, the setter and the setting. */
public class TestDefaultMaxConnections {

	static class Plain extends AbstractCoreServer {
		@Override
		public void run() {
		}
	}

	static class Limited extends AbstractCoreServer {
		@Override
		public void run() {
		}

		@Override
		protected int getDefaultMaxConnections() {
			return 3;
		}
	}

	private static SettingDescriptor setting(AbstractCoreServer s) {
		for (SettingDescriptor d : s.getSettingDescriptors()) {
			if (AbstractCoreServer.PROPERTY_MAX_CONNECTIONS.equals(d.getKey())) {
				return d;
			}
		}
		throw new AssertionError("no maxConnections setting");
	}

	@Test
	public void aPlainServerStillHasNoLimit() {
		Plain s = new Plain();
		assertEquals(0, s.getMaxConnections());
		assertEquals("0", setting(s).getDefaultValue());
		for (int i = 0; i < 50; i++) {
			assertTrue(s.tryAcquireConnection());
		}
	}

	@Test
	public void aServerCanGiveItsOwnDefault() {
		Limited s = new Limited();
		assertEquals(3, s.getMaxConnections());
		assertEquals("3", setting(s).getDefaultValue());
		assertEquals("3", setting(s).currentValue());
		for (int i = 0; i < 3; i++) {
			assertTrue(s.tryAcquireConnection());
		}
		assertFalse(s.tryAcquireConnection(), "the fourth connection is over the limit");
		s.releaseConnection();
		assertTrue(s.tryAcquireConnection());
	}

	@Test
	public void theDeployerCanRaiseItLowerItOrTurnItOff() {
		Limited raised = new Limited();
		raised.setMaxConnections(10);
		assertEquals(10, raised.getMaxConnections());

		Limited off = new Limited();
		off.setMaxConnections(0);
		assertEquals(0, off.getMaxConnections(), "0 still means no limit, even where the default is above 0");
		for (int i = 0; i < 50; i++) {
			assertTrue(off.tryAcquireConnection());
		}
	}

	@Test
	public void thePropertyBeatsTheDefault() {
		String key = Limited.class.getName() + "." + AbstractCoreServer.PROPERTY_MAX_CONNECTIONS;
		System.setProperty(key, "7");
		try {
			assertEquals(7, new Limited().getMaxConnections());
		} finally {
			System.clearProperty(key);
		}
	}
}
