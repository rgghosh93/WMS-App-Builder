package com.wms.reporting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** The dashboards add up what the demo warehouse holds, and point at what is late. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:wms-dashboards;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "wms.demo-data.enabled=true", "wms.demo-data.user-pin=9753", "wms.time-zone=UTC"})
@AutoConfigureMockMvc
class DashboardTest {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate db;

    @Test
    void thereAreFourDashboards() throws Exception {
        mvc.perform(get("/api/dashboards")).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id").value(org.hamcrest.Matchers.contains("inbound", "outbound", "inventory", "replenishment")));
        mvc.perform(get("/api/dashboards/finance")).andExpect(status().isNotFound());
    }

    @Test
    void everyDashboardHasFiguresChartsAndAttention() throws Exception {
        for (String id : List.of("inbound", "outbound", "inventory", "replenishment")) {
            JsonNode d = dashboard(id);
            assertThat(d.get("figures").size()).as(id).isGreaterThanOrEqualTo(4);
            assertThat(d.get("charts").size()).as(id).isEqualTo(2);
            assertThat(d.get("attention").size()).as(id).isGreaterThanOrEqualTo(1);
            for (JsonNode chart : d.get("charts")) {
                if (chart.get("kind").asString().equals("DAYS")) {
                    assertThat(chart.get("points").size()).as(id).isEqualTo(14);
                    assertThat(chart.at("/points/13/label").asString()).isEqualTo("Today");
                }
            }
        }
    }

    @Test
    void dayChartsCanCoverLonger() throws Exception {
        JsonNode d = mapper.readTree(mvc.perform(get("/api/dashboards/outbound").param("days", "90")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        JsonNode shipped = d.at("/charts/1");
        assertThat(shipped.get("title").asString()).endsWith("last 90 days");
        assertThat(shipped.get("points").size()).isEqualTo(90);
        assertThat(shipped.at("/points/89/label").asString()).isEqualTo("Today");
        mvc.perform(get("/api/dashboards/outbound").param("days", "7")).andExpect(status().isBadRequest());
    }

    @Test
    void inventoryAddsUpTheStock() throws Exception {
        JsonNode d = dashboard("inventory");
        long onHand = db.queryForObject("SELECT COALESCE(SUM(quantity), 0) FROM inventory", Long.class);
        long available = db.queryForObject("SELECT COALESCE(SUM(quantity), 0) FROM inventory WHERE status = 'AVAILABLE'", Long.class);
        assertThat(onHand).isPositive();
        assertThat(figure(d, "on-hand")).isEqualTo(onHand);
        assertThat(figure(d, "available")).isEqualTo(available);
        assertThat(d.at("/charts/0/points/0/value").asLong()).isEqualTo(available);
    }

    @Test
    void outboundCountsOpenOrdersAndShowsTheLateOnes() throws Exception {
        long open = db.queryForObject("SELECT COUNT(*) FROM outbound_orders WHERE status NOT IN ('SHIPPED', 'CANCELLED')", Long.class);
        String number = db.queryForObject("SELECT order_number FROM outbound_orders WHERE status NOT IN ('SHIPPED', 'CANCELLED') "
                + "ORDER BY order_number LIMIT 1", String.class);
        db.update("UPDATE outbound_orders SET requested_ship_date = ? WHERE order_number = ?", LocalDate.now(java.time.ZoneOffset.UTC).minusDays(3),
                number);

        JsonNode d = dashboard("outbound");
        assertThat(figure(d, "open")).isEqualTo(open);
        long stages = 0;
        for (JsonNode point : d.at("/charts/0/points")) {
            stages += point.get("value").asLong();
        }
        assertThat(stages).as("every open order is at one stage").isEqualTo(open);
        assertThat(figure(d, "late")).isGreaterThanOrEqualTo(1);
        JsonNode late = rowFor(d.at("/attention/0/rows"), number);
        assertThat(late.get("detail").asString()).isEqualTo("3 days late");
        assertThat(late.get("tone").asString()).isEqualTo("CRITICAL");
        assertThat(late.get("link").asString()).startsWith("/outbound/orders/");
    }

    @Test
    void inboundShowsLateAsns() throws Exception {
        String number = db.queryForObject("SELECT asn_number FROM asns WHERE status IN ('EXPECTED', 'RECEIVING') ORDER BY asn_number LIMIT 1",
                String.class);
        db.update("UPDATE asns SET expected_date = ? WHERE asn_number = ?", LocalDate.now(java.time.ZoneOffset.UTC).minusDays(1), number);

        JsonNode d = dashboard("inbound");
        assertThat(figure(d, "late")).isGreaterThanOrEqualTo(1);
        JsonNode late = rowFor(d.at("/attention/0/rows"), number);
        assertThat(late.get("detail").asString()).isEqualTo("1 day late");
        assertThat(late.get("tone").asString()).isEqualTo("WARNING");
        assertThat(late.get("subtitle").asString()).contains("units received");
    }

    @Test
    void replenishmentFindsLocationsBelowMinimum() throws Exception {
        JsonNode d = dashboard("replenishment");
        long below = figure(d, "below-minimum");
        assertThat(d.at("/attention/0/rows").size()).isEqualTo((int) Math.min(below, DashboardService.LISTED));
        assertThat(d.at("/charts/1/points").size()).isEqualTo(3);
    }

    // --- Helpers ---------------------------------------------------------------------------------------------------

    private JsonNode dashboard(String id) throws Exception {
        return mapper.readTree(mvc.perform(get("/api/dashboards/" + id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id)).andReturn().getResponse().getContentAsString());
    }

    private static long figure(JsonNode d, String key) {
        for (JsonNode f : d.get("figures")) {
            if (f.get("key").asString().equals(key)) {
                return f.get("value").asLong();
            }
        }
        throw new AssertionError("No figure " + key);
    }

    private static JsonNode rowFor(JsonNode rows, String number) {
        for (JsonNode row : rows) {
            if (row.get("title").asString().startsWith(number)) {
                return row;
            }
        }
        throw new AssertionError(number + " isn't listed in " + rows);
    }
}
