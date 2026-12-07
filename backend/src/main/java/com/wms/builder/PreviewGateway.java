package com.wms.builder;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Where previews are opened when this server runs where people can't reach its own ports, as on Render: the preview
 * gateway, a small service of its own at a web address of its own, which passes everything on to the preview running
 * here. People get there with a link this server signs, for one preview's port, for a while; nothing else gets them in.
 * Its own web address keeps a preview's screens, which run the agent's code, from ever acting as the person on the App
 * Builder. Without a gateway, previews are opened at their own port on this computer.
 */
@Component
public class PreviewGateway {

    private static final Logger log = LoggerFactory.getLogger(PreviewGateway.class);

    /** How long a link to a preview lets someone in, from when the App Builder last showed it. */
    static final Duration VALID_FOR = Duration.ofHours(12);
    /** The shortest secret that will do: the gateway refuses shorter ones too. */
    static final int SHORTEST_SECRET = 32;

    private final String url;
    private final byte[] secret;

    public PreviewGateway(@Value("${wms.builder.preview-gateway:}") String url,
                          @Value("${wms.builder.preview-gateway-secret:}") String secret) {
        String address = url == null ? "" : url.strip();
        while (address.endsWith("/")) {
            address = address.substring(0, address.length() - 1);
        }
        if (!address.isEmpty() && (secret == null || secret.strip().length() < SHORTEST_SECRET)) {
            log.warn("The preview gateway {} is set but its secret is missing or shorter than {} characters: previews are opened "
                    + "at their own ports instead", address, SHORTEST_SECRET);
            address = "";
        }
        this.url = address;
        this.secret = address.isEmpty() ? new byte[0] : secret.strip().getBytes(StandardCharsets.UTF_8);
    }

    /** Previews are opened through the gateway. */
    boolean on() {
        return !url.isEmpty();
    }

    /** Where to open the preview on {@code port}: through the gateway, with a link that lets them in for a while. */
    String link(int port) {
        if (!on()) {
            return "http://127.0.0.1:" + port;
        }
        return url + "/__preview/open?ticket=" + ticket(secret, port, Instant.now().plus(VALID_FOR).getEpochSecond());
    }

    /** {@code port.expires.signature}: the port and until when, signed with the secret the gateway shares. */
    static String ticket(byte[] secret, int port, long expires) {
        String payload = port + "." + expires;
        return payload + "." + sign(secret, payload);
    }

    static String sign(byte[] secret, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Can't sign a preview link", e);
        }
    }
}
