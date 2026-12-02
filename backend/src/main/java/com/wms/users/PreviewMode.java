package com.wms.users;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Whether this server is an App Builder preview: a change request's copy of the WMS, running on a copy of an environment's
 * data on the App Builder's own computer. Only then can test data be made in it: a request from this computer carrying the
 * preview's key acts as the test-data user. Everywhere else, which is everywhere the WMS really runs, this is off and the
 * key does nothing; the App Builder switches it on only for the previews it starts, each with a key of its own.
 */
@Component
public class PreviewMode {

    /** The header the App Builder sends the preview's key in. */
    public static final String HEADER = "X-WMS-Preview-Key";
    static final int MIN_KEY = 32;
    private static final Logger log = LoggerFactory.getLogger(PreviewMode.class);

    /** Who makes test data in a preview; the records it makes say so. */
    static final DesktopUser TEST_DATA = new DesktopUser(UUID.fromString("00000000-0000-4000-8003-0000000000d7"), "TEST-DATA",
            "Test data (App Builder preview)", EnumSet.allOf(Permission.class), false);

    /** The same user on a handheld: receiving, putting away, picking, packing, loading, counting, replenishing. */
    static final DeviceUser TEST_DATA_DEVICE = new DeviceUser(TEST_DATA.id(), TEST_DATA.userCode(), TEST_DATA.displayName(),
            EnumSet.allOf(Permission.class), TEST_DATA.facility(), List.of());

    private final boolean enabled;
    private final byte[] key;
    private final String builderUrl;

    /** @param builderUrl where the App Builder that started this preview listens, on this computer */
    public PreviewMode(@Value("${wms.preview.enabled:false}") boolean enabled, @Value("${wms.preview.key:}") String key,
                       @Value("${wms.preview.builder-url:}") String builderUrl) {
        String trimmed = key == null ? "" : key.strip();
        if (enabled && trimmed.length() < MIN_KEY) {
            log.warn("wms.preview.enabled is set without a key of {} characters or more, so test data can't be made", MIN_KEY);
        }
        this.enabled = enabled && trimmed.length() >= MIN_KEY;
        this.key = this.enabled ? trimmed.getBytes(StandardCharsets.UTF_8) : new byte[0];
        String url = builderUrl == null ? "" : builderUrl.strip();
        // Only ever an App Builder on this computer: the key goes nowhere else.
        this.builderUrl = this.enabled && url.matches("http://(127\\.0\\.0\\.1|localhost):\\d{1,5}") ? url : null;
    }

    /** People can make test data from this preview's own screens: it knows the App Builder that started it. */
    public boolean linked() {
        return builderUrl != null;
    }

    String builderUrl() {
        return builderUrl;
    }

    /** This preview's key, for the App Builder that started it and gave it. */
    String key() {
        return new String(key, StandardCharsets.UTF_8);
    }

    /** This server is a preview that test data can be made in. */
    public boolean enabled() {
        return enabled;
    }

    /** The request is the App Builder making test data in this preview: from this computer, with this preview's key. */
    boolean makesTestData(HttpServletRequest request) {
        String given = request.getHeader(HEADER);
        return enabled && given != null && LocalRequests.isLocal(request)
                && MessageDigest.isEqual(key, given.strip().getBytes(StandardCharsets.UTF_8));
    }
}
