package com.wms.builder;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The functional areas of the WMS a change request can be about, in the words the warehouse uses. Claude chooses one when
 * it proposes the plan; for change requests from before that, or with no plan yet, it is worked out from their words.
 * The same areas as the marketplace's, so a change request is in the same area in both.
 */
public final class FunctionalAreas {

    public static final String OTHER = "Other";

    /** In the order a warehouse works: in through the door, stored, then out again; then what supports it all. */
    public static final List<String> AREAS = List.of("Receiving", "Put-away", "Inventory", "Counting", "Replenishment", "Orders",
            "Picking", "Packing", "Shipping", "Master data", "Handhelds", "Dashboards and reports", "Users and security", OTHER);

    /**
     * The beginnings of words that point to each area; on a tie, the area put here first. Handhelds last: most handheld
     * work belongs to another area first.
     */
    private static final Map<String, List<String>> WORDS = new LinkedHashMap<>();

    static {
        // First, so a dashboard or report about picking is listed with the dashboards.
        WORDS.put("Dashboards and reports", List.of("dashboard", "report", "chart", "kpi", "analytic", "export", "metric"));
        WORDS.put("Receiving", List.of("receiv", "asn", "inbound", "vendor", "unload", "dock appointment"));
        WORDS.put("Put-away", List.of("putaway", "put-away", "put away", "putting away", "stow"));
        WORDS.put("Counting", List.of("count", "cycle"));
        WORDS.put("Replenishment", List.of("replen", "top up", "top-up", "min/max"));
        WORDS.put("Picking", List.of("pick", "wave"));
        WORDS.put("Packing", List.of("pack", "carton"));
        WORDS.put("Shipping", List.of("ship", "manifest", "carrier", "loading", "load ", "dock door", "trailer", "freight"));
        WORDS.put("Orders", List.of("order", "allocat", "backorder", "customer"));
        WORDS.put("Inventory", List.of("inventory", "stock", "lot", "expir", "hold", "adjust", "move", "lpn", "transfer"));
        WORDS.put("Master data", List.of("item", "sku", "location", "zone", "uom", "unit of measure", "owner", "facilit",
                "container", "barcode", "master data"));
        WORDS.put("Users and security", List.of("user", "role", "permission", "password", "sign in", "sign-in", "login",
                "log in", "audit"));
        WORDS.put("Handhelds", List.of("handheld", "rf ", "rf-", "scanner", "scan", "device"));
    }

    private FunctionalAreas() {
    }

    /** The area named, written as the list writes it; null if it isn't one of them. */
    public static String known(Object named) {
        if (!(named instanceof String text)) {
            return null;
        }
        String wanted = text.trim();
        return AREAS.stream().filter(a -> a.equalsIgnoreCase(wanted)).findFirst().orElse(null);
    }

    /**
     * The area of a change request: the one its plan chose, or else the one its words point to most. Where the plan says
     * it changes the WMS counts most, then the title, then what the plan says it is for.
     *
     * @param plan  its latest plan's input, if it has one
     * @param title its title
     */
    public static String of(Map<String, Object> plan, String title) {
        if (plan != null) {
            String chosen = known(plan.get("functional_area"));
            if (chosen != null) {
                return chosen;
            }
        }
        Map<String, Integer> score = new LinkedHashMap<>();
        if (plan != null && plan.get("changes") instanceof List<?> changes) {
            List<String> areas = new ArrayList<>();
            for (Object change : changes) {
                if (change instanceof Map<?, ?> each && each.get("area") instanceof String area) {
                    areas.add(area);
                }
            }
            add(score, String.join(" | ", areas), 3);
        }
        add(score, title, 2);
        if (plan != null) {
            add(score, plan.get("summary") instanceof String s ? s : null, 1);
            if (plan.get("requirements") instanceof List<?> requirements) {
                add(score, String.join(" | ", requirements.stream().map(String::valueOf).toList()), 1);
            }
        }
        return score.entrySet().stream().filter(e -> e.getValue() > 0)
                .max((a, b) -> a.getValue() != b.getValue().intValue() ? Integer.compare(a.getValue(), b.getValue())
                        // A tie goes to the area that comes first in WORDS.
                        : Integer.compare(order(b.getKey()), order(a.getKey())))
                .map(Map.Entry::getKey).orElse(OTHER);
    }

    private static void add(Map<String, Integer> score, String text, int weight) {
        if (text == null || text.isBlank()) {
            return;
        }
        // Spaces round it and between its words, so "rf " and "load " only match as whole words.
        String words = " " + String.join(" ", Arrays.stream(text.toLowerCase(Locale.ROOT).split("[^a-z0-9/\\-]+"))
                .filter(w -> !w.isEmpty()).toList()) + " ";
        WORDS.forEach((area, beginnings) -> {
            int found = 0;
            for (String beginning : beginnings) {
                // Each time it is mentioned.
                for (int at = words.indexOf(" " + beginning); at >= 0; at = words.indexOf(" " + beginning, at + 1)) {
                    found++;
                }
            }
            if (found > 0) {
                score.merge(area, found * weight, Integer::sum);
            }
        });
    }

    private static int order(String area) {
        return new ArrayList<>(WORDS.keySet()).indexOf(area);
    }
}
