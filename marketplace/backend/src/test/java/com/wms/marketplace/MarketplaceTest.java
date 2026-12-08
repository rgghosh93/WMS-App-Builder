package com.wms.marketplace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import jakarta.servlet.http.Cookie;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** The marketplace end to end, with a stand-in for the customer environments it reads. */
@SpringBootTest
@AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class MarketplaceTest {

    static final String KEY = "a-marketplace-key-for-tests";
    static final UUID CHANGE = UUID.randomUUID();

    /** What the stand-in environment answers: a feed, or why it can't be read. */
    static final AtomicReference<Object> ANSWER = new AtomicReference<>();
    static final AtomicReference<String> ASKED = new AtomicReference<>();

    @TestConfiguration
    static class Environments {
        @Bean
        @Primary
        com.wms.marketplace.environments.TestFeeds testFeeds() {
            return new com.wms.marketplace.environments.TestFeeds(ANSWER, ASKED);
        }
    }

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;

    private static Cookie session;

    @BeforeEach
    void answer() {
        ANSWER.set(feed("READY"));
    }

    static Map<String, Object> feed(String summaryState) {
        Map<String, Object> summary = Map.of("state", summaryState, "by", "BOSS", "at", "2026-12-07T12:00:00Z",
                "summary", Map.of("overview", "Receivers record the temperature of chilled items.",
                        "built", List.of(Map.of("area", "Handheld Receiving", "what", "Asks for the temperature.")),
                        "implement", List.of("Train the receivers."),
                        "test", List.of(Map.of("scenario", "Receive chilled", "steps", List.of("Receive it"), "expect", "It asks."))));
        return Map.of("builder", true, "changes", List.of(
                Map.of("id", CHANGE.toString(), "number", "CR-000001", "title", "Record temperatures", "status", "ACCEPTED",
                        "requestedBy", "BOSS", "createdAt", "2026-12-01T10:00:00Z", "updatedAt", "2026-12-07T11:00:00Z",
                        "acceptedAt", "2026-12-07T11:00:00Z", "acceptedBy", "BOSS", "summary", summary),
                Map.of("id", UUID.randomUUID().toString(), "number", "CR-000002", "title", "Still drafting", "status", "DRAFTING",
                        "requestedBy", "ANNA", "createdAt", "2026-12-06T10:00:00Z", "updatedAt", "2026-12-06T11:00:00Z")));
    }

    private MockHttpServletRequestBuilder signedIn(MockHttpServletRequestBuilder request) {
        return request.cookie(session);
    }

    private JsonNode json(String text) {
        return mapper.readTree(text);
    }

    @Test
    @Order(1)
    void theFirstAdministratorIsMadeOnThisComputerThenEveryoneSignsIn() throws Exception {
        mvc.perform(get("/api/session")).andExpect(status().isOk())
                .andExpect(jsonPath("$.setupNeeded").value(true)).andExpect(jsonPath("$.signedIn").doesNotExist());
        mvc.perform(get("/api/environments")).andExpect(status().isUnauthorized());

        mvc.perform(post("/api/setup").contentType(MediaType.APPLICATION_JSON)
                .content("{\"userId\":\"rnd1\",\"name\":\"R and D\",\"password\":\"short\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.password").value("use at least 12 characters"));
        var made = mvc.perform(post("/api/setup").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"rnd1\",\"name\":\"R and D\",\"password\":\"chilled-items-77\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.signedIn.userId").value("RND1")).andReturn();
        session = made.getResponse().getCookie("MARKETPLACE_SESSION");
        assertThat(session).isNotNull();
        assertThat(made.getResponse().getHeader("Set-Cookie")).contains("HttpOnly", "SameSite=Strict");

        // Once there is one, setup is done.
        mvc.perform(post("/api/setup").contentType(MediaType.APPLICATION_JSON)
                .content("{\"userId\":\"rnd2\",\"name\":\"Other\",\"password\":\"chilled-items-77\"}")).andExpect(status().isConflict());
        mvc.perform(post("/api/session").contentType(MediaType.APPLICATION_JSON)
                .content("{\"userId\":\"rnd1\",\"password\":\"wrong-password-1\"}")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/session").contentType(MediaType.APPLICATION_JSON)
                .content("{\"userId\":\"RnD1\",\"password\":\"chilled-items-77\"}")).andExpect(status().isOk());
        mvc.perform(signedIn(get("/api/session"))).andExpect(jsonPath("$.signedIn.name").value("R and D"))
                .andExpect(jsonPath("$.setupNeeded").value(false));
    }

    @Test
    @Order(2)
    void anEnvironmentIsReadWithItsKeyAndItsChangeRequestsAndSummariesShown() throws Exception {
        mvc.perform(signedIn(post("/api/environments")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customer\":\"Acme\",\"name\":\"Builder\",\"url\":\"http://wms.example.com\",\"key\":\"" + KEY + "\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.url").value("use the environment's https:// address"));
        mvc.perform(signedIn(post("/api/environments")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customer\":\"Acme\",\"name\":\"Builder\",\"url\":\"https://wms.example.com\",\"key\":\"short\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.key").exists());

        String added = mvc.perform(signedIn(post("/api/environments")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customer\":\"Acme\",\"name\":\"Builder\",\"url\":\"https://wms.example.com/\",\"key\":\"" + KEY + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.url").value("https://wms.example.com"))
                .andExpect(jsonPath("$.builder").value(true))
                .andExpect(jsonPath("$.changes").value(2)).andExpect(jsonPath("$.accepted").value(1)).andExpect(jsonPath("$.summaries").value(1))
                .andExpect(jsonPath("$.lastProblem").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        assertThat(added).doesNotContain(KEY);
        assertThat(ASKED.get()).isEqualTo("https://wms.example.com " + KEY);
        String id = json(added).get("id").asString();

        JsonNode list = json(mvc.perform(signedIn(get("/api/environments/" + id + "/changes"))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(list.valueStream().map(c -> c.get("number").asString()).toList()).containsExactly("CR-000001", "CR-000002");
        assertThat(list.get(0).get("hasSummary").asBoolean()).isTrue();
        assertThat(list.get(1).get("hasSummary").asBoolean()).isFalse();

        mvc.perform(signedIn(get("/api/changes/" + list.get(0).get("id").asString()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.customer").value("Acme")).andExpect(jsonPath("$.environment").value("Builder"))
                .andExpect(jsonPath("$.summary.state").value("READY"))
                .andExpect(jsonPath("$.summary.summary.overview").value("Receivers record the temperature of chilled items."))
                .andExpect(jsonPath("$.summary.summary.test[0].expect").value("It asks."));

        // When it can't be read, what was read stays, with why.
        ANSWER.set("The environment refused the key. Check it matches its WMS_MARKETPLACE_KEY.");
        mvc.perform(signedIn(post("/api/environments/" + id + "/sync"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.lastProblem").value("The environment refused the key. Check it matches its WMS_MARKETPLACE_KEY."))
                .andExpect(jsonPath("$.changes").value(2));

        // A change request gone from the environment goes from here too; the key is kept unless a new one is given.
        ANSWER.set(Map.of("builder", true, "changes", List.of()));
        mvc.perform(signedIn(put("/api/environments/" + id)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customer\":\"Acme\",\"name\":\"Builder (US)\",\"url\":\"https://wms.example.com\",\"key\":\"\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Builder (US)"))
                .andExpect(jsonPath("$.changes").value(0)).andExpect(jsonPath("$.lastProblem").doesNotExist());
        assertThat(ASKED.get()).endsWith(KEY);

        mvc.perform(signedIn(delete("/api/environments/" + id))).andExpect(status().isNoContent());
        mvc.perform(signedIn(get("/api/environments"))).andExpect(jsonPath("$").isEmpty());
    }

    @Test
    @Order(3)
    void administratorsAddAndRemoveEachOtherButNotThemselves() throws Exception {
        mvc.perform(signedIn(post("/api/admins")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"anna\",\"name\":\"Anna\",\"password\":\"anna-is-anna-99\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.password").value("don't use the user ID in it"));
        String added = mvc.perform(signedIn(post("/api/admins")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"anna\",\"name\":\"Anna\",\"password\":\"frozen-goods-42\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.createdBy").value("RND1"))
                .andReturn().getResponse().getContentAsString();
        assertThat(added).doesNotContain("pbkdf2");
        JsonNode admins = json(mvc.perform(signedIn(get("/api/admins"))).andReturn().getResponse().getContentAsString());
        assertThat(admins.valueStream().map(a -> a.get("userId").asString()).toList()).containsExactlyInAnyOrder("RND1", "ANNA");
        String me = admins.valueStream().filter(a -> a.get("userId").asString().equals("RND1")).findFirst().orElseThrow().get("id").asString();

        mvc.perform(signedIn(delete("/api/admins/" + me))).andExpect(status().isConflict());
        mvc.perform(signedIn(delete("/api/admins/" + json(added).get("id").asString()))).andExpect(status().isNoContent());

        mvc.perform(signedIn(post("/api/session/password")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"current\":\"chilled-items-77\",\"password\":\"warm-items-88!\"}")).andExpect(status().isNoContent());
        mvc.perform(signedIn(delete("/api/session"))).andExpect(status().isNoContent());
        mvc.perform(signedIn(get("/api/environments"))).andExpect(status().isUnauthorized());
    }

    @Test
    @Order(4)
    void requestsFromOtherSitesChangeNothing() throws Exception {
        mvc.perform(post("/api/session").header("Sec-Fetch-Site", "cross-site").contentType(MediaType.APPLICATION_JSON)
                .content("{\"userId\":\"rnd1\",\"password\":\"warm-items-88!\"}")).andExpect(status().isForbidden());
        mvc.perform(get("/api/health")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
    }
}
