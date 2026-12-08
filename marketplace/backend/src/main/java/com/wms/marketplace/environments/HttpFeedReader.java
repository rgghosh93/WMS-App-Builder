package com.wms.marketplace.environments;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;

import org.springframework.stereotype.Component;

import tools.jackson.databind.ObjectMapper;

/** Reads the feed over HTTPS, with the environment's key. */
@Component
class HttpFeedReader implements FeedReader {

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final ObjectMapper mapper;

    HttpFeedReader(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Feed read(String url, String key) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url + PATH)).timeout(Duration.ofSeconds(60))
                .header("Authorization", "Bearer " + key).header("Accept", "application/json").GET().build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (HttpTimeoutException e) {
            throw new Unreadable("The environment took too long to answer. It may be starting up; try again in a minute.");
        } catch (IOException e) {
            throw new Unreadable("Can't reach the environment at " + url + ". Check the address.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Unreadable("Reading the environment was stopped");
        }
        return switch (response.statusCode()) {
            case 200 -> {
                try {
                    yield mapper.readValue(response.body(), Feed.class);
                } catch (RuntimeException e) {
                    throw new Unreadable("The environment answered with something that isn't its marketplace feed. Check the address.");
                }
            }
            case 401 -> throw new Unreadable("The environment refused the key. Check it matches its WMS_MARKETPLACE_KEY.");
            case 404 -> throw new Unreadable("The environment has no marketplace feed: set WMS_MARKETPLACE_KEY there, "
                    + "and check it runs a WMS recent enough to have one.");
            case 502, 503, 504 -> throw new Unreadable("The environment isn't answering (HTTP " + response.statusCode()
                    + "). It may be deploying; try again in a few minutes.");
            default -> throw new Unreadable("The environment answered HTTP " + response.statusCode() + ".");
        };
    }
}
