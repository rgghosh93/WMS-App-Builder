package com.wms.demo;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class TimelineTest {

    private static final Instant MONDAY = Instant.parse("2026-09-07T10:00:00Z");

    @Test
    void workIsMovedToWhenItIsMeantToHaveHappened() {
        Timeline timeline = new Timeline(Instant.now().minusSeconds(60), MONDAY.minusSeconds(7200), MONDAY.minusSeconds(3600));
        List<Instant> first = new ArrayList<>();
        List<Instant> second = new ArrayList<>();
        // Run in the opposite order to when they are meant to have happened.
        timeline.at(MONDAY.plus(Duration.ofHours(3)), Duration.ofMinutes(10), () -> stamp(first));
        timeline.at(MONDAY, Duration.ofMinutes(5), () -> stamp(second));

        for (Instant real : first) {
            assertThat(timeline.map(real)).isBetween(MONDAY.plus(Duration.ofHours(3)), MONDAY.plus(Duration.ofHours(3)).plus(Duration.ofMinutes(10)));
        }
        for (Instant real : second) {
            assertThat(timeline.map(real)).isBetween(MONDAY, MONDAY.plus(Duration.ofMinutes(5)));
        }
        // In order within a window.
        assertThat(timeline.map(first.getLast())).isAfter(timeline.map(first.getFirst()));
        // The last moment of one window never falls in the next, however coarse the clock.
        assertThat(timeline.map(first.getLast())).isAfter(MONDAY.plus(Duration.ofHours(3)));
        assertThat(timeline.map(second.getFirst())).isBefore(MONDAY.plus(Duration.ofMinutes(5)));
    }

    @Test
    void whatCameBeforeTheFirstWindowIsTheSetUp() {
        Instant began = Instant.now().minusSeconds(60);
        Timeline timeline = new Timeline(began, MONDAY.minusSeconds(7200), MONDAY.minusSeconds(3600));
        Instant before = Instant.now();
        timeline.at(MONDAY, Duration.ofMinutes(5), () -> { });
        assertThat(timeline.map(before)).isBetween(MONDAY.minusSeconds(7200), MONDAY.minusSeconds(3600));
    }

    private static void stamp(List<Instant> into) {
        for (int i = 0; i < 5; i++) {
            into.add(Instant.now());
            long until = System.nanoTime() + 3_000_000;
            while (System.nanoTime() < until) {
                Thread.onSpinWait();
            }
        }
    }
}
