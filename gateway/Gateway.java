import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * The preview gateway: where people open a preview of an App Builder change when the App Builder runs where its own ports
 * can't be reached, as on Render. It passes everything on to the preview, which runs inside the App Builder's service, over
 * the platform's private network.
 *
 * <p>The App Builder gives people a link here with a ticket it signed: a preview's port and until when. The gateway checks
 * the signature with the secret they share, keeps the ticket in a cookie of its own, and from then on sends everything this
 * browser asks for to that preview. It has a web address of its own, so a preview's screens, which run code the App
 * Builder's agent wrote, can never act as the person on the App Builder.
 *
 * <p>Settings, from the environment: {@code PORT}, where it listens (10000); {@code PREVIEW_HOST}, the App Builder's
 * service on the private network (127.0.0.1); {@code PREVIEW_PORTS}, the ports previews use (8090-8094);
 * {@code WMS_PREVIEW_GATEWAY_SECRET}, the secret shared with the App Builder, at least 32 characters.
 *
 * <p>No dependencies: run with {@code java Gateway.java}.
 */
public final class Gateway {

    static final String COOKIE = "__wms_preview";
    static final String OPEN = "/__preview/open";
    static final String HEALTH = "/__preview/health";
    static final int SHORTEST_SECRET = 32;

    /** Headers that belong to one connection, or that the HTTP client sets itself; they are never passed on. */
    private static final Set<String> NOT_PASSED = Set.of("connection", "content-length", "date", "expect", "from", "host",
            "keep-alive", "proxy-authenticate", "proxy-authorization", "proxy-connection", "te", "trailer", "transfer-encoding",
            "upgrade", "via", "warning", "http2-settings");

    private final byte[] secret;
    private final String host;
    private final int firstPort;
    private final int lastPort;
    private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(5)).build();

    Gateway(String secret, String host, String ports) {
        if (secret == null || secret.strip().length() < SHORTEST_SECRET) {
            throw new IllegalArgumentException("WMS_PREVIEW_GATEWAY_SECRET must be set, at least " + SHORTEST_SECRET + " characters");
        }
        this.secret = secret.strip().getBytes(StandardCharsets.UTF_8);
        this.host = host;
        String[] range = ports.split("-");
        this.firstPort = Integer.parseInt(range[0].strip());
        this.lastPort = Integer.parseInt(range[range.length - 1].strip());
    }

    public static void main(String[] args) throws IOException {
        Map<String, String> env = System.getenv();
        Gateway gateway = new Gateway(env.get("WMS_PREVIEW_GATEWAY_SECRET"), env.getOrDefault("PREVIEW_HOST", "127.0.0.1"),
                env.getOrDefault("PREVIEW_PORTS", "8090-8094"));
        int port = Integer.parseInt(env.getOrDefault("PORT", "10000"));
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 64);
        server.createContext("/", gateway::handle);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
        System.out.println("Preview gateway listening on " + port + ", passing on to " + gateway.host + " ports "
                + gateway.firstPort + "-" + gateway.lastPort);
    }

    void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String path = exchange.getRequestURI().getRawPath();
            if (HEALTH.equals(path)) {
                page(exchange, 200, "ok", "The preview gateway is running.");
                return;
            }
            if (OPEN.equals(path)) {
                open(exchange);
                return;
            }
            String ticket = cookie(exchange.getRequestHeaders().get("Cookie"));
            Integer port = ticket == null ? null : port(ticket, Instant.now());
            if (port == null) {
                page(exchange, 401, "No preview is open here",
                        "No preview is open in this browser, or its link has run out. Open the preview again from the App Builder.");
                return;
            }
            pass(exchange, port);
        } catch (RuntimeException e) {
            System.err.println("Couldn't answer " + exchange.getRequestURI().getRawPath() + ": " + e);
        }
    }

    /** Lets this browser into the preview the ticket is for, then shows it. */
    private void open(HttpExchange exchange) throws IOException {
        String ticket = query(exchange.getRequestURI().getRawQuery(), "ticket");
        Instant now = Instant.now();
        Integer port = ticket == null ? null : port(ticket, now);
        if (port == null) {
            page(exchange, 403, "This link has run out",
                    "This link to a preview has run out or isn't right. Open the preview again from the App Builder.");
            return;
        }
        long seconds = Long.parseLong(ticket.split("\\.")[1]) - now.getEpochSecond();
        boolean https = "https".equalsIgnoreCase(exchange.getRequestHeaders().getFirst("X-Forwarded-Proto"));
        exchange.getResponseHeaders().add("Set-Cookie", COOKIE + "=" + ticket + "; Path=/; Max-Age=" + seconds
                + "; HttpOnly; SameSite=Lax" + (https ? "; Secure" : ""));
        exchange.getResponseHeaders().add("Location", "/");
        exchange.getResponseHeaders().add("Cache-Control", "no-store");
        exchange.getResponseHeaders().add("Referrer-Policy", "no-referrer");
        exchange.sendResponseHeaders(303, -1);
    }

    /** Sends the request on to the preview on {@code port}, and its answer back. */
    private void pass(HttpExchange exchange, int port) throws IOException {
        String raw = exchange.getRequestURI().getRawPath() + (exchange.getRequestURI().getRawQuery() == null ? ""
                : "?" + exchange.getRequestURI().getRawQuery());
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://" + host + ":" + port + raw))
                .timeout(Duration.ofMinutes(5));
        byte[] body = exchange.getRequestBody().readAllBytes();
        request.method(exchange.getRequestMethod(), body.length == 0 ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(body));
        exchange.getRequestHeaders().forEach((name, values) -> {
            String lower = name.toLowerCase(Locale.ROOT);
            if (NOT_PASSED.contains(lower)) {
                return;
            }
            for (String value : values) {
                // The gateway's own cookie stays here.
                String kept = lower.equals("cookie") ? withoutOurs(value) : value;
                if (kept != null && !kept.isBlank()) {
                    request.header(name, kept);
                }
            }
        });
        HttpResponse<InputStream> answer;
        try {
            answer = client.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
        } catch (IOException e) {
            page(exchange, 502, "The preview isn't running",
                    "The preview isn't running any more, or is still starting. Check it in the App Builder, and start it again if it stopped.");
            return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        answer.headers().map().forEach((name, values) -> {
            String lower = name.toLowerCase(Locale.ROOT);
            if (NOT_PASSED.contains(lower) || lower.equals(":status")) {
                return;
            }
            for (String value : values) {
                exchange.getResponseHeaders().add(name, lower.equals("location") ? local(value, port) : value);
            }
        });
        int status = answer.statusCode();
        long length = answer.headers().firstValueAsLong("Content-Length").orElse(-1);
        boolean empty = exchange.getRequestMethod().equalsIgnoreCase("HEAD") || status == 204 || status == 304 || length == 0;
        exchange.sendResponseHeaders(status, empty ? -1 : length > 0 ? length : 0);
        try (InputStream in = answer.body(); OutputStream out = exchange.getResponseBody()) {
            if (!empty) {
                in.transferTo(out);
            }
        }
    }

    /** A redirect the preview sends to itself, by its own address, is sent to the same place here. */
    private String local(String location, int port) {
        for (String self : List.of("http://" + host + ":" + port, "http://127.0.0.1:" + port, "http://localhost:" + port)) {
            if (location.startsWith(self)) {
                String rest = location.substring(self.length());
                return rest.isEmpty() ? "/" : rest;
            }
        }
        return location;
    }

    /** The port of a preview the ticket lets this browser into, if it is signed by the App Builder and hasn't run out. */
    Integer port(String ticket, Instant now) {
        String[] parts = ticket.split("\\.");
        if (parts.length != 3) {
            return null;
        }
        byte[] expected = sign(parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII);
        if (!MessageDigest.isEqual(expected, parts[2].getBytes(StandardCharsets.US_ASCII))) {
            return null;
        }
        try {
            int port = Integer.parseInt(parts[0]);
            long until = Long.parseLong(parts[1]);
            return now.getEpochSecond() < until && port >= firstPort && port <= lastPort ? port : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    String sign(String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static String cookie(List<String> headers) {
        if (headers == null) {
            return null;
        }
        for (String header : headers) {
            for (String part : header.split(";")) {
                String[] pair = part.strip().split("=", 2);
                if (pair.length == 2 && pair[0].equals(COOKIE)) {
                    return pair[1];
                }
            }
        }
        return null;
    }

    static String withoutOurs(String header) {
        List<String> kept = new ArrayList<>();
        for (String part : header.split(";")) {
            if (!part.strip().startsWith(COOKIE + "=")) {
                kept.add(part.strip());
            }
        }
        return String.join("; ", kept);
    }

    static String query(String raw, String name) {
        if (raw == null) {
            return null;
        }
        for (String part : raw.split("&")) {
            String[] pair = part.split("=", 2);
            if (pair.length == 2 && pair[0].equals(name)) {
                return URLDecoder.decode(pair[1], StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    private static void page(HttpExchange exchange, int status, String title, String text) throws IOException {
        byte[] html = ("<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\"><title>" + title
                + "</title><meta name=\"viewport\" content=\"width=device-width\"></head><body style=\"font-family:system-ui,"
                + "sans-serif;max-width:36rem;margin:4rem auto;padding:0 1rem;color:#1f2933\"><h1 style=\"font-size:1.4rem\">"
                + title + "</h1><p>" + text + "</p></body></html>").getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(status, html.length);
        exchange.getResponseBody().write(html);
    }
}
