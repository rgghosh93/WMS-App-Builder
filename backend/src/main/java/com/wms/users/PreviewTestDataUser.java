package com.wms.users;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * In an App Builder preview, the test-data user is a user of the preview's database like any other, so what it makes can
 * say who made it. It has no PIN or password: it can't sign in, only act through the preview's key. Outside a preview
 * nothing is added.
 */
@Component
class PreviewTestDataUser {

    private final PreviewMode preview;
    private final AppUserRepository users;
    private final PinHasher hasher;

    PreviewTestDataUser(PreviewMode preview, AppUserRepository users, PinHasher hasher) {
        this.preview = preview;
        this.users = users;
        this.hasher = hasher;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    void addToThePreview() {
        if (!preview.enabled() || users.existsById(PreviewMode.TEST_DATA.id())) {
            return;
        }
        // A PIN nobody knows: it is never shown or kept anywhere.
        AppUser user = new AppUser(PreviewMode.TEST_DATA.id(), PreviewMode.TEST_DATA.userCode(), PreviewMode.TEST_DATA.displayName(),
                hasher.hash(java.util.UUID.randomUUID().toString()));
        users.save(user);
    }
}
