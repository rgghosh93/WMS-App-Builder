package com.wms.users;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.wms.common.api.ApiException;

/**
 * Make test data from the preview's own screens: what the signed-in person says goes to the App Builder that started this
 * preview, with the preview's key, and comes back as the conversation and plan. The App Builder plans and makes the data,
 * in this preview only. Anywhere that isn't a preview, there is nothing here.
 */
@RestController
@RequestMapping("/api/preview/test-data")
@Requires(Permission.APP_BUILDER)
public class PreviewTestDataController {

    /** Where the App Builder listens for its previews. */
    static final String LINK = "/api/builder-link/test-data";

    private final PreviewMode preview;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public PreviewTestDataController(PreviewMode preview) {
        this.preview = preview;
    }

    @GetMapping
    public ResponseEntity<String> view(@RequestAttribute(DesktopUser.ATTRIBUTE) DesktopUser user) {
        return pass("GET", "", user, null);
    }

    @PostMapping
    public ResponseEntity<String> ask(@RequestAttribute(DesktopUser.ATTRIBUTE) DesktopUser user, @RequestBody String body) {
        return pass("POST", "", user, body);
    }

    @PostMapping("/approve")
    public ResponseEntity<String> approve(@RequestAttribute(DesktopUser.ATTRIBUTE) DesktopUser user) {
        return pass("POST", "/approve", user, null);
    }

    @PostMapping("/discard")
    public ResponseEntity<String> discard(@RequestAttribute(DesktopUser.ATTRIBUTE) DesktopUser user) {
        return pass("POST", "/discard", user, null);
    }

    /** Passes the request on to the App Builder, and its answer back as it is. */
    private ResponseEntity<String> pass(String method, String path, DesktopUser user, String body) {
        if (!preview.linked()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Test data is made only in an App Builder preview");
        }
        boolean developer = user.permissions().contains(Permission.APP_BUILDER_DEVELOPER);
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(preview.builderUrl() + LINK + path + "?developer=" + developer))
                .timeout(Duration.ofSeconds(30)).header(PreviewMode.HEADER, preview.key()).header("Accept", "application/json");
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        try {
            HttpResponse<String> answer = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            if (answer.statusCode() == 401 || answer.statusCode() == 403) {
                // The App Builder no longer knows this preview. Not passed on as is: here it would read as the person's own
                // sign-in having run out.
                throw ApiException.conflict("The App Builder doesn't know this preview any more. Start the preview again from "
                        + "the App Builder to make test data in it.", java.util.Map.of());
            }
            return ResponseEntity.status(answer.statusCode()).contentType(answer.statusCode() >= 400
                    ? MediaType.APPLICATION_PROBLEM_JSON : MediaType.APPLICATION_JSON).body(answer.body());
        } catch (IOException e) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "The App Builder didn't answer. Is it still running?");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Interrupted");
        }
    }
}
