package com.wms.marketplace.environments;

import java.util.Map;

import tools.jackson.databind.json.JsonMapper;

/** Stands in for several customer environments: each address answers with its own feed. */
public class FeedsByAddress implements FeedReader {

    private final Map<String, Object> feeds;
    private final JsonMapper mapper = JsonMapper.builder().build();

    public FeedsByAddress(Map<String, Object> feeds) {
        this.feeds = feeds;
    }

    @Override
    public Feed read(String url, String key) {
        Object feed = feeds.get(url);
        if (feed == null) {
            throw new Unreadable("Nothing answers at " + url);
        }
        return mapper.convertValue(feed, Feed.class);
    }
}
