package com.wms.marketplace.environments;

/** Reads a customer environment's marketplace feed. */
interface FeedReader {

    /** The path of the feed in a WMS. */
    String PATH = "/api/marketplace/changes";

    /** @throws Unreadable when it can't be read, saying why so R&D can act on it */
    Feed read(String url, String key);

    class Unreadable extends RuntimeException {
        Unreadable(String message) {
            super(message);
        }
    }
}
