# Changelog

## parley-core 2.0.0 (unreleased)

### Added (2026-12-22: sending without a copy)
- **`HubConnection.writeNoCopy(data, offset, length)`**: the array is handed over, so the connection can keep it until it
  is sent instead of copying it. The caller must not touch it afterwards. `write` is unchanged and still safe to reuse.
  A transport overrides `AbstractHubConnection.sendOwnedBytes` to skip its copy.

### Added (2026-12-22: a decoder says how long its messages can be)
- **`HubDecoder.getMaxMessageSize()`** and **`getBytesNeeded()`**, both default methods. A connection stopped reading for
  good once more than 256 KB of an incomplete message had arrived. It now keeps up to the decoder's maximum (256 KB
  unless the decoder says more), and a message longer than that is an error that closes the connection. A decoder that
  knows how many bytes it needs isn't called again until they have arrived.

### Fixed (2026-12-22: a hub connection's input buffer kept growing)
- `AbstractHubConnection` doubled its input buffer whenever new bytes reached its end, even with room at the front, so a
  connection that always had a little unread (a long upload) used far more memory than what was waiting. The room is now
  used again, and the buffer grows only when the waiting bytes need it.

### Fixed (2026-12-22: a hub connection could stop reading for good)
- `AbstractHubConnection` decided to pause or resume its transport under a lock but made the call outside it, so a reader
  that emptied the buffer at the wrong moment could have its resume run before the pause it answered. The transport then
  stayed paused and the connection hung, seen with large messages. The two calls are now made in the order decided.

### Added (2026-12-22: unread input, for a transport that starts TLS)

- **`AbstractHubConnection.takeUnreadInput()`** (protected): takes the bytes that arrived and nothing has read, so a transport can give a TLS handshake that came early to TLS.

### Added (2026-12-21: a read timeout on a hub connection's stream)

- **`HubConnection.setReadTimeout(millis)`** (`getReadTimeout()`): a read of `getInputStream()` that waits this long throws `SocketTimeoutException`, as a socket's does; the stream carries on. 0, the default, waits as long as it takes. Whoever implements `HubConnection` other than through `AbstractHubConnection` adds the two methods.

### Added (2026-12-20: a setting that needs a restart)

- **`SettingDescriptor.isRestartNeeded()`** (`Builder.restartNeeded(boolean)`, false by default) says that a new value takes effect only when the object is restarted: the value is accepted and kept, and the object goes on with the old one until then. `withKey` keeps it.

### Added (2026-12-20: a descriptor under another name)

- **`SettingDescriptor.withKey(String)`** returns the same setting under another name. An object that lists the settings of the objects inside it (a server and its listeners) uses it to put the part's name in the key; the setter and getter still reach the part, so applying a value changes it.

### Changed (2026-12-18: PrivateKeys moves to parley-net)

- **`PrivateKeys` is no longer in parley-core**: it is `us.bringardner.parley.net.security.PrivateKeys` in parley-net, where it reads and writes key files through a `FileSource` (parley-core has none, and parley-files, which has it, depends on parley-core). `Pem`, `Der` and `Ec` stay here. Code that used `PrivateKeys` imports the new class and gives `load`, `writePrivateFile` and `exposure` a `FileSource` in place of a `File`.

### Added (2026-12-16: a setting that is a list of records)

- **`SettingType.RECORDS`** is for a setting that comes in repeating groups, such as the servers a server may link to. Its descriptor gives the fields of one record with `Builder.fields(...)` (`getFields()`): each field is a descriptor (key, label, type, default, required, allowed values, range) with no setter or getter, the first is the record's name, and a field can't be a list of records. The value is written like `name=a,host=x,port=6697;name=b,host=y`: records separated by `;`, fields as `name=value` separated by `,`. **`Records`** reads and writes it (`parse`, `format`, `isRecords`): a name or value may not hold a comma, a semicolon or a line break. `check` tests every record: an unknown field, a missing required field, a name used twice (in any case), and each field's own type, range and allowed words, saying which record. A value with no `=` is an older form that the object reads and checks itself.

### Added (2026-12-14: ExpiringCache tells a listener when an answer leaves)

- **`ExpiringCacheListener`** has one method for each way an answer leaves an `ExpiringCache`: `expired` (found to have run out of
  time when its key is asked for or removed, since nothing runs in the background), `evicted` (pushed out because the cache was
  full) and `removed` (forgotten by `remove(key)`). **`ExpiringCacheAdapter`** implements all three with empty bodies, so an owner
  overrides only the ones it wants. The listener is given with the new constructor
  `ExpiringCache(maxEntries, nanoClock, listener)`; the existing constructors and the cache's behavior without a listener are
  unchanged. `clear()` and a `put` over an existing answer are not reported, because the owner makes those calls itself, and a kept
  failure holds no answer and is not reported. The cache collects the answers that are leaving while it holds its lock, lets the
  lock go, and then calls the listener on the thread that caused the removal, so a slow listener never blocks other users of the
  cache and may call the cache itself. A listener that throws a `RuntimeException` is logged and the cache goes on.

### Changed (2026-12-13: connectTimeout covers the host name look up, and every address is tried)

- **`SocketClient.getSocket` keeps the promise of `connectTimeout`.** Before, the setting started only after the host name had
  been looked up, and the look up has no limit of its own (it lasts as long as the system's name server settings allow), so a slow
  name server made the call take far longer than the setting. Now the look up and every connection attempt share one budget of
  `connectTimeout`, and the call fails with a `SocketTimeoutException` when it runs out. The look up runs on a helper thread (at
  most 32 at once in the JVM, from `NamedExecutors.cached`), and when it times out it carries on in the background until the name
  servers answer or give up, since Java cannot cancel it; when 32 are already waiting the next call fails at once and says so.
  A host given as an IP address is not looked up and uses no helper thread. `connectTimeout=0` keeps no limit: the look up runs on
  the calling thread and each address is tried with no time limit. Override the new `protected InetAddress[] resolve(String host)`
  to look names up another way.
- **A name with several addresses is tried address by address.** Until now only the first address was tried, so a host whose
  first address (an IPv6 one, say) was down failed even when its others worked. The addresses are tried in the order the look up
  gives them, each attempt gets an equal share of the time that is left, and when all fail the first failure (the preferred
  address's, which is what a caller got before) is thrown with the later ones attached as suppressed exceptions. The socket still carries the host name it was asked for, so the TLS host name
  check and SNI are as before. A custom socket factory that can only connect with `createSocket(host, port)` is unchanged and still
  has no limit.

### Added (2026-12-13: NamedExecutors has bounded forms)

- **`NamedExecutors.cached(name, maxThreads)`** and **`NamedExecutors.fixed(name, threads, idle, maxQueued)`** make an executor
  with a limit. The first makes a thread for a task when none is free, up to `maxThreads`, and has no queue; the second runs
  `threads` tasks and lets `maxQueued` wait. A task that arrives when the executor is full is refused with a
  `RejectedExecutionException` thrown to the thread that submits it, so a server can answer "busy" and close the connection,
  and `setRejectedExecutionHandler` on the returned `ThreadPoolExecutor` changes that. The existing `cached(name)`,
  `fixed(name, threads)` and `fixed(name, threads, idle)` are unchanged and have no limit (a burst makes a thread for each task;
  tasks that arrive faster than they finish queue without end), which their Javadoc now says, with a pointer to the bounded forms.

### Changed (2026-12-13: ExpiringCache loads each key once at a time, and can keep a failure)

- **One load per key.** When several threads miss on the same key together through `ExpiringCache.get(key, foundNanos, noneNanos,
  loader)` (or its other forms), the first runs the loader and the others wait for its answer, so a popular key that expires under
  load asks the source once, not once per thread. Until now each thread loaded it and the later put won. The waiting threads get the
  same answer, or the same exception if the loader throws. Different keys still load in parallel. A waiter that is interrupted stops
  waiting and loads the key itself (its interrupt stays set), and when the thread that was loading is interrupted the waiters do
  not inherit that: one of them loads the key again. The loader still runs outside the lock, and `clear()` still means an answer
  read before it is not kept (the waiters get that answer, as the loading thread does).
- **`failureNanos`.** New forms `get(key, foundNanos, noneNanos, failureNanos, loader)` and `get(key, foundNanos, noneNanos,
  failureNanos, loader, none)` keep an `Exception` the loader throws for `failureNanos`: until then every caller for the key gets
  that same exception object, with its original stack trace, and the source is not asked, so callers do not each wait out the
  timeout of a source that is down. The existing forms use 0, which keeps nothing, so a caller that does not opt in behaves as
  before. An `Error`, an `InterruptedException` and a failure that arrives after a `clear()` are never kept. A failure served
  from the cache counts as a hit; `get(key)` does not return one, and it is not "there is none".

### Changed (2026-12-13: loginTimeLimit defaults to 2 minutes)

- **`loginTimeLimit`** now defaults to 2 minutes (`DEFAULT_LOGIN_TIME_LIMIT` is 120000 ms, it was 0, no limit). The read timeout
  restarts with every byte a client sends, so before this a client that sent a byte now and then could hold a connection for ever
  without logging in. A server whose protocol needs another time still overrides `getDefaultLoginTimeLimit()` (SSH did already), and
  `loginTimeLimit=0` keeps the old behavior of no limit. It applies only where a login is required and the server applies it
  (parley-net's servers); a server with no login is not affected.

### Added (2026-12-13: writeTimeout, a write that makes no progress is cut off)

- **`writeTimeout`** (default `1m`, `0` turns it off) is a setting of every server (`AbstractCoreServer`) and client
  (`SocketClient`), described like the others. A Java socket has one timeout, and it covers reads and accepts only: a write to a
  peer that stops reading held the writing thread until TCP gave up, which can be a very long time and is the same for a
  `SSLSocket`. `guardWrites(socket, out)` (on `AbstractCoreServer`, `SocketClient` and `SocketOptions.guard`) returns a
  `WriteTimeoutOutputStream` that writes in 16 KB pieces, and a single shared watchdog thread (`parley-write-watchdog`, started
  when a stream is guarded and ended when none are left) closes the socket when one piece has not been accepted in time. The
  blocked write then fails with a `SocketTimeoutException` that says the peer is not reading. The socket is closed with a linger of
  0 on a short-lived thread, because closing a TLS socket whose write is blocked would otherwise wait for that write. It protects
  nothing until a server or client calls `guardWrites` on the stream it writes to; `getSocketTimeout`'s Javadoc no longer claims to
  limit writes. (Closing a blocked secure socket this way was checked on JDK 21 only.)

### Added (2026-12-13: reloadKeyStore, renew a certificate without restarting)

- **`SecureBaseObject.reloadKeyStore()`** reads the key store again and the next TLS handshake uses its keys, including on a
  listening secure socket, so a renewed certificate needs no restart and no connection is dropped. The keys are served through a
  delegating key manager (`ReloadableKeyManager`); nothing runs in the background and nothing watches the file, the application
  calls it (from an admin action, a signal handler or a timer of its own). It returns `true` when the keys now in use differ from the
  ones before and `false` when the key store has the same certificates. A key store that can't be read (wrong password, file gone,
  no keys where there were keys) leaves the keys in use, logs a WARN with the cause (never the password) and throws an
  `IOException`. Each successful reload is logged at INFO. It throws `IllegalStateException` when there is nothing to reload: the
  key store name or password is not set, or the key managers or `SSLContext` were given with `setKeyManagers` or `setSSLContext`.
  Connections already open keep the keys they were made with.

### Fixed (2026-12-13: a server's listening socket is closed however its thread ends)

- **`BaseThread.afterRun()`** is a new hook that runs when `run()` returns or throws, before `isRunning()` goes false (if both
  throw, the hook's exception is attached to the first as suppressed). `AbstractCoreServer` overrides it to close the listening
  socket, so an `Error` that ends the accept loop no longer leaves a port that is open and accepts nothing. A subclass that
  overrides `afterRun()` should call `super.afterRun()`.

### Changed (2026-12-13: a server with TLS set up must have a usable key store when it starts)

- **A server that is secure, has `requireTls` on, or has a key store name or password set refuses to start when the key store
  can't be used.** `checkSettings` adds a problem that names the setting and the cause (file not found, wrong password, no keys),
  so it is reported with the other problems and the server doesn't start. Before, such a server started and quietly offered no
  TLS (or failed every handshake). A server with none of these settings starts as before and just doesn't offer TLS, so check a
  deployment's key store settings before you upgrade. `SecureBaseObject` has `getTlsProblem()` (why TLS can't be offered, never
  showing the password) and `isKeyStoreConfigured()`, and `isTlsAvailable()` now logs the cause at WARN when a key store was
  configured but doesn't work (it logged at debug, which nobody sees at the default level).

### Added (2026-12-12: ExpiringCache, a shared bounded cache with a lifetime for each answer)

- **`us.bringardner.parley.core.cache.ExpiringCache<K, V>`** keeps answers for a time of their own, holds at most `maxEntries`
  and pushes out the one used least recently, so the caches that were written by hand in each module can share one tested
  behavior. "There is none" (a null value) is an answer and is kept like any other, so a lookup that found nothing is not repeated
  until its time runs out. The read helper `get(key, foundNanos, noneNanos, loader)` asks the cache, runs the loader outside the
  lock on a miss, keeps what it returns, and keeps nothing when it throws; a second form takes a predicate for a "none" that is not
  null (an empty set). `clear()` starts a new generation, and an answer that was read before the clear is not kept, so a change
  made while a read was on its way back cannot bring back what it replaced. Lifetimes use `System.nanoTime` (or a clock given to
  the constructor, for tests), so a change to the system time does not shift them; `FOREVER_NANOS` is a lifetime for a cache
  that is bounded only by size. `stats()` gives the hits, misses (an expired answer is a miss) and evictions, counted inside the
  cache's lock at no measurable cost, with the size and `maxEntries`. A null key is refused. It needs nothing outside the JDK and
  runs on Java 11. No existing cache has moved onto it yet.

### Added (2026-12-02: requireTls is a setting of every server)

- **`requireTls`** (true or false, default false): refuse logins on a connection that is not using TLS. `isRequireTls()` reads the
  property under the server's prefix when `setRequireTls` has not been called, and `AbstractCoreServer` describes it
  (`SecureBaseObject.PROPERTY_REQUIRE_TLS`), so every server reports, checks and applies it the same way.

### Added (2026-12-01: BuildInfo, the commit and version a jar was built from)

- **`BuildInfo` reports where a Parley jar was built from.** parley-parent's build now writes
  `META-INF/parley/build-info/<artifactId>.properties` into every jar module: the commit (full and abbreviated), the
  project version, the commit time, the build time (UTC) and whether the working tree had changes that were not committed.
  `BuildInfo.of("parley-fsh").getSummary()` is the line a program prints for `--version` or at start up, for example
  `parley-core 2.0.1-SNAPSHOT (28bd5da, built 2026-12-01T18:38:46Z)` (`-dirty` after the commit when it had changes).
  `BuildInfo.all()` lists every Parley jar on the class path, each with its own commit and the jar it came from, and a
  module that is on the class path twice is listed twice, which is how a deployment that mixes jars shows. `java -cp 'lib/*'
  us.bringardner.parley.core.BuildInfo` prints that list. A jar built without a `.git` directory, or before this, has no
  file: it is not `isKnown()` and its values are `unknown`. A GraalVM native image cannot list a directory, so `all()` finds
  nothing there and `of(artifactId)` is the way to ask; the native-image resource configuration must include the files.
  `BuildInfo.versionReport(artifactId)` is what a program prints for `--version`: its own line, then one indented line for every
  other Parley jar (with the jar's name after the line of a module that is there twice), and `getDetail()` is the commit
  and build time alone, for a window that shows the version on a line of its own.

### Added (2026-11-30: environment variables give settings their values)

- **`BaseObject.getProperty` reads an environment variable first.** The variable is named after the setting: the dots
  become underscores and the letters upper case, so `parley.smtp.port` is `PARLEY_SMTP_PORT`
  (`BaseObject.environmentName(name)` gives the name). The order is now: environment variable, system property
  (`-D`), settings added with `addSettings`, the class's properties files, the default in code. A secret or a path can be
  given without writing it in a file or on a command line. Only a name with a dot has a variable (a name like `port` is never read from `PORT`; `environmentName` returns null for it). An underscore already in a setting's name is left as it is, so
  such a name can clash with another. The environment is read once, when `BaseObject` is loaded.

### Changed (2026-11-27: BaseObject logs through System.Logger only)

- **`ILogger` is gone, and so are `SystemLogger` and `ParleyLogger`** (`ParleyLogger` is in parley-logging). `BaseObject`
  writes to a `System.Logger` (`getLogger()` returns one; `setLogger(System.Logger)` replaces it) and has no log level of
  its own: what is written is decided by the logging system behind System.Logger (java.util.logging unless the
  application installs another, for example parley-logging, log4j-jpl or slf4j-jdk-platform-logging).
- **Removed from `BaseObject`:** the `parley.logger` setting (`PROPERTY_LOGGER`, `getLoggerClass()`), the
  `parley.log.level` settings (`PROPERTY_LOG_LEVEL`, `applyLogLevelSetting()`, `levelName(String)`) and
  `getLogger(String)` returning an `ILogger`; `getLogger(String)` now returns a `System.Logger`. `AbstractCoreServer` no
  longer applies log levels from its settings file. **`LogLevel` is removed** (it was only the level type of `ILogger`).
- The logger benchmarks (JMH) and their `benchmark` Maven profile moved out with `ParleyLogger`: parley-logging has its own.

### Added (2026-11-23: settings the servers of a protocol share)

- **`isSupportPrefixProperty` and `setSupportPrefixProperty` are removed.** An empty prefix does the same: an object whose
  settings have no prefix calls `setPropertyPrefix("")`, and `getPropertyPrefix()` is then `""` (it was `null`).
- **`setPropertyPrefix` and `setPropertyPrefixes` are `public`** (they were `protected`), so the code that makes an
  object can set where its settings are read from. A class that overrides `setPropertyPrefix` must now make the
  override `public`.

- **`getInheritedProperty(name)`** finds a setting that the servers of a protocol can share (ftp and ftps, say): the
  first value found for `prefix.name`, trying the prefixes given with **`setPropertyPrefixes(...)`** (most specific
  first, for example `parley.mail.ftps`, `parley.mail.ftp`, `parley.mail`). Each name is looked up completely before the
  next, so the more specific prefix wins wherever its value comes from. A class asks for this setting by setting, so a
  setting that has to differ from one server to the next (a port) is read as before with `propertyName` and never
  falls back. Nothing else is searched (no class name, no name without a prefix). **`getInheritedPropertyName(name)`**
  gives the full name the value came from, so a server can log it. An object with one prefix works as it did.

### Added (2026-11-23: a properties file can include another)

- **`parley.include=name` in a properties file** reads the file it names where the setting stands, so the settings
  after it override the included file and the ones before it are overridden by it. `BaseObject.getProperty` reads
  it, so every class that reads its settings through BaseObject has it. The name may have `${name}` variables (the
  settings read so far, then the system properties; `${env.NAME}` is an environment variable). The file is found next
  to the file that names it on the class path, or by an **`IncludeResolver`** listed as a service
  (`META-INF/services`), so a module that can open some kind of file (a FileSource, say) gives the include
  those files without parley-core knowing about them. A file that is not found, a variable without a value and
  files that include each other are an `IllegalStateException`; the include setting is not one of the settings.

### Added (2026-11-21: named executors, To-Do 19.7)

- **`NamedExecutors`**: the executors and threads Parley code needs, made with a `NamedThreadFactory`
  (named daemon threads): `singleThread`, `singleThreadScheduled`, `cached`, `fixed(name, threads)`,
  `fixed(name, threads, idle)` (idle threads end), `newThread` and `start`. Code in Parley makes its
  threads here, not with `new Thread` or the bare `java.util.concurrent.Executors`.

### Added (2026-11-11: an ID for the work a thread does, To-Do 19.7)

- **`LogContext`**: the ID of the work the current thread is doing (a server's session, say).
  `BaseObject` puts it in front of every message logged on the thread (`[pop3-4127] message`),
  whichever object logs it, so one session can be followed through a log. `LogContext.enter(id)`
  sets it until the returned scope is closed; `LogContext.wrap(task)` carries it to another thread.
- **`BaseThread.setLogContext(String)`**: the thread runs with that ID. **`BaseObject.getLogContext()`**
  (protected, null by default) is an object's own ID, used when the thread has none.

### Changed (2026-11-10: logging through System.Logger, To-Do 19.5)

- **Parley logs through the JDK's `System.Logger`**: `BaseObject`'s `logDebug`, `logInfo`, `logWarn`
  and `logError` write to the `System.Logger` of the object's logger name, so the application decides
  what writes the messages (java.util.logging unless it installs a `System.LoggerFinder`).
- **Removed**: `ILogger`, `JulLogger`, `Log4JLogger`, `SystemLogger`, the `parley.core.logger` setting,
  and `BaseObject`'s `getLogger()`, `getLogger(String)`, `setLogger`, `findLogger`, `getLoggerClass`
  and `clearLoggerCache`. `ParleyLogger` moved to the new module parley-logging
  (`us.bringardner.parley.logging`), with a `System.LoggerFinder` that applications include.
- **Per-object levels**: `BaseObject.setLogLevel(LogLevel)` and `getLogLevel()` replace
  `getLogger().setLevel/getLevel`; one server's level no longer changes every server of its class.
  The levels are the new enum `LogLevel` (was `ILogger.Level`).
- **`parley.log.level` moved into `BaseObject`**: an object without a level of its own uses the
  nearest `parley.log.level.<name>` setting (read with `getProperty`, so from its configuration when
  it has one); with none, nothing is held back and the `System.Logger` decides.
  `BaseObject.refreshLogLevels()` reads the settings again; `levelName(name)` moved from ParleyLogger.
- **`getLoggerName()`** (protected) names an object's logger; `LogHelper` overrides it.
- log4j is no longer a test dependency.

### Changed (2026-11-09: default log level WARN, To-Do 19)

- **ParleyLogger's default level is WARN** (was ERROR). Parley's lock services and other classes that
  logged through java.util.logging, whose default showed warnings, now log through ILogger; with
  ERROR as the default their warnings (a lost lease, a damaged queue file) would have gone unseen.
  Set `parley.log.level=ERROR` for the old behavior.

### Added (2026-11-08: System.Logger, To-Do 19.3)

- **`SystemLogger`**: an `ILogger` that writes to the JDK's `System.Logger`, chosen with
  `parley.core.logger=us.bringardner.parley.core.SystemLogger` (never on its own). An application on
  SLF4J/Logback or log4j adds that library's `System.Logger` provider and gets Parley's messages
  directly. `setLevel` sets a level of its own in front of the logging system's, since `System.Logger`
  can't set one; the logging system may report `SystemLogger` or `BaseObject` as a message's source.

### Added (2026-11-07: shared wildcard matching)

- **`util.Wildcards`**: `*` and `?` patterns, the whole text matching. `matches(pattern, text)` compares exactly;
  `matches(pattern, text, escapes, folding)` lets `\` escape `*`, `?` and `\`, and compares characters through a
  `Wildcards.CaseFolding` (`EXACT`, `ASCII`, or the protocol's own, such as IRC's case mapping).
  `hasWildcards(pattern, escapes)`.

### Changed (2026-11-02: durations and log settings, To-Do 2.19)

- **Durations with units**: every length of time is a whole number with `ms`, `s`, `m`, `h` or `d` (`30s`,
  `5m`), a bare number being milliseconds. `BaseObject.getDuration(name, default)` and
  `getDurations(name, default...)` (a list, `1m,5m,1h`), and `util.Durations` to parse and format them.
  parley-core's own times read this way: `acceptTimeout`, `socketTimeout`, `connectTimeout`,
  `loginFailureDelay`, `loginTimeLimit` and `soLinger`. A bare number is in the setting's own unit,
  milliseconds for all of them except **`soLinger`, whose bare number is seconds**, the unit
  `Socket.setSoLinger` takes, so 1.x's `soLinger=10` still means 10 seconds (`10s` works too).
  `Durations.parse(text, unit)` and `getDuration(name, default, unit)` read such a setting. `soLinger` is at most 600 seconds (`SocketOptions.MAX_SO_LINGER`); a file with more is reported and
  the default 10 is used. `Durations.toInt(long)` clamps any count to an int.
- **The log settings are `parley.log.*`**: `parley.log.level` (all loggers), `parley.log.level.<name>` (one
  logger, or every logger under a name, the nearest one set winning; a logger's name here is its name without
  `us.bringardner.parley.`, so `parley.log.level.pop3`), `parley.log.file`, `parley.log.fileMaxSize`,
  `parley.log.fileCount` and `parley.log.flushInterval` (a duration). 1.x's `logLevel`, `<logger>.logLevel`,
  `logFile`, `logFileMaxSize`, `logFileCount` and `logFlushInterval` are no longer read.

### Changed (2026-10-26: each server alone, shared assets carry their own settings)

- **An object can have settings of its own** (`BaseObject.setConfiguration`, `getConfiguration`,
  `useConfigurationOf`, and `makeWith(configuration, make)` for what a constructor reads): `getProperty` then
  reads the configuration, with the class files as defaults, and not the system properties, so two servers in
  one JVM can have different values for one name. An object without one reads the system properties as before.

### Changed (needs a configuration change)

- **`getProperty(name)` looks up exactly the name it is given**: the system property, then the properties
  files of the class and its super classes. It no longer adds the object's prefix or class names to the name,
  and no longer falls back to the name alone. A class whose settings share a prefix builds the full name with
  the new `propertyName(name)` (prefix, a dot and the name): `AbstractCoreServer`, `SecureBaseObject`,
  `SocketClient` and `SocketOptions` read `<prefix>.port`, `<prefix>.keyStoreName` ... that way, so `-Dport=...`
  no longer applies to every server. `ParleyLogger` reads `logLevel`, `<logger name>.logLevel`, `logFile` ...
  by those names only (`us.bringardner.parley.core.ParleyLogger.logFile` is no longer read).
- **Property names are lowerCamel** (Parley 2.0.0 renamed every property; the old names are no longer read).
  The server, socket and key store settings read with an object's prefix: `Port` is `port`, `BindAddress`
  `bindAddress`, `Backlog` `backlog`, `AcceptTimeout` `acceptTimeout`, `SocketTimeout` `socketTimeout`,
  `IsSoLinger` / `SoLinger` `isSoLinger` / `soLinger`, `KeepAlive` `keepAlive`, `TcpNoDelay` `tcpNoDelay`,
  `MaxConnections` `maxConnections`, `MaxConnectionsPerClient` `maxConnectionsPerClient`, `AllowedClients`
  `allowedClients`, `LoginFailureDelay` `loginFailureDelay`, `MaxLoginAttempts` `maxLoginAttempts`,
  `LoginTimeLimit` `loginTimeLimit`, `ConnectTimeout` `connectTimeout`, `VerifyHostname` `verifyHostname`,
  `KeyStoreName` `keyStoreName`, `KeyStorePassword` `keyStorePassword`, `KeyStoreType` `keyStoreType`,
  `Algorithm` `algorithm`, `Protocol` `protocol`.
- Logging: `LogLevel` is `logLevel` (and `<logger name>.logLevel`), `LogFile` `logFile`, `LogFileMaxSize`
  `logFileMaxSize`, `LogFileCount` `logFileCount`, `LogFlushInterval` `logFlushInterval`; the logger class is
  named by `parley.core.logger` (was `ILogger`).
- `us.bringardner.parley.core.virtualThreads` is `parley.core.virtualThreads`; `ForceTlsVersion` is
  `parley.core.forceTlsVersion`.
- `BaseObject.getPropertyPrefix()` is public (servers expose their prefix through `IServer`).

### Added

- **The settings this module reads are listed** in `META-INF/parley/settings.list`, so a Parley server's
  start-up check (parley-net's `KnownSettings`, To-Do 2.16) knows them and warns only about a setting
  nothing reads. parley-net's KnownSettingsTest checks the list has every name the code here spells out.
- **Plugins** (`us.bringardner.parley.plugin`): `Plugins.load(app, restricted)` loads the jars in an
  application's plugin folders (system before user, application's own before shared; settings
  `parley.plugins.systemRoot`, `parley.plugins.userRoot`, `parley.plugins.path` and
  `parley.<app>.plugins.path`, which an administrator sets in `/etc/parley/parley.properties` or
  `$PARLEY_CONF`) into one class loader, checks `Parley-Plugin-Api`, registers JDBC drivers, and
  reports what it loaded, skipped and shadowed (`PluginReport`). `Plugins.providers(type, onError)`
  and `Plugins.onLoad(listener)`.

### Fixed

- `SocketClient.getSocket()` keeps the connect timeout when a custom `getSocketFactory()` is a TLS factory that
  can't create unconnected sockets: it connects a plain socket with the timeout and the factory puts TLS on it.
  Before, it fell back to `createSocket(host, port)`, which can hang for as long as the operating system allows.
  Other such factories still connect with `createSocket(host, port)` (no timeout), as the javadoc now says.

## parley-core 1.1.0 (unreleased)

No changes yet.

## parley-core 1.0.0 (2026-10-16)

BjlCore is now **parley-core**, part of the Parley library family. It continues from BjlCore 1.3.0
(see [BjlCore history](#bjlcore-history)); the changes since then are below, with the renames first.

### Changed (needs a code change)

- Maven coordinates: `us.bringardner:bjl_core` is now `us.bringardner.parley:parley-core`.
- Packages: `us.bringardner.core` (and `.swing`, `.util`) is now `us.bringardner.parley.core`.
- Module name (`Automatic-Module-Name`): `us.bringardner.core` is now `us.bringardner.parley.core`.
- The Swing components (`DatePanel`, `DayPanel`, `TimePanel`, `Clock`, `DateDialog`, `TimeDialog`,
  `DateAndTimeDialog`, `DateTimeCombo`, `ICalendarDialog`) moved to a separate library outside
  Parley, `us.bringardner:bringardner-swing-widgets`, package `us.bringardner.swing.datetime`. parley-core
  no longer uses Swing or AWT.
- `BjlLogger` is now `ParleyLogger`.
- Property names that start with a class name change with the package, for example
  `us.bringardner.core.BjlLogger.LogLevel` is now `us.bringardner.parley.core.ParleyLogger.LogLevel`
  and `us.bringardner.core.virtualThreads` is now `us.bringardner.parley.core.virtualThreads`.


### Fixed

- `SecureBaseObject.getSSLContext()` could return null when a setter (`setTrustManagers`, say) ran while
  the context was being built: the setter waited for the build, then cleared the cached context before the
  getter returned it. `getKeyManagers()`, `getKeyManagerFactory()`, `getKeyStore()`,
  `SocketClient.getSocketFactory()` and `AbstractCoreServer.getServerSocketFactory()` had the same race.
  They now return the value they built or found. `testSetterDuringBuildIsNotLost` failed about half the
  time because of this.
- `SecureBaseObject.getKeyManagers()` left the key store password in a `char[]` that was never cleared.
  It is now cleared once the key store is loaded and the key managers are made, or loading fails.
- When `KeyStorePassword` or `KeyStoreName` wasn't set, every call to `getKeyStorePassword()` or
  `getKeyStoreFileName()` looked the property up again (taking the object's lock) and logged it again
  at debug level. Each is now looked up once.

### Changed (may need a code change)

- A `KeyStorePassword` or `KeyStoreName` property that wasn't set when it was first needed is not looked
  for again, so setting it later (as a system property, say) has no effect on that object. Call
  `setKeyStorePassword` / `setKeyStoreFileName`; setting null looks the property up again.
- Properties files of the same name in more than one place on the class path are now merged: the first on
  the class path wins for each key and later ones fill in the rest. Before, only the first file was read and
  the others were hidden, so overriding one value meant copying the whole file.
- `getProperty`: a property set for a super class now also applies to its sub classes, both as a system
  property (`-Dcom.example.Base.timeout=5`) and as a prefixed key in the super class's properties file
  (`com.example.Base.timeout = 5`). Before, the prefix was always the object's own class name, so these
  were only seen by the super class itself. The object's own prefix is still looked up first.

### Added

- `Base32Hex` (RFC 4648 base32 with the extended hex alphabet) and `RenamedProperty` (read a renamed
  system property, warning once about the old name), moved from parley-dns.
- `Ec`: elliptic curve helpers shared by parley-ssh and parley-dns: the on-curve check for points
  from outside (`checkOnCurve`), SEC1 uncompressed and raw x||y point encodings (decoding checks the
  point), and ECDSA signatures between the JDK's DER form, (r, s) and r||s (DNSSEC), with strict,
  bounds-checked DER parsing.
- `PrivateKeys.exposure(File)`: says whether a private key file can be read by its group or by
  everyone.
- Limits per client for every server: `MaxConnectionsPerClient` (`tryAcquireClient` /
  `releaseClient`, and `tryAcquireConnection(InetAddress)` / `releaseConnection(InetAddress)` for both
  limits at once) so one host can't take every place under `MaxConnections`, and `AllowedClients`
  (`isClientAllowed`), an `AddressMatcher` list of the client addresses allowed to connect. Both
  default to no limit, so nothing changes unless they are set. Servers built on parley-net use them.
- `TlsSockets.configureClient(SSLEngine, host, verifyHostname)` and
  `TlsSockets.clientEngine(ctx, host, port, verifyHostname)`: the same client settings (SNI, host
  name check) for non-blocking connections that use an SSLEngine instead of an SSLSocket, used by the
  Parley NIO framework.
- `util.Hex`: hex encoding (lower or upper case, optional separator such as `:` for fingerprints)
  and decoding. `java.util.HexFormat` needs Java 17; this replaces `String.format("%02x")` loops in
  the DNS, mail, SFTP and NIO framework code.
- `NamedThreadFactory`: named daemon threads for executors (`name`, `name-2` ..., or
  `NamedThreadFactory.numbered("prefix")` for `prefix1`, `prefix2` ...), optionally non-daemon or
  virtual (Java 21+). Replaces hand-written thread factories in the DNS, mail and NIO framework code.
- Properties files can be put in `META-INF/parley/<fully qualified class name>.properties`. A file in a
  package of a named module is encapsulated and was silently not found by `BaseObject` (unless the
  module opened the package to it); this location never is.
- The properties file of a super class in another module is now found when the object's class is in a
  different module of the same class loader (before, only a different class loader was checked).
- README: the Properties section now explains the search order with examples, the module path, and caching.
- `ParleyLogger` property `LogFlushInterval` (milliseconds, default 0): write the log file on a timer
  instead of after every entry. About ten times cheaper per entry for a busy logger; the last entries
  can be lost if the JVM is killed (they are written at a normal exit and by `closeLogFiles()`).

### Performance

- Property lookups don't allocate: the strings that depend only on the class (file names, cache keys,
  `className.` prefixes) are worked out once per class. On a three level class a plain system property
  hit takes 29 ns (30 ns in BjlCore 1.3.0), a hit in a super class's file 75 ns (134 ns) and a miss
  78 ns (224 ns), with no allocation.
- `ParleyLogger` builds the time stamp from a per second cached "MM-dd-yyyy HH:mm:ss" and writes the
  entry with a `StringBuilder`; an entry to a file takes about 15% less time and 30% less allocation.
- Loading an EC private key that has no public key in the file (OpenSSL's PKCS#8 output, for example)
  takes about 2.5 ms instead of 12 ms: the public key is worked out with Jacobian coordinates, one
  modular inverse instead of hundreds. `PrivateKeys.multiply` gives the same points, checked against the
  JDK's own public keys for P-256, P-384 and P-521.
- `AddressMatcher.parse` and `isAddressLiteral` no longer compile a regular expression for every
  entry: 6 times faster and 14 times less allocation. The accepted syntax is unchanged.

### Removed

- `LruMap`, `SearchableClassLoader` and `ThreadSafeDateFormat` (use `java.time.format.DateTimeFormatter`).
  Nothing in the Parley libraries used them.
- Compatibility members that BjlCore kept for older code: `BaseThread.DEFAULT_ERROR_SLEEP_TIME`,
  `getErrorSleepTime()` / `setErrorSleepTime(int)`, `SecureBaseObject.init()` and `ParleyLogger.format`.
  `BaseThread.isStopOnError()` / `setStopOnError(boolean)` stay and are no longer deprecated.

## BjlCore history

Releases made before the library became parley-core, as `us.bringardner:bjl_core` (BjlCore).

## 1.3.0

### Added

- `util.AddressMatcher`: lists of IP addresses and networks (CIDR) for allow lists, moved here from
  bjl_dns so other projects can use it (bjl_email's relay networks do). Only address literals are
  accepted, never a host name, so parsing never does a DNS lookup: IPv4 is parsed here, because
  `InetAddress.getByName` looks an invalid literal such as `1.2.3.999` up as a host name. A prefix
  length must fit the address (0-32, 0-128). Also `isAddressLiteral(String)` and `and(AddressMatcher)`.
- `util.TlsSockets`: `layer()` puts TLS on a connected socket (STARTTLS, FTP's AUTH TLS),
  `configureClient()` sets SNI and the HTTPS host name check on a client `SSLSocket`, and
  `hostnameVerifying()` wraps a socket factory so its sockets check the host name. bjl_email,
  bjl_net_framework and bjl_net_ftp each had their own version (bjl_net_ftp's had no host name check).
- `util.TrustAllCertificates`: the one, clearly named, trust manager that accepts every certificate,
  for opportunistic TLS and tests, with `trustManagers()` and `sslContext(protocol)`.
- `SocketClient.startTls(Socket, String)`: TLS on a connected socket with the client's `SSLContext`
  and host name check; the handshake is done and the socket closed if it fails.

## 1.2.0

### Fixed

- An `AbstractCoreServer` could not be started again after it stopped: `getServerSocket()` returned
  the cached socket even after it had been closed, so `accept()` failed. A closed socket is now replaced.
- `AbstractCoreServer.stop()` only set `stopping`, so the server kept running until `accept()` timed out
  (60 seconds by default). It now also closes the listening socket so `accept()` returns at once.
  Connections that were already accepted are not affected.
- `SocketClient.getSocket()` had no connect timeout, so an unreachable host blocked for as long as the
  operating system kept trying (about 75 seconds on macOS, minutes on Linux). It also left the socket
  open if `configure()` threw. The socket is now closed on any failure.
- A properties file for a class in another class loader (a plugin, say) was not found when the lookup
  was made by an object whose class can't see that loader, such as `new LogHelper(PluginClass.class)`
  or a `getPropertyClass()` override. If the file isn't found through the object's own class it is now
  also looked for through the class being searched.
- With only the log4j2 API on the class path (no log4j-core or other implementation), `BaseObject` still
  chose `Log4JLogger`. log4j2 then printed a warning, logged only errors to the console and ignored the
  `LogLevel` and `LogFile` properties. `BjlLogger` is now the default unless a log4j2 implementation is
  found, and log4j2 isn't started just to find out. Naming `Log4JLogger` in the `ILogger` property still
  uses it.
- `DayPanel` was wrong where the week starts on Monday (most of Europe): the month started on the 2nd,
  so the 1st was missing and clicking a day selected the next one. It now follows the locale's first
  day of the week, and the day names in the header come from the locale (`S M T W T F S` in the US,
  as before).
- `Clock` drew into a 1x image and copied it to the screen, so it was blurry on high resolution
  (Retina) displays, leaked a `Graphics2D` on every repaint, and threw a `NullPointerException` when
  painted before it was displayable or with no size. It now draws directly in `paintComponent`.
  Pressing the mouse on a clock before its first paint also threw a `NullPointerException`.
- With `Log4JLogger`, log4j layouts that show the caller (`%C`, `%M`, `%L`, `%l`) showed
  `Log4JLogger.invoke` for every message. They now show the code that logged, whether it called the
  logger directly or through `BaseObject.logError` (etc.), including the `Supplier` versions.
- A server could keep its port after it had stopped. If `stop()` was called before the run method
  asked for its socket (a `start()` followed at once by `stop()`, say), `getServerSocket()` opened a
  new socket that nothing closed. While the server thread is stopping it now throws a `SocketException`
  instead; once the thread has ended it works as before.
- A `BaseThread` whose run method threw could not be started again: `running` stayed true, so
  `start()` did nothing. `running` is now cleared when the run method ends, however it ends, and
  `start()` checks whether the thread is alive.
- `JulLogger` logged debug messages at `FINEST`, so with the java.util.logging level at `FINE` or
  `FINER`, `getLevel()` said `DEBUG` but debug messages weren't logged. They are now logged at `FINE`,
  and at `CONFIG` `getLevel()` says `INFO`.
- `JulLogger` reported `JulLogger.log` as the source class and method of every message. It now
  reports the code that logged, whether it called the logger directly or through `BaseObject.logError`
  (etc.), including the `Supplier` versions.
- `SearchableClassLoader.findTarget` followed symbolic links to directories without noticing it had been
  there before. A link back to a parent directory made it search the same files again and again; with
  two such links the search never finished. Each directory and jar is now searched once.
- `SocketClient.getSocket()` returned secure sockets before the TLS handshake, so a bad certificate,
  a host name that doesn't match it or a server that doesn't answer TLS failed on the caller's first
  read or write, and the socket was left for the caller to close. The handshake is now done in
  `getSocket()` (with the socket timeout), and the socket is closed if it fails.
- Changing a security setting on a `SecureBaseObject` (`setKeyStorePassword`, `setTrustManagers`,
  `setProtocol` ...) while another thread was in `getSSLContext()` could be lost: the context being
  built from the old settings was kept after the setter had cleared it, and used from then on. The
  setters (and `resetSecurityContext()`, also in `AbstractCoreServer` and `SocketClient`) are now
  synchronized like the getters, so a setter waits for a build in progress and then clears it.
- `SecureBaseObject.getSSLContext()` caught `Throwable`, so an `Error` such as `OutOfMemoryError` came
  back as an `IOException`. It now wraps only `GeneralSecurityException`, `IOException` and
  `RuntimeException`.
- The properties file cache was shared by every class loader, so in plugin or application server setups
  the first loader searched decided the result for all of them: a plugin's file could be returned for a
  class with the same name in another loader, or a cached "not found" could hide it. The cache is now
  kept per class loader, and doesn't keep a loader from being garbage collected.
- `BjlLogger` kept writing to its log file after another program (logrotate, say) had moved or deleted
  it, so new entries went to the moved file, or were lost, and the new file stayed empty. At most once a
  second a write now checks the file and starts a new one under the same name if it has gone. A file
  emptied in place (logrotate's `copytruncate`) is written to from its new end, and `LogFileMaxSize`
  counts from its new size; before, it was rotated much too soon.

### Performance

- `Log4JLogger` calls log4j through cached `MethodHandle`s instead of `Method.invoke`. A disabled
  `debug()` call (the most common kind) takes about half the time on Java 21 and two thirds on Java 11.
- `BjlLogger` writes a message and its stack trace to a log file in one write, instead of one write
  per line of the trace: logging an error with a stack trace takes about half the time.
- `SearchableClassLoader.findTarget` loaded every class it looked at, and they stayed loaded. It now
  reads the class file header (the class, super class and interfaces) and only loads classes that can
  match. Searching the log4j jars (about 1400 classes) for implementations of `Runnable` loaded 1683
  classes; it now loads 17 (115 to include indirect implementations). The results are the same.
  A class found twice is no longer checked with a linear search of the results.
- Looking up a property no longer takes a global lock: the properties file cache is a
  `ConcurrentHashMap` instead of an `LruMap`. A lookup takes about a third of the time with one
  thread, and much less than that when several threads look up properties at once.
- `DEFAULT_MAX_PROPERTIES` is 1000 (was 200), so an application with a few hundred `BaseObject`
  classes doesn't read the same properties files again and again. Over the limit, the files dropped
  from the cache are no longer the least recently used ones.
- `SearchableClassLoader` is registered as parallel capable, so threads loading different classes through
  it no longer wait for each other.

### BjlLogger log files

- New `LogFileMaxSize` and `LogFileCount` properties start a new log file when it reaches a size and
  keep a number of old ones (`app.log.1`, `app.log.2` ...). Off by default, so log files grow as before.
- A failure writing the log file (a full disk, say) was silently ignored and log entries were lost
  without any sign. It is now reported once on `System.err`, and again when writing works again.
- New `BjlLogger.closeLogFiles()` flushes and closes every log file, so it can be moved or deleted
  (Windows doesn't allow that while it is open). Logging can go on: the next entry opens the file again.

### Changed (may need a code change)

- `Clock` no longer overrides `paint(Graphics)` and `update(Graphics)`; it draws in `paintComponent`.
  A subclass that overrides `paint` and calls `super.paint` still gets the clock drawn.
  `createGraphics2D(int, int)` is deprecated and unused; it now returns a `Graphics2D` for a new image.

- Because `stop()` closes the server socket, a run method blocked in `accept()` now gets a
  `SocketException` when the server is stopped. Check `stopping` before treating it as an error.
- `SocketClient.getSocket()` gives up after 60 seconds by default (the `ConnectTimeout` property,
  in milliseconds; 0 means no limit).
- Secure `SocketClient` connections now check that the server's certificate was issued for the host
  being connected to (as HTTPS does). Before, any certificate the trust managers accepted was accepted
  for every host. This applies to sockets from `getSocketFactory()` as well as `getSocket()`. A server
  whose certificate doesn't match the name used to reach it (a test certificate, or connecting by IP
  address to a certificate without that address) now fails the TLS handshake; set the `VerifyHostname`
  property to false, or call `setVerifyHostname(false)`, for those.
- `AbstractCoreServer.getServerSocket()` throws a `SocketException` while the server thread is
  stopping and its socket has been closed. A run method should check `stopping` when it gets one.
- `JulLogger` logs debug messages at `FINE` instead of `FINEST`. A java.util.logging filter or
  configuration that picks out debug messages by the `FINEST` level needs to use `FINE`.
- Secure sockets from `SocketClient.getSocket()` have finished the TLS handshake, so TLS settings made on
  the returned socket (enabled protocols, cipher suites) no longer apply. Make them in an override of
  `configure(Socket)`, which runs before the handshake. Sockets from `getSocketFactory()` are unchanged.
- The `SecureBaseObject` setters are synchronized, so a setter called while another thread is in
  `getSSLContext()` (loading a key store, say) waits for it to finish.
- An `Error` thrown while `getSSLContext()` builds the context is no longer wrapped in an `IOException`.
- `MaxProperties` (`setMaxProperties`, default 1000) is now the most properties files cached for each
  class loader, not for all of them together. With one class loader nothing changes.

### Added

- `AbstractCoreServer.closeServerSocket()`.
- `SocketClient.getConnectTimeout()`/`setConnectTimeout(int)`, `PROPERTY_CONNECT_TIMEOUT` and
  `DEFAULT_CONNECT_TIMEOUT`.
- `SocketClient.isVerifyHostname()`/`setVerifyHostname(boolean)` and `PROPERTY_VERIFY_HOSTNAME`.
- `Log4JLogger.isLog4jProviderAvailable()`.
- `BaseThread` can run on virtual threads on Java 21+ (multi-release jar; see `BaseThread.VIRTUAL_THREADS_PROPERTY`).
- `BaseThread.isAlive()`.
- `KeepAlive` and `TcpNoDelay` properties (and `isKeepAlive()`/`setKeepAlive(boolean)`,
  `isTcpNoDelay()`/`setTcpNoDelay(boolean)`) in `AbstractCoreServer` and `SocketClient`, applied to
  sockets in `configure(Socket)`. Both are off by default.
- An opt-in connection limit for `AbstractCoreServer` accept loops: the `MaxConnections` property
  (`getMaxConnections()`/`setMaxConnections(int)`, default 0, no limit), `tryAcquireConnection()`,
  `releaseConnection()` and `getActiveConnections()`. The server doesn't call them itself; see the
  `tryAcquireConnection()` javadoc for how an accept loop uses them.
- The sub-components of `TimePanel`, `DatePanel`, `DayPanel` and `DateTimeCombo` have names
  (`Component.setName`), such as `hourSpinner`, `todayButton`, `btnBrowse` and `day1` to `day31`,
  so tests and GUI tools can find them.

### Deprecated

- `ThreadSafeDateFormat`: every call takes the same lock. Use `java.time.format.DateTimeFormatter`,
  which is thread safe without one. It will be removed in a future major version.

### Restored

- `BaseThread.setStopOnError`/`isStopOnError`, `setErrorSleepTime`/`getErrorSleepTime`,
  `DEFAULT_ERROR_SLEEP_TIME`, `SecureBaseObject.init()`, `SecureBaseObject.PROPERTY_FORCE_TLS_VERSION`,
  `BjlLogger.format` and `DateTimeCombo.setdate(Date)` were removed or renamed in 1.1.0 and are back
  (deprecated) because other BJL projects still use them (BJL-53).

### Documentation

- `BaseObject.findLogger(String)` and `LogHelper(String)`: loggers are kept for as long as the application
  runs, so logger names should come from a fixed set (class names), not from changing data such as a
  user or request id.

## 1.1.0

### Fixed

- `LruMap.setMaxSize(0)` (or a negative size) removed every entry. It now means "no limit",
  the same as the constructor.
- `LogHelper` did not find properties for the class or name it was created with: it looked them up
  under its own class name. `new LogHelper(Mailer.class).getProperty("SmtpHost")` now finds
  `com.example.Mailer.SmtpHost` and the `Mailer.properties` file, as if `Mailer` extended `BaseObject`.
- `Clock` printed "Bad hr" to `System.out`.

### Changed (may need a code change)

- `DateTimeCombo.setdate(Date)` is renamed `setDate(Date)`, to match `getDate()`.
- `AbstractCoreServer.PROPERTY_PORT` is now public, like the other property names.

### Removed (may need a code change)

- `BaseThread.setStopOnError`/`isStopOnError`, `setErrorSleepTime`/`getErrorSleepTime` and
  `DEFAULT_ERROR_SLEEP_TIME`. `BaseThread` never used them; a subclass that needs these settings
  should keep its own.
- The protected `init()` methods of `SecureBaseObject`, `SocketClient` and `AbstractCoreServer`.
  Nothing called them; the same properties are read the first time each value is needed.
- `SecureBaseObject.PROPERTY_FORCE_TLS_VERSION`, which was never used.
- The deprecated `BjlLogger.format`. `ThreadSafeDateFormat` itself is unchanged.
- The `main()` test drivers in `LruMap` and the Swing classes.

### Added

- `BaseObject.logWarn(Supplier<String>)` and `logError(Supplier<String>)`, like `logDebug` and `logInfo`:
  the message is only built when that level is enabled.
- `BaseObject.getPropertyClass()`: a subclass can choose which class's properties files are searched.
- The jar declares the module name `us.bringardner.core` (`Automatic-Module-Name`).
- License and SCM information in the POM.

### Other

- The `getProperty` Javadoc now describes the search that is actually done (the class, then its
  super classes), and the Javadoc builds without errors.
- `maven-deploy-plugin` updated to 3.1.4; the unused `site-maven-plugin` configuration was removed.
- Two `Clock` tests that were disabled for bugs that had already been fixed are enabled again.

## 1.0.0

First stable release. See the git history for the changes since 0.1.2.
