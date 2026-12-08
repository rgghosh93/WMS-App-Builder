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

    /** A change request as the marketplace sees it. */
    public record Change(UUID id, String number, String title, ChangeRequest.Status status, String requestedBy, Instant createdAt,
                         Instant updatedAt, Instant acceptedAt, String acceptedBy, FinalSummaries.View summary) {
    }

    /** @param builder whether the App Builder is switched on here */
    public record Feed(boolean builder, List<Change> changes) {
    }

    private final ChangeRequestRepository changes;
    private final BuilderSettings settings;
    private final ObjectMapper mapper;
    private final byte[] key;

    public MarketplaceFeed(ChangeRequestRepository changes, BuilderSettings settings, ObjectMapper mapper,
                           @Value("${wms.marketplace.key:}") String key) {
        this.changes = changes;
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
        return new Feed(true, changes.findAllByOrderByUpdatedAtDesc().stream().map(c -> new Change(c.getId(), c.getNumber(), c.getTitle(),
                c.getStatus(), c.getRequestedBy(), c.getCreatedAt(), c.getUpdatedAt(), c.getAcceptedAt(), c.getAcceptedBy(),
                FinalSummaries.view(c, mapper))).toList());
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
