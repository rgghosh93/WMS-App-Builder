package com.wms.users;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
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

    public record Status(boolean preview) {
    }

    @GetMapping
    public Status status() {
        if (!preview.enabled()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "This isn't an App Builder preview");
        }
        return new Status(true);
    }
}
