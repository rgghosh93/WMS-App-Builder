package com.wms.users;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/** In an App Builder preview, its key acts as the test-data user: only the right key, only from this computer. */
// A database of its own: the test-data user it adds would otherwise be one more user in other tests.
@SpringBootTest(properties = {"wms.preview.enabled=true", "wms.preview.key=" + PreviewModeTest.KEY,
        "spring.datasource.url=jdbc:h2:mem:wms-preview-test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1"})
class PreviewModeTest {

    static final String KEY = "a-preview-key-that-is-long-enough-0123456789";

    /** Stands in for the App Builder that started this preview: says what it was asked, with which key. */
    private static final java.util.List<String> ASKED = new java.util.concurrent.CopyOnWriteArrayList<>();
    private static final com.sun.net.httpserver.HttpServer BUILDER;
    /** The stand-in App Builder no longer knows the preview. */
    private static final java.util.concurrent.atomic.AtomicBoolean REFUSE = new java.util.concurrent.atomic.AtomicBoolean();

    static {
        try {
            BUILDER = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        BUILDER.createContext("/api/builder-link/test-data", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            if (REFUSE.get()) {
                exchange.sendResponseHeaders(401, -1);
                exchange.close();
                return;
            }
            ASKED.add(exchange.getRequestMethod() + " " + exchange.getRequestURI() + " " + exchange.getRequestHeaders()
                    .getFirst(PreviewMode.HEADER) + " " + body);
            byte[] answer = "{\"state\":\"PLANNING\",\"notes\":[],\"plan\":null}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(exchange.getRequestMethod().equals("POST") ? 202 : 200, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        BUILDER.start();
    }

    @DynamicPropertySource
    static void builder(DynamicPropertyRegistry registry) {
        registry.add("wms.preview.builder-url", () -> "http://127.0.0.1:" + BUILDER.getAddress().getPort());
    }

    @Autowired private WebApplicationContext context;
    @Autowired private AppUserRepository users;
    private MockMvc mvc;

    @BeforeEach
    void nobodySignedIn() {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void theKeyActsAsTheTestDataUser() throws Exception {
        mvc.perform(get("/api/preview").header(PreviewMode.HEADER, KEY)).andExpect(status().isOk())
                .andExpect(jsonPath("$.preview").value(true));
        mvc.perform(get("/api/orders").header(PreviewMode.HEADER, KEY)).andExpect(status().isOk());
        org.assertj.core.api.Assertions.assertThat(users.findByUserCode("TEST-DATA")).isPresent();
    }

    @Test
    void theKeyDoesHandheldWorkToo() throws Exception {
        mvc.perform(get("/api/rf/picking").header(PreviewMode.HEADER, KEY)).andExpect(status().isOk());
        mvc.perform(get("/api/rf/picking").header(PreviewMode.HEADER, KEY + "x")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/rf/picking")).andExpect(status().isUnauthorized());
    }

    @Test
    void itsScreensMakeTestDataThroughTheAppBuilderThatStartedIt() throws Exception {
        mvc.perform(get("/api/preview").header(PreviewMode.HEADER, KEY)).andExpect(jsonPath("$.testData").value(true))
                .andExpect(jsonPath("$.developer").value(true));
        ASKED.clear();
        mvc.perform(get("/api/preview/test-data").header(PreviewMode.HEADER, KEY)).andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("PLANNING"));
        mvc.perform(post("/api/preview/test-data").header(PreviewMode.HEADER, KEY).contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"3 orders\"}")).andExpect(status().isAccepted());
        mvc.perform(post("/api/preview/test-data/approve").header(PreviewMode.HEADER, KEY)).andExpect(status().isAccepted());
        assertThat(ASKED).containsExactly(
                "GET /api/builder-link/test-data?developer=true " + KEY + " ",
                "POST /api/builder-link/test-data?developer=true " + KEY + " {\"text\":\"3 orders\"}",
                "POST /api/builder-link/test-data/approve?developer=true " + KEY + " ");
        // An App Builder that no longer knows the preview isn't the person's sign-in running out.
        REFUSE.set(true);
        mvc.perform(get("/api/preview/test-data").header(PreviewMode.HEADER, KEY)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.startsWith("The App Builder doesn't know this preview")));
        REFUSE.set(false);
        ASKED.clear();
        // Signed out, nothing is passed on.
        mvc.perform(get("/api/preview/test-data")).andExpect(status().isUnauthorized());
        assertThat(ASKED).isEmpty();
    }

    @Test
    void theKeyOnlyGoesToAnAppBuilderOnThisComputer() {
        assertThat(new PreviewMode(true, KEY, "http://127.0.0.1:8080").linked()).isTrue();
        assertThat(new PreviewMode(true, KEY, "http://localhost:8080").linked()).isTrue();
        assertThat(new PreviewMode(true, KEY, "http://elsewhere.example:8080").linked()).isFalse();
        assertThat(new PreviewMode(true, KEY, "https://127.0.0.1:8080/api").linked()).isFalse();
        assertThat(new PreviewMode(true, KEY, "").linked()).isFalse();
        assertThat(new PreviewMode(false, KEY, "http://127.0.0.1:8080").linked()).isFalse();
    }

    @Test
    void aWrongKeyOrNoneIsNobody() throws Exception {
        mvc.perform(get("/api/orders").header(PreviewMode.HEADER, KEY + "x")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/orders")).andExpect(status().isUnauthorized());
    }

    @Test
    void theKeyOnlyCountsFromThisComputer() throws Exception {
        mvc.perform(get("/api/orders").header(PreviewMode.HEADER, KEY).with(r -> {
            r.setRemoteAddr("203.0.113.9");
            return r;
        })).andExpect(status().isUnauthorized());
    }
}
