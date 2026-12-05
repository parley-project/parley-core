package us.bringardner.parley.core;

import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;
import java.util.Properties;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * Where a Parley jar was built from: the commit, the project version and the time of the build.
 * <p>
 * Every jar module of Parley has a file <code>META-INF/parley/build-info/&lt;artifactId&gt;.properties</code>,
 * written by parley-parent's build (git-commit-id-maven-plugin) from the repository the module is built
 * in. There is one file per artifact, so a shaded jar keeps the file of every module in it, and a class
 * path that has two jars of one module (two versions) shows both. {@link #of(String)} reads the file of
 * one module, {@link #all()} the files of every Parley jar on the class path, and {@link #getSummary()}
 * is the one line a program prints for <code>--version</code> or at start up.
 * <p>
 * A jar that was built without a <code>.git</code> directory, or before the build wrote the files, has no
 * file: its {@link BuildInfo} is not {@link #isKnown() known} and every value is {@link #UNKNOWN}.
 * <p>
 * {@link #all()} lists the <code>build-info</code> directory of the class path, which works for jars and
 * for directories (a GraalVM native image cannot list a directory, so there it finds nothing, and
 * {@link #of(String)} is the way to ask). The objects do not change after they are made.
 * <p>
 * <code>java -cp 'lib/*' us.bringardner.parley.core.BuildInfo</code> prints the list for a class path,
 * for a deployment that has to be checked.
 */
public class BuildInfo {

	/** The directory, in every jar, that holds the files */
	public static final String DIRECTORY = "META-INF/parley/build-info/";

	/** What a value is when there is no file or the file does not have it */
	public static final String UNKNOWN = "unknown";

	private static final String SUFFIX = ".properties";

	private final String artifactId;
	private final String source;
	private final boolean known;
	private final String version;
	private final String commit;
	private final String fullCommit;
	private final String commitTime;
	private final String buildTime;
	private final boolean dirty;

	/**
	 * @param artifactId the module, as in the file name
	 * @param source where the file was read from (a jar or a directory), or null
	 * @param properties the content of the file, or null when there is none
	 */
	public BuildInfo(String artifactId, String source, Properties properties) {
		if (artifactId == null) {
			throw new IllegalArgumentException("artifactId is null");
		}
		this.artifactId = artifactId;
		this.source = source;
		this.known = properties != null;
		Properties p = properties == null ? new Properties() : properties;
		this.version = p.getProperty("git.build.version", UNKNOWN);
		this.commit = p.getProperty("git.commit.id.abbrev", UNKNOWN);
		this.fullCommit = p.getProperty("git.commit.id.full", UNKNOWN);
		this.commitTime = p.getProperty("git.commit.time", UNKNOWN);
		this.buildTime = p.getProperty("git.build.time", UNKNOWN);
		this.dirty = Boolean.parseBoolean(p.getProperty("git.dirty", "false"));
	}

	/** The module this describes, for example <code>parley-core</code> */
	public String getArtifactId() {
		return artifactId;
	}

	/** The jar or directory the file was read from, null when it is not known */
	public String getSource() {
		return source;
	}

	/** False when the jar has no file, so every other value is {@link #UNKNOWN} */
	public boolean isKnown() {
		return known;
	}

	/** The project version the jar was built as, for example <code>2.0.1-SNAPSHOT</code> */
	public String getVersion() {
		return version;
	}

	/** The abbreviated hash of the commit the jar was built from */
	public String getCommit() {
		return commit;
	}

	/** The full hash of the commit the jar was built from */
	public String getFullCommit() {
		return fullCommit;
	}

	/** The time of that commit, ISO 8601 in UTC */
	public String getCommitTime() {
		return commitTime;
	}

	/** The time of the build, ISO 8601 in UTC */
	public String getBuildTime() {
		return buildTime;
	}

	/** True when the working tree had changes that were not committed, so the commit is not all of what was built */
	public boolean isDirty() {
		return dirty;
	}

	/**
	 * The one line a program prints, for example
	 * <code>parley-core 2.0.1-SNAPSHOT (28bd5da, built 2026-12-01T18:38:46Z)</code>. A commit with changes
	 * that were not committed ends in <code>-dirty</code>, and a jar with no file is only
	 * <code>parley-core unknown</code>.
	 */
	public String getSummary() {
		if (!known) {
			return artifactId + " " + UNKNOWN;
		}
		return artifactId + " " + version + " (" + getDetail() + ")";
	}

	/**
	 * The commit and the build time, for example <code>28bd5da, built 2026-12-01T18:38:46Z</code>: what stands in
	 * the parentheses of {@link #getSummary()}, for a window that shows the version on a line of its own. A commit
	 * with changes that were not committed ends in <code>-dirty</code>, and a jar with no file is {@link #UNKNOWN}.
	 */
	public String getDetail() {
		if (!known) {
			return UNKNOWN;
		}
		return commit + (dirty ? "-dirty" : "") + ", built " + buildTime;
	}

	@Override
	public String toString() {
		return getSummary();
	}

	/**
	 * The information of one module, read with the class loader of this class.
	 *
	 * @param artifactId the module, for example <code>parley-fsh</code>
	 * @return what the file says, or an object that is not {@link #isKnown() known} when there is none
	 */
	public static BuildInfo of(String artifactId) {
		return of(artifactId, defaultLoader());
	}

	/**
	 * The information of one module, read with a given class loader. When the class path has more than one jar of
	 * the module this is the first one the class loader finds, as a class would be.
	 *
	 * @param artifactId the module, for example <code>parley-fsh</code>
	 * @param loader the class loader to ask, null for the one of this class
	 * @return what the file says, or an object that is not {@link #isKnown() known} when there is none
	 */
	public static BuildInfo of(String artifactId, ClassLoader loader) {
		ClassLoader cl = loader == null ? defaultLoader() : loader;
		URL url = cl.getResource(DIRECTORY + artifactId + SUFFIX);
		if (url == null) {
			return new BuildInfo(artifactId, null, null);
		}
		try (InputStream in = url.openStream()) {
			Properties p = new Properties();
			p.load(in);
			return new BuildInfo(artifactId, sourceOf(url), p);
		} catch (IOException e) {
			return new BuildInfo(artifactId, sourceOf(url), null);
		}
	}

	/**
	 * Every Parley jar on the class path of this class, sorted by module and then by where it was found.
	 *
	 * @return the list, empty when the class path has none
	 */
	public static List<BuildInfo> all() {
		return all(defaultLoader());
	}

	/**
	 * Every Parley jar a class loader can see, sorted by module and then by where it was found. A module that
	 * is on the class path twice is in the list twice, with a different {@link #getSource() source}.
	 *
	 * @param loader the class loader to ask, null for the one of this class
	 * @return the list, empty when the class loader has none
	 */
	public static List<BuildInfo> all(ClassLoader loader) {
		ClassLoader cl = loader == null ? defaultLoader() : loader;
		List<BuildInfo> ret = new ArrayList<>();
		try {
			Enumeration<URL> dirs = cl.getResources(DIRECTORY);
			while (dirs.hasMoreElements()) {
				URL dir = dirs.nextElement();
				try {
					list(dir, ret);
				} catch (IOException | URISyntaxException | RuntimeException e) {
					// a directory that cannot be listed (a jar that is gone, a protocol this does not know) has no say
				}
			}
		} catch (IOException e) {
			// the class loader cannot list anything: the list is what was found
		}
		ret.sort(Comparator.comparing(BuildInfo::getArtifactId).thenComparing(b -> String.valueOf(b.getSource())));
		return Collections.unmodifiableList(ret);
	}

	/**
	 * What {@link #main(String[])} prints: {@link #getSummary()} of every Parley jar, one on each line, with the
	 * jar or directory it came from.
	 *
	 * @param infos the list, usually {@link #all()}
	 * @return the lines, or a line that says there are none
	 */
	public static String report(List<BuildInfo> infos) {
		if (infos.isEmpty()) {
			return "No Parley build information on the class path.";
		}
		StringBuilder sb = new StringBuilder();
		for (BuildInfo i : infos) {
			if (sb.length() > 0) {
				sb.append('\n');
			}
			sb.append(i.getSummary());
			if (i.getSource() != null) {
				sb.append("  ").append(i.getSource());
			}
		}
		return sb.toString();
	}

	/**
	 * What a program prints for <code>--version</code>: its own {@link #getSummary()}, then the summary of every
	 * other Parley jar on the class path, indented, so a deployment that mixes jars shows. A module that is on
	 * the class path more than once has the jar it came from after its line, because that is what tells the
	 * jars apart.
	 *
	 * @param artifactId the program, for example <code>parley-fsh</code>
	 * @return one line for the program, then one for each other jar; the program's line says unknown when its jar has no file
	 */
	public static String versionReport(String artifactId) {
		return versionReport(artifactId, defaultLoader());
	}

	/**
	 * The same as {@link #versionReport(String)}, read with a given class loader.
	 *
	 * @param artifactId the program, for example <code>parley-fsh</code>
	 * @param loader the class loader to ask, null for the one of this class
	 * @return the lines
	 */
	public static String versionReport(String artifactId, ClassLoader loader) {
		ClassLoader cl = loader == null ? defaultLoader() : loader;
		BuildInfo own = of(artifactId, cl);
		StringBuilder sb = new StringBuilder(own.getSummary());
		List<BuildInfo> all = all(cl);
		for (BuildInfo i : all) {
			if (i.getArtifactId().equals(artifactId) && i.getSource() != null && i.getSource().equals(own.getSource())) {
				continue;
			}
			long same = all.stream().filter(o -> o.getArtifactId().equals(i.getArtifactId())).count();
			sb.append("\n  ").append(i.getSummary());
			if (same > 1 && i.getSource() != null) {
				sb.append("  ").append(i.getSource());
			}
		}
		return sb.toString();
	}

	/** Prints {@link #report(List)} of {@link #all()}, for <code>java -cp 'lib/*' us.bringardner.parley.core.BuildInfo</code> */
	public static void main(String[] args) {
		System.out.println(report(all()));
	}

	private static ClassLoader defaultLoader() {
		ClassLoader cl = BuildInfo.class.getClassLoader();
		return cl == null ? ClassLoader.getSystemClassLoader() : cl;
	}

	/** The jar or directory a url inside it names */
	private static String sourceOf(URL url) {
		String s = url.toString();
		if ("jar".equals(url.getProtocol())) {
			int i = s.indexOf("!/");
			if (i > 0) {
				return s.substring(4, i);
			}
		}
		int i = s.indexOf(DIRECTORY);
		return i > 0 ? s.substring(0, i) : s;
	}

	/** Adds the files in the build-info directory a url names: a directory on disk or a directory in a jar */
	private static void list(URL dir, List<BuildInfo> ret) throws IOException, URISyntaxException {
		if ("file".equals(dir.getProtocol())) {
			Path path = Paths.get(dir.toURI());
			try (DirectoryStream<Path> files = Files.newDirectoryStream(path, "*" + SUFFIX)) {
				for (Path file : files) {
					try (InputStream in = Files.newInputStream(file)) {
						String name = file.getFileName().toString();
						ret.add(read(name.substring(0, name.length() - SUFFIX.length()), sourceOf(dir), in));
					}
				}
			}
		} else if ("jar".equals(dir.getProtocol())) {
			JarURLConnection con = (JarURLConnection) dir.openConnection();
			// the jar is opened for this alone and closed here, a cached one is shared and must stay open
			con.setUseCaches(false);
			try (JarFile jar = con.getJarFile()) {
				String prefix = con.getEntryName();
				Enumeration<JarEntry> entries = jar.entries();
				while (entries.hasMoreElements()) {
					JarEntry entry = entries.nextElement();
					String name = entry.getName();
					if (!entry.isDirectory() && name.startsWith(prefix) && name.endsWith(SUFFIX)
							&& name.indexOf('/', prefix.length()) < 0) {
						try (InputStream in = jar.getInputStream(entry)) {
							ret.add(read(name.substring(prefix.length(), name.length() - SUFFIX.length()),
									sourceOf(dir), in));
						}
					}
				}
			}
		}
	}

	private static BuildInfo read(String artifactId, String source, InputStream in) throws IOException {
		Properties p = new Properties();
		p.load(in);
		return new BuildInfo(artifactId, source, p);
	}
}
