package com.wms.builder;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.wms.users.DesktopUser;
import com.wms.users.Permission;
import com.wms.users.Requires;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** The App Builder: change requests, the conversation with the agent about each, and what it has changed. */
@RestController
@RequestMapping("/api/builder")
@Requires(Permission.APP_BUILDER)
public class BuilderController {

    private final BuilderService service;
    private final BuilderRunner runner;
    private final RegressionTests regression;
    private final FinalSummaries summaries;

    public BuilderController(BuilderService service, BuilderRunner runner, RegressionTests regression, FinalSummaries summaries) {
        this.service = service;
        this.runner = runner;
        this.regression = regression;
        this.summaries = summaries;
    }

    /** What someone says to the agent. */
    public record Say(@NotBlank(message = "Say what you'd like") @Size(max = 20_000, message = "is too long") String text) {
    }

    /**
     * What someone asks for or says to the agent, the pictures they add to it, like screenshots, and the documents they
     * attach, like a requirements document.
     */
    public record Message(@Size(max = 20_000, message = "is too long") String text, List<BuilderService.Picture> images,
                          List<BuilderService.Attachment> documents) {

        private boolean saysNothing() {
            return text == null || text.isBlank();
        }

        private boolean attachesNothing() {
            return documents == null || documents.isEmpty();
        }

        private static com.wms.common.api.ApiException sayWhat() {
            return com.wms.common.api.ApiException.invalid("Say what you'd like", java.util.Map.of("text", "Say what you'd like"));
        }

        /** A change request starts from words or a document that says what is wanted; pictures can only go with them. */
        void requireWords() {
            if (saysNothing() && attachesNothing()) {
                throw sayWhat();
            }
        }

        /** Something has to be said, shown or attached. */
        void requireSomething() {
            if (saysNothing() && attachesNothing() && (images == null || images.isEmpty())) {
                throw sayWhat();
            }
        }
    }

    @GetMapping("/status")
    public BuilderService.Status status() {
        return service.status();
    }

    /** What the change requests the person signed in asked for need from them. */
    /** Runs every server and screen test on the change in the background; whoever asked for it is told when they finish. */
    @PostMapping("/changes/{id}/regression")
    public ResponseEntity<BuilderService.Detail> regression(@PathVariable UUID id, @RequestAttribute(DesktopUser.ATTRIBUTE) DesktopUser user) {
        regression.start(id, user.userCode());
        return ResponseEntity.accepted().body(service.detail(id, developer(user)));
    }

    /** Writes the final summary of an accepted change request, or writes it again, in the background. */
    @PostMapping("/changes/{id}/summary")
    public ResponseEntity<BuilderService.Detail> summary(@PathVariable UUID id, @RequestAttribute(DesktopUser.ATTRIBUTE) DesktopUser user) {
        summaries.start(id, user.userCode());
        return ResponseEntity.accepted().body(service.detail(id, developer(user)));
    }

    @GetMapping("/notifications")
    public List<BuilderService.Notification> notifications(@RequestAttribute(DesktopUser.ATTRIBUTE) DesktopUser user) {
        return service.notifications(user.userCode());
    }

    @PostMapping("/changes/{id}/seen")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void seen(@PathVariable UUID id, @RequestAttribute(DesktopUser.ATTRIBUTE) DesktopUser user) {
        service.seen(id, user.userCode());
    }

    @GetMapping("/changes")
    public List<BuilderService.Summary> list() {
        return service.list();
    }

    @PostMapping("/changes")
    public ResponseEntity<BuilderService.Detail> create(@Valid @RequestBody Message say,
                                                        @RequestAttribute(DesktopUser.ATTRIBUTE) DesktopUser user) {
        say.requireWords();
        UUID id = service.create(say.text(), say.images(), say.documents(), user.userCode());
        runner.begin(id);
        return ResponseEntity.created(URI.create("/api/builder/changes/" + id)).body(service.detail(id, developer(user)));
    }

    @GetMapping("/changes/{id}")
    public BuilderService.Detail detail(@PathVariable UUID id, @RequestAttribute(DesktopUser.ATTRIBUTE) DesktopUser user) {
        return service.detail(id, developer(user));
    }

    @PostMapping("/changes/{id}/messages")
    public ResponseEntity<BuilderService.Detail> say(@PathVariable UUID id, @Valid @RequestBody Message say,
                                                     @RequestAttribute(DesktopUser.ATTRIBUTE) DesktopUser user) {
        say.requireSomething();
        service.say(id, say.text(), say.images(), say.documents(), user.userCode());
        runner.begin(id);
        return ResponseEntity.accepted().body(service.detail(id, developer(user)));
    }

    /** A picture someone added to the conversation. */
    @GetMapping("/changes/{id}/images/{imageId}")
    public ResponseEntity<byte[]> image(@PathVariable UUID id, @PathVariable UUID imageId) {
        ChangeImage image = service.image(id, imageId);
        return ResponseEntity.ok()
                .contentType(org.springframework.http.MediaType.parseMediaType(image.getMediaType()))
                .cacheControl(org.springframework.http.CacheControl.maxAge(java.time.Duration.ofDays(1)).cachePrivate())
                .header("X-Content-Type-Options", "nosniff")
                .body(java.util.Base64.getDecoder().decode(image.getData()));
    }

    /** A document someone attached to the conversation, to download; never shown in the page itself. */
    @GetMapping("/changes/{id}/documents/{documentId}")
    public ResponseEntity<byte[]> document(@PathVariable UUID id, @PathVariable UUID documentId) {
        ChangeDocument document = service.document(id, documentId);
        String name = document.getName() == null ? "document" : document.getName();
        return ResponseEntity.ok()
                .contentType(org.springframework.http.MediaType.parseMediaType(document.getKind().mediaType))
                .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION, org.springframework.http.ContentDisposition
                        .attachment().filename(name, java.nio.charset.StandardCharsets.UTF_8).build().toString())
                .cacheControl(org.springframework.http.CacheControl.maxAge(java.time.Duration.ofDays(1)).cachePrivate())
                .header("X-Content-Type-Options", "nosniff")
                .body(java.util.Base64.getDecoder().decode(document.getOriginal()));
    }

    /** Answers to the questions the agent asked. */
    public record Answers(@NotBlank String callId, List<BuilderService.Answer> answers) {
    }

    @PostMapping("/changes/{id}/answers")
    public ResponseEntity<BuilderService.Detail> answer(@PathVariable UUID id, @Valid @RequestBody Answers answers,
                                                        @RequestAttribute(DesktopUser.ATTRIBUTE) DesktopUser user) {
        service.answer(id, answers.callId(), answers.answers());
        runner.begin(id);
        return ResponseEntity.accepted().body(service.detail(id, developer(user)));
    }

    /** Which plan is being approved: the agent's latest. */
    public record ApprovePlan(@NotBlank String callId) {
    }

    /** The person approves the agent's plan; it builds it. */
    @PostMapping("/changes/{id}/plan/approve")
    public ResponseEntity<BuilderService.Detail> approvePlan(@PathVariable UUID id, @Valid @RequestBody ApprovePlan approve,
                                                             @RequestAttribute(DesktopUser.ATTRIBUTE) DesktopUser user) {
        service.approvePlan(id, approve.callId(), user.userCode());
        runner.begin(id);
        return ResponseEntity.accepted().body(service.detail(id, developer(user)));
    }

    @PostMapping("/changes/{id}/accept")
    public BuilderService.Detail accept(@PathVariable UUID id, @RequestAttribute(DesktopUser.ATTRIBUTE) DesktopUser user) {
        runner.accept(id, user.userCode());
        return service.detail(id, developer(user));
    }

    @PostMapping("/changes/{id}/preview")
    public ResponseEntity<BuilderService.Detail> preview(@PathVariable UUID id,
                                                         @RequestParam(defaultValue = "false") boolean keepData,
                                                         @RequestAttribute(DesktopUser.ATTRIBUTE) DesktopUser user) {
        runner.preview(id, new PreviewManager.Person(user.userCode(), user.displayName()), keepData);
        return ResponseEntity.accepted().body(service.detail(id, developer(user)));
    }

    @DeleteMapping("/changes/{id}/preview")
    public BuilderService.Detail stopPreview(@PathVariable UUID id, @RequestAttribute(DesktopUser.ATTRIBUTE) DesktopUser user) {
        runner.stopPreview(id);
        return service.detail(id, developer(user));
    }

    /** Why a change request is being closed, if they say. */
    public record Discard(@Size(max = 500, message = "is too long") String reason) {
    }

    @PostMapping("/changes/{id}/discard")
    public BuilderService.Detail discard(@PathVariable UUID id, @Valid @RequestBody(required = false) Discard discard,
                                         @RequestAttribute(DesktopUser.ATTRIBUTE) DesktopUser user) {
        runner.discard(id, user.userCode(), discard == null ? null : discard.reason());
        return service.detail(id, developer(user));
    }

    @PostMapping("/changes/{id}/reopen")
    public BuilderService.Detail reopen(@PathVariable UUID id, @RequestAttribute(DesktopUser.ATTRIBUTE) DesktopUser user) {
        runner.reopen(id);
        return service.detail(id, developer(user));
    }

    /** Someone describes test data they want in the change request's preview. */
    @PostMapping("/changes/{id}/test-data")
    public ResponseEntity<BuilderService.Detail> testData(@PathVariable UUID id, @Valid @RequestBody Say say,
                                                          @RequestAttribute(DesktopUser.ATTRIBUTE) DesktopUser user) {
        runner.testData(id, say.text());
        return ResponseEntity.accepted().body(service.detail(id, developer(user)));
    }

    @PostMapping("/changes/{id}/test-data/approve")
    public ResponseEntity<BuilderService.Detail> approveTestData(@PathVariable UUID id,
                                                                 @RequestAttribute(DesktopUser.ATTRIBUTE) DesktopUser user) {
        runner.approveTestData(id);
        return ResponseEntity.accepted().body(service.detail(id, developer(user)));
    }

    @PostMapping("/changes/{id}/test-data/discard")
    public BuilderService.Detail discardTestData(@PathVariable UUID id, @RequestAttribute(DesktopUser.ATTRIBUTE) DesktopUser user) {
        runner.discardTestData(id);
        return service.detail(id, developer(user));
    }

    @PostMapping("/changes/{id}/stop")
    public BuilderService.Detail stop(@PathVariable UUID id, @RequestAttribute(DesktopUser.ATTRIBUTE) DesktopUser user) {
        service.stop(id);
        return service.detail(id, developer(user));
    }

    /** They may see how the App Builder works, not only what it does. */
    private static boolean developer(DesktopUser user) {
        return user.permissions().contains(Permission.APP_BUILDER_DEVELOPER);
    }
}
