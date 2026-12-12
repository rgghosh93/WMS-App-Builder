package com.wms.builder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import com.wms.builder.llm.Llm;
import com.wms.builder.llm.LlmGateway;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The App Builder end to end, with a scripted stand-in for Claude and a small git repository of its own in place of the
 * WMS code: a change request is made, the agent reads and changes files, is refused what it may not touch, and its work
 * is committed to the change request's branch.
 */
@SpringBootTest(properties = {"wms.builder.enabled=true", "wms.builder.checks=false", "wms.builder.preview-ports=18090-18094"})
@AutoConfigureMockMvc
class BuilderTest {

    private static final Path HOME = temp();
    private static final Path SOURCE = HOME.resolve("source");
    /** What previews were sent to make their administrator. */
    private static final List<String> SETUPS = new java.util.concurrent.CopyOnWriteArrayList<>();

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private ScriptedLlm llm;
    @Autowired private PreviewManager previews;
    @Autowired private TestDataService testData;
    @Autowired private RegressionTests regression;

    @TestConfiguration
    static class Script {
        @Bean
        @Primary
        ScriptedLlm scriptedLlm() {
            return new ScriptedLlm();
        }
    }

    private static final String MARKETPLACE_KEY = "a-marketplace-key-for-tests";

    @DynamicPropertySource
    static void repository(DynamicPropertyRegistry registry) throws Exception {
        Files.createDirectories(SOURCE.resolve("docs"));
        Files.writeString(SOURCE.resolve("docs/hello.txt"), "Hello\nfrom the WMS\n");
        git(SOURCE, "init", "--quiet", "--initial-branch=main");
        git(SOURCE, "-c", "user.name=t", "-c", "user.email=t@t", "add", "--all");
        Files.writeString(SOURCE.resolve("docs/doors.txt"), "Door 1\n");
        Files.writeString(SOURCE.resolve("docs/accept.txt"), "Hello\n");
        Files.writeString(SOURCE.resolve("docs/summary.txt"), "Hello\n");
        Files.writeString(SOURCE.resolve("docs/gates.txt"), "Door 1\n");
        // A server and screens, for the regression tests to run on.
        Files.createDirectories(SOURCE.resolve("backend"));
        Files.writeString(SOURCE.resolve("backend/README.txt"), "The server\n");
        Files.createDirectories(SOURCE.resolve("frontend"));
        Files.writeString(SOURCE.resolve("frontend/README.txt"), "The screens\n");
        git(SOURCE, "-c", "user.name=t", "-c", "user.email=t@t", "add", "--all");
        git(SOURCE, "-c", "user.name=t", "-c", "user.email=t@t", "commit", "--quiet", "-m", "start");
        git(SOURCE, "branch", "builder");
        registry.add("wms.builder.source", SOURCE::toString);
        registry.add("wms.marketplace.key", () -> MARKETPLACE_KEY);
        registry.add("wms.builder.workdir", () -> HOME.resolve("work").toString());
    }

    @BeforeEach
    void freshScript() {
        llm.reset();
        SETUPS.clear();
        MADE.clear();
        previews.useLauncher(BuilderTest::healthOnly);
    }

    @Test
    void theAgentChangesTheCodeOnTheChangeRequestsOwnBranch() throws Exception {
        llm.uses("Let me look at the greeting.", ScriptedLlm.call("c1", "read_file", Map.of("path", "docs/hello.txt")));
        llm.uses(null,
                ScriptedLlm.call("c2", "edit_file", Map.of("path", "docs/hello.txt", "old_text", "Hello\n", "new_text", "Hello there\n")),
                ScriptedLlm.call("c3", "write_file", Map.of("path", ".github/workflows/x.yml", "content", "on: push")),
                ScriptedLlm.call("c4", "write_file", Map.of("path", "backend/src/main/resources/db/migration/V31__x.sql", "content", "")),
                ScriptedLlm.call("c5", "read_file", Map.of("path", "../outside.txt")));
        llm.uses("The greeting now says hello there.", ScriptedLlm.call("c6", "report_change", SUMMARY));

        String id = building("Make the greeting friendlier\nIt is too short.");
        JsonNode done = settled(id);
        assertThat(done.at("/change/title").asString()).isEqualTo("Make the greeting friendlier");
        assertThat(done.at("/change/status").asString()).isEqualTo("DRAFTING");
        String number = done.at("/change/number").asString();
        assertThat(done.at("/lastProblem").isNull()).isTrue();
        List<String> roles = done.get("entries").valueStream().map(e -> e.get("role").asString()).toList();
        // The plan, its approval, then the building.
        assertThat(roles).containsExactly("PERSON", "AGENT", "RESULTS", "PERSON", "AGENT", "RESULTS", "AGENT", "RESULTS", "AGENT", "RESULTS");

        JsonNode read = done.at("/entries/5/blocks/0");
        assertThat(read.get("type").asString()).isEqualTo("tool_result");
        assertThat(read.get("content").asString()).contains("1\tHello", "2\tfrom the WMS");

        JsonNode results = done.at("/entries/7/blocks");
        assertThat(results.get(0).get("error").asBoolean()).isFalse();
        assertThat(results.get(1).get("error").asBoolean()).isTrue();
        assertThat(results.get(1).get("content").asString()).contains("can't be changed by the App Builder");
        assertThat(results.get(2).get("content").asString()).contains("numbered from V1000__");
        assertThat(results.get(3).get("content").asString()).contains("outside the WMS code");

        assertThat(done.at("/files").valueStream().map(JsonNode::asString).toList()).containsExactly("M docs/hello.txt");
        assertThat(done.at("/inputTokens").asLong()).isEqualTo(400);
        assertThat(done.at("/outputTokens").asLong()).isEqualTo(40);

        Path work = HOME.resolve("work").resolve(number);
        assertThat(Files.readString(work.resolve("docs/hello.txt"))).isEqualTo("Hello there\nfrom the WMS\n");
        assertThat(git(work, "rev-parse", "--abbrev-ref", "HEAD").strip()).isEqualTo("change/" + number.toLowerCase());
        assertThat(git(work, "log", "-1", "--format=%s").strip()).isEqualTo(number + " Make the greeting friendlier");
        assertThat(Files.readString(SOURCE.resolve("docs/hello.txt"))).as("where it started from").isEqualTo("Hello\nfrom the WMS\n");

        // Every call had the same tools, and was told which stage it was at; the last one carried the whole conversation.
        assertThat(llm.requests).hasSize(4);
        assertThat(llm.requests.stream().map(Llm.Request::tools).distinct()).hasSize(1);
        assertThat(llm.requests.getFirst().system()).endsWith(BuilderAgent.PLANNING_NOW);
        assertThat(llm.requests.subList(1, 4).stream().map(Llm.Request::system).distinct()).containsExactly(
                BuilderAgent.SYSTEM + BuilderAgent.BUILDING_NOW);
        assertThat(llm.requests.getLast().messages()).hasSize(7);

        // Saying more carries the same conversation on.
        llm.says("Done.");
        mvc.perform(post("/api/builder/changes/" + id + "/messages").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"Thanks\"}")).andExpect(status().isAccepted());
        settled(id);
        List<Llm.Message> carried = llm.requests.getLast().messages();
        assertThat(carried).hasSize(9);
        assertThat(carried.getLast().blocks()).containsExactly(new Llm.ToolResult("c6", "The summary is shown to them.", false),
                new Llm.Text("Thanks"));
        assertThat(carried.get(7).role()).isEqualTo(Llm.Role.ASSISTANT);

        mvc.perform(get("/api/builder/changes")).andExpect(jsonPath("$[?(@.number == '" + number + "')].working").value(false));
    }

    @Test
    void oneRunAtATimeAndItCanBeStopped() throws Exception {
        CountDownLatch thinking = new CountDownLatch(1);
        CountDownLatch carryOn = new CountDownLatch(1);
        llm.then(() -> {
            thinking.countDown();
            await(carryOn);
            return ScriptedLlm.reply(Llm.Stop.TOOL_USE, List.of(ScriptedLlm.call("c1", "list_files", Map.of())));
        });

        String id = json(mvc.perform(post("/api/builder/changes").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"Add a field\"}")).andReturn().getResponse().getContentAsString()).at("/change/id").asString();
        assertThat(thinking.await(10, TimeUnit.SECONDS)).isTrue();

        mvc.perform(post("/api/builder/changes/" + id + "/messages").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"Also another\"}")).andExpect(status().isConflict());
        mvc.perform(post("/api/builder/changes/" + id + "/stop")).andExpect(status().isOk());
        carryOn.countDown();

        JsonNode stopped = settled(id);
        assertThat(stopped.at("/lastProblem").asString()).startsWith("Stopped as asked");
        assertThat(stopped.get("entries").valueStream().map(e -> e.get("role").asString()).toList())
                .containsExactly("PERSON", "AGENT", "RESULTS");
        assertThat(llm.requests).hasSize(1);
    }

    @Test
    void whatTheModelSaysWentWrongIsShown() throws Exception {
        llm.then(() -> {
            throw new LlmGateway.LlmException("Claude is busy or the account's limit is reached. Try again in a minute.", null);
        });
        String id = json(mvc.perform(post("/api/builder/changes").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"Add a report\"}")).andReturn().getResponse().getContentAsString()).at("/change/id").asString();
        assertThat(settled(id).at("/lastProblem").asString()).isEqualTo("Claude is busy or the account's limit is reached. Try again in a minute.");
    }

    @Test
    void somethingHasToBeSaid() throws Exception {
        mvc.perform(post("/api/builder/changes").contentType(MediaType.APPLICATION_JSON).content("{\"text\":\"  \"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/builder/status")).andExpect(jsonPath("$.enabled").value(true));
        mvc.perform(get("/api/navigation/modules")).andExpect(jsonPath("$[?(@.id == 'administration')].pages[?(@.id == 'app-builder')]").exists());
    }

    @Test
    void anAcceptedChangeGoesOntoTheBuilderBranch() throws Exception {
        String id = changed("docs/accept.txt", "Hello\n", "Good morning\n");

        mvc.perform(post("/api/builder/changes/" + id + "/accept")).andExpect(status().isOk())
                .andExpect(jsonPath("$.change.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.accepted.by").value("TEST"))
                .andExpect(jsonPath("$.accepted.into").value("builder"))
                .andExpect(jsonPath("$.accepted.upToDate").value(true));

        assertThat(git(SOURCE, "show", "builder:docs/accept.txt")).isEqualTo("Good morning\n");
        assertThat(git(SOURCE, "log", "-1", "--format=%s", "builder")).startsWith("Accept CR-");
        assertThat(git(SOURCE, "show", "main:docs/accept.txt")).as("the base").isEqualTo("Hello\n");

        // Once accepted, it is done: nothing more is said, tested, accepted or closed, and what it says stays to be read.
        String accepted = "This change request is accepted, so it can't be changed any more. Start a new change request for anything else.";
        mvc.perform(post("/api/builder/changes/" + id + "/accept")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(accepted));
        mvc.perform(post("/api/builder/changes/" + id + "/messages").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"Say good day instead\"}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(accepted));
        mvc.perform(post("/api/builder/changes/" + id + "/regression")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(accepted));
        mvc.perform(post("/api/builder/changes/" + id + "/discard").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isConflict());
        mvc.perform(get("/api/builder/changes/" + id)).andExpect(jsonPath("$.change.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.entries").isNotEmpty());
        assertThat(git(SOURCE, "show", "builder:docs/accept.txt")).isEqualTo("Good morning\n");
    }

    @Test
    void anAcceptedChangeHasAFinalSummaryForTheBusiness() throws Exception {
        String id = changed("docs/summary.txt", "Hello\n", "Good morning\n");
        mvc.perform(post("/api/builder/changes/" + id + "/summary")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("The final summary is written once the change request is accepted"));
        mvc.perform(post("/api/builder/changes/" + id + "/accept")).andExpect(status().isOk())
                .andExpect(jsonPath("$.summary").value(org.hamcrest.Matchers.nullValue()));

        Map<String, Object> written = Map.of("overview", "The docs now greet people with good morning.",
                "built", List.of(Map.of("area", "Docs", "what", "The greeting says good morning.")),
                "implement", List.of("Nothing needs setting up."),
                "test", List.of(Map.of("scenario", "The greeting", "steps", List.of("Open the docs"), "expect", "It says good morning.")));
        llm.reset();
        llm.uses(null, ScriptedLlm.call("s1", FinalSummaries.TOOL, written));
        mvc.perform(post("/api/builder/changes/" + id + "/summary")).andExpect(status().isAccepted());
        JsonNode summary = summaryDone(id);
        assertThat(summary.at("/state").asString()).isEqualTo("READY");
        assertThat(summary.at("/by").asString()).isEqualTo("TEST");
        assertThat(summary.at("/summary/overview").asString()).isEqualTo("The docs now greet people with good morning.");
        assertThat(summary.at("/summary/test/0/expect").asString()).isEqualTo("It says good morning.");

        // The marketplace reads it with its key, and nobody signed in.
        mvc.perform(get(MarketplaceFeed.PATH + "/changes").header("Authorization", "Bearer not-the-key"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(MarketplaceFeed.PATH + "/changes").header("Authorization", "Bearer " + MARKETPLACE_KEY))
                .andExpect(status().isOk()).andExpect(jsonPath("$.builder").value(true))
                .andExpect(jsonPath("$.changes[?(@.id == '" + id + "')].status").value("ACCEPTED"))
                .andExpect(jsonPath("$.changes[?(@.id == '" + id + "')].summary.summary.overview")
                        .value("The docs now greet people with good morning."))
                // The plan as the business saw it, never how it was built; and what it took to build.
                .andExpect(jsonPath("$.changes[?(@.id == '" + id + "')].plan.summary").value("Change the docs so they read better."))
                .andExpect(jsonPath("$.changes[?(@.id == '" + id + "')].plan.requirements[0].requirement").value("The docs say it more kindly"))
                .andExpect(jsonPath("$.changes[?(@.id == '" + id + "')].plan.technical_notes").isEmpty())
                .andExpect(jsonPath("$.changes[?(@.id == '" + id + "')].usage[0].model").value("scripted"))
                .andExpect(jsonPath("$.changes[?(@.id == '" + id + "')].usage[0].inputTokens").value(300));

        // It is written from what was asked and reported, never from the code.
        Llm.Request sent = llm.requests.getFirst();
        assertThat(sent.tools()).extracting(Llm.Tool::name).containsExactly(FinalSummaries.TOOL);
        String material = ((Llm.Text) sent.messages().getFirst().blocks().getFirst()).text();
        assertThat(material).contains("Change docs/summary.txt", "\"headline\":\"Done.\"", "accepted by TEST");
        assertThat(material).doesNotContain("old_text", "Good morning");

        // Written again, a failure keeps the summary there was.
        llm.reset();
        llm.says("I can't.");
        mvc.perform(post("/api/builder/changes/" + id + "/summary")).andExpect(status().isAccepted());
        summary = summaryDone(id);
        assertThat(summary.at("/state").asString()).isEqualTo("FAILED");
        assertThat(summary.at("/problem").asString()).isEqualTo("The summary couldn't be written. Try again.");
        assertThat(summary.at("/summary/overview").asString()).isEqualTo("The docs now greet people with good morning.");
    }

    private JsonNode summaryDone(String id) throws Exception {
        Instant until = Instant.now().plus(Duration.ofSeconds(20));
        while (Instant.now().isBefore(until)) {
            JsonNode summary = json(mvc.perform(get("/api/builder/changes/" + id)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString()).get("summary");
            if (summary != null && !summary.isNull() && !"WRITING".equals(summary.at("/state").asString())) {
                return summary;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("The summary was still being written after 20 seconds");
    }

    @Test
    void aChangeThatClashesIsNotAccepted() throws Exception {
        String id = changed("docs/doors.txt", "Door 1\n", "Dock door 1\n");
        // Meanwhile someone else's change to the same line was accepted.
        git(SOURCE, "checkout", "--quiet", "builder");
        Files.writeString(SOURCE.resolve("docs/doors.txt"), "Door one\n");
        git(SOURCE, "-c", "user.name=t", "-c", "user.email=t@t", "commit", "--quiet", "-am", "someone else");
        git(SOURCE, "checkout", "--quiet", "main");
        String before = git(SOURCE, "rev-parse", "builder");

        mvc.perform(post("/api/builder/changes/" + id + "/accept")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.startsWith("This change clashes with changes already accepted")))
                .andExpect(jsonPath("$.errors.files").value("docs/doors.txt"));
        assertThat(git(SOURCE, "rev-parse", "builder")).isEqualTo(before);
        mvc.perform(get("/api/builder/changes/" + id)).andExpect(jsonPath("$.change.status").value("DRAFTING"))
                .andExpect(jsonPath("$.change.working").value(false));
    }

    @Test
    void nothingChangedIsNothingToAccept() throws Exception {
        llm.says("Which owners should this apply to?");
        llm.uses(null, ScriptedLlm.call("p1", "propose_plan", PLAN));
        String id = json(mvc.perform(post("/api/builder/changes").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"Add a field\"}")).andReturn().getResponse().getContentAsString()).at("/change/id").asString();
        settled(id);
        mvc.perform(post("/api/builder/changes/" + id + "/accept")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("There is nothing to accept yet: the agent hasn't changed anything"));
    }

    @Test
    void aPreviewRunsTheChangeUntilTheAgentWorksOnItAgain() throws Exception {
        String id = changed("docs/hello.txt", "Hello\n", "Hi\n");

        mvc.perform(post("/api/builder/changes/" + id + "/preview")).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.preview.state").exists());
        JsonNode running = null;
        Instant until = Instant.now().plus(Duration.ofSeconds(20));
        while (Instant.now().isBefore(until)) {
            running = json(mvc.perform(get("/api/builder/changes/" + id)).andReturn().getResponse().getContentAsString()).get("preview");
            if ("RUNNING".equals(running.get("state").asString())) {
                break;
            }
            Thread.sleep(100);
        }
        assertThat(running.get("state").asString()).isEqualTo("RUNNING");
        assertThat(running.get("url").asString()).matches("http://127\\.0\\.0\\.1:1809[0-4]");
        assertThat(running.get("upToDate").asBoolean()).isTrue();
        Path data = HOME.resolve("work").resolve(json(mvc.perform(get("/api/builder/changes/" + id)).andReturn().getResponse()
                .getContentAsString()).at("/change/number").asString()).resolve("backend/data");
        if (Boolean.getBoolean("wms.test.postgres")) {
            // PostgreSQL can't be copied here: the preview has the demo warehouse, and an administrator
            // made for whoever started it.
            assertThat(running.get("data").asString()).isEqualTo("DEMO");
            assertThat(running.at("/signIn/userCode").asString()).isNotBlank();
            assertThat(running.at("/signIn/password").asString()).hasSizeGreaterThanOrEqualTo(12);
        } else {
            // It runs on a copy of this WMS's data, which has its users: you sign in with your own account.
            assertThat(running.get("data").asString()).isEqualTo("COPY");
            assertThat(running.get("copiedAt").isNull()).isFalse();
            assertThat(running.at("/signIn/userCode").isNull()).isTrue();
            assertThat(running.at("/signIn/note").asString()).startsWith("Sign in with your own WMS account");
            assertThat(data.resolve("wms.mv.db")).exists();
            try (java.sql.Connection copy = java.sql.DriverManager.getConnection("jdbc:h2:file:" + data.resolve("wms").toAbsolutePath()
                    + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH", "wms", "");
                 java.sql.ResultSet rows = copy.createStatement().executeQuery("SELECT COUNT(*) FROM builder_changes")) {
                rows.next();
                assertThat(rows.getLong(1)).as("the copy has what the WMS had").isPositive();
            }

            // Started again keeping its data, the copy stays; started fresh, it is copied again.
            Files.writeString(data.resolve("kept.txt"), "test data");
            mvc.perform(post("/api/builder/changes/" + id + "/preview").param("keepData", "true")).andExpect(status().isAccepted());
            running(id);
            assertThat(data.resolve("kept.txt")).exists();
            mvc.perform(post("/api/builder/changes/" + id + "/preview")).andExpect(status().isAccepted());
            running(id);
            assertThat(data.resolve("kept.txt")).doesNotExist();
        }

        llm.says("Nothing to change.");
        mvc.perform(post("/api/builder/changes/" + id + "/messages").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"Anything else?\"}")).andExpect(jsonPath("$.preview").isEmpty());

        settled(id);
        mvc.perform(post("/api/builder/changes/" + id + "/preview")).andExpect(status().isAccepted());
        mvc.perform(delete("/api/builder/changes/" + id + "/preview")).andExpect(status().isOk()).andExpect(jsonPath("$.preview").isEmpty());
        // Stopped, the copy is deleted with it.
        assertThat(data).doesNotExist();
    }

    @Test
    void aChangeIsPlannedAndApprovedBeforeAnythingIsBuilt() throws Exception {
        // While planning it can look at the WMS but not change it, and it ends with its plan.
        llm.uses(null, ScriptedLlm.call("a1", "read_file", Map.of("path", "docs/hello.txt")),
                ScriptedLlm.call("a2", "edit_file", Map.of("path", "docs/hello.txt", "old_text", "Hello\n", "new_text", "Hi\n")));
        llm.uses("Here is my plan.", ScriptedLlm.call("p1", "propose_plan", PLAN));
        String id = create("Kinder greeting");
        JsonNode planned = settled(id);
        assertThat(planned.at("/change/planning").asBoolean()).isTrue();
        assertThat(planned.at("/plan/latest").asString()).isEqualTo("p1");
        assertThat(planned.at("/plan/approvedId").isNull()).isTrue();
        assertThat(planned.at("/entries/2/blocks/0/error").asBoolean()).isFalse();
        assertThat(planned.at("/entries/2/blocks/1/content").asString()).startsWith("Not done: nothing is built until the person approves a plan");
        assertThat(planned.at("/entries/4/blocks/0/content").asString()).isEqualTo("The plan is shown to them to approve.");
        assertThat(planned.at("/files").size()).isZero();
        assertThat(llm.requests).hasSize(2);
        assertThat(llm.requests.getFirst().system()).endsWith(BuilderAgent.PLANNING_NOW);
        mvc.perform(get("/api/builder/changes")).andExpect(jsonPath("$[?(@.id == '" + id + "')].planning").value(true))
                // A plan that names no functional area is put in the one its words point to: none here.
                .andExpect(jsonPath("$[?(@.id == '" + id + "')].area").value("Other"));

        // Asked to change it, the agent proposes it again; only the latest plan can be approved.
        Map<String, Object> more = new java.util.HashMap<>(PLAN);
        more.put("summary", "Kinder words, and a goodbye.");
        more.put("functional_area", "Packing");
        llm.uses(null, ScriptedLlm.call("p2", "propose_plan", more));
        mvc.perform(post("/api/builder/changes/" + id + "/messages").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"Add a goodbye too\"}")).andExpect(status().isAccepted());
        assertThat(settled(id).at("/plan/latest").asString()).isEqualTo("p2");
        // The area the latest plan chose is the one it is listed in.
        mvc.perform(get("/api/builder/changes")).andExpect(jsonPath("$[?(@.id == '" + id + "')].area").value("Packing"));
        mvc.perform(post("/api/builder/changes/" + id + "/plan/approve").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"callId\":\"p1\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.detail").value("There is a newer plan. Read that one before approving it."));

        // Approved, it builds what the plan says.
        llm.uses(null, ScriptedLlm.call("b1", "edit_file", Map.of("path", "docs/hello.txt", "old_text", "Hello\n", "new_text", "Hi\n")),
                ScriptedLlm.call("b2", "propose_plan", PLAN));
        llm.uses(null, ScriptedLlm.call("b3", "report_change", SUMMARY));
        approve(id, "p2");
        JsonNode built = settled(id);
        assertThat(built.at("/change/planning").asBoolean()).isFalse();
        assertThat(built.at("/plan/approvedId").asString()).isEqualTo("p2");
        assertThat(built.at("/plan/approvedBy").asString()).isEqualTo("TEST");
        assertThat(built.at("/files/0").asString()).isEqualTo("M docs/hello.txt");
        assertThat(llm.requests.getLast().system()).endsWith(BuilderAgent.BUILDING_NOW);
        List<Llm.Message> sent = llm.requests.get(3).messages();
        assertThat(sent.getLast().blocks()).containsExactly(new Llm.ToolResult("p2", "The plan is shown to them to approve.", false),
                new Llm.Text(BuilderService.PLAN_APPROVED));
        // Once it is approved, it isn't planned again.
        assertThat(llm.requests.getLast().messages().getLast().blocks().get(1)).isEqualTo(new Llm.ToolResult("b2",
                "Not done: the plan is approved already, so build it. Say in your summary where what you built differs from it.", true));
        mvc.perform(post("/api/builder/changes/" + id + "/plan/approve").contentType(MediaType.APPLICATION_JSON)
                .content("{\"callId\":\"p2\"}")).andExpect(status().isConflict()).andExpect(jsonPath("$.detail").value("The plan is approved already"));
    }

    @Test
    void anAgentThatFinishesPlanningWithoutAPlanIsAskedOnceForIt() throws Exception {
        llm.says("I would add a field to the order.");
        llm.uses(null, ScriptedLlm.call("p1", "propose_plan", PLAN));
        String id = create("Add a field");
        JsonNode planned = settled(id);
        assertThat(planned.at("/plan/latest").asString()).isEqualTo("p1");
        assertThat(llm.requests).hasSize(2);
        assertThat(llm.requests.getLast().messages().getLast().blocks()).containsExactly(new Llm.Text(BuilderAgent.PLAN_PLEASE));

        // There is nothing to approve without a plan, nor while questions wait.
        llm.uses(null, ScriptedLlm.call("q1", "ask_questions", Map.of("questions", List.of(Map.of("question", "Which orders?")))));
        mvc.perform(post("/api/builder/changes/" + id + "/messages").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"Can it be optional?\"}")).andExpect(status().isAccepted());
        settled(id);
        mvc.perform(post("/api/builder/changes/" + id + "/plan/approve").contentType(MediaType.APPLICATION_JSON)
                .content("{\"callId\":\"p1\"}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("The agent has questions waiting. Answer them first; it may change the plan."));
    }

    /** A real picture: one PNG pixel. */
    private static final String PIXEL = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==";

    @Test
    void picturesGoWithWhatIsSaidAndAreShownToTheAgent() throws Exception {
        llm.uses(null, ScriptedLlm.call("p1", "propose_plan", PLAN));
        Map<String, Object> picture = Map.of("name", "receiving.png", "mediaType", "image/png", "data", PIXEL);
        String id = json(mvc.perform(post("/api/builder/changes").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("text", "This screen needs a temperature", "images", List.of(picture)))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).at("/change/id").asString();
        JsonNode planned = settled(id);
        JsonNode shown = planned.at("/entries/0/blocks/1");
        assertThat(shown.get("type").asString()).isEqualTo("image");
        assertThat(shown.get("mediaType").asString()).isEqualTo("image/png");
        assertThat(shown.get("name").asString()).isEqualTo("receiving.png");
        assertThat(shown.has("data")).as("the picture is fetched on its own, not with the conversation").isFalse();

        // The agent is sent the picture itself, after the words.
        List<Llm.Block> sent = llm.requests.getFirst().messages().getFirst().blocks();
        assertThat(sent.get(0)).isEqualTo(new Llm.Text("This screen needs a temperature"));
        assertThat(sent.get(1)).isEqualTo(new Llm.Image(shown.get("id").asString(), "image/png", "receiving.png", PIXEL));

        byte[] bytes = mvc.perform(get("/api/builder/changes/" + id + "/images/" + shown.get("id").asString()))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().contentType("image/png"))
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(bytes).isEqualTo(java.util.Base64.getDecoder().decode(PIXEL));
        mvc.perform(get("/api/builder/changes/" + id + "/images/" + java.util.UUID.randomUUID())).andExpect(status().isNotFound());

        // People who aren't developers see the pictures too.
        com.wms.users.DesktopUser analyst = new com.wms.users.DesktopUser(java.util.UUID.randomUUID(), "ANNA", "Anna Analyst",
                java.util.Set.of(com.wms.users.Permission.DESKTOP, com.wms.users.Permission.APP_BUILDER), false);
        mvc.perform(get("/api/builder/changes/" + id).requestAttr(com.wms.users.DesktopUser.ATTRIBUTE, analyst))
                .andExpect(jsonPath("$.entries[0].blocks[1].type").value("image"));

        // Only pictures, whatever they say they are; not too many; a message can be a picture alone.
        mvc.perform(post("/api/builder/changes/" + id + "/messages").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("text", "x", "images", List.of(Map.of("mediaType", "image/png", "data", "aGVsbG8="))))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors['images[0]']").value("isn't a PNG, JPEG, GIF or WebP picture"));
        mvc.perform(post("/api/builder/changes/" + id + "/messages").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("text", "x", "images", java.util.Collections.nCopies(6, picture)))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value("Add at most 5 pictures at a time"));
        mvc.perform(post("/api/builder/changes").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("text", " ", "images", List.of(picture)))))
                .andExpect(status().isBadRequest());
        llm.uses(null, ScriptedLlm.call("p2", "propose_plan", PLAN));
        mvc.perform(post("/api/builder/changes/" + id + "/messages").contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("images", List.of(picture))))).andExpect(status().isAccepted());
        settled(id);
        List<Llm.Block> again = llm.requests.getLast().messages().getLast().blocks();
        assertThat(again.getLast()).isInstanceOf(Llm.Image.class);
        assertThat(((Llm.Image) again.getLast()).data()).isEqualTo(PIXEL);
    }

    /** A Word document, as Word saves one: its text is in word/document.xml, inside a zip. */
    static String word(String body) throws Exception {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(bytes)) {
            zip.putNextEntry(new java.util.zip.ZipEntry("[Content_Types].xml"));
            zip.write("<Types/>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zip.putNextEntry(new java.util.zip.ZipEntry("word/document.xml"));
            zip.write(("<?xml version=\"1.0\" encoding=\"UTF-8\"?><w:document xmlns:w=\"http://schemas.openxmlformats.org/"
                    + "wordprocessingml/2006/main\" xmlns:mc=\"http://schemas.openxmlformats.org/markup-compatibility/2006\">"
                    + "<w:body>" + body + "</w:body></w:document>").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        return java.util.Base64.getEncoder().encodeToString(bytes.toByteArray());
    }

    @Test
    void aWordDocumentIsReadAsTextThatKeepsItsShape() throws Exception {
        String body = "<w:p><w:pPr><w:pStyle w:val=\"Heading1\"/></w:pPr><w:r><w:t>Chilled receiving</w:t></w:r></w:p>"
                + "<w:p><w:r><w:t xml:space=\"preserve\">Receivers record </w:t></w:r><w:r><w:t>the temperature.</w:t></w:r></w:p>"
                + "<w:p><w:pPr><w:numPr><w:ilvl w:val=\"0\"/></w:numPr></w:pPr><w:r><w:t>Below 5 degrees</w:t></w:r></w:p>"
                + "<w:tbl><w:tr><w:tc><w:p><w:r><w:t>Item</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>Limit</w:t></w:r></w:p></w:tc></w:tr>"
                + "<w:tr><w:tc><w:p><w:r><w:t>Milk</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>5</w:t></w:r></w:p></w:tc></w:tr></w:tbl>"
                + "<w:p><w:r><mc:AlternateContent><mc:Choice><w:t>Box</w:t></mc:Choice><mc:Fallback><w:t>Box again</w:t></mc:Fallback>"
                + "</mc:AlternateContent></w:r></w:p>";
        Documents.Read read = Documents.read("Chilled.docx", java.util.Base64.getDecoder().decode(word(body)), "documents[0]");
        assertThat(read.kind()).isEqualTo(Documents.Kind.WORD);
        assertThat(read.text()).isEqualTo("""
                # Chilled receiving
                Receivers record the temperature.
                - Below 5 degrees
                | Item | Limit |
                | Milk | 5 |
                Box""");

        // Nothing outside the document is fetched.
        String outside = "<?xml version=\"1.0\"?><!DOCTYPE d [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><d><t>&x;</t></d>";
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> Documents.wordText(
                new java.io.ByteArrayInputStream(outside.getBytes(java.nio.charset.StandardCharsets.UTF_8))))
                .isInstanceOf(javax.xml.stream.XMLStreamException.class);
    }

    @Test
    void documentsAreReadByTheAgentFirstAndThePlanSaysWhereEachRequirementComesFrom() throws Exception {
        Map<String, Object> plan = new java.util.LinkedHashMap<>(PLAN);
        plan.put("requirements", List.of(Map.of("requirement", "Receiving asks for the temperature", "source", "Section 1")));
        llm.uses(null, ScriptedLlm.call("p1", "propose_plan", plan));
        String text = "# Chilled receiving\nReceivers record the temperature.";
        Map<String, Object> notes = Map.of("name", "requirements.md",
                "data", java.util.Base64.getEncoder().encodeToString(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        String pdf = java.util.Base64.getEncoder().encodeToString(
                "%PDF-1.4\n1 0 obj << /Type /Pages /Count 1 >> endobj 2 0 obj << /Type /Page >> endobj\n%%EOF"
                        .getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
        Map<String, Object> spec = Map.of("name", "Spec.pdf", "data", pdf);

        // A document alone can start a change request: it says what is wanted.
        String id = json(mvc.perform(post("/api/builder/changes").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("documents", List.of(notes, spec)))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).at("/change/id").asString();
        JsonNode planned = settled(id);
        assertThat(planned.at("/change/title").asString()).isEqualTo("Build what requirements.md describes");
        JsonNode shown = planned.at("/entries/0/blocks/0");
        assertThat(shown.get("type").asString()).isEqualTo("document");
        assertThat(shown.get("name").asString()).isEqualTo("requirements.md");
        assertThat(shown.get("pdf").asBoolean()).isFalse();
        assertThat(shown.has("content")).as("the document is fetched on its own, not with the conversation").isFalse();
        assertThat(planned.at("/entries/0/blocks/1/pdf").asBoolean()).isTrue();
        assertThat(planned.at("/entries/0/blocks/1/pages").asInt()).isEqualTo(1);
        assertThat(planned.at("/plan/latest").isMissingNode()).isFalse();

        // The agent reads the text of a text document, and a PDF as it is; and it is told to start from them.
        List<Llm.Block> sent = llm.requests.getFirst().messages().getFirst().blocks();
        assertThat(sent.get(0)).isEqualTo(new Llm.Document(shown.get("id").asString(), false, "requirements.md", null, text));
        assertThat(((Llm.Document) sent.get(1)).content()).isEqualTo(pdf);
        assertThat(llm.requests.getFirst().system()).contains("requirements document");

        // Downloaded as it was attached, never shown in the page.
        String pdfId = planned.at("/entries/0/blocks/1/id").asString();
        mvc.perform(get("/api/builder/changes/" + id + "/documents/" + pdfId))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().contentType("application/pdf"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("Content-Disposition", org.hamcrest.Matchers.startsWith("attachment")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .bytes(java.util.Base64.getDecoder().decode(pdf)));
        mvc.perform(get("/api/builder/changes/" + id + "/documents/" + java.util.UUID.randomUUID())).andExpect(status().isNotFound());

        // Only documents the agent can read, saying why not.
        mvc.perform(post("/api/builder/changes/" + id + "/messages").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("documents", List.of(Map.of("name", "sheet.xlsx", "data", "aGVsbG8="))))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors['documents[0]']").value(org.hamcrest.Matchers.containsString("Attach a PDF, a Word document")));
        mvc.perform(post("/api/builder/changes/" + id + "/messages").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("documents", List.of(Map.of("name", "old.doc",
                                "data", java.util.Base64.getEncoder().encodeToString(new byte[] {(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, 1, 2})))))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors['documents[0]']").value(org.hamcrest.Matchers.containsString("Save it as .docx or PDF")));
        mvc.perform(post("/api/builder/changes/" + id + "/messages").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("documents", java.util.Collections.nCopies(4, notes)))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value("Attach at most 3 documents at a time"));

        // A Word document said with more words.
        llm.uses(null, ScriptedLlm.call("p2", "propose_plan", PLAN));
        mvc.perform(post("/api/builder/changes/" + id + "/messages").contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("text", "And this one", "documents", List.of(Map.of("name", "More.docx",
                        "data", word("<w:p><w:r><w:t>Also chilled pallets.</w:t></w:r></w:p>")))))))
                .andExpect(status().isAccepted());
        settled(id);
        List<Llm.Block> again = llm.requests.getLast().messages().getLast().blocks();
        assertThat(again.get(again.size() - 2)).isInstanceOf(Llm.Document.class);
        assertThat(((Llm.Document) again.get(again.size() - 2)).content()).isEqualTo("Also chilled pallets.");
        assertThat(again.getLast()).isEqualTo(new Llm.Text("And this one"));
    }

    @Test
    void theAgentAsksQuestionsAndWaitsForTheAnswers() throws Exception {
        llm.uses("Before I build this, a few questions.",
                ScriptedLlm.call("q1", "ask_questions", Map.of("intro", "Two things decide how staging works.", "questions", List.of(
                        Map.of("question", "How should stock get into staging?", "multiple", true, "recommended", "Inventory Move",
                                "options", List.of(Map.of("label", "Inventory Move"), Map.of("label", "Put-away", "description", "As a stop on the way"))),
                        Map.of("question", "Anything else?")))),
                ScriptedLlm.call("l1", "list_files", Map.of()));

        String id = json(mvc.perform(post("/api/builder/changes").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"Add staging\"}")).andReturn().getResponse().getContentAsString()).at("/change/id").asString();
        JsonNode waiting = settled(id);
        assertThat(waiting.at("/lastProblem").isNull()).isTrue();
        assertThat(waiting.at("/questions/callId").asString()).isEqualTo("q1");
        assertThat(waiting.at("/questions/intro").asString()).isEqualTo("Two things decide how staging works.");
        assertThat(waiting.at("/questions/questions/0/multiple").asBoolean()).isTrue();
        assertThat(waiting.at("/questions/questions/0/recommended").asString()).isEqualTo("Inventory Move");
        assertThat(waiting.at("/questions/questions/0/options/1/description").asString()).isEqualTo("As a stop on the way");
        assertThat(waiting.at("/questions/questions/1/options").size()).isZero();
        // What was asked for alongside the questions wasn't done.
        assertThat(waiting.at("/entries/2/blocks/0/callId").asString()).isEqualTo("l1");
        assertThat(waiting.at("/entries/2/blocks/0/error").asBoolean()).isTrue();

        mvc.perform(post("/api/builder/changes/" + id + "/answers").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"callId\":\"q1\",\"answers\":[{\"question\":0,\"chosen\":[\"Inventory Move\",\"Teleport\"]}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.q0").value("isn't one of the choices"))
                .andExpect(jsonPath("$.errors.q1").value("answer this"));

        llm.uses(null, ScriptedLlm.call("p1", "propose_plan", PLAN));
        mvc.perform(post("/api/builder/changes/" + id + "/answers").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"callId\":\"q1\",\"answers\":[{\"question\":0,\"chosen\":[\"Inventory Move\",\"Put-away\"]},"
                                + "{\"question\":1,\"chosen\":[],\"other\":\"Count it too\"}]}"))
                .andExpect(status().isAccepted());
        JsonNode answered = settled(id);
        assertThat(answered.at("/questions").isNull()).isTrue();

        Llm.Message sent = llm.requests.getLast().messages().getLast();
        assertThat(sent.role()).isEqualTo(Llm.Role.USER);
        assertThat(sent.blocks()).containsExactly(
                new Llm.ToolResult("l1", "Not done: ask_questions is used on its own. Do this again after the answers if it is still needed.", true),
                new Llm.ToolResult("q1", "1. How should stock get into staging?\nInventory Move, Put-away\n\n2. Anything else?\nCount it too", false));

        mvc.perform(post("/api/builder/changes/" + id + "/answers").contentType(MediaType.APPLICATION_JSON)
                .content("{\"callId\":\"q1\",\"answers\":[]}")).andExpect(status().isConflict());
    }

    @Test
    void answeringInOwnWordsAnswersTheQuestionsToo() throws Exception {
        llm.uses(null, ScriptedLlm.call("q2", "ask_questions", Map.of("questions", List.of(Map.of("question", "Which owners?")))));
        String id = json(mvc.perform(post("/api/builder/changes").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"Add a field\"}")).andReturn().getResponse().getContentAsString()).at("/change/id").asString();
        assertThat(settled(id).at("/questions/callId").asString()).isEqualTo("q2");

        llm.uses(null, ScriptedLlm.call("p1", "propose_plan", PLAN));
        mvc.perform(post("/api/builder/changes/" + id + "/messages").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"Only ACME\"}")).andExpect(status().isAccepted());
        assertThat(settled(id).at("/questions").isNull()).isTrue();
        assertThat(llm.requests.getLast().messages().getLast().blocks()).containsExactly(
                new Llm.ToolResult("q2", "They answered in their own words instead; see their message.", false), new Llm.Text("Only ACME"));
    }

    @Test
    void tooManyQuestionsAreSentBack() throws Exception {
        Map<String, Object> one = Map.of("question", "Why?");
        llm.uses(null, ScriptedLlm.call("q3", "ask_questions", Map.of("questions", List.of(one, one, one, one, one))));
        llm.says("I'll ask fewer.");
        llm.uses(null, ScriptedLlm.call("p1", "propose_plan", PLAN));
        String id = json(mvc.perform(post("/api/builder/changes").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"Add a field\"}")).andReturn().getResponse().getContentAsString()).at("/change/id").asString();
        JsonNode done = settled(id);
        assertThat(done.at("/questions").isNull()).isTrue();
        assertThat(done.at("/entries/2/blocks/0/content").asString()).startsWith("Ask at most 4 questions");
    }

    @Test
    void aClosedChangeRequestIsLeftAloneUntilItIsReopened() throws Exception {
        String id = changed("docs/hello.txt", "Hello\n", "Hiya\n");
        String number = json(mvc.perform(get("/api/builder/changes/" + id)).andReturn().getResponse().getContentAsString())
                .at("/change/number").asString();
        Path work = HOME.resolve("work").resolve(number);
        Files.createDirectories(work.resolve("backend/target/classes"));
        Files.writeString(work.resolve("backend/target/classes/built.txt"), "built");
        Files.createDirectories(work.resolve("frontend/node_modules/x"));

        mvc.perform(post("/api/builder/changes/" + id + "/discard").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Not needed after all\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.change.status").value("DISCARDED"))
                .andExpect(jsonPath("$.discarded.by").value("TEST"))
                .andExpect(jsonPath("$.discarded.reason").value("Not needed after all"));

        // What was built is cleared away; the change itself stays.
        Instant until = Instant.now().plus(Duration.ofSeconds(10));
        while (Files.exists(work.resolve("backend/target")) && Instant.now().isBefore(until)) {
            Thread.sleep(50);
        }
        assertThat(work.resolve("backend/target")).doesNotExist();
        assertThat(work.resolve("frontend/node_modules")).doesNotExist();
        assertThat(Files.readString(work.resolve("docs/hello.txt"))).isEqualTo("Hiya\nfrom the WMS\n");

        for (String refused : List.of("messages", "accept", "preview")) {
            mvc.perform(post("/api/builder/changes/" + id + "/" + refused).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"text\":\"More\",\"callId\":\"x\"}"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.detail").value("This change request is closed. Reopen it to carry on."));
        }
        mvc.perform(post("/api/builder/changes/" + id + "/discard")).andExpect(status().isConflict());

        mvc.perform(post("/api/builder/changes/" + id + "/reopen")).andExpect(status().isOk())
                .andExpect(jsonPath("$.change.status").value("DRAFTING"))
                .andExpect(jsonPath("$.discarded").isEmpty())
                .andExpect(jsonPath("$.files[0]").value("M docs/hello.txt"));
        mvc.perform(post("/api/builder/changes/" + id + "/reopen")).andExpect(status().isConflict());

        llm.says("Back on it.");
        mvc.perform(post("/api/builder/changes/" + id + "/messages").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"Carry on\"}")).andExpect(status().isAccepted());
        assertThat(settled(id).at("/lastProblem").isNull()).isTrue();
    }

    @Test
    void closingStopsTheAgentAfterTheStepItIsOn() throws Exception {
        CountDownLatch thinking = new CountDownLatch(1);
        CountDownLatch carryOn = new CountDownLatch(1);
        llm.then(() -> {
            thinking.countDown();
            await(carryOn);
            return ScriptedLlm.reply(Llm.Stop.TOOL_USE, List.of(ScriptedLlm.call("c1", "list_files", Map.of())));
        });
        String id = json(mvc.perform(post("/api/builder/changes").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"Add a field\"}")).andReturn().getResponse().getContentAsString()).at("/change/id").asString();
        assertThat(thinking.await(10, TimeUnit.SECONDS)).isTrue();

        mvc.perform(post("/api/builder/changes/" + id + "/discard")).andExpect(status().isOk())
                .andExpect(jsonPath("$.change.status").value("DISCARDED"));
        carryOn.countDown();

        JsonNode closed = settled(id);
        assertThat(closed.at("/change/status").asString()).isEqualTo("DISCARDED");
        assertThat(closed.at("/lastProblem").isNull()).as("closing isn't a problem").isTrue();
        assertThat(llm.requests).hasSize(1);
    }

    @Test
    void theAgentFinishesWithASummaryThatEndsItsTurn() throws Exception {
        Map<String, Object> summary = Map.of(
                "headline", "Staging is a new location type, ready to try.",
                "changes", List.of(Map.of("area", "Locations page", "what", "Staging is in the type list.")),
                "try_it", List.of("Create a staging location", "Move an LPN into it"),
                "checklist", List.of(Map.of("item", "Staging can be created", "result", "passed"),
                        Map.of("item", "Moved on a real device", "result", "not_checked", "note", "No device here")),
                "left_out", List.of("Counting staging locations"));
        llm.uses("Here is what I built.", ScriptedLlm.call("r1", "report_change", summary));

        String id = building("Add staging");
        JsonNode done = settled(id);
        assertThat(done.at("/lastProblem").isNull()).isTrue();
        assertThat(llm.requests).as("nothing more is asked of the model").hasSize(2);
        assertThat(done.at("/entries/4/blocks/1/name").asString()).isEqualTo("report_change");
        assertThat(done.at("/entries/4/blocks/1/input/checklist/1/result").asString()).isEqualTo("not_checked");
        assertThat(done.at("/entries/5/blocks/0/content").asString()).isEqualTo("The summary is shown to them.");

        // Carrying on afterwards is a normal conversation.
        llm.says("Sure.");
        mvc.perform(post("/api/builder/changes/" + id + "/messages").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"Thanks\"}")).andExpect(status().isAccepted());
        settled(id);
        assertThat(llm.requests.getLast().messages().getLast().blocks()).containsExactly(
                new Llm.ToolResult("r1", "The summary is shown to them.", false), new Llm.Text("Thanks"));
    }

    @Test
    void anAgentThatBuiltSomethingIsAskedOnceForItsSummaryPage() throws Exception {
        llm.uses(null, ScriptedLlm.call("n1", "edit_file", Map.of("path", "docs/hello.txt", "old_text", "Hello\n", "new_text", "Hi\n")));
        llm.says("I've changed the greeting. Here is how to try it: open the docs.");
        llm.uses(null, ScriptedLlm.call("n2", "report_change", SUMMARY));
        String id = building("Shorter greeting");
        JsonNode done = settled(id);
        assertThat(done.at("/lastProblem").isNull()).isTrue();
        assertThat(llm.requests).hasSize(4);
        assertThat(llm.requests.getLast().messages().getLast().blocks()).containsExactly(new Llm.Text(BuilderAgent.SUMMARY_PLEASE));
        List<JsonNode> entries = done.get("entries").valueStream().toList();
        assertThat(entries.get(entries.size() - 2).at("/blocks/0/name").asString()).isEqualTo("report_change");

        // Asked once only: a second message instead is where it ends.
        llm.uses(null, ScriptedLlm.call("n3", "edit_file", Map.of("path", "docs/hello.txt", "old_text", "Hi\n", "new_text", "Hey\n")));
        llm.says("Changed it.");
        llm.says("Still changed.");
        int before = llm.requests.size();
        mvc.perform(post("/api/builder/changes/" + id + "/messages").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"Hey instead\"}")).andExpect(status().isAccepted());
        assertThat(settled(id).at("/lastProblem").isNull()).isTrue();
        assertThat(llm.requests).hasSize(before + 3);

        // Talking without building anything isn't asked for a summary.
        llm.says("Greetings are in docs/hello.txt.");
        mvc.perform(post("/api/builder/changes/" + id + "/messages").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"Where are greetings?\"}")).andExpect(status().isAccepted());
        settled(id);
        assertThat(llm.requests).hasSize(before + 4);
    }

    @Test
    void anIncompleteSummaryIsSentBack() throws Exception {
        llm.uses(null, ScriptedLlm.call("r2", "report_change", Map.of("headline", "Done",
                "changes", List.of(Map.of("area", "Orders", "what", "A field")),
                "checklist", List.of(Map.of("item", "It works", "result", "probably")))));
        llm.says("Fixed.");
        String id = building("Add a field");
        JsonNode done = settled(id);
        assertThat(done.at("/entries/5/blocks/0/error").asBoolean()).isTrue();
        assertThat(done.at("/entries/5/blocks/0/content").asString()).startsWith("Each checklist item needs");
        assertThat(llm.requests).hasSize(3);
    }

    @Test
    void whoeverAskedIsToldWhenTheAgentFinishesOrNeedsThem() throws Exception {
        llm.uses(null, ScriptedLlm.call("q9", "ask_questions", Map.of("questions", List.of(Map.of("question", "Which owners?")))));
        String id = json(mvc.perform(post("/api/builder/changes").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"Notify me\"}")).andReturn().getResponse().getContentAsString()).at("/change/id").asString();
        settled(id);
        JsonNode asking = mine(id);
        assertThat(asking.get("kind").asString()).isEqualTo("QUESTIONS");
        assertThat(asking.get("message").asString()).isEqualTo("The agent has questions for you before it builds anything.");

        // Answering starts the agent again; it plans, and they are told the plan is ready.
        llm.uses(null, ScriptedLlm.call("p9", "propose_plan", PLAN));
        mvc.perform(post("/api/builder/changes/" + id + "/messages").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"All of them\"}")).andExpect(status().isAccepted());
        settled(id);
        JsonNode planned = mine(id);
        assertThat(planned.get("kind").asString()).isEqualTo("PLAN_READY");
        assertThat(planned.get("message").asString()).isEqualTo("The agent's plan is ready. Read it, then approve it or say what to change.");

        // Approving it starts the building, and they are told when it is done.
        llm.says("Built it.");
        approve(id, "p9");
        settled(id);
        assertThat(mine(id).get("kind").asString()).isEqualTo("FINISHED");

        mvc.perform(post("/api/builder/changes/" + id + "/seen")).andExpect(status().isNoContent());
        assertThat(mine(id)).isNull();

        llm.then(() -> {
            throw new LlmGateway.LlmException("Can't reach Claude. Check the connection and try again.", null);
        });
        mvc.perform(post("/api/builder/changes/" + id + "/messages").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"One more thing\"}")).andExpect(status().isAccepted());
        settled(id);
        JsonNode problem = mine(id);
        assertThat(problem.get("kind").asString()).isEqualTo("PROBLEM");
        assertThat(problem.get("message").asString()).isEqualTo("Can't reach Claude. Check the connection and try again.");

        // A closed request needs nobody.
        mvc.perform(post("/api/builder/changes/" + id + "/discard")).andExpect(status().isOk());
        assertThat(mine(id)).isNull();
    }

    @Test
    void onlyDevelopersSeeHowTheChangeIsBuilt() throws Exception {
        llm.uses("Let me look at the greeting.", ScriptedLlm.call("d1", "read_file",
                Map.of("path", "docs/gates.txt", "purpose", "Checking what dock doors are called today")));
        llm.uses(null, ScriptedLlm.call("d2", "edit_file", Map.of("path", "docs/gates.txt", "old_text", "Door 1", "new_text", "Gate 1")));
        llm.uses(null, ScriptedLlm.call("d3", "report_change", Map.of("headline", "Doors are gates now.",
                        "changes", List.of(Map.of("area", "Dock doors", "what", "They are called gates.")),
                        "checklist", List.of(Map.of("item", "Gates show", "result", "passed")))));
        String id = building("Call doors gates");
        settled(id);

        com.wms.users.DesktopUser analyst = new com.wms.users.DesktopUser(java.util.UUID.randomUUID(), "ANNA", "Anna Analyst",
                java.util.Set.of(com.wms.users.Permission.DESKTOP, com.wms.users.Permission.APP_BUILDER), false);
        JsonNode plain = json(mvc.perform(get("/api/builder/changes/" + id).requestAttr(com.wms.users.DesktopUser.ATTRIBUTE, analyst))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(plain.get("developer").asBoolean()).isFalse();
        assertThat(plain.get("files").size()).isZero();
        assertThat(plain.get("branch").isNull()).isTrue();
        assertThat(plain.get("inputTokens").asLong()).isZero();
        // The plan as written for them, without how it will be built.
        assertThat(plain.at("/entries/1/blocks/0/input/summary").asString()).isEqualTo(PLAN.get("summary"));
        assertThat(plain.at("/entries/1/blocks/0/input/technical_notes").isMissingNode()).isTrue();
        assertThat(plain.at("/entries/4/blocks/0/text").asString()).isEqualTo("Let me look at the greeting.");
        assertThat(plain.at("/entries/4/blocks/1/name").asString()).isEqualTo("read_file");
        assertThat(plain.at("/entries/4/blocks/1/input").size()).as("only what it was for").isEqualTo(1);
        // A step without a purpose says which part of the WMS it was in, never which file.
        assertThat(plain.at("/entries/6/blocks/0/input/purpose").isMissingNode()).isTrue();
        assertThat(plain.at("/entries/4/blocks/1/input/purpose").asString()).isEqualTo("Checking what dock doors are called today");
        assertThat(plain.at("/entries/5/blocks/0/content").asString()).as("what was in it").isEmpty();
        assertThat(plain.at("/entries/8/blocks/0/input/headline").asString()).as("the summary").isEqualTo("Doors are gates now.");
        assertThat(plain.toString()).doesNotContain("docs/gates.txt").doesNotContain("Door 1");

        JsonNode developer = json(mvc.perform(get("/api/builder/changes/" + id)).andReturn().getResponse().getContentAsString());
        assertThat(developer.get("developer").asBoolean()).isTrue();
        assertThat(developer.at("/files/0").asString()).isEqualTo("M docs/gates.txt");
        assertThat(developer.at("/entries/4/blocks/1/input/path").asString()).isEqualTo("docs/gates.txt");
        assertThat(developer.at("/entries/1/blocks/0/input/technical_notes").asString()).isEqualTo(PLAN.get("technical_notes"));
    }

    @Test
    void testDataIsPlannedApprovedAndMadeInThePreviewOnly() throws Exception {
        String id = changed("docs/hello.txt", "Hello\n", "Hullo\n");
        mvc.perform(post("/api/builder/changes/" + id + "/test-data").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"Two orders for apples\"}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Start the preview first: test data is only ever made in a preview"));

        mvc.perform(post("/api/builder/changes/" + id + "/preview")).andExpect(status().isAccepted());
        running(id);

        llm.uses(null, ScriptedLlm.call("g1", "wms_get", Map.of("path", "/api/items?q=APPLE")));
        llm.uses("Here is the plan.", ScriptedLlm.call("p1", "propose_plan", Map.of(
                "summary", "One order for Acme with a line of apples.",
                "steps", List.of(
                        Map.of("says", "Order for Acme, due yesterday", "method", "POST", "path", "/api/orders",
                                "body", Map.of("customerName", "Acme")),
                        Map.of("says", "A line of 5 apples on it", "method", "POST", "path", "/api/orders/{{step1.id}}/lines",
                                "body", Map.of("itemId", "APPLE", "quantity", 5, "order", "{{step1.orderNumber}}"))))));
        mvc.perform(post("/api/builder/changes/" + id + "/test-data").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"An order for Acme with some apples, due yesterday\"}")).andExpect(status().isAccepted());

        JsonNode planned = testDataSettled(id);
        assertThat(planned.get("state").asString()).isEqualTo("PLANNED");
        assertThat(planned.at("/plan/summary").asString()).isEqualTo("One order for Acme with a line of apples.");
        assertThat(planned.at("/plan/steps/1/says").asString()).isEqualTo("A line of 5 apples on it");
        assertThat(planned.at("/plan/steps/1/request").asString()).isEqualTo("POST /api/orders/{{step1.id}}/lines");
        assertThat(MADE).as("nothing is made before it is approved").isEmpty();
        // It looked the item up in the preview, with the preview's key.
        List<Llm.Request> planning = llm.requests.stream().filter(r -> r.system().equals(TestDataService.SYSTEM)).toList();
        assertThat(planning).hasSize(2);
        assertThat(planning.get(1).messages().getLast().blocks().getFirst().toString()).contains("APPLE");

        mvc.perform(post("/api/builder/changes/" + id + "/test-data/approve")).andExpect(status().isAccepted());
        JsonNode made = testDataSettled(id);
        assertThat(made.get("state").asString()).isEqualTo("IDLE");
        assertThat(MADE).hasSize(2);
        assertThat(MADE.get(0)).isEqualTo("POST /api/orders {\"customerName\":\"Acme\"}");
        assertThat(MADE.get(1)).startsWith("POST /api/orders/o1/lines ");
        JsonNode line = mapper.readTree(MADE.get(1).substring("POST /api/orders/o1/lines ".length()));
        assertThat(line.get("itemId").asString()).isEqualTo("APPLE");
        assertThat(line.get("quantity").asInt()).isEqualTo(5);
        assertThat(line.get("order").asString()).as("what the first step made").isEqualTo("SO-T01");
        assertThat(made.at("/plan/steps/0/outcome").asString()).isEqualTo("DONE");
        assertThat(made.at("/plan/steps/1/outcome").asString()).isEqualTo("DONE");
        assertThat(made.get("notes").valueStream().map(n -> n.get("text").asString()).toList()).contains("Made all 2 steps.");

        // A step the WMS refuses stops the plan there, and says why in the WMS's own words.
        llm.uses(null, ScriptedLlm.call("p2", "propose_plan", Map.of("summary", "A pear order.", "steps", List.of(
                Map.of("says", "An order line of pears", "method", "POST", "path", "/api/order-lines", "body", Map.of("itemId", "PEAR")),
                Map.of("says", "Another order", "method", "POST", "path", "/api/orders", "body", Map.of())))));
        mvc.perform(post("/api/builder/changes/" + id + "/test-data").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"Now some pears\"}")).andExpect(status().isAccepted());
        assertThat(testDataSettled(id).get("state").asString()).isEqualTo("PLANNED");
        mvc.perform(post("/api/builder/changes/" + id + "/test-data/approve")).andExpect(status().isAccepted());
        JsonNode refused = testDataSettled(id);
        assertThat(refused.get("state").asString()).isEqualTo("WAITING");
        assertThat(refused.at("/plan/steps/0/outcome").asString()).isEqualTo("FAILED");
        assertThat(refused.at("/plan/steps/1/outcome").asString()).isEqualTo("NOT_RUN");
        assertThat(refused.get("notes").valueStream().map(n -> n.get("text").asString()).toList().getLast())
                .contains("Step 1 was refused by the WMS: That item isn't active (itemId isn't active)");
        assertThat(MADE).hasSize(2);

        // Stopped, the preview's test data talk goes with it.
        mvc.perform(delete("/api/builder/changes/" + id + "/preview")).andExpect(status().isOk());
        mvc.perform(post("/api/builder/changes/" + id + "/test-data/approve")).andExpect(status().isConflict());
    }

    @Test
    void testDataIsMadeInStagesWithHandheldWorkAndWaits() throws Exception {
        testData.minute = Duration.ofMillis(50);
        String id = changed("docs/hello.txt", "Hello\n", "Hullo\n");
        mvc.perform(post("/api/builder/changes/" + id + "/preview")).andExpect(status().isAccepted());
        running(id);

        llm.uses(null, ScriptedLlm.call("p1", "propose_plan", Map.of(
                "summary", "An order for Acme, then picked.",
                "then", "Pick the order on a handheld.",
                "steps", List.of(Map.of("says", "Order for Acme", "method", "POST", "path", "/api/orders",
                        "body", Map.of("customerName", "Acme"))))));
        mvc.perform(post("/api/builder/changes/" + id + "/test-data").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"An order for Acme, picked\"}")).andExpect(status().isAccepted());
        JsonNode first = testDataSettled(id);
        assertThat(first.at("/plan/then").asString()).isEqualTo("Pick the order on a handheld.");

        // Once the first stage is made, the next is planned from what the preview holds then, and waits for approval too.
        llm.uses(null, ScriptedLlm.call("p2", "propose_plan", Map.of(
                "summary", "Pick it, a minute later.",
                "steps", List.of(Map.of("says", "Start picking the order", "method", "POST", "path", "/api/rf/picking/start",
                        "body", Map.of("taskId", "t1"), "wait_minutes", 1)))));
        mvc.perform(post("/api/builder/changes/" + id + "/test-data/approve")).andExpect(status().isAccepted());
        JsonNode second = testDataSettled(id);
        assertThat(second.get("state").asString()).isEqualTo("PLANNED");
        assertThat(second.at("/plan/summary").asString()).isEqualTo("Pick it, a minute later.");
        assertThat(second.at("/plan/steps/0/waitMinutes").asInt()).isEqualTo(1);
        assertThat(second.at("/plan/then").isNull()).isTrue();
        assertThat(second.get("notes").valueStream().map(n -> n.get("text").asString()).toList())
                .contains("Made it. Now working out the next part: Pick the order on a handheld.");
        assertThat(MADE).containsExactly("POST /api/orders {\"customerName\":\"Acme\"}");
        Llm.Request next = llm.requests.stream().filter(r -> r.system().equals(TestDataService.SYSTEM)).toList().getLast();
        assertThat(next.messages().getLast().blocks().toString()).contains("Approved and carried out", "Now plan the next stage");

        mvc.perform(post("/api/builder/changes/" + id + "/test-data/approve")).andExpect(status().isAccepted());
        JsonNode made = testDataSettled(id);
        assertThat(made.get("state").asString()).isEqualTo("IDLE");
        assertThat(MADE).hasSize(2);
        assertThat(MADE.get(1)).isEqualTo("POST /api/rf/picking/start {\"taskId\":\"t1\"}");
        mvc.perform(delete("/api/builder/changes/" + id + "/preview")).andExpect(status().isOk());
    }

    @Test
    void aPreviewsScreensMakeTestDataWithItsKeyFromThisComputerOnly() throws Exception {
        String id = changed("docs/hello.txt", "Hello\n", "Hey\n");
        String link = PreviewLinkController.PATH;
        // No preview, no key that works.
        mvc.perform(get(link).header(com.wms.users.PreviewMode.HEADER, "no-such-key")).andExpect(status().isUnauthorized());

        mvc.perform(post("/api/builder/changes/" + id + "/preview")).andExpect(status().isAccepted());
        running(id);
        String key = LAUNCHED.key();
        // The preview knows where to find this App Builder.
        assertThat(LAUNCHED.builderUrl()).matches("http://127\\.0\\.0\\.1:\\d+");

        mvc.perform(get(link)).andExpect(status().isUnauthorized());
        mvc.perform(get(link).header(com.wms.users.PreviewMode.HEADER, key + "x")).andExpect(status().isUnauthorized());
        mvc.perform(get(link).header(com.wms.users.PreviewMode.HEADER, key).with(r -> {
            r.setRemoteAddr("203.0.113.9");
            return r;
        })).andExpect(status().isForbidden());
        mvc.perform(get(link).header(com.wms.users.PreviewMode.HEADER, key)).andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("IDLE"));

        llm.uses(null, ScriptedLlm.call("p1", "propose_plan", Map.of("summary", "An order for Acme.", "steps", List.of(
                Map.of("says", "Order for Acme", "method", "POST", "path", "/api/orders", "body", Map.of("customerName", "Acme"))))));
        mvc.perform(post(link).header(com.wms.users.PreviewMode.HEADER, key).contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"An order for Acme\"}")).andExpect(status().isAccepted());
        JsonNode planned = testDataSettled(id);
        assertThat(planned.get("state").asString()).isEqualTo("PLANNED");
        // Not a developer in the preview: how it is made stays out of what they see.
        JsonNode seen = json(mvc.perform(get(link).header(com.wms.users.PreviewMode.HEADER, key)).andReturn().getResponse()
                .getContentAsString());
        assertThat(seen.at("/plan/steps/0/request").isNull()).isTrue();
        JsonNode developer = json(mvc.perform(get(link).param("developer", "true").header(com.wms.users.PreviewMode.HEADER, key))
                .andReturn().getResponse().getContentAsString());
        assertThat(developer.at("/plan/steps/0/request").asString()).isEqualTo("POST /api/orders");

        mvc.perform(post(link + "/approve").header(com.wms.users.PreviewMode.HEADER, key)).andExpect(status().isAccepted());
        assertThat(testDataSettled(id).get("state").asString()).isEqualTo("IDLE");
        assertThat(MADE).containsExactly("POST /api/orders {\"customerName\":\"Acme\"}");

        // Stopped, its key is no good any more.
        mvc.perform(delete("/api/builder/changes/" + id + "/preview")).andExpect(status().isOk());
        mvc.perform(get(link).header(com.wms.users.PreviewMode.HEADER, key)).andExpect(status().isUnauthorized());
    }

    @Test
    void regressionTestsRunOnlyWhenAskedAndSayWhatBroke() throws Exception {
        String id = changed("docs/hello.txt", "Hello\n", "Howdy\n");
        assertThat(json(mvc.perform(get("/api/builder/changes/" + id)).andReturn().getResponse().getContentAsString())
                .get("regression").isNull()).as("nothing runs unless asked").isTrue();

        // A server test breaks; the screens' tests pass.
        List<String> copies = new java.util.concurrent.CopyOnWriteArrayList<>();
        regression.useRunner(new RegressionTests.Runner() {
            @Override
            public Workspace.Result server(Workspace workspace, Path copy) {
                try {
                    copies.add(Files.readString(copy.resolve("docs/hello.txt")));
                    Path reports = Files.createDirectories(copy.resolve("backend/target/surefire-reports"));
                    Files.writeString(reports.resolve("com.wms.outbound.PickingTest.txt"),
                            "Tests run: 25, Failures: 1, Errors: 0, Skipped: 0, Time elapsed: 4.8 s <<< FAILURE! -- in PickingTest\n");
                    Files.writeString(reports.resolve("com.wms.inbound.ReceivingTest.txt"),
                            "Tests run: 23, Failures: 0, Errors: 0, Skipped: 1, Time elapsed: 3.4 s -- in ReceivingTest\n");
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
                return new Workspace.Result(1, "[ERROR] Failures:\n[ERROR]   PickingTest.aShortPickIsReported:212 expected 2 but was 3\n"
                        + "[ERROR] Tests run: 48, Failures: 1, Errors: 0, Skipped: 1\n");
            }

            @Override
            public Workspace.Result screens(Workspace workspace) {
                return new Workspace.Result(0, " Test Files  2 passed (2)\n      Tests  12 passed (12)\n");
            }
        });
        mvc.perform(post("/api/builder/changes/" + id + "/regression")).andExpect(status().isAccepted());
        JsonNode failed = testsSettled(id);
        assertThat(failed.get("state").asString()).isEqualTo("FAILED");
        assertThat(failed.get("upToDate").asBoolean()).isTrue();
        assertThat(failed.at("/server/passed").asInt()).isEqualTo(46);
        assertThat(failed.at("/server/failed").asInt()).isEqualTo(1);
        assertThat(failed.at("/server/failures/0").asString()).isEqualTo("PickingTest.aShortPickIsReported");
        assertThat(failed.at("/server/output").asString()).contains("expected 2 but was 3");
        assertThat(failed.at("/screens/passed").asInt()).isEqualTo(12);
        assertThat(copies).as("the tests ran on the change, in a copy of its own").containsExactly("Howdy\nfrom the WMS\n");
        String number = json(mvc.perform(get("/api/builder/changes/" + id)).andReturn().getResponse().getContentAsString())
                .at("/change/number").asString();
        assertThat(HOME.resolve("work").resolve(number + "-tests")).as("the copy is gone afterwards").doesNotExist();
        assertThat(mine(id).get("kind").asString()).isEqualTo("TESTS_FAILED");

        // Someone who isn't a developer sees which part of the WMS broke, not the test.
        com.wms.users.DesktopUser analyst = new com.wms.users.DesktopUser(java.util.UUID.randomUUID(), "ANNA", "Anna Analyst",
                java.util.Set.of(com.wms.users.Permission.DESKTOP, com.wms.users.Permission.APP_BUILDER), false);
        JsonNode plain = json(mvc.perform(get("/api/builder/changes/" + id).requestAttr(com.wms.users.DesktopUser.ATTRIBUTE, analyst))
                .andReturn().getResponse().getContentAsString()).get("regression");
        assertThat(plain.at("/server/failures/0").asString()).isEqualTo("picking");
        assertThat(plain.at("/server/output").isNull()).isTrue();

        // Run again once fixed: they pass. While they run, asking again is refused.
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        regression.useRunner(new RegressionTests.Runner() {
            @Override
            public Workspace.Result server(Workspace workspace, Path copy) {
                await(release);
                return new Workspace.Result(0, "");
            }

            @Override
            public Workspace.Result screens(Workspace workspace) {
                return new Workspace.Result(0, "      Tests  12 passed (12)\n");
            }
        });
        mvc.perform(post("/api/builder/changes/" + id + "/regression")).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.regression.state").value("RUNNING"));
        mvc.perform(post("/api/builder/changes/" + id + "/regression")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("The regression tests are already running"));
        release.countDown();
        JsonNode passed = testsSettled(id);
        assertThat(passed.get("state").asString()).isEqualTo("PASSED");
        assertThat(mine(id).get("kind").asString()).isEqualTo("TESTS_PASSED");

        // The agent changes it again: the result is for the change as it was.
        llm.uses(null, ScriptedLlm.call("x1", "edit_file", Map.of("path", "docs/hello.txt", "old_text", "Howdy\n", "new_text", "Hiya\n")));
        llm.uses(null, ScriptedLlm.call("x2", "report_change", SUMMARY));
        mvc.perform(post("/api/builder/changes/" + id + "/messages").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"Hiya instead\"}")).andExpect(status().isAccepted());
        assertThat(settled(id).at("/regression/upToDate").asBoolean()).isFalse();
    }

    @Test
    void regressionResultsAreReadFromWhatTheTestsPrint() {
        RegressionTests.Part server = RegressionTests.serverPart(new Workspace.Result(1,
                "[INFO] Results:\n[ERROR] Failures: \n[ERROR]   InventoryControlTest.theDeviceNeverSeesWhatIsExpected:344 \n"
                        + "[ERROR]   BuilderTest.aPreviewRunsTheChangeUntilTheAgentWorksOnItAgain:279 \n[ERROR] Tests run: 372, Failures: 2"),
                "Tests run: 200, Failures: 1, Errors: 0, Skipped: 0\nTests run: 172, Failures: 0, Errors: 1, Skipped: 2\n");
        assertThat(server.passed()).isEqualTo(368);
        assertThat(server.failed()).isEqualTo(2);
        assertThat(server.failures()).containsExactly("InventoryControlTest.theDeviceNeverSeesWhatIsExpected",
                "BuilderTest.aPreviewRunsTheChangeUntilTheAgentWorksOnItAgain");
        assertThat(RegressionTests.serverPart(new Workspace.Result(1, "[ERROR] COMPILATION ERROR"), "").failures())
                .containsExactly("The server didn't build");

        RegressionTests.Part screens = RegressionTests.screenPart(new Workspace.Result(1,
                "\u001B[31m FAIL \u001B[39m src/pages/rf/RfApp.test.tsx > Picking > refuses a unit bigger than what is left\n"
                        + " FAIL  src/pages/rf/RfApp.test.tsx > Picking > refuses a unit bigger than what is left\n"
                        + "\u001B[2m Test Files \u001B[22m 1 failed | 32 passed (33)\n\u001B[2m      Tests \u001B[22m 1 failed | 283 passed (284)\n"));
        assertThat(screens.passed()).isEqualTo(283);
        assertThat(screens.failed()).isEqualTo(1);
        assertThat(screens.failures()).containsExactly("src/pages/rf/RfApp.test.tsx > Picking > refuses a unit bigger than what is left");
        assertThat(RegressionTests.screenPart(new Workspace.Result(2, "TYPE CHECK FAILED\nsrc/x.ts(1,1): error")).failures())
                .containsExactly("The screens don't type-check");
        assertThat(RegressionTests.screenPart(new Workspace.Result(0, "      Tests  287 passed (287)")).passed()).isEqualTo(287);
    }

    @Test
    void aTestDataPlanOnlyMakesThings() {
        Map<String, Object> step = Map.of("says", "x", "method", "POST", "path", "/api/orders");
        assertThat(TestDataService.planProblem(Map.of("summary", "s", "steps", List.of(step)))).isNull();
        assertThat(TestDataService.planProblem(Map.of("summary", "s", "steps", List.of(Map.of("says", "x", "method", "DELETE",
                "path", "/api/orders/o1"))))).isEqualTo("Test data doesn't delete anything");
        assertThat(TestDataService.planProblem(Map.of("summary", "s", "steps", List.of(Map.of("says", "x", "method", "POST",
                "path", "/api/users"))))).isEqualTo("Test data doesn't touch users, sign-in or the App Builder");
        assertThat(TestDataService.planProblem(Map.of("summary", "s", "steps", List.of(Map.of("says", "x", "method", "POST",
                "path", "https://elsewhere/api"))))).isEqualTo("Each step's path starts with /api/");
        assertThat(TestDataService.planProblem(Map.of("summary", "s", "steps", List.of(Map.of("says", "x", "method", "GET",
                "path", "/api/orders"))))).startsWith("Each step's method is");
        assertThat(TestDataService.planProblem(Map.of("summary", "s", "steps", List.of(Map.of("says", "x", "method", "POST",
                "path", "/api/rf/session"))))).isEqualTo("Test data doesn't touch users, sign-in or the App Builder");
        assertThat(TestDataService.planProblem(Map.of("summary", "s", "steps", List.of(Map.of("says", "x", "method", "POST",
                "path", "/api/rf/picking/start"))))).isNull();
        assertThat(TestDataService.planProblem(Map.of("summary", "s", "steps", List.of(Map.of("says", "x", "method", "POST",
                "path", "/api/orders", "wait_minutes", 31))))).startsWith("wait_minutes is a whole number");
        Map<String, Object> waits = Map.of("says", "x", "method", "POST", "path", "/api/orders", "wait_minutes", 30);
        assertThat(TestDataService.planProblem(Map.of("summary", "s", "steps", List.of(waits, waits, waits, waits)))).isNull();
        assertThat(TestDataService.planProblem(Map.of("summary", "s", "steps", List.of(waits, waits, waits, waits, waits))))
                .startsWith("Keep the waiting");
        assertThat(TestDataService.planProblem(Map.of("summary", "s", "then", " ", "steps", List.of(step)))).startsWith("then says");
    }

    // --- Helpers ---------------------------------------------------------------------------------------------------

    /** What the change request needs from the person signed in, if anything. */
    private JsonNode mine(String id) throws Exception {
        JsonNode all = json(mvc.perform(get("/api/builder/notifications")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString());
        return all.valueStream().filter(n -> n.get("id").asString().equals(id)).findFirst().orElse(null);
    }

    /** A change request in which the agent has replaced {@code from} with {@code to} in {@code path}. */
    private String changed(String path, String from, String to) throws Exception {
        llm.uses(null, ScriptedLlm.call("e1", "edit_file", Map.of("path", path, "old_text", from, "new_text", to)));
        llm.uses(null, ScriptedLlm.call("e9", "report_change", SUMMARY));
        String id = building("Change " + path);
        assertThat(settled(id).at("/files").valueStream().map(JsonNode::asString).toList()).containsExactly("M " + path);
        return id;
    }

    /** A plan for the agent to propose; its technical notes name a file, as they would. */
    private static final Map<String, Object> PLAN = Map.of("summary", "Change the docs so they read better.",
            "requirements", List.of(Map.of("requirement", "The docs say it more kindly")),
            "changes", List.of(Map.of("area", "Docs", "what", "Kinder words.")),
            "technical_notes", "Edit docs/gates.txt and docs/hello.txt.");

    /** Asks for a change request. */
    private String create(String text) throws Exception {
        return json(mvc.perform(post("/api/builder/changes").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("text", text))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).at("/change/id").asString();
    }

    /**
     * Asks for a change request and approves the agent's plan for it, as people do before anything is built; the agent
     * then builds with the replies scripted before this.
     */
    private String building(String text) throws Exception {
        llm.first(() -> ScriptedLlm.reply(Llm.Stop.TOOL_USE, List.of(ScriptedLlm.call("plan", "propose_plan", PLAN))));
        String id = create(text);
        assertThat(settled(id).at("/plan/latest").asString()).isEqualTo("plan");
        approve(id, "plan");
        return id;
    }

    private void approve(String id, String plan) throws Exception {
        mvc.perform(post("/api/builder/changes/" + id + "/plan/approve").contentType(MediaType.APPLICATION_JSON)
                .content("{\"callId\":\"" + plan + "\"}")).andExpect(status().isAccepted());
    }

    /** A summary for a run that built something to finish with. */
    private static final Map<String, Object> SUMMARY = Map.of("headline", "Done.",
            "changes", List.of(Map.of("area", "Docs", "what", "Changed.")),
            "checklist", List.of(Map.of("item", "It changed", "result", "passed")));

    /** What the stand-in preview was asked to make: method, path and body. */
    private static final List<String> MADE = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** How the last preview was started. */
    private static volatile PreviewManager.Launch LAUNCHED;

    /**
     * Stands in for a preview server: answers its health check, says it is a preview, and acts as a small WMS for test
     * data, but only for requests with the preview's key.
     */
    private static PreviewManager.Handle healthOnly(Workspace workspace, PreviewManager.Launch launch, Path log) throws IOException {
        LAUNCHED = launch;
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), launch.port()), 0);
        server.createContext("/api/health", exchange -> {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        // First-time setup, as a preview on the demo warehouse has it: once, and no key needed.
        java.util.concurrent.atomic.AtomicBoolean setUp = new java.util.concurrent.atomic.AtomicBoolean();
        server.createContext("/api/session/setup", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(setUp.getAndSet(true) ? 409 : 200, -1);
            exchange.close();
        });
        server.createContext("/api/", exchange -> {
            String key = exchange.getRequestHeaders().getFirst(com.wms.users.PreviewMode.HEADER);
            if (!launch.key().equals(key)) {
                exchange.sendResponseHeaders(401, -1);
                exchange.close();
                return;
            }
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String answer;
            int status = 200;
            if (path.equals("/api/preview")) {
                answer = "{\"preview\":true}";
            } else if (method.equals("GET") && path.equals("/api/items")) {
                answer = "[{\"id\":\"i1\",\"itemId\":\"APPLE\"}]";
            } else if (method.equals("POST") && path.equals("/api/orders")) {
                MADE.add(method + " " + path + " " + body);
                answer = "{\"id\":\"o" + MADE.size() + "\",\"orderNumber\":\"SO-T0" + MADE.size() + "\"}";
                status = 201;
            } else if (method.equals("POST") && path.equals("/api/rf/picking/start")) {
                MADE.add(method + " " + path + " " + body);
                answer = "{\"task\":\"t1\"}";
            } else if (method.equals("POST") && path.matches("/api/orders/o\\d+/lines")) {
                MADE.add(method + " " + path + " " + body);
                answer = "{\"line\":1}";
            } else {
                answer = "{\"detail\":\"That item isn't active\",\"errors\":{\"itemId\":\"isn't active\"}}";
                status = 400;
            }
            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        return new PreviewManager.Handle() {
            private volatile boolean alive = true;

            @Override
            public boolean isAlive() {
                return alive;
            }

            @Override
            public void stop() {
                alive = false;
                server.stop(0);
            }
        };
    }

    /** The change request's preview, once it is running. */
    private JsonNode running(String id) throws Exception {
        Instant until = Instant.now().plus(Duration.ofSeconds(20));
        JsonNode preview = null;
        while (Instant.now().isBefore(until)) {
            preview = json(mvc.perform(get("/api/builder/changes/" + id)).andReturn().getResponse().getContentAsString()).get("preview");
            if ("RUNNING".equals(preview.get("state").asString())) {
                return preview;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("The preview didn't start: " + preview);
    }

    /** The change request's regression tests, once they have finished. */
    private JsonNode testsSettled(String id) throws Exception {
        Instant until = Instant.now().plus(Duration.ofSeconds(20));
        JsonNode tests = null;
        while (Instant.now().isBefore(until)) {
            tests = json(mvc.perform(get("/api/builder/changes/" + id)).andReturn().getResponse().getContentAsString()).get("regression");
            if (tests != null && !tests.isNull() && !"RUNNING".equals(tests.get("state").asString())) {
                return tests;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("The regression tests were still running: " + tests);
    }

    /** The change request's test data, once nothing is being worked on. */
    private JsonNode testDataSettled(String id) throws Exception {
        Instant until = Instant.now().plus(Duration.ofSeconds(20));
        JsonNode testData = null;
        while (Instant.now().isBefore(until)) {
            testData = json(mvc.perform(get("/api/builder/changes/" + id)).andReturn().getResponse().getContentAsString()).get("testData");
            String state = testData.get("state").asString();
            if (!state.equals("PLANNING") && !state.equals("MAKING")) {
                return testData;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Test data was still being worked on: " + testData);
    }

    /** The change request once the agent has stopped working on it. */
    private JsonNode settled(String id) throws Exception {
        Instant until = Instant.now().plus(Duration.ofSeconds(20));
        while (Instant.now().isBefore(until)) {
            JsonNode detail = json(mvc.perform(get("/api/builder/changes/" + id)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString());
            if (!detail.at("/change/working").asBoolean()) {
                return detail;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("The agent was still working after 20 seconds");
    }

    private JsonNode json(String body) {
        return mapper.readTree(body);
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static Path temp() {
        try {
            return Files.createTempDirectory("builder-test");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static String git(Path in, String... args) throws Exception {
        String[] command = new String[args.length + 1];
        command[0] = "git";
        System.arraycopy(args, 0, command, 1, args.length);
        Process process = new ProcessBuilder(command).directory(in.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (process.waitFor() != 0) {
            throw new IllegalStateException("git " + String.join(" ", args) + ": " + output);
        }
        return output;
    }
}
