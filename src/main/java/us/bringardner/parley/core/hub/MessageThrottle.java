package us.bringardner.parley.core.hub;

/**
 * Slows a peer that sends messages faster than a protocol allows, without losing one. IRC's flood control is the model (RFC
 * 2813 section 5.8): each message handled moves a timer on by the penalty, and while the timer is more than the limit ahead of
 * now the next message waits. It counts messages, not bytes. Used by {@link AbstractHubConnection}; see
 * {@link HubConnection#setInputThrottle(long, long)}.
 */
final class MessageThrottle {

	private final long penalty;
	private final long limit;
	private long timer;

	/**
	 * @param penaltyMillis how far each message moves the timer on, more than 0
	 * @param limitMillis how far ahead of now the timer may run, 0 or more (a burst of limit/penalty messages is not held)
	 */
	MessageThrottle(long penaltyMillis, long limitMillis) {
		if (penaltyMillis <= 0) {
			throw new IllegalArgumentException("The penalty must be more than 0: " + penaltyMillis);
		}
		if (limitMillis < 0) {
			throw new IllegalArgumentException("The limit can't be negative: " + limitMillis);
		}
		this.penalty = penaltyMillis;
		this.limit = limitMillis;
	}

	long getPenalty() {
		return penalty;
	}

	long getLimit() {
		return limit;
	}

	/**
	 * A message is ready to be handled.
	 *
	 * @return 0 if it may be handled now (it is counted), else how many milliseconds it has to wait (it is not counted yet)
	 */
	synchronized long admit(long nowMillis) {
		if (timer < nowMillis) {
			timer = nowMillis;
		}
		long ahead = timer - nowMillis;
		if (ahead > limit) {
			return ahead - limit;
		}
		timer += penalty;
		return 0;
	}
}
