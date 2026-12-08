package com.wms.marketplace.features;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.wms.marketplace.environments.ChangeRecord;
import com.wms.marketplace.environments.ChangeRecordRepository;
import com.wms.marketplace.environments.Environment;
import com.wms.marketplace.environments.EnvironmentRepository;
import com.wms.marketplace.environments.Environments;
import com.wms.marketplace.web.ApiException;

import jakarta.annotation.PreDestroy;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Features: the accepted change requests of every environment, grouped by Claude into what they do for the business, by
 * area of the WMS. New change requests are grouped after each environment is read; everything can be grouped again.
 */
@Service
public class Features {

    private static final Logger log = LoggerFactory.getLogger(Features.class);
    private static final TypeReference<Map<String, Object>> OBJECT = new TypeReference<>() { };
    private static final TypeReference<List<Map<String, Object>>> LIST = new TypeReference<>() { };
    /** The most of a change request's text Claude is given. */
    private static final int MOST_MATERIAL = 30_000;

    private final FeatureRepository features;
    private final ChangeRecordRepository records;
    private final EnvironmentRepository environments;
    private final FeatureGrouper grouper;
    private final ObjectMapper mapper;
    private final TransactionTemplate transactions;
    private final ExecutorService work = Executors.newSingleThreadExecutor(Thread.ofPlatform().name("marketplace-grouping").daemon().factory());
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean again = new AtomicBoolean();
    private volatile String lastProblem;

    Features(FeatureRepository features, ChangeRecordRepository records, EnvironmentRepository environments, FeatureGrouper grouper,
             ObjectMapper mapper, TransactionTemplate transactions) {
        this.features = features;
        this.records = records;
        this.environments = environments;
        this.grouper = grouper;
        this.mapper = mapper;
        this.transactions = transactions;
    }

    @PreDestroy
    void shutDown() {
        work.shutdownNow();
    }

    // --- Grouping ------------------------------------------------------------------------------------------------------

    @EventListener
    void read(Environments.Read read) {
        groupSoon();
    }

    /** Groups what isn't grouped yet, in the background; if it is grouping already, it carries on with what is new after. */
    public void groupSoon() {
        if (!grouper.available()) {
            return;
        }
        again.set(true);
        if (running.compareAndSet(false, true)) {
            work.submit(() -> {
                try {
                    while (again.getAndSet(false)) {
                        groupWaiting();
                    }
                } finally {
                    running.set(false);
                }
            });
        }
    }

    /** Takes every feature apart and groups all the change requests again, from the start. */
    public void regroup() {
        requireGrouper();
        if (running.get()) {
            throw ApiException.conflict("The features are being grouped. Wait for it to finish, then group them again.");
        }
        transactions.executeWithoutResult(t -> {
            records.ungroupAll();
            features.deleteAll();
        });
        groupSoon();
    }

    /** Groups each change request that isn't grouped yet, one at a time, so each one sees the features made before it. */
    void groupWaiting() {
        List<UUID> waiting = transactions.execute(t -> records.findByAcceptedAtIsNotNullAndFeatureIdIsNullOrderByAcceptedAtAsc()
                .stream().map(ChangeRecord::getId).toList());
        String problem = null;
        for (UUID id : waiting) {
            try {
                place(id);
            } catch (FeatureGrouper.Unplaced e) {
                problem = e.getMessage();
                String why = problem;
                transactions.executeWithoutResult(t -> records.findById(id).ifPresent(r -> r.couldNotGroup(why)));
            } catch (RuntimeException e) {
                log.warn("Couldn't group change request {}", id, e);
                problem = "Something went wrong grouping a change request. Group again.";
            }
        }
        lastProblem = problem;
        transactions.executeWithoutResult(t -> removeEmpty());
    }

    private void place(UUID id) {
        record Asking(List<FeatureGrouper.Known> known, FeatureGrouper.Change change) {
        }
        Asking asking = transactions.execute(t -> {
            ChangeRecord record = records.findById(id).orElse(null);
            if (record == null || record.getFeatureId() != null) {
                return null;
            }
            Environment environment = environments.findById(record.getEnvironmentId()).orElseThrow();
            List<FeatureGrouper.Known> known = features.findAllByOrderByAreaAscNameAsc().stream()
                    .map(f -> new FeatureGrouper.Known(f.getId().toString(), f.getArea(), f.getName(), f.getProblem())).toList();
            return new Asking(known, new FeatureGrouper.Change(environment.getCustomer(), environment.getName(), record.getNumber(),
                    record.getTitle(), material(record)));
        });
        if (asking == null) {
            return;
        }
        FeatureGrouper.Placement placement = grouper.place(asking.known(), asking.change());
        transactions.executeWithoutResult(t -> {
            ChangeRecord record = records.findById(id).orElse(null);
            if (record == null) {
                return;
            }
            Instant now = Instant.now();
            Feature feature = placement.featureId() == null ? null : parse(placement.featureId()) == null ? null
                    : features.findById(parse(placement.featureId())).orElse(null);
            String area = placement.area() != null && FeatureGrouper.AREAS.contains(placement.area()) ? placement.area() : null;
            if (feature == null) {
                if (placement.name() == null || placement.problem() == null) {
                    throw new FeatureGrouper.Unplaced("Claude named no feature for it. Group again.");
                }
                feature = features.save(new Feature(area == null ? "Other" : area, placement.name(), placement.problem(), now));
            } else if (placement.name() != null || placement.problem() != null || area != null) {
                feature.change(area == null ? feature.getArea() : area, placement.name() == null ? feature.getName() : placement.name(),
                        placement.problem() == null ? feature.getProblem() : placement.problem(), now);
            }
            record.groupInto(feature.getId());
        });
    }

    private static UUID parse(String id) {
        try {
            return UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Features whose change requests have all gone from their environments go too. */
    private void removeEmpty() {
        Set<UUID> used = new java.util.HashSet<>();
        records.findAll().forEach(r -> {
            if (r.getFeatureId() != null) {
                used.add(r.getFeatureId());
            }
        });
        features.findAll().stream().filter(f -> !used.contains(f.getId())).forEach(features::delete);
    }

    /** What Claude is told about a change request: what was asked, planned and built, in business terms. */
    String material(ChangeRecord record) {
        StringBuilder out = new StringBuilder();
        Map<String, Object> plan = object(record.getPlan());
        if (plan != null) {
            out.append("Plan: ").append(mapper.writeValueAsString(plan)).append('\n');
        }
        Map<String, Object> summary = object(record.getSummary());
        if (summary != null) {
            Map<String, Object> built = new LinkedHashMap<>();
            built.put("overview", summary.get("overview"));
            built.put("built", summary.get("built"));
            out.append("Final summary: ").append(mapper.writeValueAsString(built)).append('\n');
        }
        if (out.isEmpty()) {
            out.append("(Only its title is known.)");
        }
        return out.length() <= MOST_MATERIAL ? out.toString() : out.substring(0, MOST_MATERIAL) + " …";
    }

    private Map<String, Object> object(String json) {
        if (json == null) {
            return null;
        }
        try {
            return mapper.readValue(json, OBJECT);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private List<Map<String, Object>> list(String json) {
        if (json == null) {
            return List.of();
        }
        try {
            return mapper.readValue(json, LIST);
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private void requireGrouper() {
        if (!grouper.available()) {
            throw ApiException.conflict("Claude isn't set up here: set ANTHROPIC_API_KEY on the marketplace to group features.");
        }
    }

    // --- What people see -----------------------------------------------------------------------------------------------

    /**
     * How grouping is going.
     *
     * @param available Claude is set up, so change requests can be grouped
     * @param waiting   accepted change requests not grouped yet
     * @param problem   why the last grouping didn't place everything, if it didn't
     */
    public record Grouping(boolean available, boolean running, int waiting, String problem) {
    }

    public record Totals(int features, int changeRequests, int environments, int customers, Double cost) {
    }

    /** A feature on the dashboard. */
    public record Card(UUID id, String area, String name, String problem, int environments, int customers, int changeRequests,
                       Double averageCost, Long averageTokens, Instant lastAccepted) {
    }

    public record Area(String area, List<Card> features) {
    }

    public record Dashboard(Grouping grouping, Totals totals, List<Area> areas) {
    }

    /** A change request in a feature's report. */
    public record Item(UUID id, String number, String title, UUID environmentId, String customer, String environment,
                       Instant createdAt, Instant acceptedAt, String acceptedBy, long inputTokens, long outputTokens, Double cost,
                       boolean hasSummary) {
    }

    /** Where a requirement came from. */
    public record Source(UUID changeId, String number, String customer, String environment) {
    }

    /** A functional requirement the feature's change requests cover; the same one in several of them is shown once. */
    public record Requirement(String requirement, String detail, List<Source> from) {
    }

    /** Where in the WMS a change request changed things. */
    public record Part(String area, String what, String number) {
    }

    /**
     * How big the feature is to build.
     *
     * @param costKnownFor how many of its change requests have a cost: those built with models whose price is known
     */
    public record Size(long averageInputTokens, long averageOutputTokens, Double averageCost, Double totalCost, Double smallestCost,
                       Double largestCost, int costKnownFor, Double averageDaysToAccept) {
    }

    public record Report(UUID id, String area, String name, String problem, int environments, int customers, List<Item> changeRequests,
                         List<Requirement> requirements, List<Part> parts, Size size, Instant firstAccepted, Instant lastAccepted) {
    }

    public Dashboard dashboard() {
        return transactions.execute(t -> {
            Map<UUID, Environment> envs = new HashMap<>();
            environments.findAll().forEach(e -> envs.put(e.getId(), e));
            List<ChangeRecord> accepted = records.findByAcceptedAtIsNotNull().stream().filter(r -> envs.containsKey(r.getEnvironmentId())).toList();
            Map<UUID, List<ChangeRecord>> byFeature = new HashMap<>();
            accepted.stream().filter(r -> r.getFeatureId() != null)
                    .forEach(r -> byFeature.computeIfAbsent(r.getFeatureId(), k -> new ArrayList<>()).add(r));
            Map<String, List<Card>> areas = new LinkedHashMap<>();
            FeatureGrouper.AREAS.forEach(a -> areas.put(a, new ArrayList<>()));
            for (Feature f : features.findAllByOrderByAreaAscNameAsc()) {
                List<ChangeRecord> in = byFeature.getOrDefault(f.getId(), List.of());
                if (in.isEmpty()) {
                    continue;
                }
                List<Item> items = in.stream().map(r -> item(r, envs.get(r.getEnvironmentId()))).toList();
                Size size = size(items);
                areas.computeIfAbsent(f.getArea(), k -> new ArrayList<>()).add(new Card(f.getId(), f.getArea(), f.getName(), f.getProblem(),
                        (int) in.stream().map(ChangeRecord::getEnvironmentId).distinct().count(),
                        (int) in.stream().map(r -> envs.get(r.getEnvironmentId()).getCustomer().toLowerCase(Locale.ROOT)).distinct().count(),
                        in.size(), size.averageCost(), size.averageInputTokens() + size.averageOutputTokens(),
                        in.stream().map(ChangeRecord::getAcceptedAt).max(Comparator.naturalOrder()).orElse(null)));
            }
            List<Area> shown = areas.entrySet().stream().filter(e -> !e.getValue().isEmpty()).map(e -> new Area(e.getKey(),
                    e.getValue().stream().sorted(Comparator.comparingInt(Card::environments).reversed()
                            .thenComparing(Comparator.comparingInt(Card::changeRequests).reversed()).thenComparing(Card::name)).toList()))
                    .toList();
            Double cost = null;
            for (ChangeRecord r : accepted) {
                Double each = item(r, envs.get(r.getEnvironmentId())).cost();
                if (each != null) {
                    cost = (cost == null ? 0 : cost) + each;
                }
            }
            int waiting = (int) accepted.stream().filter(r -> r.getFeatureId() == null).count();
            String problem = lastProblem != null ? lastProblem
                    : accepted.stream().map(ChangeRecord::getGroupingProblem).filter(java.util.Objects::nonNull).findFirst().orElse(null);
            return new Dashboard(new Grouping(grouper.available(), running.get(), waiting, waiting == 0 ? null : problem),
                    new Totals(shown.stream().mapToInt(a -> a.features().size()).sum(), accepted.size(),
                            (int) accepted.stream().map(ChangeRecord::getEnvironmentId).distinct().count(),
                            (int) accepted.stream().map(r -> envs.get(r.getEnvironmentId()).getCustomer().toLowerCase(Locale.ROOT)).distinct().count(),
                            cost),
                    shown);
        });
    }

    @SuppressWarnings("unchecked")
    public Report report(UUID id) {
        return transactions.execute(t -> {
            Feature f = features.findById(id).orElseThrow(() -> ApiException.notFound("There is no such feature"));
            Map<UUID, Environment> envs = new HashMap<>();
            environments.findAll().forEach(e -> envs.put(e.getId(), e));
            List<ChangeRecord> in = records.findByFeatureId(id).stream().filter(r -> r.getAcceptedAt() != null && envs.containsKey(r.getEnvironmentId()))
                    .sorted(Comparator.comparing(ChangeRecord::getAcceptedAt)).toList();
            List<Item> items = in.stream().map(r -> item(r, envs.get(r.getEnvironmentId()))).toList();

            Map<String, Requirement> requirements = new LinkedHashMap<>();
            List<Part> parts = new ArrayList<>();
            for (ChangeRecord r : in) {
                Environment e = envs.get(r.getEnvironmentId());
                Source source = new Source(r.getId(), r.getNumber(), e.getCustomer(), e.getName());
                Map<String, Object> plan = object(r.getPlan());
                if (plan == null) {
                    continue;
                }
                if (plan.get("requirements") instanceof List<?> listed) {
                    for (Object each : listed) {
                        if (each instanceof Map<?, ?> req && req.get("requirement") instanceof String text && !text.isBlank()) {
                            String key = text.strip().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").strip();
                            Requirement had = requirements.get(key);
                            List<Source> from = new ArrayList<>(had == null ? List.of() : had.from());
                            from.add(source);
                            String detail = had != null && had.detail() != null ? had.detail()
                                    : req.get("detail") instanceof String d && !d.isBlank() ? d.strip() : null;
                            requirements.put(key, new Requirement(text.strip(), detail, from));
                        }
                    }
                }
                if (plan.get("changes") instanceof List<?> changed) {
                    for (Object each : changed) {
                        if (each instanceof Map<?, ?> part && part.get("area") instanceof String area && part.get("what") instanceof String what) {
                            parts.add(new Part(area, what, r.getNumber()));
                        }
                    }
                }
            }
            return new Report(f.getId(), f.getArea(), f.getName(), f.getProblem(),
                    (int) in.stream().map(ChangeRecord::getEnvironmentId).distinct().count(),
                    (int) in.stream().map(r -> envs.get(r.getEnvironmentId()).getCustomer().toLowerCase(Locale.ROOT)).distinct().count(),
                    items, List.copyOf(requirements.values()), parts, size(items),
                    in.isEmpty() ? null : in.getFirst().getAcceptedAt(), in.isEmpty() ? null : in.getLast().getAcceptedAt());
        });
    }

    private Item item(ChangeRecord r, Environment e) {
        long input = 0;
        long output = 0;
        Double cost = 0d;
        for (Map<String, Object> used : list(r.getTokenUsage())) {
            long in = used.get("inputTokens") instanceof Number n ? n.longValue() : 0;
            long out = used.get("outputTokens") instanceof Number n ? n.longValue() : 0;
            input += in;
            output += out;
            Double each = Prices.cost(used.get("model") instanceof String m ? m : null, in, out);
            cost = cost == null || each == null ? null : cost + each;
        }
        if (input == 0 && output == 0) {
            cost = null;
        }
        return new Item(r.getId(), r.getNumber(), r.getTitle(), e.getId(), e.getCustomer(), e.getName(), r.getCreatedAt(), r.getAcceptedAt(),
                r.getAcceptedBy(), input, output, cost, r.getSummary() != null);
    }

    private static Size size(List<Item> items) {
        if (items.isEmpty()) {
            return new Size(0, 0, null, null, null, null, 0, null);
        }
        long input = Math.round(items.stream().mapToLong(Item::inputTokens).average().orElse(0));
        long output = Math.round(items.stream().mapToLong(Item::outputTokens).average().orElse(0));
        List<Double> costs = items.stream().map(Item::cost).filter(java.util.Objects::nonNull).toList();
        Double total = costs.isEmpty() ? null : costs.stream().mapToDouble(Double::doubleValue).sum();
        List<Double> days = items.stream().filter(i -> i.createdAt() != null && i.acceptedAt() != null)
                .map(i -> Duration.between(i.createdAt(), i.acceptedAt()).toMinutes() / (60d * 24)).toList();
        return new Size(input, output, total == null ? null : total / costs.size(), total,
                costs.stream().min(Double::compare).orElse(null), costs.stream().max(Double::compare).orElse(null), costs.size(),
                days.isEmpty() ? null : days.stream().mapToDouble(Double::doubleValue).average().orElse(0));
    }
}
