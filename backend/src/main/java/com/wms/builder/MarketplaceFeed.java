package com.wms.builder;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import com.wms.common.api.ApiException;

import tools.jackson.databind.ObjectMapper;

/**
 * What the marketplace reads from this environment: its change requests and their final summaries, for R&D. It only
 * reads, nobody signs in: the marketplace sends the key it was given ({@code wms.marketplace.key}), and without a key set
 * here there is nothing to read.
 */
@RestController
public class MarketplaceFeed {

    public static final String PATH = "/api/marketplace";
    private static final Logger log = LoggerFactory.getLogger(MarketplaceFeed.class);
    /** A key short enough to guess opens nothing. */
    static final int MIN_KEY = 20;

    /**
     * A change request as the marketplace sees it.
     *
     * @param plan  the plan that was approved, as the business saw it: summary, requirements and where it changes the WMS;
     *              never how it is built
     * @param usage what building it took from each model
     */
    public record Change(UUID id, String number, String title, ChangeRequest.Status status, String requestedBy, Instant createdAt,
                         Instant updatedAt, Instant acceptedAt, String acceptedBy, FinalSummaries.View summary,
                         Map<String, Object> plan, List<Usage> usage) {
    }

    /** Tokens one model used on a change request. Input includes what was read from the cache. */
    public record Usage(String model, long inputTokens, long outputTokens) {
    }

    /** @param builder whether the App Builder is switched on here */
    public record Feed(boolean builder, List<Change> changes) {
    }

    private static final tools.jackson.core.type.TypeReference<List<com.wms.builder.llm.Llm.Block>> BLOCKS =
            new tools.jackson.core.type.TypeReference<>() { };

    private final ChangeRequestRepository changes;
    private final ChangeEntryRepository entries;
    private final BuilderSettings settings;
    private final ObjectMapper mapper;
    private final byte[] key;

    public MarketplaceFeed(ChangeRequestRepository changes, ChangeEntryRepository entries, BuilderSettings settings, ObjectMapper mapper,
                           @Value("${wms.marketplace.key:}") String key) {
        this.changes = changes;
        this.entries = entries;
        this.settings = settings;
        this.mapper = mapper;
        String trimmed = key == null ? "" : key.trim();
        if (!trimmed.isEmpty() && trimmed.length() < MIN_KEY) {
            log.warn("wms.marketplace.key is shorter than {} characters, so it is not used", MIN_KEY);
            trimmed = "";
        }
        this.key = trimmed.getBytes(StandardCharsets.UTF_8);
    }

    @GetMapping(PATH + "/changes")
    @Transactional(readOnly = true)
    public Feed changes(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        requireKey(authorization);
        if (!settings.enabled()) {
            return new Feed(false, List.of());
        }
        return new Feed(true, changes.findAllByOrderByUpdatedAtDesc().stream().map(this::change).toList());
    }

    private Change change(ChangeRequest c) {
        Map<String, Object> plan = null;
        Map<String, long[]> used = new java.util.LinkedHashMap<>();
        for (ChangeEntry entry : entries.findByChangeIdOrderBySeq(c.getId())) {
            if (entry.getModel() != null && (entry.getInputTokens() != null || entry.getOutputTokens() != null)) {
                long[] tokens = used.computeIfAbsent(entry.getModel(), m -> new long[2]);
                tokens[0] += entry.getInputTokens() == null ? 0 : entry.getInputTokens();
                tokens[1] += entry.getOutputTokens() == null ? 0 : entry.getOutputTokens();
            }
            if (entry.getRole() != ChangeEntry.Role.AGENT) {
                continue;
            }
            for (com.wms.builder.llm.Llm.Block block : mapper.readValue(entry.getBlocks(), BLOCKS)) {
                // The approved plan, or the latest one for change requests from before plans were approved.
                if (block instanceof com.wms.builder.llm.Llm.ToolCall call && call.name().equals(BuilderTools.PLAN)
                        && (c.getPlanCallId() == null || c.getPlanCallId().equals(call.id()))) {
                    plan = new java.util.LinkedHashMap<>(call.input());
                    plan.remove("technical_notes");
                    plan.remove(BuilderTools.PURPOSE);
                }
            }
        }
        List<Usage> usage = used.entrySet().stream().map(e -> new Usage(e.getKey(), e.getValue()[0], e.getValue()[1])).toList();
        return new Change(c.getId(), c.getNumber(), c.getTitle(), c.getStatus(), c.getRequestedBy(), c.getCreatedAt(), c.getUpdatedAt(),
                c.getAcceptedAt(), c.getAcceptedBy(), FinalSummaries.view(c, mapper), plan, usage);
    }

    private void requireKey(String authorization) {
        if (key.length == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "The marketplace can't read this environment: it has no key");
        }
        String given = authorization != null && authorization.startsWith("Bearer ") ? authorization.substring(7).trim() : "";
        // Compared in the same time whatever it is, so it can't be found a character at a time.
        if (!MessageDigest.isEqual(key, given.getBytes(StandardCharsets.UTF_8))) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "That isn't this environment's marketplace key", Map.of());
        }
    }
}
