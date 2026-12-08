package com.wms.marketplace.features;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The features dashboard, each feature's report, and grouping. */
@RestController
public class FeatureController {

    private final Features features;

    FeatureController(Features features) {
        this.features = features;
    }

    @GetMapping("/api/dashboard")
    public Features.Dashboard dashboard() {
        return features.dashboard();
    }

    @GetMapping("/api/features/{id}")
    public Features.Report report(@PathVariable UUID id) {
        return features.report(id);
    }

    /** Groups what isn't grouped yet, in the background. */
    @PostMapping("/api/features/group")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Features.Dashboard group() {
        features.groupSoon();
        return features.dashboard();
    }

    /** Groups every change request again, from the start, in the background. */
    @PostMapping("/api/features/regroup")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Features.Dashboard regroup() {
        features.regroup();
        return features.dashboard();
    }
}
