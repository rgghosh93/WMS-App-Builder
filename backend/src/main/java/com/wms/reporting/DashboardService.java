package com.wms.reporting;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.wms.common.api.ApiException;
import com.wms.facility.Site;
import com.wms.reporting.Dashboard.Attention;
import com.wms.reporting.Dashboard.Chart;
import com.wms.reporting.Dashboard.Figure;
import com.wms.reporting.Dashboard.Kind;
import com.wms.reporting.Dashboard.Point;
import com.wms.reporting.Dashboard.Row;
import com.wms.reporting.Dashboard.Tone;

/**
 * Works out the operational dashboards from what the WMS already records, for the facility the person is working in.
 * Nothing is stored for them: each is counted when it is asked for.
 */
@Service
public class DashboardService {

    /** How many days the day-by-day charts cover, today included, unless asked for another of {@link #PERIODS}. */
    static final int DAYS = 14;
    public static final List<Integer> PERIODS = List.of(14, 30, 90);
    /** How many things a "needs attention" list shows. */
    static final int LISTED = 8;

    public static final List<String> AREAS = List.of("inbound", "outbound", "inventory", "replenishment");

    private final NamedParameterJdbcTemplate db;
    private final ZoneId zone;

    /** @param zone the warehouse's time zone, which says when a day begins; the server's own if not set */
    public DashboardService(NamedParameterJdbcTemplate db, @Value("${wms.time-zone:}") String zone) {
        this.db = db;
        this.zone = zone == null || zone.isBlank() ? ZoneId.systemDefault() : ZoneId.of(zone);
    }

    @Transactional(readOnly = true)
    public Dashboard dashboard(String id) {
        return dashboard(id, DAYS);
    }

    /** @param days how many days the day-by-day charts cover: one of {@link #PERIODS} */
    @Transactional(readOnly = true)
    public Dashboard dashboard(String id, int days) {
        if (!PERIODS.contains(days)) {
            throw ApiException.invalid("Choose " + PERIODS.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(", ")) + " days",
                    Map.of("days", "one of " + PERIODS));
        }
        Instant now = Instant.now();
        Scope scope = new Scope(Site.current(), LocalDate.ofInstant(now, zone), now, days);
        return switch (id) {
            case "inbound" -> inbound(scope);
            case "outbound" -> outbound(scope);
            case "inventory" -> inventory(scope);
            case "replenishment" -> replenishment(scope);
            default -> throw ApiException.notFound("There is no " + id + " dashboard");
        };
    }

    /** The facility, and what "today" is there. */
    private record Scope(UUID facility, LocalDate today, Instant now, int days) {
    }

    // --- Inbound -----------------------------------------------------------------------------------------------------

    private Dashboard inbound(Scope s) {
        long expected = count("SELECT COUNT(*) FROM asns WHERE facility_id = :f AND status = 'EXPECTED'", s);
        long receiving = count("SELECT COUNT(*) FROM asns WHERE facility_id = :f AND status = 'RECEIVING'", s);
        long late = count("SELECT COUNT(*) FROM asns WHERE facility_id = :f AND status IN ('EXPECTED', 'RECEIVING') "
                + "AND expected_date < :today", s);
        long receivedToday = count("SELECT COALESCE(SUM(quantity), 0) FROM asn_receipts WHERE facility_id = :f "
                + "AND received_at >= :todayStart AND reversed_at IS NULL", s);
        long waitingPutaway = count("SELECT COUNT(*) FROM putaway_tasks WHERE facility_id = :f AND status IN ('OPEN', 'IN_PROGRESS')", s);

        List<Row> lateAsns = db.query("""
                SELECT a.id, a.asn_number, a.vendor_name, a.expected_date, a.status,
                       (SELECT COALESCE(SUM(l.expected_quantity), 0) FROM asn_lines l WHERE l.asn_id = a.id) AS expected_units,
                       (SELECT COALESCE(SUM(l.received_quantity), 0) FROM asn_lines l WHERE l.asn_id = a.id) AS received_units
                FROM asns a
                WHERE a.facility_id = :f AND a.status IN ('EXPECTED', 'RECEIVING') AND a.expected_date < :today
                ORDER BY a.expected_date, a.asn_number""" + " LIMIT " + LISTED, params(s), (rs, i) -> {
            LocalDate due = rs.getObject("expected_date", LocalDate.class);
            long daysLate = ChronoUnit.DAYS.between(due, s.today());
            return new Row(rs.getString("asn_number") + (rs.getString("vendor_name") == null ? "" : " · " + rs.getString("vendor_name")),
                    rs.getLong("received_units") + " of " + rs.getLong("expected_units") + " units received · expected " + day(due),
                    daysLate + (daysLate == 1 ? " day late" : " days late"), daysLate > 2 ? Tone.CRITICAL : Tone.WARNING,
                    "/inbound/asns/" + rs.getObject("id"));
        });

        List<Row> oldestPutaway = db.query("""
                SELECT t.id, t.task_number, t.created_at, c.lpn_id
                FROM putaway_tasks t LEFT JOIN containers c ON c.id = t.container_id
                WHERE t.facility_id = :f AND t.status IN ('OPEN', 'IN_PROGRESS')
                ORDER BY t.created_at""" + " LIMIT " + LISTED, params(s), (rs, i) -> {
            Instant since = rs.getObject("created_at", OffsetDateTime.class).toInstant();
            return new Row(rs.getString("lpn_id") == null ? rs.getString("task_number") : "LPN " + rs.getString("lpn_id"),
                    rs.getString("task_number"), "waiting " + age(since, s.now()), hoursBetween(since, s.now()) >= 24 ? Tone.WARNING : Tone.NEUTRAL,
                    "/putaway/tasks/" + rs.getObject("id"));
        });

        return new Dashboard("inbound", "Inbound", s.now(), List.of(
                new Figure("expected", "ASNs expected", expected, "ASNs", "Announced, not started", Tone.NEUTRAL, "/inbound/asns"),
                new Figure("receiving", "Being received", receiving, "ASNs", "Receiving has started", Tone.NEUTRAL, "/inbound/asns"),
                new Figure("late", "Late ASNs", late, "ASNs", "Past their expected date", late > 0 ? Tone.WARNING : Tone.GOOD, "/inbound/asns"),
                new Figure("received-today", "Received today", receivedToday, "units", "Units received since midnight", Tone.NEUTRAL, null),
                new Figure("putaway-waiting", "Waiting for put-away", waitingPutaway, "LPNs", "Received, not put away yet",
                        Tone.NEUTRAL, "/putaway/tasks")),
                List.of(
                        days("received", "Units received", "units", s, """
                                SELECT received_at AS at, quantity AS amount FROM asn_receipts
                                WHERE facility_id = :f AND received_at >= :from AND reversed_at IS NULL"""),
                        days("putaways", "Put-aways completed", "LPNs", s, """
                                SELECT completed_at AS at, 1 AS amount FROM putaway_tasks
                                WHERE facility_id = :f AND status = 'COMPLETED' AND completed_at >= :from""")),
                List.of(new Attention("late-asns", "Late ASNs", "No ASNs are late.", lateAsns),
                        new Attention("oldest-putaway", "Waiting longest for put-away", "Nothing is waiting to be put away.", oldestPutaway)));
    }

    // --- Outbound ----------------------------------------------------------------------------------------------------

    /** Order stages in the order work goes through them; statuses that are one stage to people are one bar. */
    private static final Map<String, List<String>> STAGES = stages();

    private static Map<String, List<String>> stages() {
        Map<String, List<String>> stages = new LinkedHashMap<>();
        stages.put("New", List.of("NEW"));
        stages.put("Short of stock", List.of("BACKORDERED", "PARTIALLY_ALLOCATED"));
        stages.put("Allocated", List.of("ALLOCATED"));
        stages.put("Picking", List.of("PICKING"));
        stages.put("Picked", List.of("PICKED"));
        stages.put("Packing", List.of("PACKING"));
        stages.put("Packed", List.of("PACKED"));
        stages.put("Partly shipped", List.of("PARTIALLY_SHIPPED"));
        return stages;
    }

    private Dashboard outbound(Scope s) {
        String open = "status NOT IN ('SHIPPED', 'CANCELLED')";
        long openOrders = count("SELECT COUNT(*) FROM outbound_orders WHERE facility_id = :f AND " + open, s);
        long shortOfStock = count("SELECT COUNT(*) FROM outbound_orders WHERE facility_id = :f AND status IN ('BACKORDERED', 'PARTIALLY_ALLOCATED')", s);
        long late = count("SELECT COUNT(*) FROM outbound_orders WHERE facility_id = :f AND " + open + " AND requested_ship_date < :today", s);
        long toPick = count("SELECT COUNT(*) FROM pick_tasks WHERE facility_id = :f AND status IN ('OPEN', 'IN_PROGRESS')", s);
        long toPack = count("SELECT COUNT(*) FROM pack_tasks WHERE facility_id = :f AND status IN ('OPEN', 'IN_PROGRESS')", s);
        long shippedToday = count("SELECT COUNT(*) FROM shipments WHERE facility_id = :f AND status = 'SHIPPED' AND shipped_at >= :todayStart", s);

        Map<String, Long> byStatus = new LinkedHashMap<>();
        db.query("SELECT status, COUNT(*) AS n FROM outbound_orders WHERE facility_id = :f AND " + open + " GROUP BY status", params(s),
                rs -> {
                    byStatus.put(rs.getString("status"), rs.getLong("n"));
                });
        List<Point> stages = STAGES.entrySet().stream().map(stage -> new Point(stage.getKey(), null,
                stage.getValue().stream().mapToLong(status -> byStatus.getOrDefault(status, 0L)).sum())).toList();

        List<Row> lateOrders = db.query("""
                SELECT id, order_number, customer_name, requested_ship_date, status
                FROM outbound_orders
                WHERE facility_id = :f AND status NOT IN ('SHIPPED', 'CANCELLED') AND requested_ship_date < :today
                ORDER BY requested_ship_date, priority, order_number""" + " LIMIT " + LISTED, params(s), (rs, i) -> {
            LocalDate due = rs.getObject("requested_ship_date", LocalDate.class);
            long daysLate = ChronoUnit.DAYS.between(due, s.today());
            return new Row(rs.getString("order_number") + (rs.getString("customer_name") == null ? "" : " · " + rs.getString("customer_name")),
                    stageOf(rs.getString("status")) + " · to ship " + day(due), daysLate + (daysLate == 1 ? " day late" : " days late"),
                    daysLate > 2 ? Tone.CRITICAL : Tone.WARNING, "/outbound/orders/" + rs.getObject("id"));
        });

        List<Row> short_ = db.query("""
                SELECT id, order_number, customer_name, requested_ship_date, status
                FROM outbound_orders
                WHERE facility_id = :f AND status IN ('BACKORDERED', 'PARTIALLY_ALLOCATED')
                ORDER BY requested_ship_date, priority, order_number""" + " LIMIT " + LISTED, params(s), (rs, i) -> {
            LocalDate due = rs.getObject("requested_ship_date", LocalDate.class);
            return new Row(rs.getString("order_number") + (rs.getString("customer_name") == null ? "" : " · " + rs.getString("customer_name")),
                    due == null ? "No ship date" : "To ship " + day(due),
                    "BACKORDERED".equals(rs.getString("status")) ? "No stock yet" : "Partly allocated", Tone.WARNING,
                    "/outbound/orders/" + rs.getObject("id"));
        });

        OnTime onTime = onTime(s);
        long shippedToday_ = onTime.shipped()[DAYS - 1];
        long onTimeToday = onTime.onTime()[DAYS - 1];
        long week = 0;
        long weekOnTime = 0;
        for (int i = DAYS - WEEK; i < DAYS; i++) {
            week += onTime.shipped()[i];
            weekOnTime += onTime.onTime()[i];
        }

        long[] fill = fillRate(s);
        MapSqlParameterSource lastWeek = params(s).addValue("week", start(s.today().minusDays(WEEK - 1L)));
        long[] shortPicks = db.queryForObject("""
                SELECT COUNT(*) AS picks, COALESCE(SUM(quantity - picked_quantity), 0) AS missing FROM pick_task_details
                WHERE facility_id = :f AND status = 'SHORT' AND picked_at >= :week""", lastWeek,
                (rs, i) -> new long[] {rs.getLong("picks"), rs.getLong("missing")});
        List<Row> mostShort = db.query("""
                SELECT i.item_id, i.description, COUNT(*) AS times, SUM(d.quantity - d.picked_quantity) AS missing,
                       COUNT(DISTINCT d.from_location_id) AS places
                FROM pick_task_details d JOIN items i ON i.id = d.item_id
                WHERE d.facility_id = :f AND d.status = 'SHORT' AND d.picked_at >= :week
                GROUP BY i.id, i.item_id, i.description
                ORDER BY COUNT(*) DESC, SUM(d.quantity - d.picked_quantity) DESC, i.item_id""" + " LIMIT " + LISTED, lastWeek, (rs, i) -> {
            long times = rs.getLong("times");
            long places = rs.getLong("places");
            String item = rs.getString("item_id");
            return new Row(item + " · " + nullToEmpty(rs.getString("description")),
                    rs.getLong("missing") + " EA missing from " + places + (places == 1 ? " location" : " locations"),
                    times + (times == 1 ? " time" : " times"), times > 1 ? Tone.WARNING : Tone.NEUTRAL,
                    "/inventory/by-item?q=" + URLEncoder.encode(item, StandardCharsets.UTF_8));
        });

        return new Dashboard("outbound", "Outbound", s.now(), List.of(
                new Figure("open", "Open orders", openOrders, "orders", "Not shipped or cancelled", Tone.NEUTRAL, "/outbound/orders"),
                new Figure("late", "Late orders", late, "orders", "Past their ship date", late > 0 ? Tone.WARNING : Tone.GOOD, "/outbound/orders"),
                new Figure("short", "Short of stock", shortOfStock, "orders", "Waiting for stock to allocate", shortOfStock > 0 ? Tone.WARNING : Tone.GOOD,
                        "/outbound/orders"),
                new Figure("to-pick", "Picks to do", toPick, "pick tasks", "Open or being picked", Tone.NEUTRAL, "/picking/tasks"),
                new Figure("to-pack", "Packs to do", toPack, "pack tasks", "Open or being packed", Tone.NEUTRAL, "/pack-ship/packing-tasks"),
                new Figure("shipped-today", "Shipped today", shippedToday, "shipments", "Shipments sent since midnight", Tone.NEUTRAL,
                        "/pack-ship/shipments"),
                new Figure("on-time-today", "On time today", percent(onTimeToday, shippedToday_), "%",
                        shippedToday_ == 0 ? "No orders with a ship date have shipped today" : ofOrders(onTimeToday, shippedToday_),
                        Tone.NEUTRAL, "/outbound/orders"),
                new Figure("on-time-week", "On time, last " + WEEK + " days", percent(weekOnTime, week), "%",
                        week == 0 ? "No orders with a ship date shipped" : ofOrders(weekOnTime, week), Tone.NEUTRAL, "/outbound/orders"),
                new Figure("fill-rate-week", "Order fill rate, last " + WEEK + " days", percent(fill[0], fill[1]), "%",
                        fill[1] == 0 ? "No orders shipped" : fill[0] + " of " + fill[1] + (fill[1] == 1 ? " order" : " orders")
                                + " shipped complete", Tone.NEUTRAL, "/outbound/orders"),
                new Figure("short-picks-week", "Short picks, last " + WEEK + " days", shortPicks[0], "pick lines",
                        shortPicks[0] == 0 ? "Nothing picked short" : shortPicks[1] + " EA missing",
                        shortPicks[0] > 0 ? Tone.WARNING : Tone.GOOD, "/picking/tasks")),
                List.of(new Chart("stages", "Open orders by stage", Kind.BARS, "orders", stages),
                        days("shipped", "Shipments sent", "shipments", s, """
                                SELECT shipped_at AS at, 1 AS amount FROM shipments
                                WHERE facility_id = :f AND status = 'SHIPPED' AND shipped_at >= :from"""),
                        onTimeChart(onTime, s)),
                List.of(new Attention("late-orders", "Late orders", "No orders are late.", lateOrders),
                        new Attention("short-orders", "Short of stock", "Every open order has its stock.", short_),
                        new Attention("most-short", "Most picked short, last " + WEEK + " days", "Nothing was picked short.", mostShort)));
    }

    /**
     * Orders that finished shipping in the last {@link #WEEK} days, and how many of those shipped every line in full:
     * {complete, shipped}. An order counts on the day its last shipment left, once it has shipped everything. A line closed
     * short on purpose shipped less than was ordered, so its order is not complete, even if nothing of it shipped at all.
     */
    private long[] fillRate(Scope s) {
        LocalDate first = s.today().minusDays(WEEK - 1L);
        long[] fill = new long[2];
        db.query("""
                SELECT (SELECT MAX(sh.shipped_at) FROM shipments sh WHERE sh.order_id = o.id AND sh.status = 'SHIPPED') AS last_shipped,
                       CASE WHEN EXISTS (SELECT 1 FROM order_lines l WHERE l.order_id = o.id AND l.shipped_quantity < l.ordered_quantity)
                            THEN 0 ELSE 1 END AS complete
                FROM outbound_orders o
                WHERE o.facility_id = :f AND o.status = 'SHIPPED'
                  AND EXISTS (SELECT 1 FROM shipments sh WHERE sh.order_id = o.id AND sh.status = 'SHIPPED' AND sh.shipped_at >= :from)""",
                params(s).addValue("from", start(first)), rs -> {
                    LocalDate left = LocalDate.ofInstant(rs.getObject("last_shipped", OffsetDateTime.class).toInstant(), zone);
                    if (left.isBefore(first) || left.isAfter(s.today())) {
                        return;
                    }
                    fill[1]++;
                    fill[0] += rs.getInt("complete");
                });
        return fill;
    }

    /** How many days the 7-day on-time figure covers, today included. */
    static final int WEEK = 7;

    /**
     * Orders by the day they finished shipping, for the last {@link #DAYS} days, today last.
     *
     * @param shipped orders whose last shipment left that day, that have a requested ship date
     * @param onTime of those, the ones that left on or before their requested ship date
     */
    private record OnTime(LocalDate first, long[] shipped, long[] onTime) {
    }

    /**
     * An order is on time when everything on it shipped on or before its requested ship date. It counts towards the
     * day its last shipment left, once it has shipped everything; until then it doesn't count. Orders with no
     * requested ship date, and orders closed short without anything going out, don't count.
     */
    private OnTime onTime(Scope s) {
        LocalDate first = s.today().minusDays(DAYS - 1L);
        OnTime o = new OnTime(first, new long[DAYS], new long[DAYS]);
        db.query("""
                SELECT o.requested_ship_date,
                       (SELECT MAX(sh.shipped_at) FROM shipments sh WHERE sh.order_id = o.id AND sh.status = 'SHIPPED') AS last_shipped
                FROM outbound_orders o
                WHERE o.facility_id = :f AND o.status = 'SHIPPED' AND o.requested_ship_date IS NOT NULL
                  AND EXISTS (SELECT 1 FROM shipments sh WHERE sh.order_id = o.id AND sh.status = 'SHIPPED' AND sh.shipped_at >= :from)""",
                params(s).addValue("from", start(first)), rs -> {
                    LocalDate due = rs.getObject("requested_ship_date", LocalDate.class);
                    LocalDate left = LocalDate.ofInstant(rs.getObject("last_shipped", OffsetDateTime.class).toInstant(), zone);
                    int index = (int) ChronoUnit.DAYS.between(first, left);
                    if (index < 0 || index >= DAYS) {
                        return;
                    }
                    o.shipped()[index]++;
                    if (!left.isAfter(due)) {
                        o.onTime()[index]++;
                    }
                });
        return o;
    }

    /** The on-time percentage for each of the last {@link #DAYS} days, today last; no bar on days nothing shipped. */
    private Chart onTimeChart(OnTime o, Scope s) {
        List<Point> points = new ArrayList<>();
        for (int i = 0; i < DAYS; i++) {
            LocalDate day = o.first().plusDays(i);
            long shipped = o.shipped()[i];
            points.add(new Point(day.equals(s.today()) ? "Today" : day(day), day, percent(o.onTime()[i], shipped),
                    shipped == 0 ? "No orders with a ship date shipped" : ofOrders(o.onTime()[i], shipped)));
        }
        return new Chart("on-time", "On-time shipping, last " + DAYS + " days", Kind.PERCENT_DAYS, "%", points);
    }

    /** Like "4 of 6 orders on time". */
    private static String ofOrders(long onTime, long of) {
        return onTime + " of " + of + (of == 1 ? " order" : " orders") + " on time";
    }

    /** A whole percentage, never 100 unless every one was, nor 0 unless none were; null out of nothing. */
    static Long percent(long part, long whole) {
        if (whole == 0) {
            return null;
        }
        long p = Math.round(part * 100.0 / whole);
        if (part < whole) {
            p = Math.min(p, 99);
        }
        if (part > 0) {
            p = Math.max(p, 1);
        }
        return p;
    }

    private static String stageOf(String status) {
        return STAGES.entrySet().stream().filter(stage -> stage.getValue().contains(status)).map(Map.Entry::getKey).findFirst()
                .orElse(status.charAt(0) + status.substring(1).toLowerCase(Locale.ROOT).replace('_', ' '));
    }

    // --- Inventory control -------------------------------------------------------------------------------------------

    private Dashboard inventory(Scope s) {
        Map<String, Long> units = new LinkedHashMap<>(Map.of("AVAILABLE", 0L, "ON_HOLD", 0L, "DAMAGED", 0L));
        db.query("SELECT status, COALESCE(SUM(quantity), 0) AS n FROM inventory WHERE facility_id = :f GROUP BY status", params(s),
                rs -> {
                    units.merge(rs.getString("status"), rs.getLong("n"), Long::sum);
                });
        long onHand = units.values().stream().mapToLong(Long::longValue).sum();
        long toApprove = count("SELECT COUNT(*) FROM inventory_adjustments WHERE facility_id = :f AND status = 'PENDING'", s);
        long countsOpen = count("SELECT COUNT(*) FROM count_tasks WHERE facility_id = :f AND status IN ('OPEN', 'COUNTING', 'RECOUNT')", s);
        long countsReview = count("SELECT COUNT(*) FROM count_tasks WHERE facility_id = :f AND status = 'REVIEW'", s);

        // Adjustments made in the last 30 days, by reason: the most common five, and the rest together. Small ones are
        // applied straight away, without a decision.
        Map<String, Long> reasons = new LinkedHashMap<>();
        db.query("""
                SELECT COALESCE(reason, 'No reason given') AS reason, COUNT(*) AS n FROM inventory_adjustments
                WHERE facility_id = :f AND status = 'APPLIED' AND COALESCE(decided_at, requested_at) >= :month
                GROUP BY COALESCE(reason, 'No reason given') ORDER BY COUNT(*) DESC""",
                params(s).addValue("month", start(s.today().minusDays(29))), rs -> {
                    reasons.put(rs.getString("reason"), rs.getLong("n"));
                });
        List<Point> byReason = new ArrayList<>();
        long other = 0;
        for (Map.Entry<String, Long> reason : reasons.entrySet()) {
            if (byReason.size() < 5) {
                byReason.add(new Point(shortReason(reason.getKey()), null, reason.getValue()));
            } else {
                other += reason.getValue();
            }
        }
        if (other > 0) {
            byReason.add(new Point("Other reasons", null, other));
        }

        List<Row> approvals = db.query("""
                SELECT a.number, a.change, a.reason, a.requester, a.requested_at, i.item_id AS item, l.location_id AS location
                FROM inventory_adjustments a
                LEFT JOIN items i ON i.id = a.item_id
                LEFT JOIN locations l ON l.id = a.location_id
                WHERE a.facility_id = :f AND a.status = 'PENDING'
                ORDER BY a.requested_at""" + " LIMIT " + LISTED, params(s), (rs, i) -> {
            int change = rs.getInt("change");
            Instant at = rs.getObject("requested_at", OffsetDateTime.class).toInstant();
            return new Row(rs.getString("number") + " · " + (change > 0 ? "+" : "") + change + " " + nullToEmpty(rs.getString("item")),
                    "At " + nullToEmpty(rs.getString("location")) + " · " + shortReason(rs.getString("reason")) + " · by "
                            + nullToEmpty(rs.getString("requester")),
                    "waiting " + age(at, s.now()), Tone.WARNING, "/inventory/adjustments");
        });

        List<Row> reviews = db.query("""
                SELECT t.id, t.number, t.counter, t.counted_at, l.location_id AS location
                FROM count_tasks t LEFT JOIN locations l ON l.id = t.location_id
                WHERE t.facility_id = :f AND t.status = 'REVIEW'
                ORDER BY t.counted_at""" + " LIMIT " + LISTED, params(s), (rs, i) -> {
            OffsetDateTime counted = rs.getObject("counted_at", OffsetDateTime.class);
            return new Row(rs.getString("number") + " · " + nullToEmpty(rs.getString("location")),
                    rs.getString("counter") == null ? "Counted" : "Counted by " + rs.getString("counter"),
                    counted == null ? "to review" : "waiting " + age(counted.toInstant(), s.now()), Tone.WARNING,
                    "/inventory/counts/" + rs.getObject("id"));
        });

        return new Dashboard("inventory", "Inventory Control", s.now(), List.of(
                new Figure("on-hand", "On hand", onHand, "units", "All stock in the facility", Tone.NEUTRAL, "/inventory/by-item"),
                new Figure("available", "Available", units.get("AVAILABLE"), "units", "Free to allocate to orders", Tone.NEUTRAL, "/inventory/by-item"),
                new Figure("on-hold", "On hold", units.get("ON_HOLD") + units.get("DAMAGED"), "units", "Held or damaged",
                        units.get("ON_HOLD") + units.get("DAMAGED") > 0 ? Tone.WARNING : Tone.GOOD, "/inventory/holds"),
                new Figure("to-approve", "Adjustments to approve", toApprove, "adjustments", "Waiting for a decision",
                        toApprove > 0 ? Tone.WARNING : Tone.GOOD, "/inventory/adjustments"),
                new Figure("counts-open", "Counts to do", countsOpen, "counts", "Planned, counting or recounting", Tone.NEUTRAL, "/inventory/counts"),
                new Figure("counts-review", "Counts to review", countsReview, "counts", "Counted with a difference",
                        countsReview > 0 ? Tone.WARNING : Tone.GOOD, "/inventory/counts")),
                List.of(new Chart("by-status", "Stock by status", Kind.BARS, "units", List.of(
                                new Point("Available", null, units.get("AVAILABLE")),
                                new Point("On hold", null, units.get("ON_HOLD")),
                                new Point("Damaged", null, units.get("DAMAGED")))),
                        new Chart("by-reason", "Adjustments by reason, last 30 days", Kind.BARS, "adjustments", byReason)),
                List.of(new Attention("approvals", "Adjustments waiting for approval", "No adjustments are waiting.", approvals),
                        new Attention("reviews", "Counts waiting for review", "No counts are waiting for review.", reviews)));
    }

    /** A reason as people read it: the code or first words, not a paragraph. */
    private static String shortReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return "No reason given";
        }
        String first = reason.strip().lines().findFirst().orElse("");
        return first.length() <= 40 ? first : first.substring(0, 37).strip() + "…";
    }

    // --- Replenishment -----------------------------------------------------------------------------------------------

    private Dashboard replenishment(Scope s) {
        long open = count("SELECT COUNT(*) FROM replenishment_tasks WHERE facility_id = :f AND status = 'OPEN'", s);
        long inProgress = count("SELECT COUNT(*) FROM replenishment_tasks WHERE facility_id = :f AND status = 'IN_PROGRESS'", s);
        long doneToday = count("SELECT COUNT(*) FROM replenishment_tasks WHERE facility_id = :f AND status = 'COMPLETED' AND ended_at >= :todayStart", s);
        long shortToday = count("SELECT COUNT(*) FROM replenishment_tasks WHERE facility_id = :f AND status = 'COMPLETED' "
                + "AND ended_at >= :todayStart AND short_quantity > 0", s);

        record Low(String id, String location, String item, long onHand, long min, long max, long tasks) {
        }
        List<Low> low = db.query("""
                SELECT r.id, l.location_id AS location, i.item_id AS item, r.min_quantity, r.max_quantity,
                       (SELECT COALESCE(SUM(v.quantity), 0) FROM inventory v
                         WHERE v.location_id = r.location_id AND v.item_id = r.item_id AND v.status = 'AVAILABLE') AS on_hand,
                       (SELECT COUNT(*) FROM replenishment_tasks t WHERE t.rule_id = r.id AND t.status IN ('OPEN', 'IN_PROGRESS')) AS tasks
                FROM replenishment_rules r
                JOIN locations l ON l.id = r.location_id
                JOIN items i ON i.id = r.item_id
                WHERE r.facility_id = :f AND r.status = 'ACTIVE'""", params(s), (rs, i) -> new Low(rs.getString("id"),
                rs.getString("location"), rs.getString("item"), rs.getLong("on_hand"), rs.getLong("min_quantity"),
                rs.getLong("max_quantity"), rs.getLong("tasks"))).stream()
                .filter(l -> l.onHand() < l.min())
                .sorted(java.util.Comparator.comparingDouble((Low l) -> l.min() == 0 ? 1 : (double) l.onHand() / l.min())
                        .thenComparing(Low::location))
                .toList();
        long belowMinimum = low.size();
        long noTask = low.stream().filter(l -> l.tasks() == 0).count();

        Map<String, Long> reasons = new LinkedHashMap<>();
        db.query("SELECT reason, COUNT(*) AS n FROM replenishment_tasks WHERE facility_id = :f AND status IN ('OPEN', 'IN_PROGRESS') "
                + "GROUP BY reason", params(s), rs -> {
                    reasons.put(rs.getString("reason"), rs.getLong("n"));
                });

        return new Dashboard("replenishment", "Replenishment", s.now(), List.of(
                new Figure("open", "Tasks to do", open, "tasks", "Waiting to be started", Tone.NEUTRAL, "/replenishment/tasks"),
                new Figure("in-progress", "In progress", inProgress, "tasks", "Being replenished now", Tone.NEUTRAL, "/replenishment/tasks"),
                new Figure("done-today", "Done today", doneToday, "tasks", "Completed since midnight", Tone.NEUTRAL, "/replenishment/tasks"),
                new Figure("short-today", "Short today", shortToday, "tasks", "Finished with less than asked for",
                        shortToday > 0 ? Tone.WARNING : Tone.GOOD, "/replenishment/tasks"),
                new Figure("below-minimum", "Below minimum", belowMinimum, "locations", noTask == 0 ? "Every one has a task"
                        : noTask + " without a task yet", noTask > 0 ? Tone.CRITICAL : belowMinimum > 0 ? Tone.WARNING : Tone.GOOD,
                        "/replenishment/rules")),
                List.of(days("done", "Replenishments completed", "tasks", s, """
                                SELECT ended_at AS at, 1 AS amount FROM replenishment_tasks
                                WHERE facility_id = :f AND status = 'COMPLETED' AND ended_at >= :from"""),
                        new Chart("by-reason", "Open tasks by reason", Kind.BARS, "tasks", List.of(
                                new Point("Orders waiting", null, reasons.getOrDefault("ORDERS_WAITING", 0L)),
                                new Point("Location empty", null, reasons.getOrDefault("EMPTY", 0L)),
                                new Point("Below minimum", null, reasons.getOrDefault("BELOW_MINIMUM", 0L))))),
                List.of(new Attention("below-minimum", "Locations below minimum", "Every pick location is at or above its minimum.",
                        low.stream().limit(LISTED).map(l -> new Row(l.location() + " · " + l.item(),
                                l.onHand() + " on hand · minimum " + l.min() + ", maximum " + l.max(),
                                l.tasks() > 0 ? "Task open" : "No task yet", l.tasks() > 0 ? Tone.WARNING : Tone.CRITICAL,
                                "/replenishment/rules")).toList())));
    }

    // --- Helpers -----------------------------------------------------------------------------------------------------

    private MapSqlParameterSource params(Scope s) {
        return new MapSqlParameterSource("f", s.facility()).addValue("today", s.today()).addValue("todayStart", start(s.today()));
    }

    private long count(String sql, Scope s) {
        Long n = db.queryForObject(sql, params(s), Long.class);
        return n == null ? 0 : n;
    }

    /**
     * A value for each of the scope's last days, today last, from rows of {@code at} (a moment) and {@code amount}.
     * Days begin at midnight in the warehouse's time zone; days with nothing are 0.
     */
    private Chart days(String key, String title, String unit, Scope s, String sql) {
        int n = s.days();
        LocalDate first = s.today().minusDays(n - 1L);
        long[] totals = new long[n];
        db.query(sql, params(s).addValue("from", start(first)), rs -> {
            LocalDate day = LocalDate.ofInstant(rs.getObject("at", OffsetDateTime.class).toInstant(), zone);
            int index = (int) ChronoUnit.DAYS.between(first, day);
            if (index >= 0 && index < n) {
                totals[index] += rs.getLong("amount");
            }
        });
        List<Point> points = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            LocalDate day = first.plusDays(i);
            points.add(new Point(day.equals(s.today()) ? "Today" : day(day), day, totals[i]));
        }
        return new Chart(key, title + ", last " + n + " days", Kind.DAYS, unit, points);
    }

    /** Midnight at the start of {@code day} in the warehouse's time zone. */
    private OffsetDateTime start(LocalDate day) {
        return day.atStartOfDay(zone).toInstant().atOffset(ZoneOffset.UTC);
    }

    private static String day(LocalDate day) {
        return day.getDayOfMonth() + " " + day.getMonth().getDisplayName(TextStyle.SHORT, Locale.ENGLISH);
    }

    private static long hoursBetween(Instant from, Instant to) {
        return elapsed(from, to).toHours();
    }

    /** How long since, the way people say it: "3 hours", "2 days". */
    private static String age(Instant since, Instant now) {
        java.time.Duration d = elapsed(since, now);
        if (d.toDays() >= 1) {
            return d.toDays() + (d.toDays() == 1 ? " day" : " days");
        }
        if (d.toHours() >= 1) {
            return d.toHours() + (d.toHours() == 1 ? " hour" : " hours");
        }
        long minutes = Math.max(1, d.toMinutes());
        return minutes + (minutes == 1 ? " minute" : " minutes");
    }

    private static String nullToEmpty(String text) {
        return text == null ? "" : text;
    }

    /** The time from {@code from} to {@code to}, never less than nothing. */
    private static java.time.Duration elapsed(Instant from, Instant to) {
        return java.time.Duration.between(from, to.isBefore(from) ? from : to);
    }
}
