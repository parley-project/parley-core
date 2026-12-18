package us.bringardner.parley.core.setting;

/**
 * The names of the groups that settings every server has belong to, so each one says them the same way. A server
 * type with settings of its own names its own groups.
 *
 * @see SettingDescriptor#getSection()
 * @since 2.0.1
 */
public final class SettingSections {

	/** The port, where to listen and the buffers of the connections */
	public static final String PORTS = "Ports";

	/** Use TLS and the key store that holds the certificate */
	public static final String TLS = "TLS";

	/** Who may connect and how many at once */
	public static final String CONNECTIONS = "Who may connect";

	/** How long a login may take, what a failed one costs, and the ban of an address that keeps failing */
	public static final String LOGINS = "Logins";

	/** How long a connection may be quiet or slow */
	public static final String TIMEOUTS = "Timeouts and idle time";

	/** Options of the sockets and of the threads that serve them, for people who tune a server */
	public static final String SOCKETS = "Socket tuning";

	/** Where the server keeps its data and how it tells itself from the other servers that use it */
	public static final String STORAGE = "Data and storage";

	private SettingSections() {
	}
}
