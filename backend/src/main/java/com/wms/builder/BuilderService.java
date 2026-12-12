package com.wms.builder;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.wms.builder.llm.Llm;
import com.wms.common.api.ApiException;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** Change requests and their conversations: starting them, carrying them on, and showing where they are. */
@Service
public class BuilderService {

    static final int SHOWN_TEXT = 4000;
    private static final TypeReference<List<Llm.Block>> BLOCKS = new TypeReference<>() { };

    private final ChangeRequestRepository changes;
    private final ChangeEntryRepository entries;
    private final BuilderSettings settings;
    private final ObjectMapper mapper;
    private final PreviewManager previews;
    private final TestDataService testData;
    private final ChangeImageRepository images;
    private final ChangeDocumentRepository documents;

    public BuilderService(ChangeRequestRepository changes, ChangeEntryRepository entries, BuilderSettings settings,
                          ObjectMapper mapper, PreviewManager previews, TestDataService testData, ChangeImageRepository images,
                          ChangeDocumentRepository documents) {
        this.changes = changes;
        this.entries = entries;
        this.images = images;
        this.documents = documents;
        this.settings = settings;
        this.mapper = mapper;
        this.previews = previews;
        this.testData = testData;
    }

    /**
     * @param previews     change requests can be tried in a preview here
     * @param acceptBranch the branch accepted changes go to
     */
    public record Status(boolean enabled, String model, boolean checks, boolean previews, String acceptBranch) {
    }

    /**
     * @param planning no plan is approved yet, so nothing is built
     * @param area     the functional area of the WMS it is about, one of {@link FunctionalAreas#AREAS}
     */
    public record Summary(UUID id, String number, String title, ChangeRequest.Status status, boolean working,
                          String requestedBy, Instant createdAt, Instant updatedAt, boolean planning, String area) {
    }

    /**
     * Where the change request's plan is.
     *
     * @param latest     the agent's latest plan, its propose_plan call; none until it has proposed one
     * @param approvedId the plan that was approved; none if none was, or from before plans
     */
    public record Plan(String latest, String approvedId, String approvedBy, Instant approvedAt) {
    }

    /**
     * @param files       what the change touches so far, as "M path" (changed), "A path" (added) or "D path" (deleted)
     * @param lastProblem why the agent's last run didn't finish, if it didn't
     */
    public record Detail(Summary change, List<EntryView> entries, List<String> files, String branch, String lastProblem,
                         long inputTokens, long outputTokens, Accepted accepted, PreviewManager.View preview, Pending questions,
                         Discarded discarded, boolean developer, TestDataService.View testData,
                         RegressionTests.View regression, Plan plan, FinalSummaries.View summary) {
    }

    /** Who closed it, when and why. */
    public record Discarded(Instant at, String by, String reason) {
    }

    /** Questions the agent asked that haven't been answered; the agent waits for them. */
    public record Pending(String callId, String intro, List<BuilderTools.Questions.Question> questions) {
    }

    /**
     * An answer to one of the agent's questions.
     *
     * @param question which, counting from 0
     * @param chosen   the choices picked
     * @param other    an answer in their own words, as well or instead
     */
    public record Answer(int question, List<String> chosen, String other) {
    }

    /**
     * When the change was last accepted, and by whom.
     *
     * @param upToDate nothing has changed in it since
     */
    public record Accepted(Instant at, String by, String into, boolean upToDate) {
    }

    /** A turn of the conversation as shown; long texts are cut short. */
    public record EntryView(int seq, ChangeEntry.Role role, List<Llm.Block> blocks, String model, Instant at) {
    }

    public Status status() {
        return new Status(settings.enabled(), settings.model(), settings.checks(), settings.previews(), settings.acceptBranch());
    }

    @Transactional(readOnly = true)
    public List<Summary> list() {
        requireEnabled();
        return changes.findAllByOrderByUpdatedAtDesc().stream().map(BuilderService::summary).toList();
    }

    /**
     * The change request as someone sees it. Only developers see how it is being built: the code read and changed, test
     * output, where its work is kept and what it has used. Everyone else sees the conversation in business terms (AB-30).
     */
    @Transactional(readOnly = true)
    public Detail detail(UUID id, boolean developer) {
        requireEnabled();
        ChangeRequest change = find(id);
        List<ChangeEntry> kept = entries.findByChangeIdOrderBySeq(id);
        java.util.Map<String, String> tools = new java.util.HashMap<>();
        kept.forEach(e -> blocks(e).stream().filter(Llm.ToolCall.class::isInstance).map(Llm.ToolCall.class::cast)
                .forEach(call -> tools.put(call.id(), call.name())));
        List<EntryView> shown = kept.stream().map(e -> new EntryView(e.getSeq(), e.getRole(),
                developer ? shown(blocks(e)) : plainly(blocks(e), tools), developer ? e.getModel() : null, e.getCreatedAt())).toList();
        List<String> files = List.of();
        String head = null;
        try {
            Workspace workspace = existingWorkspace(change);
            if (workspace != null) {
                files = workspace.changedFiles();
                head = workspace.head();
            }
        } catch (RuntimeException e) {
            // Shown without them: its copy may still be being made, or the agent may be in the middle of something.
        }
        Accepted accepted = change.getAcceptedAt() == null ? null : new Accepted(change.getAcceptedAt(), change.getAcceptedBy(),
                settings.acceptBranch(), change.getAcceptedCommit() != null && change.getAcceptedCommit().equals(head));
        PreviewManager.View preview = previews.view(id, head);
        if (!developer && preview != null && preview.problem() != null) {
            preview = new PreviewManager.View(preview.state(), preview.url(), null, preview.upToDate(), preview.step(),
                    "A developer can see what went wrong.", preview.since(), preview.signIn(), preview.data(), preview.copiedAt());
        }
        String problem = change.getLastProblem();
        if (!developer && problem != null && problem.startsWith("Something went wrong")) {
            problem = "Something went wrong. Send a message to try again; a developer can see what happened.";
        }
        return new Detail(summary(change), shown, developer ? files : List.of(), developer ? change.getBranch() : null, problem,
                developer ? change.getInputTokens() : 0, developer ? change.getOutputTokens() : 0, accepted, preview,
                change.isWorking() || closed(change) || finalised(change) ? null : pending(kept),
                closed(change) ? new Discarded(change.getDiscardedAt(), change.getDiscardedBy(), change.getDiscardReason()) : null,
                developer, preview == null ? null : testData.view(id, developer),
                RegressionTests.view(change, head, developer, mapper),
                new Plan(latestPlan(kept), change.getPlanCallId(), change.getPlanApprovedBy(),
                        change.isPlanning() ? null : change.getPlanApprovedAt()),
                FinalSummaries.view(change, mapper));
    }

    /** Most pictures in one message. */
    static final int PICTURES_AT_A_TIME = 5;
    /** Most pictures in one change request: each is sent to the agent every time it is asked something. */
    static final int MOST_PICTURES = 20;
    /** Largest picture, in bytes: the most the model takes. */
    static final int LARGEST_PICTURE = 3_750_000;

    /**
     * A picture someone adds to what they say, usually a screenshot.
     *
     * @param data the picture, base64
     */
    public record Picture(String name, String mediaType, String data) {
    }

    /** Most documents in one message. */
    static final int DOCUMENTS_AT_A_TIME = 3;
    /** Most documents in one change request. */
    static final int MOST_DOCUMENTS = 10;
    /** Largest document, in bytes. */
    static final int LARGEST_DOCUMENT = 10_000_000;
    /** Most bytes of documents in one change request: all of them are sent to the agent every time it is asked something. */
    static final long MOST_DOCUMENT_BYTES = 16_000_000;

    /**
     * A document someone attaches to what they say, such as a requirements document: a PDF, a Word document or a text
     * file.
     *
     * @param data the file, base64
     */
    public record Attachment(String name, String data) {
    }

    /** A new change request, with what the person asked for. The agent is to start on it. */
    @Transactional
    public UUID create(String text, List<Picture> pictures, List<Attachment> attached, String userCode) {
        requireEnabled();
        List<Decoded> decoded = decode(pictures, 0);
        List<Opened> opened = open(attached, 0, 0);
        Instant now = Instant.now();
        String title = text != null && !text.isBlank() ? title(text)
                : opened.isEmpty() || opened.get(0).name() == null ? "A change described in a document"
                : title("Build what " + opened.get(0).name() + " describes");
        ChangeRequest change = changes.save(new ChangeRequest(changes.nextNumber(), title, userCode, now));
        changes.flush();
        add(change.getId(), ChangeEntry.Role.PERSON, said(change.getId(), text, decoded, opened, userCode, now), null, null, null, now);
        changes.flush();
        start(change.getId(), now);
        return change.getId();
    }

    /** The person says more; the agent is to carry on. Said while it is waiting for answers, it is the answer. */
    @Transactional
    public void say(UUID id, String text, List<Picture> pictures, List<Attachment> attached, String userCode) {
        requireEnabled();
        requireChangeable(find(id));
        List<Decoded> decoded = decode(pictures, images.countByChangeId(id));
        List<Opened> opened = open(attached, documents.countByChangeId(id), documents.totalSize(id));
        Pending waiting = pending(entries.findByChangeIdOrderBySeq(id));
        Instant now = Instant.now();
        start(id, now);
        List<Llm.Block> said = new ArrayList<>();
        if (waiting != null) {
            said.add(new Llm.ToolResult(waiting.callId(), "They answered in their own words instead; see their message.", false));
        }
        said.addAll(said(id, text, decoded, opened, userCode, now));
        add(id, ChangeEntry.Role.PERSON, said, null, null, null, now);
    }

    /** A picture as it was sent, checked. */
    private record Decoded(String name, String mediaType, byte[] bytes, String data) {
    }

    /** A document as it was sent, read. */
    private record Opened(String name, Documents.Read read, int size, String data) {
    }

    /**
     * What the person said: their documents, their words, then their pictures, kept apart and referred to. Documents go
     * first, so the agent has read them by the time it reads what is asked about them.
     */
    private List<Llm.Block> said(UUID id, String text, List<Decoded> pictures, List<Opened> attached, String userCode,
                                 Instant now) {
        List<Llm.Block> blocks = new ArrayList<>();
        for (Opened document : attached) {
            ChangeDocument kept = documents.save(new ChangeDocument(id, document.read(), document.name(), document.size(),
                    document.data(), userCode, now));
            blocks.add(new Llm.Document(kept.getId().toString(), kept.getKind() == Documents.Kind.PDF, kept.getName(),
                    kept.getPages(), null));
        }
        if (text != null && !text.isBlank()) {
            blocks.add(new Llm.Text(text.strip()));
        }
        for (Decoded picture : pictures) {
            ChangeImage kept = images.save(new ChangeImage(id, picture.mediaType(), picture.name(), picture.bytes().length,
                    picture.data(), userCode, now));
            blocks.add(new Llm.Image(kept.getId().toString(), kept.getMediaType(), kept.getName(), null));
        }
        return blocks;
    }

    /** The pictures sent, checked to be pictures the model can look at, within the limits. */
    static List<Decoded> decode(List<Picture> pictures, long already) {
        if (pictures == null || pictures.isEmpty()) {
            return List.of();
        }
        if (pictures.size() > PICTURES_AT_A_TIME) {
            throw ApiException.invalid("Add at most " + PICTURES_AT_A_TIME + " pictures at a time",
                    java.util.Map.of("images", "at most " + PICTURES_AT_A_TIME));
        }
        if (already + pictures.size() > MOST_PICTURES) {
            throw ApiException.invalid("A change request can have at most " + MOST_PICTURES + " pictures; it has " + already
                    + " already", java.util.Map.of("images", "at most " + MOST_PICTURES + " in all"));
        }
        List<Decoded> decoded = new ArrayList<>();
        for (int i = 0; i < pictures.size(); i++) {
            Picture picture = pictures.get(i);
            String field = "images[" + i + "]";
            byte[] bytes;
            try {
                bytes = picture == null || picture.data() == null ? new byte[0] : java.util.Base64.getDecoder().decode(picture.data().strip());
            } catch (IllegalArgumentException e) {
                throw ApiException.invalid("A picture couldn't be read", java.util.Map.of(field, "couldn't be read"));
            }
            String type = typeOf(bytes);
            if (type == null) {
                throw ApiException.invalid("Pictures can be PNG, JPEG, GIF or WebP", java.util.Map.of(field, "isn't a PNG, JPEG, GIF or WebP picture"));
            }
            if (bytes.length > LARGEST_PICTURE) {
                throw ApiException.invalid("A picture is too big: at most 3.7 MB", java.util.Map.of(field, "is too big"));
            }
            String name = picture.name() == null || picture.name().isBlank() ? null : picture.name().strip();
            if (name != null && name.length() > 200) {
                name = name.substring(0, 200);
            }
            decoded.add(new Decoded(name, type, bytes, java.util.Base64.getEncoder().encodeToString(bytes)));
        }
        return decoded;
    }

    /** The documents sent, read and checked to be within the limits. */
    static List<Opened> open(List<Attachment> attached, long already, long alreadyBytes) {
        if (attached == null || attached.isEmpty()) {
            return List.of();
        }
        if (attached.size() > DOCUMENTS_AT_A_TIME) {
            throw ApiException.invalid("Attach at most " + DOCUMENTS_AT_A_TIME + " documents at a time",
                    java.util.Map.of("documents", "at most " + DOCUMENTS_AT_A_TIME));
        }
        if (already + attached.size() > MOST_DOCUMENTS) {
            throw ApiException.invalid("A change request can have at most " + MOST_DOCUMENTS + " documents; it has " + already
                    + " already", java.util.Map.of("documents", "at most " + MOST_DOCUMENTS + " in all"));
        }
        List<Opened> opened = new ArrayList<>();
        long total = alreadyBytes;
        for (int i = 0; i < attached.size(); i++) {
            Attachment document = attached.get(i);
            String field = "documents[" + i + "]";
            byte[] bytes;
            try {
                bytes = document == null || document.data() == null ? new byte[0]
                        : java.util.Base64.getDecoder().decode(document.data().strip());
            } catch (IllegalArgumentException e) {
                throw ApiException.invalid("A document couldn't be read", java.util.Map.of(field, "couldn't be read"));
            }
            if (bytes.length == 0) {
                throw ApiException.invalid("A document is empty", java.util.Map.of(field, "is empty"));
            }
            if (bytes.length > LARGEST_DOCUMENT) {
                throw ApiException.invalid("A document is too big: at most 10 MB", java.util.Map.of(field, "is too big"));
            }
            total += bytes.length;
            if (total > MOST_DOCUMENT_BYTES) {
                throw ApiException.invalid("A change request's documents can come to at most 16 MB in all",
                        java.util.Map.of(field, "is more than there is room for"));
            }
            String name = document.name() == null || document.name().isBlank() ? null : document.name().strip();
            if (name != null && name.length() > 200) {
                name = name.substring(0, 200);
            }
            Documents.Read read = Documents.read(name, bytes, field);
            opened.add(new Opened(name, read, bytes.length, java.util.Base64.getEncoder().encodeToString(bytes)));
        }
        return opened;
    }

    /** What kind of picture the bytes are, from how they start, whatever they were said to be; none if they aren't one. */
    static String typeOf(byte[] b) {
        if (b.length > 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') {
            return "image/png";
        }
        if (b.length > 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) {
            return "image/jpeg";
        }
        if (b.length > 6 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F' && b[3] == '8') {
            return "image/gif";
        }
        if (b.length > 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F' && b[8] == 'W' && b[9] == 'E' && b[10] == 'B'
                && b[11] == 'P') {
            return "image/webp";
        }
        return null;
    }

    /** A picture added to the change request, to show it. */
    @Transactional(readOnly = true)
    public ChangeImage image(UUID id, UUID imageId) {
        requireEnabled();
        find(id);
        return images.findByIdAndChangeId(imageId, id).orElseThrow(() -> ApiException.notFound("There is no such picture"));
    }

    /** A document attached to the change request, to download it. */
    @Transactional(readOnly = true)
    public ChangeDocument document(UUID id, UUID documentId) {
        requireEnabled();
        find(id);
        return documents.findByIdAndChangeId(documentId, id).orElseThrow(() -> ApiException.notFound("There is no such document"));
    }

    /** The person answers the agent's questions; the agent is to carry on with the answers. */
    @Transactional
    public void answer(UUID id, String callId, List<Answer> answers) {
        requireEnabled();
        requireChangeable(find(id));
        Pending waiting = pending(entries.findByChangeIdOrderBySeq(id));
        if (waiting == null || !waiting.callId().equals(callId)) {
            throw ApiException.conflict("Those questions have been answered already", java.util.Map.of());
        }
        java.util.Map<String, String> errors = new java.util.LinkedHashMap<>();
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < waiting.questions().size(); i++) {
            BuilderTools.Questions.Question question = waiting.questions().get(i);
            int at = i;
            Answer answer = answers == null ? null : answers.stream().filter(a -> a.question() == at).findFirst().orElse(null);
            List<String> chosen = answer == null || answer.chosen() == null ? List.of()
                    : answer.chosen().stream().map(String::strip).filter(c -> !c.isEmpty()).distinct().toList();
            String other = answer == null || answer.other() == null ? "" : answer.other().strip();
            if (chosen.stream().anyMatch(c -> question.options().stream().noneMatch(o -> o.label().equals(c)))) {
                errors.put("q" + i, "isn't one of the choices");
            } else if (chosen.size() > 1 && !question.multiple()) {
                errors.put("q" + i, "pick one");
            } else if (chosen.isEmpty() && other.isEmpty()) {
                errors.put("q" + i, "answer this");
            } else if (other.length() > 2000) {
                errors.put("q" + i, "is too long");
            }
            List<String> said = new ArrayList<>(chosen);
            if (!other.isEmpty()) {
                said.add(chosen.isEmpty() ? other : "Also: " + other);
            }
            text.append(i + 1).append(". ").append(question.question()).append("\n").append(String.join(", ", said)).append("\n\n");
        }
        if (!errors.isEmpty()) {
            throw ApiException.invalid("Answer every question", errors);
        }
        Instant now = Instant.now();
        start(id, now);
        add(id, ChangeEntry.Role.PERSON, List.of(new Llm.ToolResult(callId, text.toString().strip(), false)), null, null, null, now);
    }

    /**
     * The person approves the agent's latest plan, {@code callId}; the agent is to build it. Only that plan can be approved,
     * and only once the agent has finished and has no questions waiting.
     */
    @Transactional
    public void approvePlan(UUID id, String callId, String by) {
        requireEnabled();
        ChangeRequest change = find(id);
        requireChangeable(change);
        if (!change.isPlanning()) {
            throw ApiException.conflict("The plan is approved already", java.util.Map.of());
        }
        if (change.isWorking()) {
            throw ApiException.conflict("The agent is still working on the plan. Wait for it to finish.", java.util.Map.of());
        }
        List<ChangeEntry> kept = entries.findByChangeIdOrderBySeq(id);
        String latest = latestPlan(kept);
        if (latest == null) {
            throw ApiException.conflict("There is no plan to approve yet", java.util.Map.of());
        }
        if (!latest.equals(callId)) {
            throw ApiException.conflict("There is a newer plan. Read that one before approving it.", java.util.Map.of());
        }
        if (pending(kept) != null) {
            throw ApiException.conflict("The agent has questions waiting. Answer them first; it may change the plan.", java.util.Map.of());
        }
        Instant now = Instant.now();
        changes.approvePlan(id, callId, by, now);
        start(id, now);
        add(id, ChangeEntry.Role.PERSON, List.of(new Llm.Text(PLAN_APPROVED)), null, null, null, now);
    }

    /** What the agent is told, in the person's words, when they approve the plan. */
    static final String PLAN_APPROVED = "I approve the plan. Build it.";

    /** The agent's latest plan, its propose_plan call's id, if it has proposed one. */
    private String latestPlan(List<ChangeEntry> kept) {
        String latest = null;
        for (ChangeEntry entry : kept) {
            if (entry.getRole() != ChangeEntry.Role.AGENT) {
                continue;
            }
            for (Llm.Block block : blocks(entry)) {
                if (block instanceof Llm.ToolCall call && call.name().equals(BuilderTools.PLAN)
                        && BuilderTools.Plan.problem(call.input()) == null) {
                    latest = call.id();
                }
            }
        }
        return latest;
    }

    /** The last questions the agent asked, if nothing has answered them yet. */
    private Pending pending(List<ChangeEntry> kept) {
        Llm.ToolCall asked = null;
        Set<String> answered = new HashSet<>();
        for (ChangeEntry entry : kept) {
            for (Llm.Block block : blocks(entry)) {
                if (block instanceof Llm.ToolCall call && call.name().equals(BuilderTools.ASK)
                        && BuilderTools.Questions.problem(call.input()) == null) {
                    asked = call;
                } else if (block instanceof Llm.ToolResult result) {
                    answered.add(result.callId());
                }
            }
        }
        if (asked == null || answered.contains(asked.id())) {
            return null;
        }
        BuilderTools.Questions questions = BuilderTools.Questions.of(asked.input());
        return new Pending(asked.id(), questions.intro(), questions.questions());
    }

    /**
     * Closes the change request: nothing more is done on it until it is reopened.
     *
     * @return the agent was working on it, and stops after the step it is on
     */
    @Transactional
    public boolean discard(UUID id, String by, String reason) {
        requireEnabled();
        ChangeRequest change = find(id);
        if (finalised(change)) {
            throw ApiException.conflict("This change request is accepted, so it stays as it is.", java.util.Map.of());
        }
        String why = reason == null || reason.isBlank() ? null : reason.strip();
        if (changes.discard(id, by, why, Instant.now()) == 0) {
            throw ApiException.conflict("This change request is closed already", java.util.Map.of());
        }
        return change.isWorking();
    }

    /** Opens a closed change request again, as it was. */
    @Transactional
    public void reopen(UUID id) {
        requireEnabled();
        ChangeRequest change = find(id);
        ChangeRequest.Status was = change.getAcceptedAt() == null ? ChangeRequest.Status.DRAFTING : ChangeRequest.Status.ACCEPTED;
        if (changes.reopen(id, was, Instant.now()) == 0) {
            throw ApiException.conflict("This change request isn't closed", java.util.Map.of());
        }
    }

    static boolean closed(ChangeRequest change) {
        return change.getStatus() == ChangeRequest.Status.DISCARDED;
    }

    static void requireOpen(ChangeRequest change) {
        if (closed(change)) {
            throw ApiException.conflict("This change request is closed. Reopen it to carry on.", java.util.Map.of());
        }
    }

    /** Once accepted, a change request is done: what it says and what was built are kept as they are. */
    static boolean finalised(ChangeRequest change) {
        return change.getStatus() == ChangeRequest.Status.ACCEPTED;
    }

    /** It can still be worked on: it is neither closed nor accepted. */
    static void requireChangeable(ChangeRequest change) {
        requireOpen(change);
        if (finalised(change)) {
            throw ApiException.conflict("This change request is accepted, so it can't be changed any more. "
                    + "Start a new change request for anything else.", java.util.Map.of());
        }
    }

    /** Something a change request needs from the person who asked for it. */
    public record Notification(UUID id, String number, String title, ChangeRequest.Attention kind, String message, Instant at) {
    }

    /** What the change requests someone asked for need from them, latest first. */
    @Transactional(readOnly = true)
    public List<Notification> notifications(String userCode) {
        requireEnabled();
        return changes.findByRequestedByAndAttentionIsNotNullOrderByAttentionAtDesc(userCode).stream()
                .filter(c -> !closed(c))
                .map(c -> new Notification(c.getId(), c.getNumber(), c.getTitle(), c.getAttention(), switch (c.getAttention()) {
                    case FINISHED -> "The agent has finished. Have a look at what it did.";
                    case QUESTIONS -> "The agent has questions for you before it builds anything.";
                    case PLAN_READY -> "The agent's plan is ready. Read it, then approve it or say what to change.";
                    case PROBLEM -> c.getLastProblem() == null ? "The agent stopped without finishing." : c.getLastProblem();
                    case TESTS_PASSED -> "The regression tests passed. You can accept it.";
                    case TESTS_FAILED -> "The regression tests found something broken. Have a look before accepting it.";
                }, c.getAttentionAt())).toList();
    }

    /** The person who asked for it has looked at it; it doesn't need them any more. Others looking changes nothing. */
    @Transactional
    public void seen(UUID id, String userCode) {
        requireEnabled();
        ChangeRequest change = find(id);
        if (change.getRequestedBy().equals(userCode) && change.getAttention() != null && !change.isWorking()) {
            changes.needsAttention(id, null, null);
        }
    }

    @Transactional
    void needsAttention(UUID id, ChangeRequest.Attention attention) {
        changes.needsAttention(id, attention, Instant.now());
    }

    @Transactional
    public void stop(UUID id) {
        requireEnabled();
        find(id);
        changes.requestStop(id);
    }

    // --- For the agent's runs ---------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    ChangeRequest change(UUID id) {
        return find(id);
    }

    /** What the change request's checkout has changed, as "M path", "A path" or "D path"; none without a checkout. */
    List<String> changedFiles(ChangeRequest change) {
        try {
            Workspace workspace = existingWorkspace(change);
            return workspace == null ? List.of() : workspace.changedFiles();
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    /** The conversation so far, ready to be carried on, with the pictures people added. */
    @Transactional(readOnly = true)
    List<Llm.Message> conversation(UUID id) {
        java.util.Map<String, String> pictures = new java.util.HashMap<>();
        images.findByChangeId(id).forEach(image -> pictures.put(image.getId().toString(), image.getData()));
        java.util.Map<String, String> attached = new java.util.HashMap<>();
        documents.findByChangeId(id).forEach(document -> attached.put(document.getId().toString(), document.forAgent()));
        return conversation(entries.findByChangeIdOrderBySeq(id).stream()
                .map(e -> new Llm.Message(e.getRole() == ChangeEntry.Role.AGENT ? Llm.Role.ASSISTANT : Llm.Role.USER,
                        blocks(e).stream().map(b -> switch (b) {
                            case Llm.Image image -> image.withData(pictures.get(image.id()));
                            case Llm.Document document -> document.withContent(attached.get(document.id()));
                            default -> b;
                        }).toList(),
                        null))
                .toList());
    }

    /**
     * Makes a kept conversation one the model accepts: tool calls that were never answered (the server stopped part way)
     * are answered as not done, and what the person said after tool results goes in the same message as them.
     */
    static List<Llm.Message> conversation(List<Llm.Message> kept) {
        // What the person said and what tools gave, one after another, are one message: tool results, then words.
        List<Llm.Message> joined = new ArrayList<>();
        for (Llm.Message message : kept) {
            if (!joined.isEmpty() && joined.getLast().role() == Llm.Role.USER && message.role() == Llm.Role.USER) {
                List<Llm.Block> merged = new ArrayList<>(joined.getLast().blocks());
                merged.addAll(message.blocks());
                joined.set(joined.size() - 1, Llm.Message.user(merged));
            } else if (!message.blocks().isEmpty()) {
                joined.add(message);
            }
        }
        List<Llm.Message> out = new ArrayList<>();
        for (Llm.Message message : joined) {
            if (!out.isEmpty() && calls(out.getLast())) {
                if (message.role() == Llm.Role.USER) {
                    message = answered(out.getLast(), message);
                } else {
                    out.add(answered(out.getLast(), Llm.Message.user(List.of())));
                }
            }
            out.add(message);
        }
        if (!out.isEmpty() && calls(out.getLast())) {
            out.add(answered(out.getLast(), Llm.Message.user(List.of())));
        }
        return out;
    }

    private static boolean calls(Llm.Message message) {
        return message.role() == Llm.Role.ASSISTANT && message.blocks().stream().anyMatch(Llm.ToolCall.class::isInstance);
    }

    /** {@code next}, with a "not done" result first for each of {@code call}'s tool calls it doesn't answer. */
    private static Llm.Message answered(Llm.Message call, Llm.Message next) {
        Set<String> answered = new HashSet<>();
        next.blocks().stream().filter(Llm.ToolResult.class::isInstance).forEach(b -> answered.add(((Llm.ToolResult) b).callId()));
        List<Llm.Block> blocks = new ArrayList<>();
        call.blocks().stream().filter(Llm.ToolCall.class::isInstance).map(Llm.ToolCall.class::cast)
                .filter(c -> !answered.contains(c.id()))
                .forEach(c -> blocks.add(new Llm.ToolResult(c.id(), "Not done: the work was interrupted.", true)));
        blocks.addAll(next.blocks());
        return Llm.Message.user(blocks);
    }

    @Transactional
    void agentSaid(UUID id, Llm.Reply reply) {
        Instant now = Instant.now();
        add(id, ChangeEntry.Role.AGENT, reply.message().blocks(), reply.model(), reply.usage().inputTokens(),
                reply.usage().outputTokens(), now);
        changes.addUsage(id, reply.usage().inputTokens(), reply.usage().outputTokens(), now);
    }

    @Transactional
    void toolsAnswered(UUID id, Llm.Message results) {
        add(id, ChangeEntry.Role.RESULTS, results.blocks(), null, null, null, Instant.now());
    }

    @Transactional(readOnly = true)
    boolean stopRequested(UUID id) {
        return changes.findById(id).map(ChangeRequest::isStopRequested).orElse(true);
    }

    @Transactional
    void finished(UUID id, String problem) {
        changes.stopWorking(id, problem == null ? null : problem.substring(0, Math.min(problem.length(), 1000)), Instant.now());
        changes.findById(id).ifPresent(this::sortIntoArea);
    }

    /** Puts it in the functional area its latest plan is about; nothing changes until it has a plan. */
    private void sortIntoArea(ChangeRequest change) {
        Map<String, Object> plan = latestPlanInput(entries.findByChangeIdOrderBySeq(change.getId()));
        if (plan != null) {
            String area = FunctionalAreas.of(plan, change.getTitle());
            if (!area.equals(change.getFunctionalArea())) {
                changes.setFunctionalArea(change.getId(), area);
            }
        }
    }

    /** What the agent's latest plan says, if it has proposed one. */
    private Map<String, Object> latestPlanInput(List<ChangeEntry> kept) {
        Map<String, Object> latest = null;
        for (ChangeEntry entry : kept) {
            if (entry.getRole() != ChangeEntry.Role.AGENT) {
                continue;
            }
            for (Llm.Block block : blocks(entry)) {
                if (block instanceof Llm.ToolCall call && call.name().equals(BuilderTools.PLAN)
                        && BuilderTools.Plan.problem(call.input()) == null) {
                    latest = call.input();
                }
            }
        }
        return latest;
    }

    /** Marks it as busy for accepting, so the agent isn't started on it meanwhile. */
    @Transactional
    ChangeRequest beginAccepting(UUID id) {
        requireEnabled();
        ChangeRequest change = find(id);
        requireChangeable(change);
        start(id, Instant.now());
        return change;
    }

    @Transactional
    void accepted(UUID id, String by, String commit) {
        changes.accepted(id, by, commit, Instant.now());
    }

    @Transactional
    void restarted() {
        changes.stopAllWork("The server restarted while the agent was working. Send a message to let it carry on.", Instant.now());
        changes.stopAllTests(Instant.now());
        changes.stopAllSummaries("The server restarted while the summary was being written. Write it again.");
        // Change requests planned before areas were chosen with the plan get theirs from what their plan says.
        changes.findAll().stream().filter(c -> c.getFunctionalArea() == null).forEach(this::sortIntoArea);
    }

    /** Marks regression tests as running on {@code commit}; false if they are running already. */
    @Transactional
    boolean testsStarted(UUID id, String commit, String by) {
        return changes.testsStarted(id, commit, by, Instant.now()) > 0;
    }

    /** Keeps what came of the regression tests, and tells whoever asked for the change. */
    @Transactional
    void testsFinished(UUID id, ChangeRequest.TestsState state, String report) {
        Instant now = Instant.now();
        changes.testsFinished(id, state, report, now);
        changes.needsAttention(id, state == ChangeRequest.TestsState.PASSED ? ChangeRequest.Attention.TESTS_PASSED
                : ChangeRequest.Attention.TESTS_FAILED, now);
    }

    // --- Helpers ---------------------------------------------------------------------------------------------------

    private void start(UUID id, Instant now) {
        if (changes.startWorking(id, now) == 0) {
            throw ApiException.conflict("The agent is still working on this. Wait for it, or stop it first.", java.util.Map.of());
        }
    }

    private void add(UUID id, ChangeEntry.Role role, List<Llm.Block> blocks, String model, Long input, Long output, Instant now) {
        entries.save(new ChangeEntry(id, entries.lastSeq(id) + 1, role, mapper.writerFor(BLOCKS).writeValueAsString(blocks), model,
                input, output, now));
    }

    private List<Llm.Block> blocks(ChangeEntry entry) {
        return mapper.readValue(entry.getBlocks(), BLOCKS);
    }

    /** The change request's checkout, if it has one yet. */
    Workspace existingWorkspace(ChangeRequest change) {
        java.nio.file.Path dir = settings.workdir().resolve(change.getNumber());
        if (!java.nio.file.Files.isDirectory(dir.resolve(".git"))) {
            return null;
        }
        return Workspace.open(dir, settings.source(), settings.baseBranch(), change.getBranch());
    }

    /**
     * A turn as people who aren't developers see it: what the agent said, its questions and summary, and their answers,
     * but only what kind of work it did, not on which code. Test results are just whether they passed.
     */
    private static List<Llm.Block> plainly(List<Llm.Block> blocks, java.util.Map<String, String> tools) {
        java.util.Set<String> business = java.util.Set.of(BuilderTools.ASK, BuilderTools.REPORT, BuilderTools.PLAN);
        return blocks.stream().map(block -> switch (block) {
            case Llm.Text text -> text;
            case Llm.Image image -> image;
            case Llm.Document document -> document;
            case Llm.ToolCall call when call.name().equals(BuilderTools.PLAN) -> {
                // The plan as written for them; how it will be built is for developers.
                java.util.Map<String, Object> plan = new java.util.LinkedHashMap<>(call.input());
                plan.remove("technical_notes");
                yield (Llm.Block) new Llm.ToolCall(call.id(), call.name(), plan);
            }
            case Llm.ToolCall call when business.contains(call.name()) -> call;
            case Llm.ToolCall call -> {
                // What kind of step and what it says it is for, never what it worked on.
                java.util.Map<String, Object> kept = new java.util.LinkedHashMap<>();
                if (call.input().get(BuilderTools.PURPOSE) instanceof String purpose) {
                    kept.put(BuilderTools.PURPOSE, purpose);
                }
                String area = WmsAreas.of(call.input().get("path"));
                if (area != null) {
                    kept.put("area", area);
                }
                if (BuilderTools.CHECKS.equals(call.name()) && call.input().get("which") instanceof String which) {
                    kept.put("which", which);
                }
                yield (Llm.Block) new Llm.ToolCall(call.id(), call.name(), kept);
            }
            case Llm.ToolResult result when tools.get(result.callId()) == null || business.contains(tools.get(result.callId())) -> result;
            case Llm.ToolResult result when BuilderTools.CHECKS.equals(tools.get(result.callId())) ->
                    new Llm.ToolResult(result.callId(), result.content().startsWith("Passed") ? "passed" : "not passed", result.error());
            case Llm.ToolResult result -> new Llm.ToolResult(result.callId(), "", result.error());
        }).toList();
    }

    private static List<Llm.Block> shown(List<Llm.Block> blocks) {
        return blocks.stream().map(block -> switch (block) {
            case Llm.Text text -> text;
            case Llm.Image image -> image;
            case Llm.Document document -> document;
            case Llm.ToolResult result -> new Llm.ToolResult(result.callId(), cut(result.content()), result.error());
            case Llm.ToolCall call -> {
                java.util.Map<String, Object> input = new java.util.LinkedHashMap<>();
                call.input().forEach((key, value) -> input.put(key, value instanceof String s ? cut(s) : value));
                String area = WmsAreas.of(call.input().get("path"));
                if (area != null) {
                    input.putIfAbsent("area", area);
                }
                yield (Llm.Block) new Llm.ToolCall(call.id(), call.name(), input);
            }
        }).toList();
    }

    private static String cut(String text) {
        return text == null || text.length() <= SHOWN_TEXT ? text : text.substring(0, SHOWN_TEXT) + "\n… (" + (text.length() - SHOWN_TEXT)
                + " more characters)";
    }

    /** The first line of what was asked, kept short. */
    static String title(String text) {
        String first = text.strip().lines().findFirst().orElse("").strip();
        return first.length() <= 80 ? first : first.substring(0, 77).strip() + "…";
    }

    private ChangeRequest find(UUID id) {
        return changes.findById(id).orElseThrow(() -> ApiException.notFound("There is no change request " + id));
    }

    void requireEnabled() {
        if (!settings.enabled()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "The App Builder is switched off here");
        }
    }

    private static Summary summary(ChangeRequest c) {
        // Until it has a plan, its title says what it is about.
        String area = c.getFunctionalArea() != null ? c.getFunctionalArea() : FunctionalAreas.of(null, c.getTitle());
        return new Summary(c.getId(), c.getNumber(), c.getTitle(), c.getStatus(), c.isWorking(), c.getRequestedBy(), c.getCreatedAt(),
                c.getUpdatedAt(), c.isPlanning(), area);
    }
}
