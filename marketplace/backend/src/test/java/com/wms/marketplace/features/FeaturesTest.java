package com.wms.marketplace.features;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import com.wms.marketplace.environments.FeedsByAddress;

import jakarta.servlet.http.Cookie;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Change requests from several customers grouped into features, and what the dashboard and a feature's report say. */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:features;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
class FeaturesTest {

    static final String KEY = "a-marketplace-key-for-tests";
    static final List<FeatureGrouper.Change> ASKED = new CopyOnWriteArrayList<>();

    /** Groups by a word in the title, as Claude would by what the change does: temperatures, or short picks. */
    static final class ByTopic implements FeatureGrouper {
        @Override
        public boolean available() {
            return true;
        }

        @Override
        public Placement place(List<Known> features, Change change) {
            ASKED.add(change);
            String topic = change.title().toLowerCase(Locale.ROOT).contains("temperat") ? "Temperatures" : "Short picks";
            for (Known known : features) {
                if (known.name().startsWith(topic)) {
                    return new Placement(known.id(), null, null, null);
                }
            }
            return topic.equals("Temperatures")
                    ? new Placement(null, "Receiving", "Temperatures of chilled goods at receiving", "Chilled goods must be checked.")
                    : new Placement(null, "Picking", "Short picks with a reason", "Pickers need to say why they picked short.");
        }
    }

    @TestConfiguration
    static class Stand {
        @Bean
        @Primary
        FeedsByAddress feeds() {
            return new FeedsByAddress(Map.of(
                    "https://acme.example.com", feed(List.of(
                            change("CR-000001", "Record temperatures when receiving", 2, List.of("Receiving asks for the temperature of chilled items",
                                    "A temperature out of range stops the receipt"), 400_000, 20_000),
                            change("CR-000002", "Reasons for short picks", 5, List.of("Pickers choose a reason when they pick short"), 100_000, 10_000),
                            draft("CR-000003", "Still drafting"))),
                    "https://bolt.example.com", feed(List.of(
                            change("CR-000001", "Capture the temperature of cold-chain deliveries", 4,
                                    List.of("Receiving asks for the temperature of chilled items", "Temperatures are kept with the receipt"),
                                    200_000, 10_000)))));
        }

        @Bean
        @Primary
        FeatureGrouper grouper() {
            return new ByTopic();
        }
    }

    static Map<String, Object> feed(List<Map<String, Object>> changes) {
        return Map.of("builder", true, "changes", changes);
    }

    static Map<String, Object> change(String number, String title, int days, List<String> requirements, long input, long output) {
        Instant accepted = Instant.parse("2026-12-07T10:00:00Z");
        Map<String, Object> plan = Map.of("summary", title + ".",
                "requirements", requirements.stream().map(r -> Map.of("requirement", r)).toList(),
                "changes", List.of(Map.of("area", "Handheld Receiving", "what", title + ".")));
        Map<String, Object> change = new java.util.HashMap<>(Map.of("id", UUID.randomUUID().toString(), "number", number, "title", title,
                "status", "ACCEPTED", "requestedBy", "BOSS", "createdAt", accepted.minus(Duration.ofDays(days)).toString(),
                "updatedAt", accepted.toString(), "acceptedAt", accepted.toString(), "acceptedBy", "BOSS", "plan", plan));
        change.put("usage", List.of(Map.of("model", "claude-opus-5-5", "inputTokens", input, "outputTokens", output)));
        return change;
    }

    static Map<String, Object> draft(String number, String title) {
        return Map.of("id", UUID.randomUUID().toString(), "number", number, "title", title, "status", "DRAFTING", "requestedBy", "ANNA",
                "createdAt", "2026-12-06T10:00:00Z", "updatedAt", "2026-12-06T11:00:00Z");
    }

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;

    @Test
    void changeRequestsThatSolveTheSameProblemAreOneFeatureAcrossCustomers() throws Exception {
        Cookie session = mvc.perform(post("/api/setup").contentType(MediaType.APPLICATION_JSON)
                .content("{\"userId\":\"rnd1\",\"name\":\"R and D\",\"password\":\"chilled-items-77\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie("MARKETPLACE_SESSION");
        for (String[] env : new String[][] {{"Acme Foods", "https://acme.example.com"}, {"Bolt Logistics", "https://bolt.example.com"}}) {
            mvc.perform(post("/api/environments").cookie(session).contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(Map.of("customer", env[0], "name", "Production", "url", env[1], "key", KEY))))
                    .andExpect(status().isCreated());
        }

        JsonNode dashboard = grouped(session);
        // Only accepted change requests, each told to Claude in business terms.
        assertThat(ASKED).extracting(FeatureGrouper.Change::title).containsExactlyInAnyOrder("Record temperatures when receiving",
                "Reasons for short picks", "Capture the temperature of cold-chain deliveries");
        assertThat(ASKED.getFirst().material()).contains("Receiving asks for the temperature").doesNotContain("technical");

        assertThat(dashboard.at("/totals/features").asInt()).isEqualTo(2);
        assertThat(dashboard.at("/totals/changeRequests").asInt()).isEqualTo(3);
        assertThat(dashboard.at("/totals/customers").asInt()).isEqualTo(2);
        // 700k input at $4 and 40k output at $20 per million.
        assertThat(dashboard.at("/totals/cost").asDouble()).isCloseTo(3.6, org.assertj.core.data.Offset.offset(0.001));
        List<String> areas = new ArrayList<>();
        dashboard.get("areas").forEach(a -> areas.add(a.get("area").asString()));
        assertThat(areas).containsExactly("Receiving", "Picking");
        JsonNode temperatures = dashboard.at("/areas/0/features/0");
        assertThat(temperatures.get("name").asString()).isEqualTo("Temperatures of chilled goods at receiving");
        assertThat(temperatures.get("environments").asInt()).isEqualTo(2);
        assertThat(temperatures.get("changeRequests").asInt()).isEqualTo(2);

        JsonNode report = mapper.readTree(mvc.perform(get("/api/features/" + temperatures.get("id").asString()).cookie(session))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(report.get("environments").asInt()).isEqualTo(2);
        assertThat(report.get("customers").asInt()).isEqualTo(2);
        List<String> customers = new ArrayList<>();
        report.get("changeRequests").forEach(c -> customers.add(c.get("customer").asString()));
        assertThat(customers).containsExactlyInAnyOrder("Acme Foods", "Bolt Logistics");
        // The same requirement in both is shown once, from both.
        assertThat(report.get("requirements")).hasSize(3);
        assertThat(report.at("/requirements/0/requirement").asString()).isEqualTo("Receiving asks for the temperature of chilled items");
        assertThat(report.at("/requirements/0/from")).hasSize(2);
        // Sizes: (400k + 200k) / 2 input, (20k + 10k) / 2 output; $2.00 and $1.00; 2 and 4 days to accept.
        assertThat(report.at("/size/averageInputTokens").asLong()).isEqualTo(300_000);
        assertThat(report.at("/size/averageOutputTokens").asLong()).isEqualTo(15_000);
        assertThat(report.at("/size/averageCost").asDouble()).isCloseTo(1.5, org.assertj.core.data.Offset.offset(0.001));
        assertThat(report.at("/size/largestCost").asDouble()).isCloseTo(2.0, org.assertj.core.data.Offset.offset(0.001));
        assertThat(report.at("/size/averageDaysToAccept").asDouble()).isCloseTo(3.0, org.assertj.core.data.Offset.offset(0.001));

        // Grouped again from the start, it comes out the same.
        ASKED.clear();
        mvc.perform(post("/api/features/regroup").cookie(session)).andExpect(status().isAccepted());
        dashboard = grouped(session);
        assertThat(ASKED).hasSize(3);
        assertThat(dashboard.at("/totals/features").asInt()).isEqualTo(2);
    }

    private JsonNode grouped(Cookie session) throws Exception {
        Instant until = Instant.now().plusSeconds(20);
        JsonNode dashboard = null;
        while (Instant.now().isBefore(until)) {
            dashboard = mapper.readTree(mvc.perform(get("/api/dashboard").cookie(session)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString());
            if (!dashboard.at("/grouping/running").asBoolean() && dashboard.at("/grouping/waiting").asInt() == 0
                    && dashboard.at("/totals/features").asInt() > 0) {
                return dashboard;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("The features were still being grouped after 20 seconds: " + dashboard);
    }
}
