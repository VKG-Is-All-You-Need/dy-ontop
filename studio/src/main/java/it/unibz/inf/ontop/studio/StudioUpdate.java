package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.zip.ZipInputStream;

import static java.nio.file.StandardCopyOption.COPY_ATTRIBUTES;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/** Checks the official Studio release channel and stages a verified native package. */
final class StudioUpdate {
    private static final String REPOSITORY = "VKG-Is-All-You-Need/dy-ontop";
    private static final URI RELEASES = URI.create("https://api.github.com/repos/" + REPOSITORY + "/releases?per_page=20");
    private static final String DOWNLOAD = "https://github.com/" + REPOSITORY + "/releases/download/";
    private static final Set<String> HOSTS = Set.of("api.github.com", "github.com", "release-assets.githubusercontent.com",
            "objects.githubusercontent.com");
    private static final String APP = "Dy-Ontop Studio";
    private static final String MARKER = "studio-release.properties";
    private static final int FEED_LIMIT = 2 * 1024 * 1024;
    private static final long PACKAGE_LIMIT = 1024L * 1024 * 1024;
    private static final Pattern PREVIEW = Pattern.compile("dyontop-studio-v(\\d{1,6})\\.(\\d{1,6})\\.(\\d{1,6})-preview\\.(\\d{1,6})");

    final Path root;
    final Path launcher;
    final String platform;
    final String kind;
    final String tag;

    private StudioUpdate(Path root, Path launcher, String platform, String kind, String tag) {
        this.root = root;
        this.launcher = launcher;
        this.platform = platform;
        this.kind = kind;
        this.tag = tag;
    }

    static StudioUpdate installed(Path bundle) throws IOException {
        String actual = System.getProperty("jpackage.app-path", "");
        Path marker = bundle.resolve(MARKER);
        if (actual.isBlank() || !Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)) return null;
        var properties = new Properties();
        try (var input = Files.newBufferedReader(marker)) { properties.load(input); }
        String platform = platform();
        String kind = properties.getProperty("kind", "");
        String tag = properties.getProperty("tag", "");
        if (!platform.equals(properties.getProperty("platform")) || version(tag) == null
                || !(kind.equals("portable") || kind.equals("msi") && platform.startsWith("windows-"))) return null;
        Path root = platform.startsWith("windows-") ? bundle.getParent() : bundle.getParent().getParent();
        root = root.toRealPath();
        Path launcher = root.resolve(launcherPath(platform));
        if (!Files.isSameFile(launcher, Path.of(actual))) return null;
        return new StudioUpdate(root, launcher, platform, kind, tag);
    }

    private static String platform() {
        String os = System.getProperty("os.name");
        String arch = System.getProperty("os.arch").toLowerCase(Locale.ROOT);
        String flavor = Set.of("aarch64", "arm64").contains(arch) ? "arm64"
                : Set.of("x86_64", "amd64").contains(arch) ? "x64" : "unsupported";
        if (os.startsWith("Mac")) return "macos-" + flavor;
        if (os.startsWith("Windows") && flavor.equals("x64")) return "windows-x64";
        if (os.startsWith("Linux") && flavor.equals("x64")) return "linux-x64";
        return "unsupported";
    }

    private static String launcherPath(String platform) {
        if (platform.startsWith("macos-")) return "Contents/MacOS/" + APP;
        if (platform.startsWith("windows-")) return APP + ".exe";
        return "bin/" + APP;
    }

    private static String markerPath(String platform) {
        if (platform.startsWith("macos-")) return "Contents/app/" + MARKER;
        if (platform.startsWith("windows-")) return "app/" + MARKER;
        return "lib/app/" + MARKER;
    }

    Candidate check() throws IOException {
        var response = request(RELEASES, "application/vnd.github+json");
        try (var input = response.getInputStream()) {
            byte[] bytes = input.readNBytes(FEED_LIMIT + 1);
            if (bytes.length > FEED_LIMIT) throw new IOException("The Studio release feed exceeds its size limit.");
            return choose(StudioRuntime.JSON.readTree(bytes), tag, platform, kind);
        } finally { response.disconnect(); }
    }

    static Candidate choose(JsonNode feed, String current, String platform, String kind) throws IOException {
        int[] baseline = version(current);
        if (feed == null || !feed.isArray() || baseline == null) throw new IOException("The Studio release feed is unavailable.");
        String extension = platform.startsWith("linux-") ? ".tar.gz" : kind.equals("msi") ? ".msi" : ".zip";
        Candidate best = null;
        for (var release : feed) {
            String tag = release.path("tag_name").asText();
            int[] offered = version(tag);
            if (offered == null || release.path("draft").asBoolean(true) || !release.path("prerelease").asBoolean()
                    || compare(offered, baseline) <= 0) continue;
            String name = tag + "-" + platform + extension;
            for (var asset : release.path("assets")) {
                long size = asset.path("size").asLong();
                String digest = asset.path("digest").asText();
                if (asset.path("name").asText().equals(name) && asset.path("state").asText().equals("uploaded")
                        && digest.matches("sha256:[0-9a-f]{64}") && size > 0 && size <= PACKAGE_LIMIT) {
                    best = new Candidate(tag, name, digest.substring(7), size);
                    baseline = offered;
                    break;
                }
            }
        }
        return best;
    }

    private static int[] version(String tag) {
        var match = PREVIEW.matcher(tag);
        if (!match.matches()) return null;
        return new int[]{Integer.parseInt(match.group(1)), Integer.parseInt(match.group(2)),
                Integer.parseInt(match.group(3)), Integer.parseInt(match.group(4))};
    }

    private static int compare(int[] left, int[] right) {
        for (int i = 0; i < left.length; i++) {
            if (left[i] != right[i]) return Integer.compare(left[i], right[i]);
        }
        return 0;
    }

    Prepared prepare(Candidate candidate) throws Exception {
        Path work = Files.createTempDirectory("dyontop-upgrade-");
        Path staging = null;
        boolean complete = false;
        try {
            Path archive = work.resolve(candidate.name);
            var download = request(URI.create(DOWNLOAD + candidate.tag + "/" + candidate.name), "application/octet-stream");
            try (var input = download.getInputStream()) { receive(input, archive, candidate); }
            finally { download.disconnect(); }

            Path payload = archive;
            if (kind.equals("portable")) {
                staging = Files.createTempDirectory(root.getParent(), ".dyontop-stage-");
                payload = unpack(archive, staging, platform);
                var release = new Properties();
                try (var in = Files.newBufferedReader(payload.resolve(markerPath(platform)))) { release.load(in); }
                if (!candidate.tag.equals(release.getProperty("tag")) || !platform.equals(release.getProperty("platform"))
                        || !"portable".equals(release.getProperty("kind")) || !Files.isRegularFile(payload.resolve(launcherPath(platform)))) {
                    throw new IOException("The update package does not contain the expected Studio application.");
                }
                Files.delete(archive);
            }
            var runtime = work.resolve("java");
            copyRuntime(Path.of(System.getProperty("java.home")), runtime);
            var helper = work.resolve("studio-update.jar");
            Files.copy(Path.of(StudioUpdateInstall.class.getProtectionDomain().getCodeSource().getLocation().toURI()), helper);
            var java = runtime.resolve(platform.startsWith("windows-") ? "bin/javaw.exe" : "bin/java");
            var prepared = new Prepared(work, staging, payload, java, helper);
            complete = true;
            return prepared;
        } finally {
            if (!complete) {
                removeTree(work);
                if (staging != null) removeTree(staging);
            }
        }
    }

    static void receive(InputStream input, Path target, Candidate candidate) throws IOException {
        MessageDigest sha;
        try { sha = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        long bytes = 0;
        try (var output = new DigestOutputStream(Files.newOutputStream(target, CREATE_NEW), sha)) {
            byte[] chunk = new byte[128 * 1024];
            int count;
            while ((count = input.read(chunk)) != -1) {
                bytes += count;
                if (bytes > candidate.size) throw new IOException("The Studio update is larger than its published file.");
                output.write(chunk, 0, count);
            }
        }
        String actual = com.google.common.io.BaseEncoding.base16().lowerCase().encode(sha.digest());
        if (bytes != candidate.size || !actual.equals(candidate.sha256)) throw new IOException("The Studio update did not pass its SHA-256 check.");
    }

    private static HttpURLConnection request(URI first, String accept) throws IOException {
        URI uri = first;
        for (int redirects = 0; redirects <= 5; redirects++) {
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null || !HOSTS.contains(uri.getHost())
                    || uri.getUserInfo() != null || uri.getPort() != -1) throw new IOException("Unexpected Studio release download host.");
            var response = (HttpURLConnection) uri.toURL().openConnection();
            response.setInstanceFollowRedirects(false);
            response.setConnectTimeout(7000);
            response.setReadTimeout(30000);
            response.setRequestProperty("Accept", accept);
            response.setRequestProperty("User-Agent", "Dynamic-Ontop-Studio");
            int status = response.getResponseCode();
            if (status == 200) return response;
            String location = response.getHeaderField("Location");
            response.disconnect();
            if (status < 300 || status >= 400 || location == null) throw new IOException("GitHub release service returned HTTP " + status + ".");
            uri = uri.resolve(location);
        }
        throw new IOException("The Studio release endpoint redirected too many times.");
    }

    private static Path unpack(Path archive, Path into, String platform) throws Exception {
        String name = platform.startsWith("macos-") ? APP + ".app" : APP;
        if (platform.startsWith("windows-")) {
            try (var zip = new ZipInputStream(Files.newInputStream(archive))) {
                java.util.zip.ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    Path path = into.resolve(entry.getName()).normalize();
                    if (!path.startsWith(into.resolve(name))) throw new IOException("Unexpected path inside the Studio update.");
                    if (entry.isDirectory()) Files.createDirectories(path);
                    else {
                        Files.createDirectories(path.getParent());
                        Files.copy(zip, path);
                    }
                }
            }
        } else {
            List<String> command = platform.startsWith("macos-")
                    ? List.of("/usr/bin/ditto", "-x", "-k", archive.toString(), into.toString())
                    : List.of("/bin/tar", "-xzf", archive.toString(), "--no-same-owner", "-C", into.toString());
            var process = new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            try {
                if (!process.waitFor(120, TimeUnit.SECONDS) || process.exitValue() != 0) {
                    throw new IOException("Could not unpack the verified Studio update.");
                }
            } finally { if (process.isAlive()) process.destroyForcibly(); }
        }
        return into.resolve(name);
    }

    private static void copyRuntime(Path source, Path output) throws IOException {
        Files.walkFileTree(source, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Files.createDirectory(output.resolve(source.relativize(dir)));
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.copy(file, output.resolve(source.relativize(file)), COPY_ATTRIBUTES, LinkOption.NOFOLLOW_LINKS);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    static void removeTree(Path path) throws IOException {
        try (var files = Files.walk(path)) {
            for (var file : files.sorted(Comparator.reverseOrder()).collect(java.util.stream.Collectors.toList())) Files.delete(file);
        }
    }

    static final class Candidate {
        final String tag, name, sha256;
        final long size;
        Candidate(String tag, String name, String sha256, long size) {
            this.tag = tag;
            this.name = name;
            this.sha256 = sha256;
            this.size = size;
        }
    }

    final class Prepared {
        private final Path work, staging, payload, java, helper;

        Prepared(Path work, Path staging, Path payload, Path java, Path helper) {
            this.work = work;
            this.staging = staging;
            this.payload = payload;
            this.java = java;
            this.helper = helper;
        }

        void launch(Path data, int actionPort) throws IOException {
            Files.createDirectories(data);
            var child = new ProcessBuilder(java.toString(), "-cp", helper.toString(), StudioUpdateInstall.class.getName(),
                    Long.toString(ProcessHandle.current().pid()), kind, payload.toString(), root.toString(),
                    launcher.toString(), data.resolve(StudioUpdateInstall.RESULT).toString(),
                    Path.of("").toAbsolutePath().toString(), Integer.toString(actionPort));
            child.directory(work.toFile()).redirectErrorStream(true)
                    .redirectOutput(data.resolve("studio-update.log").toFile()).start();
        }

        void discard() throws IOException {
            removeTree(work);
            if (staging != null) removeTree(staging);
        }
    }
}
