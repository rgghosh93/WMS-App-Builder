package com.wms.reporting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
            assertThat(d.get("charts").size()).as(id).isGreaterThanOrEqualTo(2);
            assertThat(d.get("attention").size()).as(id).isGreaterThanOrEqualTo(1);
            for (JsonNode chart : d.get("charts")) {
                if (chart.get("kind").asString().equals("DAYS")) {
                    assertThat(chart.get("points").size()).as(id).isEqualTo(14);
                    assertThat(chart.at("/points/13/label").asString()).isEqualTo("Today");
                }
                if (chart.get("kind").asString().equals("PERCENT_DAYS")) {
                    assertThat(chart.get("points").size()).as(id).isEqualTo(14);
                    assertThat(chart.at("/points/13/label").asString()).isEqualTo("Today");
                    assertThat(chart.at("/points/13/day").asString()).isEqualTo(LocalDate.now(ZoneOffset.UTC).toString());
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
    void outboundShowsOnTimeShippingByTheDayOrdersShipped() throws Exception {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        LocalDate day = today.minusDays(2);
        JsonNode before = dashboard("outbound");

        // Shipped two days ago (chart point 11, and in the last 7 days).
        order("OT-ONTIME", day, "SHIPPED", day);                          // shipped on its date
        order("OT-EARLY", today.plusDays(3), "SHIPPED", day);             // shipped before its date
        order("OT-LATE", day.minusDays(1), "SHIPPED", day);               // shipped the day after its date
        order("OT-NODATE", null, "SHIPPED", day);                         // no ship date: doesn't count
        // Not counted anywhere.
        order("OT-OPEN", today.minusDays(5), "PICKING", null);            // past its date, not shipped yet
        order("OT-CANCELLED", day, "CANCELLED", null);
        order("OT-CLOSED", day, "SHIPPED", null);                         // closed short, nothing went out
        // Shipped ten days ago: in the chart (point 4), not in the last 7 days.
        order("OT-OLD", today.minusDays(10), "SHIPPED", today.minusDays(10));
        // Shipped today: one on time, one a day late.
        order("OT-TODAY", today, "SHIPPED", today);
        order("OT-TODAY-LATE", today.minusDays(1), "SHIPPED", today);

        JsonNode after = dashboard("outbound");
        JsonNode chart = chart(after, "on-time");
        assertThat(chart.get("unit").asString()).isEqualTo("%");

        long[] dayBefore = counts(chart(before, "on-time").at("/points/11/note").asString());
        long[] dayAfter = counts(chart.at("/points/11/note").asString());
        assertThat(chart.at("/points/11/day").asString()).isEqualTo(day.toString());
        assertThat(dayAfter[0] - dayBefore[0]).as("on time").isEqualTo(2);
        assertThat(dayAfter[1] - dayBefore[1]).as("shipped").isEqualTo(3);
        assertThat(chart.at("/points/11/value").asLong()).isEqualTo(DashboardService.percent(dayAfter[0], dayAfter[1]));

        long[] oldBefore = counts(chart(before, "on-time").at("/points/3/note").asString());
        long[] oldAfter = counts(chart.at("/points/3/note").asString());
        assertThat(chart.at("/points/3/day").asString()).isEqualTo(today.minusDays(10).toString());
        assertThat(oldAfter[1] - oldBefore[1]).isEqualTo(1);
        assertThat(oldAfter[0] - oldBefore[0]).isEqualTo(1);

        long[] weekBefore = counts(figureNode(before, "on-time-week").get("hint").asString());
        long[] weekAfter = counts(figureNode(after, "on-time-week").get("hint").asString());
        // Two days ago (2 of 3) and today (1 of 2); ten days ago is outside the last 7 days.
        assertThat(weekAfter[0] - weekBefore[0]).isEqualTo(3);
        assertThat(weekAfter[1] - weekBefore[1]).isEqualTo(5);
        assertThat(figure(after, "on-time-week")).isEqualTo(DashboardService.percent(weekAfter[0], weekAfter[1]));
        assertThat(figureNode(after, "on-time-week").get("unit").asString()).isEqualTo("%");
        assertThat(figureNode(after, "on-time-week").get("link").asString()).isEqualTo("/outbound/orders");

        long[] todayBefore = counts(figureNode(before, "on-time-today").get("hint").asString());
        JsonNode onTimeToday = figureNode(after, "on-time-today");
        long[] todayAfter = counts(onTimeToday.get("hint").asString());
        assertThat(todayAfter[0] - todayBefore[0]).isEqualTo(1);
        assertThat(todayAfter[1] - todayBefore[1]).isEqualTo(2);
        assertThat(onTimeToday.get("value").asLong()).isEqualTo(DashboardService.percent(todayAfter[0], todayAfter[1]));
        assertThat(onTimeToday.get("unit").asString()).isEqualTo("%");
        assertThat(onTimeToday.get("link").asString()).isEqualTo("/outbound/orders");
        assertThat(chart.at("/points/13/note").asString()).isEqualTo(onTimeToday.get("hint").asString());
    }

    @Test
    void outboundFillRateCountsOrdersThatShippedEveryLineInFull() throws Exception {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        JsonNode before = dashboard("outbound");
        long[] weekBefore = counts(figureNode(before, "fill-rate-week").get("hint").asString());

        // Shipped in the last 7 days.
        lines(order("FR-FULL", today, "SHIPPED", today.minusDays(1)), new int[] {5, 5, 0}, new int[] {2, 2, 0});
        lines(order("FR-SIX-DAYS", today, "SHIPPED", today.minusDays(6)), new int[] {1, 1, 0});  // first day of the 7
        lines(order("FR-CLOSED-PART", today, "SHIPPED", today), new int[] {5, 3, 2});              // a line closed short part-way
        lines(order("FR-CLOSED-LINE", today, "SHIPPED", today.minusDays(3)), new int[] {4, 4, 0},
                new int[] {3, 0, 3});                                                              // a line closed short with nothing shipped
        lines(order("FR-NODATE", null, "SHIPPED", today), new int[] {2, 2, 0});                   // counts: fill rate needs no ship date
        // Not counted.
        lines(order("FR-OLD", today.minusDays(10), "SHIPPED", today.minusDays(7)), new int[] {1, 1, 0}); // left 7 days ago: just outside
        lines(order("FR-PART", today, "PARTIALLY_SHIPPED", today), new int[] {4, 2, 0});         // not finished shipping
        lines(order("FR-CANCELLED", today, "CANCELLED", null), new int[] {3, 0, 3});

        JsonNode fill = figureNode(dashboard("outbound"), "fill-rate-week");
        long[] weekAfter = counts(fill.get("hint").asString());
        assertThat(weekAfter[0] - weekBefore[0]).as("shipped complete").isEqualTo(3);
        assertThat(weekAfter[1] - weekBefore[1]).as("shipped").isEqualTo(5);
        assertThat(fill.get("hint").asString()).endsWith("orders shipped complete");
        assertThat(fill.get("value").asLong()).isEqualTo(DashboardService.percent(weekAfter[0], weekAfter[1]));
        assertThat(fill.get("unit").asString()).isEqualTo("%");
        assertThat(fill.get("label").asString()).isEqualTo("Order fill rate, last 7 days");
        assertThat(fill.get("link").asString()).isEqualTo("/outbound/orders");
    }

    @Test
    void outboundCountsShortPicksAndListsTheItemsMostOftenPickedShort() throws Exception {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        JsonNode before = dashboard("outbound");
        long picksBefore = figure(before, "short-picks-week");

        String often = item("SP-OFTEN", "Often short widget");
        String once = item("SP-ONCE", "Once short gadget");
        List<String> places = db.queryForList("SELECT CAST(id AS VARCHAR) FROM locations ORDER BY location_id LIMIT 2", String.class);
        UUID order = order("SP-ORDER", today, "PICKING", null);
        UUID task = pickTask();
        shortPick(task, order, often, places.get(0), 5, 2, today);          // 3 missing
        shortPick(task, order, often, places.get(1), 4, 0, today.minusDays(6)); // 4 missing
        shortPick(task, order, once, places.get(0), 6, 1, today.minusDays(2)); // 5 missing
        shortPick(task, order, once, places.get(0), 2, 0, today.minusDays(8)); // too long ago
        UUID fine = shortPick(task, order, once, places.get(0), 2, 2, today);
        db.update("UPDATE pick_task_details SET status = 'PICKED' WHERE id = ?", fine); // picked in full: not short

        JsonNode after = dashboard("outbound");
        JsonNode picks = figureNode(after, "short-picks-week");
        assertThat(picks.get("value").asLong() - picksBefore).isEqualTo(3);
        assertThat(picks.get("unit").asString()).isEqualTo("pick lines");
        assertThat(picks.get("tone").asString()).isEqualTo("WARNING");
        assertThat(picks.get("link").asString()).isEqualTo("/picking/tasks");
        assertThat(picks.get("hint").asString()).endsWith("EA missing");

        JsonNode list = null;
        for (JsonNode a : after.get("attention")) {
            if (a.get("key").asString().equals("most-short")) {
                list = a;
            }
        }
        assertThat(list).isNotNull();
        assertThat(list.get("title").asString()).isEqualTo("Most picked short, last 7 days");
        JsonNode rows = list.get("rows");
        assertThat(rows.at("/0/title").asString()).isEqualTo("SP-OFTEN · Often short widget");
        assertThat(rows.at("/0/subtitle").asString()).isEqualTo("7 EA missing from 2 locations");
        assertThat(rows.at("/0/detail").asString()).isEqualTo("2 times");
        assertThat(rows.at("/0/link").asString()).isEqualTo("/inventory/by-item?q=SP-OFTEN");
        assertThat(rows.at("/1/title").asString()).isEqualTo("SP-ONCE · Once short gadget");
        assertThat(rows.at("/1/subtitle").asString()).isEqualTo("5 EA missing from 1 location");
        assertThat(rows.at("/1/detail").asString()).isEqualTo("1 time");
        assertThat(rows.at("/1/link").asString()).isEqualTo("/inventory/by-item?q=SP-ONCE");
    }

    @Test
    void percentagesAreWholeAndNeverRoundToAllOrNothing() {
        assertThat(DashboardService.percent(0, 0)).isNull();
        assertThat(DashboardService.percent(2, 3)).isEqualTo(67L);
        assertThat(DashboardService.percent(199, 200)).isEqualTo(99L);
        assertThat(DashboardService.percent(1, 300)).isEqualTo(1L);
        assertThat(DashboardService.percent(5, 5)).isEqualTo(100L);
        assertThat(DashboardService.percent(0, 5)).isEqualTo(0L);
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
        return figureNode(d, key).get("value").asLong();
    }

    private static JsonNode figureNode(JsonNode d, String key) {
        for (JsonNode f : d.get("figures")) {
            if (f.get("key").asString().equals(key)) {
                return f;
            }
        }
        throw new AssertionError("No figure " + key);
    }

    private static JsonNode chart(JsonNode d, String key) {
        for (JsonNode c : d.get("charts")) {
            if (c.get("key").asString().equals(key)) {
                return c;
            }
        }
        throw new AssertionError("No chart " + key);
    }

    /** {on time, due} from "3 of 4 orders on time"; nothing from "No orders due". */
    private static long[] counts(String text) {
        Matcher m = Pattern.compile("(\\d+) of (\\d+)").matcher(text);
        return m.find() ? new long[] {Long.parseLong(m.group(1)), Long.parseLong(m.group(2))} : new long[] {0, 0};
    }

    /** An order in the demo facility due on {@code due}, and if {@code shipped} isn't null a shipment that left at noon that day. */
    private UUID order(String number, LocalDate due, String status, LocalDate shipped) {
        Map<String, Object> demo = db.queryForMap("SELECT facility_id, owner_id FROM outbound_orders ORDER BY order_number LIMIT 1");
        UUID id = UUID.randomUUID();
        Timestamp now = Timestamp.from(Instant.now());
        db.update("""
                INSERT INTO outbound_orders (id, order_number, customer_name, requested_ship_date, priority, status, created_at, updated_at,
                                             version, facility_id, owner_id)
                VALUES (?, ?, 'On-time test', ?, 5, ?, ?, ?, 0, ?, ?)""",
                id, number + "-" + UUID.randomUUID().toString().substring(0, 6), due, status, now, now, demo.get("facility_id"),
                demo.get("owner_id"));
        if (shipped != null) {
            Timestamp at = Timestamp.from(shipped.atTime(12, 0).toInstant(ZoneOffset.UTC));
            db.update("""
                    INSERT INTO shipments (id, shipment_number, order_id, status, created_at, updated_at, shipped_at, version, facility_id)
                    VALUES (?, ?, ?, 'SHIPPED', ?, ?, ?, 0, ?)""",
                    UUID.randomUUID(), "OTS-" + UUID.randomUUID().toString().substring(0, 8), id, at, at, at, demo.get("facility_id"));
        }
        return id;
    }

    /** Lines on an order, each {ordered, shipped, closed short}; everything shipped was picked and packed first. */
    private void lines(UUID order, int[]... lines) {
        List<String> items = db.queryForList("SELECT CAST(id AS VARCHAR) FROM items ORDER BY item_id LIMIT " + lines.length, String.class);
        Object facility = db.queryForObject("SELECT facility_id FROM outbound_orders WHERE id = ?", Object.class, order);
        for (int i = 0; i < lines.length; i++) {
            int ordered = lines[i][0];
            int shipped = lines[i][1];
            int closed = lines[i][2];
            String status = shipped == 0 ? "CANCELLED" : shipped + closed >= ordered ? "SHIPPED" : "PACKED";
            db.update("""
                    INSERT INTO order_lines (id, order_id, line_number, item_id, ordered_quantity, allocated_quantity, picked_quantity,
                                             packed_quantity, shipped_quantity, closed_quantity, status, facility_id)
                    VALUES (?, ?, ?, CAST(? AS UUID), ?, ?, ?, ?, ?, ?, ?, ?)""",
                    UUID.randomUUID(), order, i + 1, items.get(i), ordered, shipped, shipped, shipped, shipped, closed, status, facility);
        }
    }

    /** A new item; its item code. */
    private String item(String code, String description) {
        Timestamp now = Timestamp.from(Instant.now());
        Object owner = db.queryForObject("SELECT owner_id FROM outbound_orders ORDER BY order_number LIMIT 1", Object.class);
        db.update("""
                INSERT INTO items (id, item_id, description, status, lot_controlled, serial_controlled, expiry_controlled,
                                   created_at, updated_at, version, owner_id)
                VALUES (?, ?, ?, 'ACTIVE', FALSE, FALSE, FALSE, ?, ?, 0, ?)""", UUID.randomUUID(), code, description, now, now, owner);
        return code;
    }

    private UUID pickTask() {
        Object facility = db.queryForObject("SELECT facility_id FROM outbound_orders ORDER BY order_number LIMIT 1", Object.class);
        UUID id = UUID.randomUUID();
        Timestamp now = Timestamp.from(Instant.now());
        db.update("""
                INSERT INTO pick_tasks (id, task_number, status, created_at, updated_at, version, facility_id)
                VALUES (?, ?, 'COMPLETED', ?, ?, 0, ?)""", id, "SPT-" + UUID.randomUUID().toString().substring(0, 8), now, now, facility);
        return id;
    }

    /** A pick of {@code quantity} closed short with {@code picked} found, at noon on {@code day}. */
    private UUID shortPick(UUID task, UUID order, String item, String location, int quantity, int picked, LocalDate day) {
        Map<String, Object> o = db.queryForMap("SELECT facility_id FROM outbound_orders WHERE id = ?", order);
        Object itemId = db.queryForObject("SELECT id FROM items WHERE item_id = ?", Object.class, item);
        int number = db.queryForObject("SELECT COUNT(*) FROM pick_task_details WHERE pick_task_id = ?", Integer.class, task) + 1;
        UUID line = UUID.randomUUID();
        db.update("""
                INSERT INTO order_lines (id, order_id, line_number, item_id, ordered_quantity, allocated_quantity, picked_quantity, status,
                                         facility_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'PICKED', ?)""", line, order, number, itemId, quantity, picked, picked, o.get("facility_id"));
        UUID id = UUID.randomUUID();
        Timestamp at = Timestamp.from(day.atTime(12, 0).toInstant(ZoneOffset.UTC));
        db.update("""
                INSERT INTO pick_task_details (id, pick_task_id, detail_number, order_id, order_line_id, item_id, quantity, from_location_id,
                                               status, picked_quantity, picked_at, created_at, updated_at, version, facility_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS UUID), 'SHORT', ?, ?, ?, ?, 0, ?)""",
                id, task, number, order, line, itemId, quantity, location, picked, at, at, at, o.get("facility_id"));
        return id;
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
