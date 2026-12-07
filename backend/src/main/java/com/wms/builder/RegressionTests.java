package com.wms.builder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.wms.common.api.ApiException;

import jakarta.annotation.PreDestroy;
import tools.jackson.databind.ObjectMapper;

/**
 * Regression tests before accepting a change request: when the person asks, every server and screen test runs on the
 * change as it is, not only the ones the agent chose, so something it broke elsewhere in the WMS shows up before it goes
 * into the accept branch. They run in the background, and whoever asked for the change is told when they finish. Nothing
 * runs unless someone asks.
 */
@Service
public class RegressionTests {

    private static final Logger log = LoggerFactory.getLogger(RegressionTests.class);
    private static final int SHOWN_LINES = 80;
    private static final int LONGEST_LINE = 300;
    private static final Pattern ANSI = Pattern.compile("\u001B\\[[0-9;]*m");
    private static final Pattern SUREFIRE = Pattern.compile("Tests run: (\\d+), Failures: (\\d+), Errors: (\\d+), Skipped: (\\d+)");
    private static final Pattern SERVER_FAILURE = Pattern.compile("^\\[ERROR\\]\\s{2,}([A-Z]\\w*)\\.(\\w+)");
    private static final Pattern SCREEN_COUNT = Pattern.compile("^\\s*Tests\\s+(.*)$");
    private static final Pattern SCREEN_FAILURE = Pattern.compile("FAIL\\s+(\\S+\\.test\\.tsx?)\\s+>\\s+(.+?)\\s*$");

    /** How the tests are run; the App Builder's own tests stand in for them. */
    interface Runner {
        /** Every server test, in {@code copy}, a test copy of the change. */
        Workspace.Result server(Workspace workspace, Path copy);

        /** The screens' type check and every screen test. */
        Workspace.Result screens(Workspace workspace);
    }

    /**
     * What came of one side's tests.
     *
     * @param failures for developers, the tests that failed; for everyone else, the parts of the WMS they cover
     * @param output   for developers, the end of what the tests printed, when something failed
     */
    public record Part(int passed, int failed, List<String> failures, String output) {
    }

    record Report(Part server, Part screens) {
    }

    /**
     * Where the regression tests on a change request are.
     *
     * @param upToDate they ran on the change as it is now; if not, it has changed since
     */
    public record View(ChangeRequest.TestsState state, boolean upToDate, String startedBy, Instant startedAt, Instant finishedAt,
                       Part server, Part screens) {
    }

    private final BuilderService service;
    private final ObjectMapper mapper;
    private final ExecutorService runs = Executors.newCachedThreadPool(Thread.ofPlatform().name("app-builder-tests-", 1).daemon().factory());
    private volatile Runner runner = new Real();

    public RegressionTests(BuilderService service, ObjectMapper mapper) {
        this.service = service;
        this.mapper = mapper;
    }

    void useRunner(Runner runner) {
        this.runner = runner;
    }

    @PreDestroy
    void shutDown() {
        runs.shutdownNow();
    }

    /** Someone asks for the regression tests on the change request as it is now; they run in the background. */
    public void start(UUID id, String by) {
        service.requireEnabled();
        ChangeRequest change = service.change(id);
        BuilderService.requireChangeable(change);
        if (change.isWorking()) {
            throw ApiException.conflict("The agent is working on this. Run the tests once it has finished.", Map.of());
        }
        Workspace workspace = service.existingWorkspace(change);
        if (workspace == null || workspace.changedFiles().isEmpty()) {
            throw ApiException.conflict("There is nothing to test yet: the agent hasn't changed anything", Map.of());
        }
        String commit = workspace.head();
        if (!service.testsStarted(id, commit, by)) {
            throw ApiException.conflict("The regression tests are already running", Map.of());
        }
        runs.submit(() -> run(id, workspace));
    }

    private void run(UUID id, Workspace workspace) {
        Part server;
        Part screens;
        try {
            server = server(workspace);
            screens = screens(workspace);
        } catch (RuntimeException e) {
            log.warn("Regression tests couldn't run", e);
            Part couldnt = new Part(0, 1, List.of("The tests couldn't be run: " + e.getMessage()), null);
            finish(id, new Report(couldnt, null));
            return;
        }
        finish(id, new Report(server, screens));
    }

    private Part server(Workspace workspace) {
        if (!Files.isDirectory(workspace.root().resolve("backend"))) {
            return null;
        }
        Path copy = workspace.testCopy();
        try {
            Workspace.Result result = runner.server(workspace, copy);
            return serverPart(result, reports(copy.resolve("backend/target/surefire-reports")));
        } finally {
            try {
                workspace.removeTestCopy();
            } catch (RuntimeException e) {
                log.warn("Couldn't remove the test copy", e);
            }
        }
    }

    private Part screens(Workspace workspace) {
        if (!Files.isDirectory(workspace.root().resolve("frontend"))) {
            return null;
        }
        return screenPart(runner.screens(workspace));
    }

    private void finish(UUID id, Report report) {
        boolean passed = Stream.of(report.server(), report.screens()).filter(java.util.Objects::nonNull).allMatch(p -> p.failed() == 0);
        service.testsFinished(id, passed ? ChangeRequest.TestsState.PASSED : ChangeRequest.TestsState.FAILED,
                mapper.writeValueAsString(report));
    }

    // --- Reading the results -------------------------------------------------------------------------------------------

    /** What the server's tests came to: counted from their reports, with the failing tests named from what was printed. */
    static Part serverPart(Workspace.Result result, String reports) {
        int run = 0;
        int failed = 0;
        Matcher counts = SUREFIRE.matcher(reports);
        while (counts.find()) {
            run += Integer.parseInt(counts.group(1));
            failed += Integer.parseInt(counts.group(2)) + Integer.parseInt(counts.group(3));
        }
        int skipped = 0;
        Matcher skips = SUREFIRE.matcher(reports);
        while (skips.find()) {
            skipped += Integer.parseInt(skips.group(4));
        }
        LinkedHashSet<String> names = new LinkedHashSet<>();
        for (String line : clean(result.output()).lines().toList()) {
            Matcher m = SERVER_FAILURE.matcher(line);
            if (m.find() && !m.group(1).equals("Tests") && !m.group(1).equals("Failed")) {
                names.add(m.group(1) + "." + m.group(2));
            }
        }
        if (run == 0 && result.code() != 0) {
            return new Part(0, 1, List.of("The server didn't build"), tail(result.output()));
        }
        if (result.code() != 0 && failed == 0) {
            // It failed, but no test did: the build itself, or the run was stopped.
            return new Part(run - skipped, 1, List.of("The server's test run didn't finish"), tail(result.output()));
        }
        return new Part(run - skipped - failed, failed, List.copyOf(names), failed == 0 ? null : tail(result.output()));
    }

    /** What the screens' tests came to: their type check, then the counts and failing tests from what was printed. */
    static Part screenPart(Workspace.Result result) {
        String output = clean(result.output());
        if (output.contains("TYPE CHECK FAILED")) {
            return new Part(0, 1, List.of("The screens don't type-check"), tail(output));
        }
        int passed = 0;
        int failed = 0;
        for (String line : output.lines().toList()) {
            Matcher m = SCREEN_COUNT.matcher(line);
            if (m.find() && (m.group(1).contains("passed") || m.group(1).contains("failed"))) {
                passed = count(m.group(1), "passed");
                failed = count(m.group(1), "failed");
            }
        }
        LinkedHashSet<String> names = new LinkedHashSet<>();
        for (String line : output.lines().toList()) {
            Matcher m = SCREEN_FAILURE.matcher(line);
            if (m.find()) {
                names.add(m.group(1) + " > " + m.group(2));
            }
        }
        if (passed == 0 && failed == 0 && result.code() != 0) {
            return new Part(0, 1, List.of("The screens' tests didn't run"), tail(output));
        }
        if (result.code() != 0 && failed == 0) {
            return new Part(passed, 1, List.of("The screens' test run didn't finish"), tail(output));
        }
        return new Part(passed, failed, List.copyOf(names), failed == 0 ? null : tail(output));
    }

    private static int count(String text, String what) {
        Matcher m = Pattern.compile("(\\d+) " + what).matcher(text);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    private static String reports(Path dir) {
        if (!Files.isDirectory(dir)) {
            return "";
        }
        StringBuilder all = new StringBuilder();
        try (Stream<Path> files = Files.list(dir)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".txt")).toList()) {
                all.append(Files.readString(file)).append('\n');
            }
        } catch (IOException e) {
            return all.toString();
        }
        return all.toString();
    }

    private static String clean(String output) {
        return output == null ? "" : ANSI.matcher(output).replaceAll("");
    }

    /** The end of what was printed, with each line cut short: a failing Spring test prints lines thousands of characters long. */
    private static String tail(String output) {
        List<String> lines = clean(output).lines().toList();
        return String.join("\n", lines.subList(Math.max(0, lines.size() - SHOWN_LINES), lines.size()).stream()
                .map(line -> line.length() <= LONGEST_LINE ? line : line.substring(0, LONGEST_LINE) + " …").toList());
    }

    // --- What people see -----------------------------------------------------------------------------------------------

    /**
     * The regression tests on a change request, if any were asked for. Only developers see test names and output; everyone
     * else sees how many passed and failed, and which parts of the WMS the failures are in.
     */
    static View view(ChangeRequest change, String head, boolean developer, ObjectMapper mapper) {
        if (change.getTestsState() == null) {
            return null;
        }
        Report report = null;
        if (change.getTestsReport() != null) {
            try {
                report = mapper.readValue(change.getTestsReport(), Report.class);
            } catch (RuntimeException e) {
                report = null;
            }
        }
        return new View(change.getTestsState(), change.getTestsCommit() != null && change.getTestsCommit().equals(head),
                change.getTestsStartedBy(), change.getTestsStartedAt(), change.getTestsFinishedAt(),
                report == null ? null : shown(report.server(), developer), report == null ? null : shown(report.screens(), developer));
    }

    private static Part shown(Part part, boolean developer) {
        if (part == null || developer) {
            return part;
        }
        LinkedHashSet<String> areas = new LinkedHashSet<>();
        for (String failure : part.failures()) {
            String area = failure.startsWith("The ") ? failure : WmsAreas.of(failure.split(" > ")[0].replace('.', '/'));
            areas.add(area == null ? "the WMS" : area);
        }
        return new Part(part.passed(), part.failed(), new ArrayList<>(areas), null);
    }

    /** The real tests: Maven in the test copy for the server; the type check and Vitest in the checkout for the screens. */
    private static final class Real implements Runner {
        @Override
        public Workspace.Result server(Workspace workspace, Path copy) {
            return Workspace.runIn(copy.resolve("backend"), Duration.ofMinutes(30), Commands.maven(workspace, "-B", "test"));
        }

        @Override
        public Workspace.Result screens(Workspace workspace) {
            if (!Files.isDirectory(workspace.resolve("frontend/node_modules"))) {
                Workspace.Result installed = workspace.run(Duration.ofMinutes(10), Commands.node("npm", "ci", "--no-audit", "--no-fund"),
                        "frontend");
                if (installed.code() != 0) {
                    return new Workspace.Result(installed.code(), "Installing what the screens need failed\n" + installed.output());
                }
            }
            Workspace.Result types = workspace.run(Duration.ofMinutes(5), Commands.node("npx", "tsc", "--noEmit", "-p", "."), "frontend");
            if (types.code() != 0) {
                return new Workspace.Result(types.code(), "TYPE CHECK FAILED\n" + types.output());
            }
            return workspace.run(Duration.ofMinutes(15), Commands.node("npx", "vitest", "run"), "frontend");
        }
    }
}
