package com.wms.users;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.wms.common.api.ApiException;

/** Says whether this server is an App Builder preview test data can be made in; the App Builder asks before it makes any. */
@RestController
@RequestMapping("/api/preview")
public class PreviewController {

    private final PreviewMode preview;

    public PreviewController(PreviewMode preview) {
        this.preview = preview;
    }

    /**
     * @param testData test data can be made from this preview's screens, by this person
     * @param developer they may see how each step of it is made
     */
    public record Status(boolean preview, boolean testData, boolean developer) {
    }

    @GetMapping
    public Status status(@RequestAttribute(DesktopUser.ATTRIBUTE) DesktopUser user) {
        if (!preview.enabled()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "This isn't an App Builder preview");
        }
        return new Status(true, preview.linked() && user.permissions().contains(Permission.APP_BUILDER),
                user.permissions().contains(Permission.APP_BUILDER_DEVELOPER));
    }
}
