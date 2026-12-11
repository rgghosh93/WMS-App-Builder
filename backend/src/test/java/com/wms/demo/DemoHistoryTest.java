package com.wms.demo;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import com.wms.common.Automation;

/**
 * A short demo history: work goes all the way from order to shipment in the past, in the order it happens, with today's
 * work under way and the demo orders and ASNs of today still on top.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:wms-history;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "wms.demo-data.enabled=true", "wms.demo-data.user-pin=9753", "wms.demo-data.history-days=8", "wms.time-zone=UTC"})
class DemoHistoryTest {

    @Autowired private JdbcTemplate db;
    @Autowired private DemoHistoryLoader loader;

    @Test
    void ordersWentAllTheWayInThePast() {
        assertThat(loader.loadedThisStart()).isTrue();
        assertThat(Automation.paused()).isFalse();
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        assertThat(count("SELECT COUNT(*) FROM outbound_orders WHERE status = 'SHIPPED'")).isGreaterThan(20);
        assertThat(count("SELECT COUNT(*) FROM manifests WHERE status = 'CLOSED'")).isGreaterThan(3);
        assertThat(count("SELECT COUNT(*) FROM asns WHERE status = 'RECEIVED'")).isGreaterThan(3);
        assertThat(count("SELECT COUNT(*) FROM putaway_tasks WHERE status = 'COMPLETED'")).isGreaterThan(3);
        assertThat(count("SELECT COUNT(*) FROM count_tasks WHERE status = 'COMPLETED'")).isGreaterThan(3);
        assertThat(db.queryForObject("SELECT CAST(MIN(created_at) AS DATE) FROM outbound_orders", LocalDate.class))
                .isBefore(today.minusDays(7));
        assertThat(count("SELECT COUNT(DISTINCT CAST(shipped_at AS DATE)) FROM shipments WHERE status = 'SHIPPED'")).isGreaterThan(4);
    }

    @Test
    void everythingHappensInTheOrderItWouldHave() {
        assertThat(count("SELECT COUNT(*) FROM pick_tasks WHERE completed_at < started_at OR started_at < created_at")).isZero();
        assertThat(count("""
                SELECT COUNT(*) FROM pack_tasks p JOIN pick_tasks k ON k.id = p.pick_task_id
                WHERE p.completed_at < p.started_at OR p.started_at < p.created_at OR p.started_at < k.completed_at""")).isZero();
        assertThat(count("SELECT COUNT(*) FROM putaway_tasks WHERE completed_at < started_at OR started_at < created_at")).isZero();
        assertThat(count("""
                SELECT COUNT(*) FROM order_events e JOIN outbound_orders o ON o.id = e.order_id WHERE e.occurred_at < o.created_at""")).isZero();
        assertThat(count("SELECT COUNT(*) FROM asn_receipts r JOIN asns a ON a.id = r.asn_id WHERE r.received_at < a.created_at")).isZero();
        assertThat(count("SELECT COUNT(*) FROM shipments WHERE shipped_at < created_at")).isZero();
        assertThat(count("SELECT COUNT(*) FROM inventory_transactions WHERE occurred_at > CURRENT_TIMESTAMP")).isZero();
    }

    @Test
    void todaysWorkIsUnderWay() {
        assertThat(count("SELECT COUNT(*) FROM pick_tasks WHERE status IN ('OPEN', 'IN_PROGRESS')")).isPositive();
        assertThat(count("SELECT COUNT(*) FROM putaway_tasks WHERE status IN ('OPEN', 'IN_PROGRESS')")).isPositive();
        assertThat(count("SELECT COUNT(*) FROM count_tasks WHERE status IN ('OPEN', 'COUNTING', 'REVIEW')")).isPositive();
        assertThat(count("SELECT COUNT(*) FROM inventory_adjustments WHERE status = 'PENDING'")).isPositive();
        assertThat(count("SELECT COUNT(*) FROM asns WHERE status = 'RECEIVING'")).isPositive();
        // The demo orders and ASNs of today come on top of the history.
        assertThat(count("SELECT COUNT(*) FROM outbound_orders WHERE customer_name = 'Summit Outfitters' AND status = 'BACKORDERED'"))
                .isPositive();
        assertThat(count("SELECT COUNT(*) FROM asns WHERE reference = 'PO-4502'")).isEqualTo(1);
    }

    private long count(String sql) {
        Long n = db.queryForObject(sql, Long.class);
        return n == null ? 0 : n;
    }
}
