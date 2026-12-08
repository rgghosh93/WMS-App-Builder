package com.wms.marketplace.features;

import java.util.List;

/** Decides which feature a change request belongs to: one that exists, or a new one. */
public interface FeatureGrouper {

    /** The areas of the WMS features are organised by. */
    List<String> AREAS = List.of("Receiving", "Put-away", "Inventory", "Counting", "Replenishment", "Orders", "Picking", "Packing",
            "Shipping", "Master data", "Handhelds", "Dashboards and reports", "Users and security", "Other");

    /** A feature as the grouper sees it. */
    record Known(String id, String area, String name, String problem) {
    }

    /** A change request as the grouper sees it: what was asked and built, in business terms. */
    record Change(String customer, String environment, String number, String title, String material) {
    }

    /**
     * Where it goes.
     *
     * @param featureId an existing feature's id, or null for a new feature
     * @param area      for a new feature, or a better one for the existing feature; one of {@link #AREAS}
     * @param name      for a new feature, or a better name for the existing one
     * @param problem   for a new feature, or a better description of the problem the existing one solves
     */
    record Placement(String featureId, String area, String name, String problem) {
    }

    /** Whether it can group anything here: Claude is set up. */
    boolean available();

    /** @throws Unplaced when it couldn't be placed, saying why */
    Placement place(List<Known> features, Change change);

    class Unplaced extends RuntimeException {
        public Unplaced(String message) {
            super(message);
        }
    }
}
