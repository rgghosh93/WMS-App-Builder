package com.wms.builder;

import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.wms.common.api.ApiException;
import com.wms.users.LocalRequests;
import com.wms.users.PreviewMode;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/**
 * Make test data from inside a preview: the preview's own screens talk to it through the preview's server, which passes
 * what its signed-in user says on to here with the preview's key. The key says which change request's preview is asking,
 * and only works from this computer while that preview runs. Claude plans here, where the App Builder's key is, and the
 * data is made in that preview only, exactly as from the App Builder's screen.
 */
@RestController
@RequestMapping(PreviewLinkController.PATH)
public class PreviewLinkController {

    /** Where previews reach the App Builder; outside desktop sign-in, since the key is the only way in. */
    public static final String PATH = "/api/builder-link/test-data";

    private final PreviewManager previews;
    private final BuilderRunner runner;
    private final TestDataService testData;

    public PreviewLinkController(PreviewManager previews, BuilderRunner runner, TestDataService testData) {
        this.previews = previews;
        this.runner = runner;
        this.testData = testData;
    }

    /** @param developer the preview's user may see how each step is made */
    @GetMapping
    public TestDataService.View view(HttpServletRequest request, @RequestHeader(value = PreviewMode.HEADER, required = false) String key,
                                     @RequestParam(defaultValue = "false") boolean developer) {
        return testData.view(change(request, key), developer);
    }

    @PostMapping
    public ResponseEntity<TestDataService.View> ask(HttpServletRequest request,
                                                    @RequestHeader(value = PreviewMode.HEADER, required = false) String key,
                                                    @RequestParam(defaultValue = "false") boolean developer,
                                                    @Valid @RequestBody BuilderController.Say say) {
        UUID id = change(request, key);
        runner.testData(id, say.text());
        return ResponseEntity.accepted().body(testData.view(id, developer));
    }

    @PostMapping("/approve")
    public ResponseEntity<TestDataService.View> approve(HttpServletRequest request,
                                                        @RequestHeader(value = PreviewMode.HEADER, required = false) String key,
                                                        @RequestParam(defaultValue = "false") boolean developer) {
        UUID id = change(request, key);
        runner.approveTestData(id);
        return ResponseEntity.accepted().body(testData.view(id, developer));
    }

    @PostMapping("/discard")
    public TestDataService.View discard(HttpServletRequest request, @RequestHeader(value = PreviewMode.HEADER, required = false) String key,
                                        @RequestParam(defaultValue = "false") boolean developer) {
        UUID id = change(request, key);
        runner.discardTestData(id);
        return testData.view(id, developer);
    }

    /** The change request whose running preview holds this key, asking from this computer. */
    private UUID change(HttpServletRequest request, String key) {
        if (!LocalRequests.isLocal(request)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Only a preview on this computer can ask for test data", Map.of());
        }
        return previews.changeWithKey(key)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "That isn't a running preview", Map.of()));
    }
}
