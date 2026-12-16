package us.bringardner.parley.core.hub;

/** One frame a {@link HubDecoder} found: the message and how many bytes it used. */
public final class HubFrame {
	private final Object message;
	private final int consumed;

	/**
	 * @param message what the processor receives
	 * @param consumed how many bytes of the input the frame used (at least 1)
	 */
	public HubFrame(Object message, int consumed) {
		if (consumed < 1) {
			throw new IllegalArgumentException("consumed must be at least 1: " + consumed);
		}
		this.message = message;
		this.consumed = consumed;
	}

	public Object getMessage() {
		return message;
	}

	public int getConsumed() {
		return consumed;
	}
}
