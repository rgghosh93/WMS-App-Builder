package com.wms.integration;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import com.wms.common.ActiveStatus;
import com.wms.common.Codes;
import com.wms.common.api.ApiException;
import com.wms.facility.Facility;
import com.wms.facility.FacilityRepository;
import com.wms.facility.Site;
import com.wms.inbound.AsnRepository;
import com.wms.inbound.AsnRequest;
import com.wms.inbound.AsnService;
import com.wms.masterdata.owner.Owner;
import com.wms.masterdata.owner.Owners;
import com.wms.outbound.OrderRepository;
import com.wms.outbound.OrderRequest;
import com.wms.outbound.OrderService;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;

/**
 * Where other systems (an ERP, a web shop, a vendor portal) send the WMS its work: outbound orders to ship and ASNs to
 * receive, many at a time. Nobody signs in: the caller sends the key this WMS was given ({@code wms.integration.key}),
 * and without a key set here the API is closed.
 * <p>
 * Each order or ASN is taken on its own, so one with a problem doesn't hold back the rest, and every one gets a result.
 * Each needs its own number, so sending the same batch again is safe: those already here are reported as such, not
 * made twice.
 */
@RestController
public class IntegrationApi {

    public static final String PATH = "/api/integration";
    /** Most orders or ASNs in one request. */
    public static final int MAX_BATCH = 500;
    /** A key short enough to guess opens nothing. */
    static final int MIN_KEY = 20;
    private static final Logger log = LoggerFactory.getLogger(IntegrationApi.class);

    /**
     * @param facility code of the facility they are for; may be left out when there is only one
     * @param allocate whether orders are allocated as they arrive, making pick tasks; the WMS's own setting if left out
     */
    public record OrderBatch(String facility, Boolean allocate, List<OrderRequest> orders) {
    }

    /** @param facility code of the facility they are for; may be left out when there is only one */
    public record AsnBatch(String facility, List<AsnRequest> asns) {
    }

    public enum Outcome {
        /** Made now. */
        CREATED,
        /** One with this number was already here, from an earlier request; nothing was changed. */
        ALREADY_EXISTS,
        /** Not made: see the problems. */
        REJECTED
    }

    /**
     * @param index    where it was in the request, from 0
     * @param number   the order or ASN number
     * @param id       the WMS's id for it, when it is here
     * @param status   its status in the WMS, when it is here
     * @param message  what went wrong, when it was rejected
     * @param problems which fields were wrong and why, when it was rejected
     */
    public record Result(int index, String number, Outcome outcome, UUID id, String status, String message,
                         Map<String, String> problems) {
    }

    /** @param facility the facility they went to */
    public record Results(String facility, int created, int alreadyExisting, int rejected, List<Result> results) {
    }

    private final OrderService orders;
    private final OrderRepository orderRepository;
    private final AsnService asns;
    private final AsnRepository asnRepository;
    private final Owners owners;
    private final FacilityRepository facilities;
    private final Validator validator;
    private final byte[] key;

    public IntegrationApi(OrderService orders, OrderRepository orderRepository, AsnService asns, AsnRepository asnRepository,
                          Owners owners, FacilityRepository facilities, Validator validator,
                          @Value("${wms.integration.key:}") String key) {
        this.orders = orders;
        this.orderRepository = orderRepository;
        this.asns = asns;
        this.asnRepository = asnRepository;
        this.owners = owners;
        this.facilities = facilities;
        this.validator = validator;
        String trimmed = key == null ? "" : key.trim();
        if (!trimmed.isEmpty() && trimmed.length() < MIN_KEY) {
            log.warn("wms.integration.key is shorter than {} characters, so it is not used", MIN_KEY);
            trimmed = "";
        }
        this.key = trimmed.getBytes(StandardCharsets.UTF_8);
    }

    /** Outbound orders to ship. */
    @PostMapping(PATH + "/orders")
    public Results orders(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                          @RequestBody OrderBatch batch) {
        requireKey(authorization);
        List<OrderRequest> sent = batch == null ? null : batch.orders();
        requireSome(sent, "orders");
        Facility facility = facility(batch.facility());
        List<Result> results = new ArrayList<>();
        for (int i = 0; i < sent.size(); i++) {
            OrderRequest order = sent.get(i);
            int index = i;
            results.add(Site.in(facility.getId(), () -> {
                if (order == null) {
                    return rejected(index, null, "This order is empty", Map.of());
                }
                String number = Codes.normalize(order.orderNumber());
                Map<String, String> problems = problems(order);
                if (number == null) {
                    problems.put("orderNumber", "is needed, so the order isn't made twice if it is sent again");
                }
                if (!problems.isEmpty()) {
                    return rejected(index, number, "Some fields need attention", problems);
                }
                return take(index, number, () -> {
                    Owner owner = owners.forNew(order.owner());
                    return orderRepository.findByOwnerIdAndOrderNumber(owner.getId(), number)
                            .map(o -> new Result(index, number, Outcome.ALREADY_EXISTS, o.getId(), o.getStatus().name(), null, null))
                            .orElse(null);
                }, () -> {
                    var made = batch.allocate() == null ? orders.create(order) : orders.create(order, batch.allocate());
                    return new Result(index, made.orderNumber(), Outcome.CREATED, made.id(), made.status().name(), null, null);
                });
            }));
        }
        return summary(facility, results);
    }

    /** ASNs: what vendors are sending, to receive. */
    @PostMapping(PATH + "/asns")
    public Results asns(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                        @RequestBody AsnBatch batch) {
        requireKey(authorization);
        List<AsnRequest> sent = batch == null ? null : batch.asns();
        requireSome(sent, "asns");
        Facility facility = facility(batch.facility());
        List<Result> results = new ArrayList<>();
        for (int i = 0; i < sent.size(); i++) {
            AsnRequest asn = sent.get(i);
            int index = i;
            results.add(Site.in(facility.getId(), () -> {
                if (asn == null) {
                    return rejected(index, null, "This ASN is empty", Map.of());
                }
                String number = Codes.normalize(asn.asnNumber());
                Map<String, String> problems = problems(asn);
                if (number == null) {
                    problems.put("asnNumber", "is needed, so the ASN isn't made twice if it is sent again");
                }
                if (!problems.isEmpty()) {
                    return rejected(index, number, "Some fields need attention", problems);
                }
                return take(index, number, () -> {
                    Owner owner = owners.forNew(asn.owner());
                    return asnRepository.findByOwnerIdAndAsnNumber(owner.getId(), number)
                            .map(a -> new Result(index, number, Outcome.ALREADY_EXISTS, a.getId(), a.getStatus().name(), null, null))
                            .orElse(null);
                }, () -> {
                    var made = asns.create(asn);
                    return new Result(index, made.asnNumber(), Outcome.CREATED, made.id(), made.status().name(), null, null);
                });
            }));
        }
        return summary(facility, results);
    }

    /** One order or ASN: what is already here is reported as such; anything that goes wrong rejects only this one. */
    private Result take(int index, String number, Supplier<Result> existing, Supplier<Result> create) {
        try {
            Result found = existing.get();
            return found != null ? found : create.get();
        } catch (ApiException e) {
            // Sent twice at the same moment: the other one made it.
            if (e.status() == HttpStatus.CONFLICT) {
                Result found = existing.get();
                if (found != null) {
                    return found;
                }
            }
            return rejected(index, number, e.getMessage(), e.fieldErrors());
        } catch (RuntimeException e) {
            log.warn("Integration: {} could not be made", number, e);
            return rejected(index, number, "The WMS couldn't take this one; try it again", Map.of());
        }
    }

    private Map<String, String> problems(Object sent) {
        Map<String, String> problems = new LinkedHashMap<>();
        for (ConstraintViolation<Object> v : validator.validate(sent)) {
            problems.merge(v.getPropertyPath().toString(), v.getMessage(), (a, b) -> a + "; " + b);
        }
        return problems;
    }

    private static Result rejected(int index, String number, String message, Map<String, String> problems) {
        return new Result(index, number, Outcome.REJECTED, null, null, message, problems == null ? Map.of() : Map.copyOf(problems));
    }

    private static Results summary(Facility facility, List<Result> results) {
        return new Results(facility.getCode(),
                (int) results.stream().filter(r -> r.outcome() == Outcome.CREATED).count(),
                (int) results.stream().filter(r -> r.outcome() == Outcome.ALREADY_EXISTS).count(),
                (int) results.stream().filter(r -> r.outcome() == Outcome.REJECTED).count(),
                results);
    }

    private static void requireSome(List<?> sent, String field) {
        if (sent == null || sent.isEmpty()) {
            throw ApiException.invalid("Send at least one", Map.of(field, "add at least one"));
        }
        if (sent.size() > MAX_BATCH) {
            throw ApiException.invalid("Send at most " + MAX_BATCH + " at a time", Map.of(field, "at most " + MAX_BATCH));
        }
    }

    private Facility facility(String code) {
        String wanted = Codes.normalize(code);
        if (wanted == null) {
            List<Facility> active = facilities.findByStatusOrderByCodeAsc(ActiveStatus.ACTIVE);
            if (active.size() != 1) {
                throw ApiException.invalid("Say which facility these are for",
                        Map.of("facility", "one of " + active.stream().map(Facility::getCode).toList()));
            }
            return active.getFirst();
        }
        Facility facility = facilities.findByCode(wanted)
                .orElseThrow(() -> ApiException.invalid(wanted + " is not a known facility", Map.of("facility", wanted + " not found")));
        if (facility.getStatus() != ActiveStatus.ACTIVE) {
            throw ApiException.invalid(wanted + " is inactive", Map.of("facility", wanted + " is inactive"));
        }
        return facility;
    }

    private void requireKey(String authorization) {
        if (key.length == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "This WMS takes no orders or ASNs from other systems: it has no integration key");
        }
        String given = authorization != null && authorization.startsWith("Bearer ") ? authorization.substring(7).trim() : "";
        // Compared in the same time whatever it is, so it can't be found a character at a time.
        if (!MessageDigest.isEqual(key, given.getBytes(StandardCharsets.UTF_8))) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "That isn't this WMS's integration key", Map.of());
        }
    }
}
