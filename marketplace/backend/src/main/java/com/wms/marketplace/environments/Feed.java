package com.wms.marketplace.environments;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * What an environment's marketplace feed says (GET /api/marketplace/changes in the WMS).
 *
 * @param builder whether the App Builder is switched on there
 */
record Feed(boolean builder, List<Change> changes) {

    /**
     * @param plan  the approved plan's business part: summary, requirements, and where it changes the WMS
     * @param usage the tokens each model used building it
     */
    record Change(UUID id, String number, String title, String status, String requestedBy, Instant createdAt, Instant updatedAt,
                  Instant acceptedAt, String acceptedBy, Summary summary, Map<String, Object> plan, List<Usage> usage) {
    }

    record Usage(String model, long inputTokens, long outputTokens) {
    }

    /** The change request's final summary: WRITING, READY or FAILED, and the summary last written, if one was. */
    record Summary(String state, Map<String, Object> summary, String by, Instant at, String problem) {
    }
}
