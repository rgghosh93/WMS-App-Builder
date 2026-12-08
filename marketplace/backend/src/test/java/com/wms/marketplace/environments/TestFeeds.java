package com.wms.marketplace.environments;

import java.util.concurrent.atomic.AtomicReference;

import tools.jackson.databind.json.JsonMapper;

/** Stands in for the customer environments: answers with the feed it was given, or can't read it for the reason given. */
public class TestFeeds implements FeedReader {

    private final AtomicReference<Object> answer;
    private final AtomicReference<String> asked;
    private final JsonMapper mapper = JsonMapper.builder().build();

    public TestFeeds(AtomicReference<Object> answer, AtomicReference<String> asked) {
        this.answer = answer;
        this.asked = asked;
    }

    @Override
    public Feed read(String url, String key) {
        asked.set(url + " " + key);
        Object given = answer.get();
        if (given instanceof String why) {
            throw new Unreadable(why);
        }
        return mapper.convertValue(given, Feed.class);
    }
}
