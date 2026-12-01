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
     * @param hint what it counts, in a few words
     * @param link the page that lists what it counts
     */
    public record Figure(String key, String label, long value, String unit, String hint, Tone tone, String link) {
    }

    /** What a chart shows: a value for each of the last days, or a value per kind of thing. */
    public enum Kind { DAYS, BARS }

    /**
     * A chart.
     *
     * @param unit what its values count, like "units" or "tasks"
     */
    public record Chart(String key, String title, Kind kind, String unit, List<Point> points) {
    }

    /** One bar: a day (for {@link Kind#DAYS}) or a kind of thing. */
    public record Point(String label, LocalDate day, long value) {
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
