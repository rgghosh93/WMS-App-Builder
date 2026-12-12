package com.wms.builder;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class FunctionalAreasTest {

    @Test
    void theAreaThePlanChoseIsTheArea() {
        Map<String, Object> plan = Map.of("functional_area", "picking", "summary", "Receive chilled goods",
                "changes", List.of(Map.of("area", "Receiving page", "what", "x")));
        assertThat(FunctionalAreas.of(plan, "Anything")).isEqualTo("Picking");
    }

    @Test
    void withoutOneWhereThePlanChangesTheWmsCountsMost() {
        Map<String, Object> plan = Map.of("summary", "Let supervisors see orders that are late",
                "requirements", List.of("Orders past their ship date are flagged"),
                "changes", List.of(Map.of("area", "Handheld Receiving", "what", "x"), Map.of("area", "Receiving page", "what", "y")));
        assertThat(FunctionalAreas.of(plan, "Late orders")).isEqualTo("Receiving");
    }

    @Test
    void withNoPlanTheTitleSaysWhatItIsAbout() {
        assertThat(FunctionalAreas.of(null, "Ask for the temperature when receiving")).isEqualTo("Receiving");
        assertThat(FunctionalAreas.of(null, "Show the carrier on the pick list")).isEqualTo("Picking");
        assertThat(FunctionalAreas.of(null, "Add a put-away rule for heavy items")).isEqualTo("Put-away");
        assertThat(FunctionalAreas.of(null, "A dashboard of dock door use")).isEqualTo("Dashboards and reports");
        assertThat(FunctionalAreas.of(null, "Make the logo bigger")).isEqualTo(FunctionalAreas.OTHER);
        assertThat(FunctionalAreas.of(null, null)).isEqualTo(FunctionalAreas.OTHER);
    }

    @Test
    void onlyTheListedAreasAreKnown() {
        assertThat(FunctionalAreas.known("  shipping ")).isEqualTo("Shipping");
        assertThat(FunctionalAreas.known("Yard")).isNull();
        assertThat(FunctionalAreas.of(Map.of("functional_area", "Yard"), "Pick faster")).isEqualTo("Picking");
    }
}
