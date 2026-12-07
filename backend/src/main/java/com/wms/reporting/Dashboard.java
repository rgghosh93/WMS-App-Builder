package com.wms.reporting;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * One operational dashboard, for the facility the person is working in: headline figures, charts, and what needs
 * attention. The same shape for every area, so the screen draws them all the same way.
 *
 * @param asOf when the figures were worked out
 */
public record Dashboard(String id, String title, Instant asOf, List<Figure> figures, List<Chart> charts, List<Attention> attention) {

    /** How a figure should be read: as it is, or as something that wants doing. */
    public enum Tone { NEUTRAL, GOOD, WARNING, CRITICAL }

    /**
     * A headline number.
     *
     * @param value the number; null when there is nothing to work it out from, like a percentage of no orders
     * @param hint what it counts, in a few words
     * @param link the page that lists what it counts
     */
    public record Figure(String key, String label, Long value, String unit, String hint, Tone tone, String link) {
    }

    /**
     * What a chart shows: a value for each of the last days, a value per kind of thing, or a percentage for each of the
     * last days (out of 100, none on days with nothing to work it out from).
     */
    public enum Kind { DAYS, BARS, PERCENT_DAYS }

    /**
     * A chart.
     *
     * @param unit what its values count, like "units" or "tasks"
     */
    public record Chart(String key, String title, Kind kind, String unit, List<Point> points) {
    }

    /**
     * One bar: a day (for {@link Kind#DAYS} and {@link Kind#PERCENT_DAYS}) or a kind of thing.
     *
     * @param value null for no bar at all, like a percentage on a day with nothing to count
     * @param note what is behind the value, like "18 of 20 orders on time"; null if nothing more to say
     */
    public record Point(String label, LocalDate day, Long value, String note) {

        public Point(String label, LocalDate day, long value) {
            this(label, day, Long.valueOf(value), null);
        }
    }

    /** A short list of what wants looking at. */
    public record Attention(String key, String title, String empty, List<Row> rows) {
    }

    /**
     * One thing that wants looking at.
     *
     * @param detail the figure that makes it want attention, like "2 days late"
     */
    public record Row(String title, String subtitle, String detail, Tone tone, String link) {
    }
}
