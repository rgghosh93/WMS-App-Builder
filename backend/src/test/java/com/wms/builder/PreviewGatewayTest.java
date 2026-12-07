package com.wms.builder;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import org.junit.jupiter.api.Test;

class PreviewGatewayTest {

    private static final String SECRET = "a-secret-that-is-long-enough-to-sign-with-0123456789";

    @Test
    void previewsAreOpenedThroughTheGatewayWithALinkSignedForTheirPortForAWhile() {
        PreviewGateway gateway = new PreviewGateway("https://wms-preview.example.com/", SECRET);
        String link = gateway.link(8090);
        assertThat(link).startsWith("https://wms-preview.example.com/__preview/open?ticket=8090.");

        String[] ticket = link.substring(link.indexOf("=") + 1).split("\\.");
        long until = Long.parseLong(ticket[1]);
        assertThat(until).isBetween(Instant.now().plus(PreviewGateway.VALID_FOR).minusSeconds(60).getEpochSecond(),
                Instant.now().plus(PreviewGateway.VALID_FOR).getEpochSecond());
        assertThat(ticket[2]).isEqualTo(PreviewGateway.sign(SECRET.getBytes(StandardCharsets.UTF_8), "8090." + until));
        assertThat(ticket[2]).isNotEqualTo(PreviewGateway.sign("another-secret-just-as-long-as-the-first-one".getBytes(
                StandardCharsets.UTF_8), "8090." + until));
    }

    @Test
    void withoutAGatewayOrWithAWeakSecretPreviewsAreOpenedAtTheirOwnPort() {
        assertThat(new PreviewGateway("", "").link(8091)).isEqualTo("http://127.0.0.1:8091");
        assertThat(new PreviewGateway("https://wms-preview.example.com", "short").on()).isFalse();
        assertThat(new PreviewGateway("https://wms-preview.example.com", "short").link(8091)).isEqualTo("http://127.0.0.1:8091");
    }
}
