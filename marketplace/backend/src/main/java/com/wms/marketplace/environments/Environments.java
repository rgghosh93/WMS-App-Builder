package com.wms.marketplace.environments;

import java.net.URI;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.wms.marketplace.web.ApiException;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** Customer environments: registering them, reading their change requests, and showing what was read. */
@Service
public class Environments {

    private static final Logger log = LoggerFactory.getLogger(Environments.class);
    private static final TypeReference<Map<String, Object>> OBJECT = new TypeReference<>() { };
    static final int MIN_KEY = 20;

    /**
     * An environment as shown; its key never is.
     *
     * @param changes   how many change requests it has
     * @param accepted  how many of them were accepted
     * @param summaries how many have a final summary
     */
    public record View(UUID id, String customer, String name, String url, Boolean builder, Instant lastSyncedAt, String lastProblem,
                       Instant createdAt, String createdBy, int changes, int accepted, int summaries) {
    }

    /**
     * A change request in a list.
     *
     * @param hasSummary a final summary was written for it
     */
    public record Line(UUID id, String number, String title, String status, String requestedBy, Instant createdAt,
                       Instant updatedAt, Instant acceptedAt, String acceptedBy, String summaryState, boolean hasSummary) {
    }

    /** A change request with its final summary. */
    public record Detail(UUID id, UUID environmentId, String customer, String environment, String number, String title, String status,
                         String requestedBy, Instant createdAt, Instant updatedAt, Instant acceptedAt, String acceptedBy,
                         Summary summary, Instant syncedAt) {
    }

    public record Summary(String state, Map<String, Object> summary, String by, Instant at, String problem) {
    }

    private final EnvironmentRepository environments;
    private final ChangeRecordRepository records;
    private final FeedReader reader;
    private final ObjectMapper mapper;
    private final TransactionTemplate transactions;
    private final boolean httpOnThisComputer;
    private final org.springframework.context.ApplicationEventPublisher events;

    /** An environment was read: what is new in it can be grouped into features. */
    public record Read(UUID environmentId) {
    }

    Environments(EnvironmentRepository environments, ChangeRecordRepository records, FeedReader reader, ObjectMapper mapper,
                 TransactionTemplate transactions, @Value("${marketplace.sync.allow-http-localhost:false}") boolean httpOnThisComputer,
                 org.springframework.context.ApplicationEventPublisher events) {
        this.events = events;
        this.environments = environments;
        this.records = records;
        this.reader = reader;
        this.mapper = mapper;
        this.transactions = transactions;
        this.httpOnThisComputer = httpOnThisComputer;
    }

    // --- Registering ---------------------------------------------------------------------------------------------------

    public View add(String customer, String name, String url, String key, String by) {
        String address = address(url);
        requireKey(key);
        UUID id = transactions.execute(t -> {
            if (environments.existsByCustomerIgnoreCaseAndNameIgnoreCase(customer.strip(), name.strip())) {
                throw ApiException.invalid("That environment is there already", Map.of("name", "is taken for this customer"));
            }
            return environments.save(new Environment(customer.strip(), name.strip(), address, key.strip(), by, Instant.now())).getId();
        });
        sync(id);
        return view(id);
    }

    /** @param key a new key; blank keeps the one it has */
    public View change(UUID id, String customer, String name, String url, String key) {
        String address = address(url);
        boolean newKey = key != null && !key.isBlank();
        if (newKey) {
            requireKey(key);
        }
        transactions.executeWithoutResult(t -> find(id).change(customer.strip(), name.strip(), address, newKey ? key.strip() : null));
        sync(id);
        return view(id);
    }

    public void remove(UUID id) {
        transactions.executeWithoutResult(t -> environments.delete(find(id)));
    }

    /** https only, except on this computer while developing; just the site, no path. */
    String address(String url) {
        URI uri;
        try {
            uri = URI.create(url == null ? "" : url.strip());
        } catch (IllegalArgumentException e) {
            throw badAddress("isn't a web address");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        boolean local = host.equals("localhost") || host.equals("127.0.0.1");
        if (host.isEmpty() || !(scheme.equals("https") || scheme.equals("http") && local && httpOnThisComputer)) {
            throw badAddress("use the environment's https:// address");
        }
        if (uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
            throw badAddress("use just the address of the site");
        }
        return scheme + "://" + host + (uri.getPort() == -1 ? "" : ":" + uri.getPort());
    }

    private static ApiException badAddress(String why) {
        return ApiException.invalid("That address can't be used", Map.of("url", why));
    }

    private static void requireKey(String key) {
        if (key == null || key.strip().length() < MIN_KEY) {
            throw ApiException.invalid("That key can't be used", Map.of("key", "use the environment's marketplace key: at least " + MIN_KEY + " characters"));
        }
    }

    // --- Reading -------------------------------------------------------------------------------------------------------

    /** Reads every environment again, every so often. */
    @Scheduled(initialDelayString = "PT30S", fixedDelayString = "PT${marketplace.sync.interval-minutes:15}M")
    void syncAll() {
        for (Environment environment : environments.findAll()) {
            try {
                sync(environment.getId());
            } catch (RuntimeException e) {
                log.warn("Couldn't read environment {}", environment.getId(), e);
            }
        }
    }

    /** Reads the environment's change requests again. What can't be read is kept as it was, with the reason. */
    public View sync(UUID id) {
        Environment environment = transactions.execute(t -> find(id));
        Feed feed;
        try {
            feed = reader.read(environment.getUrl(), environment.getFeedKey());
        } catch (FeedReader.Unreadable e) {
            transactions.executeWithoutResult(t -> find(id).couldNotRead(e.getMessage()));
            return view(id);
        } catch (RuntimeException e) {
            log.warn("Reading environment {} failed", id, e);
            transactions.executeWithoutResult(t -> find(id).couldNotRead("Something went wrong reading it. Try again."));
            return view(id);
        }
        transactions.executeWithoutResult(t -> keep(find(id), feed));
        events.publishEvent(new Read(id));
        return view(id);
    }

    private void keep(Environment environment, Feed feed) {
        Map<UUID, ChangeRecord> had = new HashMap<>();
        records.findByEnvironmentId(environment.getId()).forEach(r -> had.put(r.getRemoteId(), r));
        Set<UUID> seen = new HashSet<>();
        for (Feed.Change change : feed.changes() == null ? List.<Feed.Change>of() : feed.changes()) {
            if (change.id() == null || change.number() == null || change.title() == null || change.status() == null || !seen.add(change.id())) {
                continue;
            }
            ChangeRecord record = had.computeIfAbsent(change.id(), remote -> new ChangeRecord(environment.getId(), remote));
            Map<String, Object> summary = change.summary() == null ? null : change.summary().summary();
            record.update(change, summary == null ? null : mapper.writeValueAsString(summary),
                    change.plan() == null ? null : mapper.writeValueAsString(change.plan()),
                    change.usage() == null ? null : mapper.writeValueAsString(change.usage()));
            records.save(record);
        }
        // Gone from the environment, gone here.
        had.values().stream().filter(r -> !seen.contains(r.getRemoteId())).forEach(records::delete);
        environment.read(feed.builder(), Instant.now());
    }

    // --- What people see -----------------------------------------------------------------------------------------------

    public List<View> list() {
        return transactions.execute(t -> environments.findAllByOrderByCustomerAscNameAsc().stream().map(this::view).toList());
    }

    public View view(UUID id) {
        return transactions.execute(t -> view(find(id)));
    }

    private View view(Environment e) {
        List<ChangeRecord> changes = records.findByEnvironmentId(e.getId());
        int accepted = (int) changes.stream().filter(c -> c.getAcceptedAt() != null).count();
        int summaries = (int) changes.stream().filter(c -> c.getSummary() != null).count();
        return new View(e.getId(), e.getCustomer(), e.getName(), e.getUrl(), e.getBuilder(), e.getLastSyncedAt(), e.getLastProblem(),
                e.getCreatedAt(), e.getCreatedBy(), changes.size(), accepted, summaries);
    }

    public List<Line> changes(UUID environmentId) {
        return transactions.execute(t -> {
            find(environmentId);
            return records.findByEnvironmentIdOrderByUpdatedAtDesc(environmentId).stream().map(c -> new Line(c.getId(), c.getNumber(),
                    c.getTitle(), c.getStatus(), c.getRequestedBy(), c.getCreatedAt(), c.getUpdatedAt(), c.getAcceptedAt(),
                    c.getAcceptedBy(), c.getSummaryState(), c.getSummary() != null)).toList();
        });
    }

    public Detail change(UUID id) {
        return transactions.execute(t -> {
            ChangeRecord c = records.findById(id).orElseThrow(() -> ApiException.notFound("There is no such change request"));
            Environment e = find(c.getEnvironmentId());
            Map<String, Object> written = null;
            if (c.getSummary() != null) {
                try {
                    written = mapper.readValue(c.getSummary(), OBJECT);
                } catch (RuntimeException ex) {
                    written = null;
                }
            }
            Summary summary = c.getSummaryState() == null && written == null ? null
                    : new Summary(c.getSummaryState(), written, c.getSummaryBy(), c.getSummaryAt(), c.getSummaryProblem());
            return new Detail(c.getId(), e.getId(), e.getCustomer(), e.getName(), c.getNumber(), c.getTitle(), c.getStatus(),
                    c.getRequestedBy(), c.getCreatedAt(), c.getUpdatedAt(), c.getAcceptedAt(), c.getAcceptedBy(), summary, e.getLastSyncedAt());
        });
    }

    private Environment find(UUID id) {
        return environments.findById(id).orElseThrow(() -> ApiException.notFound("There is no such environment"));
    }
}
