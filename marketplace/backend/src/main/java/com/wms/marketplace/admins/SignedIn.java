package com.wms.marketplace.admins;

import java.util.UUID;

/** Who is signed in, as each request knows it. */
public record SignedIn(UUID id, String userId, String name) {

    public static final String ATTRIBUTE = "marketplace.signedIn";
}
