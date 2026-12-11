package com.wms.builder;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.wms.common.api.ApiException;

import jakarta.annotation.PreDestroy;

/**
 * Previews: a change request's own copy of the WMS, built and started on this computer with a fresh demo warehouse, so
 * the change can be tried before it is accepted (AB-5). One per change request, on a port of its own. Each is reached at
 * 127.0.0.1 rather than localhost, so its sign-in doesn't replace the one for the WMS itself.
 */
@Component
public class PreviewManager {

    private static final Logger log = LoggerFactory.getLogger(PreviewManager.class);
    static final Duration STARTING_LIMIT = Duration.ofMinutes(8);
    /** Days of history a fresh demo warehouse gets in a preview: enough for its dashboards, short enough to start quickly. */
    static final int DEMO_HISTORY_DAYS = 14;

    public enum State { STARTING, RUNNING, FAILED }

    /**
     * Where a preview has got to.
     *
     * @param commit   the change's commit it was started from
     * @param upToDate it shows the change as it is now
     * @param step     what it is doing while starting
     * @param problem  why it failed
     */
    public record View(State state, String url, String commit, boolean upToDate, String step, String problem, Instant since,
                       SignIn signIn, Data data, Instant copiedAt) {
    }

    /** What data a preview has: a copy of this WMS's, or, where that can't be copied, the demo warehouse. */
    public enum Data { COPY, DEMO }

    /** How to start a preview: its port, whether it loads the demo warehouse, and the key test data is made with. */
    /**
     * @param builderUrl where this App Builder listens, so the preview's screens can ask it for test data
     * @param memory     the most memory the preview's server may take, like 768m
     */
    record Launch(int port, boolean demoData, String key, String builderUrl, String memory) {
    }

    /** Where a running preview is, and its key: what making test data in it takes. Never shown to anyone. */
    record Target(String url, String key) {
    }

    /**
     * How to sign in to the preview's desktop: an administrator made for the person who started it, in the preview's own
     * throwaway database. {@code note} says why there is none, if it couldn't be made.
     */
    public record SignIn(String userCode, String password, String note) {
    }

    /** Who starts a preview; they get its administrator. */
    public record Person(String userCode, String displayName) {
    }

    /** Starts the server of a checkout. Replaced in tests. */
    interface Launcher {
        Handle start(Workspace workspace, Launch launch, Path log) throws IOException;
    }

    /** A started preview server. */
    interface Handle {
        boolean isAlive();

        void stop();
    }

    private final BuilderSettings settings;
    private final EnvironmentCopy copy;
    private final Map<UUID, Preview> previews = new ConcurrentHashMap<>();
    private final ExecutorService starting = Executors.newCachedThreadPool(Thread.ofPlatform().name("app-builder-preview-", 1).daemon().factory());
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private Launcher launcher = PreviewManager::spring;

    private final org.springframework.core.env.Environment environment;
    private final PreviewGateway gateway;
    private final String memory;

    public PreviewManager(BuilderSettings settings, EnvironmentCopy copy, org.springframework.core.env.Environment environment,
                          PreviewGateway gateway,
                          @org.springframework.beans.factory.annotation.Value("${wms.builder.preview-memory:768m}") String memory) {
        this.settings = settings;
        this.copy = copy;
        this.environment = environment;
        this.gateway = gateway;
        this.memory = memory;
    }

    /** This server, as its previews reach it on this computer. */
    String builderUrl() {
        return "http://127.0.0.1:" + environment.getProperty("local.server.port", environment.getProperty("server.port", "8080"));
    }

    /** The change request whose running preview holds this key. */
    java.util.Optional<UUID> changeWithKey(String key) {
        if (key == null || key.isBlank()) {
            return java.util.Optional.empty();
        }
        byte[] given = key.strip().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return previews.entrySet().stream()
                .filter(e -> e.getValue().state == State.RUNNING && e.getValue().key != null
                        && java.security.MessageDigest.isEqual(e.getValue().key.getBytes(java.nio.charset.StandardCharsets.UTF_8), given))
                .map(java.util.Map.Entry::getKey).findFirst();
    }

    void useLauncher(Launcher launcher) {
        this.launcher = launcher;
    }

    /**
     * Builds and starts the change request's copy, replacing a preview it already has.
     *
     * @param keepData start on the data the preview already had, test data included, rather than a fresh copy
     */
    public void start(UUID id, String number, Workspace workspace, Person person, boolean keepData) {
        if (!settings.previews()) {
            throw ApiException.conflict("Previews can't be started here", Map.of());
        }
        Preview before = previews.get(id);
        boolean keep = keepData && before != null && before.data == Data.COPY;
        Instant copiedAt = keep ? before.copiedAt : null;
        stop(id, keep);
        int port = freePort();
        Preview preview = new Preview(port, workspace, settings.workdir().resolve(number + "-preview.log"), person, keep, copiedAt);
        previews.put(id, preview);
        starting.submit(preview::run);
    }

    /** Stops the preview and deletes its data: what was copied, and any test data made in it. */
    public void stop(UUID id) {
        stop(id, false);
    }

    private void stop(UUID id, boolean keepData) {
        Preview preview = previews.remove(id);
        if (preview != null) {
            preview.stop();
            if (!keepData) {
                EnvironmentCopy.delete(preview.dataDir());
            }
        }
    }

    /** Where a running preview of the change request is, to make test data in it. */
    java.util.Optional<Target> target(UUID id) {
        Preview preview = previews.get(id);
        return preview == null || preview.state != State.RUNNING ? java.util.Optional.empty()
                : java.util.Optional.of(new Target("http://127.0.0.1:" + preview.port, preview.key));
    }

    /** The change request's preview, if it has one; {@code head} is the change's commit now. */
    public View view(UUID id, String head) {
        Preview preview = previews.get(id);
        if (preview == null) {
            return null;
        }
        return new View(preview.state, preview.state == State.FAILED ? null : gateway.link(preview.port), preview.commit,
                preview.commit.equals(head), preview.step, preview.problem, preview.since, preview.signIn, preview.data,
                preview.copiedAt);
    }

    @PreDestroy
    void stopAll() {
        previews.keySet().forEach(this::stop);
        starting.shutdownNow();
    }

    private synchronized int freePort() {
        for (int port = settings.firstPreviewPort(); port <= settings.lastPreviewPort(); port++) {
            int candidate = port;
            if (previews.values().stream().noneMatch(p -> p.port == candidate) && free(port)) {
                return port;
            }
        }
        throw ApiException.conflict("All the preview ports (" + settings.previewPorts() + ") are in use. Stop another preview first.",
                Map.of());
    }

    private static boolean free(int port) {
        try (ServerSocket socket = new ServerSocket(port, 1, InetAddress.getLoopbackAddress())) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private final class Preview {
        final int port;
        final Workspace workspace;
        final String commit;
        final Path log;
        /** The key test data is made with in this preview: made up for it, never shown or kept. */
        final String key = key();
        final boolean keepData;
        volatile Data data;
        volatile Instant copiedAt;
        volatile State state = State.STARTING;
        volatile String step = "Getting ready";
        volatile String problem;
        volatile Instant since = Instant.now();
        final Person person;
        volatile Handle handle;
        volatile boolean stopped;
        volatile SignIn signIn;

        Preview(int port, Workspace workspace, Path log, Person person, boolean keepData, Instant copiedAt) {
            this.port = port;
            this.workspace = workspace;
            this.commit = workspace.head();
            this.log = log;
            this.person = person;
            this.keepData = keepData;
            this.data = keepData ? Data.COPY : null;
            this.copiedAt = copiedAt;
        }

        Path dataDir() {
            return workspace.root().resolve("backend/data");
        }

        void run() {
            try {
                buildScreens(workspace);
                if (!keepData) {
                    data = Data.DEMO;
                    if (settings.previewData().equals("copy")) {
                        step = "Copying the WMS's data";
                        if (copy.into(dataDir())) {
                            data = Data.COPY;
                            copiedAt = Instant.now();
                        }
                    }
                    if (data == Data.DEMO) {
                        deleteTree(dataDir());
                    }
                }
                step = data == Data.COPY ? "Building and starting the server on the copy of the data"
                        : "Building and starting the server with a fresh demo warehouse";
                if (stopped) {
                    return;
                }
                handle = launcher.start(workspace, new Launch(port, data == Data.DEMO, key, builderUrl(), memory), log);
                if (stopped) {
                    // Stopped while it was being built: what was started is stopped too.
                    handle.stop();
                    return;
                }
                Instant until = Instant.now().plus(STARTING_LIMIT);
                while (!stopped && Instant.now().isBefore(until)) {
                    if (!handle.isAlive()) {
                        fail("The preview server stopped while starting.\n" + tail(log));
                        return;
                    }
                    if (healthy()) {
                        if (data == Data.COPY) {
                            // The copy has the WMS's users: people sign in to it as they do to the WMS.
                            signIn = new SignIn(null, null, "Sign in with your own WMS account: this preview has a copy of the WMS's users.");
                        } else {
                            step = "Making your sign-in";
                            signIn = administrator();
                        }
                        state = State.RUNNING;
                        step = null;
                        since = Instant.now();
                        return;
                    }
                    Thread.sleep(2000);
                }
                if (!stopped) {
                    handle.stop();
                    fail("The preview server didn't start within " + STARTING_LIMIT.toMinutes() + " minutes.\n" + tail(log));
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Workspace.Refused e) {
                fail(e.getMessage());
            } catch (java.sql.SQLException e) {
                PreviewManager.log.warn("Copying the data for the preview on port {} failed", port, e);
                fail("The WMS's data couldn't be copied for the preview: " + e.getMessage());
            } catch (IOException | RuntimeException e) {
                PreviewManager.log.warn("Preview on port {} failed", port, e);
                fail("The preview couldn't be started: " + e.getMessage());
            }
        }

        /** The screens are packed into the server, the way the WMS is deployed. */
        private void buildScreens(Workspace workspace) throws IOException {
            if (!Files.exists(workspace.root().resolve("frontend/package.json"))) {
                return;
            }
            if (!Files.isDirectory(workspace.root().resolve("frontend/node_modules"))) {
                step = "Installing what the screens need";
                Workspace.Result installed = workspace.run(Duration.ofMinutes(10), Commands.node("npm", "ci", "--no-audit", "--no-fund"),
                        "frontend");
                if (installed.code() != 0) {
                    throw new Workspace.Refused("Installing what the screens need failed.\n" + tail(installed.output()));
                }
            }
            step = "Building the screens";
            Workspace.Result built = workspace.run(Duration.ofMinutes(5), Commands.node("npx", "vite", "build"), "frontend");
            if (built.code() != 0) {
                throw new Workspace.Refused("The screens didn't build.\n" + tail(built.output()));
            }
            Path into = workspace.root().resolve("backend/src/main/resources/static");
            deleteTree(into);
            Path dist = workspace.root().resolve("frontend/dist");
            try (Stream<Path> files = Files.walk(dist)) {
                for (Path file : files.toList()) {
                    Path target = into.resolve(dist.relativize(file).toString());
                    if (Files.isDirectory(file)) {
                        Files.createDirectories(target);
                    } else {
                        Files.copy(file, target);
                    }
                }
            }
        }

        /**
         * Makes the person who started the preview its first administrator, through the preview's own first-time setup,
         * which it allows from this computer. The password is made up for this preview only.
         */
        private SignIn administrator() {
            String password = password(person.userCode());
            String body = "{\"userCode\":" + json(person.userCode()) + ",\"displayName\":" + json(person.displayName())
                    + ",\"password\":" + json(password) + "}";
            try {
                HttpResponse<String> answer = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/session/setup"))
                        .timeout(Duration.ofSeconds(20)).header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
                if (answer.statusCode() == 200) {
                    return new SignIn(person.userCode(), password, null);
                }
                return new SignIn(null, null, answer.statusCode() == 409
                        ? "This preview already has a desktop administrator; sign in as them."
                        : "Couldn't make a sign-in for you (HTTP " + answer.statusCode() + "); create the first administrator yourself.");
            } catch (IOException e) {
                return new SignIn(null, null, "Couldn't make a sign-in for you; create the first administrator yourself.");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
        }

        private boolean healthy() {
            try {
                HttpResponse<Void> answer = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/health"))
                        .timeout(Duration.ofSeconds(3)).GET().build(), HttpResponse.BodyHandlers.discarding());
                return answer.statusCode() == 200;
            } catch (IOException e) {
                return false;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }

        private void fail(String why) {
            if (!stopped) {
                state = State.FAILED;
                step = null;
                problem = why;
                since = Instant.now();
            }
        }

        void stop() {
            stopped = true;
            Handle started = handle;
            if (started != null) {
                started.stop();
            }
        }
    }

    /** A key for one preview: long, random, and without characters a command line would trip over. */
    private static String key() {
        byte[] bytes = new byte[36];
        new java.security.SecureRandom().nextBytes(bytes);
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Longest the preview's server may take to build. */
    static final Duration BUILDING_LIMIT = Duration.ofMinutes(10);

    /**
     * The checkout's server, built with Maven and then started on its own: on its own port, with the App Builder off, as a
     * preview that test data can be made in with its key. Maven is done before the server starts, so a preview takes only
     * the server's memory while it runs.
     */
    private static Handle spring(Workspace workspace, Launch launch, Path log) throws IOException {
        Files.createDirectories(log.getParent());
        Path backend = workspace.resolve("backend");
        ProcessBuilder build = new ProcessBuilder(Commands.maven(workspace, "-B", "-q", "-DskipTests", "package"))
                .directory(backend.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        // A preview runs the change's code: it gets none of this server's secrets, and a database of its own.
        Workspace.secure(build.environment(), false);
        build.environment().remove("SPRING_PROFILES_ACTIVE");
        Process building = build.start();
        try {
            if (!building.waitFor(BUILDING_LIMIT.toMinutes(), java.util.concurrent.TimeUnit.MINUTES)) {
                building.descendants().forEach(ProcessHandle::destroyForcibly);
                building.destroyForcibly();
                throw new Workspace.Refused("The preview's server didn't build within " + BUILDING_LIMIT.toMinutes() + " minutes.");
            }
        } catch (InterruptedException e) {
            building.descendants().forEach(ProcessHandle::destroyForcibly);
            building.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("Stopped while building the preview's server", e);
        }
        if (building.exitValue() != 0) {
            throw new Workspace.Refused("The preview's server didn't build.\n" + tail(log));
        }
        Path jar;
        try (Stream<Path> built = Files.list(backend.resolve("target"))) {
            jar = built.filter(p -> p.getFileName().toString().endsWith(".jar") && !p.getFileName().toString().endsWith("-plain.jar"))
                    .findFirst().orElseThrow(() -> new Workspace.Refused("The preview's server built, but there is nothing to start."));
        }
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        ProcessBuilder builder = new ProcessBuilder(java, "-Xmx" + launch.memory(), "-XX:+ExitOnOutOfMemoryError", "-jar",
                jar.toString(), "--server.port=" + launch.port(), "--wms.builder.enabled=false",
                "--wms.demo-data.enabled=" + launch.demoData(), "--wms.demo-data.history-days=" + DEMO_HISTORY_DAYS,
                "--wms.preview.enabled=true", "--wms.preview.key=" + launch.key(),
                "--wms.preview.builder-url=" + launch.builderUrl())
                .directory(backend.toFile()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
        Workspace.secure(builder.environment(), false);
        builder.environment().remove("SPRING_PROFILES_ACTIVE");
        Process process = builder.start();
        return new Handle() {
            @Override
            public boolean isAlive() {
                return process.isAlive();
            }

            @Override
            public void stop() {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
        };
    }

    /** A password for one preview: random, long enough, and without the user ID in it. */
    static String password(String userCode) {
        String letters = "abcdefghjkmnpqrstuvwxyz23456789";
        java.security.SecureRandom random = new java.security.SecureRandom();
        while (true) {
            StringBuilder password = new StringBuilder();
            for (int i = 0; i < 16; i++) {
                if (i > 0 && i % 4 == 0) {
                    password.append('-');
                }
                password.append(letters.charAt(random.nextInt(letters.length())));
            }
            if (!password.toString().contains(userCode.toLowerCase(java.util.Locale.ROOT))) {
                return password.toString();
            }
        }
    }

    private static String json(String text) {
        StringBuilder out = new StringBuilder("\"");
        for (char c : text.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"').toString();
    }

    private static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(file);
            }
        }
    }

    private static String tail(Path log) {
        try {
            return Files.exists(log) ? tail(Files.readString(log, StandardCharsets.UTF_8)) : "";
        } catch (IOException | UncheckedIOException e) {
            return "";
        }
    }

    private static String tail(String output) {
        List<String> lines = output.lines().toList();
        return String.join("\n", lines.subList(Math.max(0, lines.size() - 40), lines.size()));
    }
}
