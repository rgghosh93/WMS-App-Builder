package com.wms.demo;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Puts demo work done now at the moment it is meant to have happened. The demo history is made through the WMS's own
 * services, which stamp everything with the time they run, so each piece of work is run inside a window: the real moments
 * it ran between are noted with the moment it is meant to have started and how long it is meant to have taken. Afterwards
 * every time stamp in the database that falls in a window is moved to the same point of its meant time; whatever
 * falls between windows goes to the end of the window before.
 * <p>
 * Only time stamps written since the history began are moved, and only up to the end of the last window, so
 * moments in the future (when a session expires, say) are left alone.
 */
final class Timeline {

    /** Real moments {@code realFrom}..{@code realTo} stand for {@code meantFrom}..{@code meantTo}. */
    private record Window(Instant realFrom, Instant realTo, Instant meantFrom, Instant meantTo) {
        Instant map(Instant real) {
            if (!real.isAfter(realFrom)) {
                return meantFrom;
            }
            if (!real.isBefore(realTo)) {
                return meantTo;
            }
            double part = (double) Duration.between(realFrom, real).toNanos() / Duration.between(realFrom, realTo).toNanos();
            return meantFrom.plusNanos((long) (part * Duration.between(meantFrom, meantTo).toNanos()))
                    .truncatedTo(ChronoUnit.MICROS);
        }
    }

    private static final Duration GAP = Duration.ofNanos(20_000);

    private final List<Window> windows = new ArrayList<>();
    private final Instant began;
    private final Instant setUpFrom;
    private final Instant setUpTo;

    /**
     * @param began     when the time stamps to move begin: whatever was written before is left alone
     * @param setUpFrom what was written after {@code began} and before the first window, such as master data and opening
     *                  stock, is spread from here to {@code setUpTo}
     */
    Timeline(Instant began, Instant setUpFrom, Instant setUpTo) {
        this.began = began;
        this.setUpFrom = setUpFrom;
        this.setUpTo = setUpTo;
    }

    /** Runs work that is meant to have taken from {@code from} for {@code length}. */
    <T> T at(Instant from, Duration length, Supplier<T> work) {
        // The clock moves in small steps, so what was written just before a window and the first thing written in it could
        // carry the same moment: each window begins only once the clock has moved clearly past whatever came before.
        Instant now = Instant.now();
        Instant after = (windows.isEmpty() || now.isAfter(windows.getLast().realTo()) ? now : windows.getLast().realTo()).plus(GAP);
        while (!now.isAfter(after)) {
            Thread.onSpinWait();
            now = Instant.now();
        }
        Instant realFrom = now.truncatedTo(ChronoUnit.MICROS);
        try {
            return work.get();
        } finally {
            // A micro-second more: the database rounds what it stores.
            Instant realTo = Instant.now().truncatedTo(ChronoUnit.MICROS).plus(1, ChronoUnit.MICROS);
            windows.add(new Window(realFrom, realTo, from, from.plus(length)));
        }
    }

    void at(Instant from, Duration length, Runnable work) {
        at(from, length, () -> {
            work.run();
            return null;
        });
    }

    /** Windows that overlap the one before by more than rounding: work run inside other work. */
    List<String> overlaps() {
        List<Window> sorted = new ArrayList<>(windows);
        sorted.sort(java.util.Comparator.comparing(Window::realFrom));
        List<String> found = new ArrayList<>();
        for (int i = 1; i < sorted.size(); i++) {
            if (Duration.between(sorted.get(i).realFrom(), sorted.get(i - 1).realTo()).toNanos() > 10_000) {
                found.add(sorted.get(i - 1) + " / " + sorted.get(i));
            }
        }
        return found;
    }

    int windows() {
        return windows.size();
    }

    /** Where a real moment belongs. */
    Instant map(Instant real) {
        if (windows.isEmpty() || real.isBefore(windows.getFirst().realFrom())) {
            Instant end = windows.isEmpty() ? Instant.now() : windows.getFirst().realFrom();
            return new Window(began, end, setUpFrom, setUpTo).map(real);
        }
        // The last window that began at or before it: windows are in the order they ran.
        int low = 0;
        int high = windows.size() - 1;
        while (low < high) {
            int mid = (low + high + 1) >>> 1;
            if (windows.get(mid).realFrom().isAfter(real)) {
                high = mid - 1;
            } else {
                low = mid;
            }
        }
        return windows.get(low).map(real);
    }

    /** Moves every time stamp in the database. @return how many were moved */
    long rewrite(JdbcTemplate db) {
        if (windows.isEmpty()) {
            return 0;
        }
        // In the order they began, so each moment finds its window by a binary search.
        windows.sort(java.util.Comparator.comparing(Window::realFrom));
        Instant until = windows.stream().map(Window::realTo).max(java.util.Comparator.naturalOrder()).orElseThrow();
        record Column(String table, String column, boolean hasId) {
        }
        List<Column> columns = new ArrayList<>();
        db.query("""
                SELECT c.table_name, c.column_name,
                       (SELECT COUNT(*) FROM information_schema.columns k
                         WHERE k.table_schema = c.table_schema AND k.table_name = c.table_name AND LOWER(k.column_name) = 'id') AS has_id
                FROM information_schema.columns c
                WHERE LOWER(c.table_schema) = 'public' AND UPPER(c.data_type) LIKE 'TIMESTAMP%'
                ORDER BY c.table_name, c.column_name""", rs -> {
            String table = rs.getString(1).toLowerCase(Locale.ROOT);
            if (!table.equals("flyway_schema_history") && !table.startsWith("builder_")) {
                columns.add(new Column(table, rs.getString(2).toLowerCase(Locale.ROOT), rs.getLong(3) > 0));
            }
        });
        Timestamp from = Timestamp.from(began);
        Timestamp to = Timestamp.from(until);
        long moved = 0;
        for (Column c : columns) {
            String where = " WHERE " + c.column() + " >= ? AND " + c.column() + " <= ?";
            if (c.hasId()) {
                List<Object[]> changes = new ArrayList<>();
                db.query("SELECT id, " + c.column() + " FROM " + c.table() + where, rs -> {
                    Instant real = rs.getObject(2, OffsetDateTime.class).toInstant();
                    changes.add(new Object[] {meant(real), rs.getObject(1)});
                }, from, to);
                db.batchUpdate("UPDATE " + c.table() + " SET " + c.column() + " = ? WHERE id = ?", changes);
                moved += changes.size();
            } else {
                List<OffsetDateTime> values = db.query("SELECT DISTINCT " + c.column() + " FROM " + c.table() + where,
                        (rs, i) -> rs.getObject(1, OffsetDateTime.class), from, to);
                List<Object[]> changes = values.stream().map(v -> new Object[] {meant(v.toInstant()), v}).toList();
                db.batchUpdate("UPDATE " + c.table() + " SET " + c.column() + " = ? WHERE " + c.column() + " = ?", changes);
                moved += changes.size();
            }
        }
        return moved;
    }

    private OffsetDateTime meant(Instant real) {
        return map(real).atOffset(ZoneOffset.UTC);
    }
}
