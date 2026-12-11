package com.wms.demo;

import java.lang.management.ManagementFactory;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import com.wms.common.ActiveStatus;
import com.wms.common.Automation;
import com.wms.common.measure.WeightUom;
import com.wms.control.Actor;
import com.wms.control.AdjustmentService;
import com.wms.control.CountService;
import com.wms.control.HoldService;
import com.wms.inbound.AsnRequest;
import com.wms.inbound.AsnService;
import com.wms.inbound.ReceivingService;
import com.wms.masterdata.item.Item;
import com.wms.masterdata.item.ItemRepository;
import com.wms.masterdata.location.LocationRepository;
import com.wms.outbound.OrderRequest;
import com.wms.outbound.OrderService;
import com.wms.outbound.PackingService;
import com.wms.outbound.PackingViews.CartonView;
import com.wms.outbound.PackingViews.PackDetailView;
import com.wms.outbound.PackingViews.PackTaskView;
import com.wms.outbound.PickingService;
import com.wms.outbound.PickingViews.PickDirective;
import com.wms.outbound.PickingViews.PickingState;
import com.wms.outbound.PickingViews.Step;
import com.wms.outbound.ShipTo;
import com.wms.outbound.ShippingService;
import com.wms.outbound.ShippingViews.ShipmentView;
import com.wms.putaway.DemoPutawayRuleLoader;
import com.wms.putaway.PutawayService;
import com.wms.putaway.PutawayViews.PutawayState;
import com.wms.replenishment.ReplenishmentRuleService;
import com.wms.replenishment.ReplenishmentRun;
import com.wms.replenishment.ReplenishmentService;
import com.wms.replenishment.ReplenishmentViews.DeviceState;
import com.wms.users.AppUser;
import com.wms.users.AppUserRepository;
import com.wms.users.DeviceSessionService;
import com.wms.users.PinHasher;
import com.wms.users.Role;
import com.wms.users.RoleRepository;

/**
 * Months of demo warehouse history (local dev only): {@code wms.demo-data.history-days} days of receiving, put-away,
 * replenishment, orders, picking, packing, loading, counts, adjustments and holds, with a crew of named people, ending
 * with today's work under way in every area.
 * <p>
 * Everything goes through the WMS's own services, the way a person on a device or at a desk would do it, so every rule
 * applies and every record, event and stock movement is the real one. Each piece of work runs in a {@link Timeline}
 * window and is moved, once all of it is done, to when it is meant to have happened: a working day from 06:00 to
 * 18:00, with parcel pickups late in the morning and in the afternoon and a freight pickup between them (Saturdays
 * 07:00 to 13:00, Sundays and public holidays closed), busier on Mondays and in the run-up to the holidays, with
 * orders arriving around the clock. The WMS's own background work is paused meanwhile: it is done here, step by step.
 * <p>
 * Runs only on a fresh database, after the demo master data and stock and before the demo orders and ASNs of today,
 * which then come on top. Off unless {@code wms.demo-data.history-days} is above 0; never where demo data is off.
 */
@Component
@ConditionalOnProperty(name = "wms.demo-data.enabled", havingValue = "true")
@Order(35)
public class DemoHistoryLoader implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoHistoryLoader.class);

    private static final UUID SUPERVISOR = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID ADJUST_DAMAGED = UUID.fromString("00000000-0000-4000-8001-000000000001");
    private static final UUID ADJUST_LOST = UUID.fromString("00000000-0000-4000-8001-000000000002");
    private static final UUID ADJUST_FOUND = UUID.fromString("00000000-0000-4000-8001-000000000003");
    private static final UUID HOLD_QUALITY = UUID.fromString("00000000-0000-4000-8001-000000000005");
    private static final UUID HOLD_CHECKED = UUID.fromString("00000000-0000-4000-8001-000000000008");
    private static final String[] RECEIVING = {"DC1-RCV-01", "DC1-RCV-02"};
    private static final String[] STATIONS = {"DC1-PACK-01", "DC1-PACK-02", "DC1-PACK-03", "DC1-PACK-04"};
    private static final String PARCEL_DOOR = "DC1-DOCK-01";
    private static final String FREIGHT_DOOR = "DC1-DOCK-02";
    private static final String MORNING_DOOR = "DC1-DOCK-03";

    // ---------- Who works here ----------

    private record Person(String code, String name, UUID id) {
        Actor actor() {
            return new Actor(id, name);
        }
    }

    private static final List<String[]> CREW = List.of(
            new String[] {"RECV1", "Ana Ruiz"}, new String[] {"RECV2", "Ben Carter"},
            new String[] {"PUT1", "Chris Nguyen"}, new String[] {"PUT2", "Dana Kim"},
            new String[] {"PICKER3", "Eli Turner"}, new String[] {"PICKER4", "Farah Haddad"},
            new String[] {"PACK1", "Gina Moretti"}, new String[] {"PACK2", "Hugo Silva"},
            new String[] {"LOAD1", "Ivan Petrov"}, new String[] {"COUNT1", "Jada Brooks"},
            new String[] {"SUPV1", "Kate Morgan"}, new String[] {"SUPV2", "Leo Grant"});

    // ---------- What is bought, and from whom ----------

    /** @param lpnType what it arrives on: pallets go to reserve racking, cartons are emptied onto shelving */
    private record Supply(String itemId, String vendor, String lpnType, int perLpn, int leadDays, String code) {
    }

    private static final List<Supply> SUPPLY = List.of(
            new Supply("SKU-10001", "Acme Tool Supply", "PLT-GMA", 24, 3, "DR18"),
            new Supply("SKU-10002", "Acme Tool Supply", "CTN-M", 60, 3, null),
            new Supply("SKU-10003", "Acme Tool Supply", "CTN-M", 100, 3, null),
            new Supply("SKU-10004", "Acme Tool Supply", "CTN-M", 100, 3, null),
            new Supply("SKU-10005", "Acme Tool Supply", "PLT-GMA", 16, 3, "LW5"),
            new Supply("SKU-20001", "Sunrise Foods", "PLT-GMA", 192, 2, "PB"),
            new Supply("SKU-20002", "Sunrise Foods", "PLT-GMA", 96, 2, "SW"),
            new Supply("SKU-20003", "Sunrise Foods", "PLT-GMA", 120, 2, "CF"),
            new Supply("SKU-20004", "Sunrise Foods", "PLT-GMA", 120, 2, "GR"),
            new Supply("SKU-30001", "VitaWell Health", "CTN-M", 120, 4, "VD"),
            new Supply("SKU-30002", "VitaWell Health", "PLT-GMA", 60, 4, "FA"),
            new Supply("SKU-40001", "Brightline Electronics", "PLT-GMA", 30, 4, "HP24"),
            new Supply("SKU-40002", "Brightline Electronics", "CTN-M", 100, 4, null),
            new Supply("SKU-40003", "Brightline Electronics", "PLT-GMA", 15, 4, "TH9K"));

    /** Pick faces on shelving, kept filled from reserve. */
    private static final List<Object[]> PICK_FACES = List.of(
            new Object[] {"SKU-20001", "DC1-BK-03-01-A-01", 24, 120},
            new Object[] {"SKU-20003", "DC1-BK-03-01-A-02", 12, 48},
            new Object[] {"SKU-20004", "DC1-BK-03-01-B-01", 12, 36},
            new Object[] {"SKU-30002", "DC1-BK-03-01-B-02", 6, 24});

    // ---------- Who buys ----------

    private record Want(String itemId, double chance, int min, int max) {
    }

    private record Customer(String name, ShipTo shipTo, int priority, boolean batched, List<Want> wants) {
    }

    private record Segment(double share, List<Customer> customers) {
    }

    private static final List<Want> HARDWARE = List.of(new Want("SKU-10003", 0.7, 6, 24), new Want("SKU-10004", 0.75, 6, 30),
            new Want("SKU-10002", 0.4, 2, 8), new Want("SKU-10001", 0.25, 1, 3), new Want("SKU-10005", 0.2, 1, 2),
            new Want("SKU-40002", 0.3, 4, 12));
    private static final List<Want> GROCERY = List.of(new Want("SKU-20001", 0.7, 12, 30), new Want("SKU-20002", 0.65, 12, 36),
            new Want("SKU-20003", 0.5, 6, 18), new Want("SKU-20004", 0.5, 6, 18), new Want("SKU-30001", 0.25, 4, 12));
    private static final List<Want> PHARMACY = List.of(new Want("SKU-30001", 0.8, 6, 24), new Want("SKU-30002", 0.6, 2, 8),
            new Want("SKU-20001", 0.3, 6, 12), new Want("SKU-10003", 0.2, 4, 12));
    private static final List<Want> OUTDOOR = List.of(new Want("SKU-20001", 0.6, 12, 24), new Want("SKU-20004", 0.5, 6, 18),
            new Want("SKU-30002", 0.5, 2, 6), new Want("SKU-10005", 0.25, 1, 3), new Want("SKU-40001", 0.3, 1, 4));
    private static final List<Want> ELECTRONICS = List.of(new Want("SKU-40002", 0.8, 10, 30), new Want("SKU-40001", 0.5, 1, 5),
            new Want("SKU-40003", 0.35, 1, 2), new Want("SKU-10005", 0.2, 1, 2));
    private static final List<Want> CAFE = List.of(new Want("SKU-20002", 0.7, 6, 12), new Want("SKU-20003", 0.6, 2, 6),
            new Want("SKU-30002", 0.2, 1, 2), new Want("SKU-10004", 0.3, 2, 6));

    private static final List<Segment> SEGMENTS = List.of(
            new Segment(0.28, List.of(
                    customer("Northwind Hardware", "410 Harbor Way", "Portland", "OR", "97209", 3, HARDWARE),
                    customer("Oak Hollow Hardware", "88 Mill Road", "Eugene", "OR", "97401", 5, HARDWARE),
                    customer("Redwood Supply Co", "1200 Industrial Pkwy", "Sacramento", "CA", "95814", 4, HARDWARE))),
            new Segment(0.27, List.of(
                    customer("Bluebird Grocers", "52 Market Street", "Seattle", "WA", "98101", 5, GROCERY),
                    customer("Lakeside Market", "7 Shoreline Drive", "Tacoma", "WA", "98402", 5, GROCERY),
                    customer("Maple & Main General Store", "301 Main Street", "Bend", "OR", "97701", 6, GROCERY))),
            new Segment(0.15, List.of(
                    customer("Cascade Pharmacy", "19 Summit Ave", "Spokane", "WA", "99201", 2, PHARMACY),
                    customer("Sunset Pharmacy", "640 Sunset Blvd", "Boise", "ID", "83702", 3, PHARMACY))),
            new Segment(0.12, List.of(
                    customer("Summit Outfitters", "2 Trailhead Lane", "Bozeman", "MT", "59715", 7, OUTDOOR),
                    customer("Granite Peak Sports", "915 Canyon Road", "Missoula", "MT", "59801", 6, OUTDOOR))),
            new Segment(0.10, List.of(
                    customer("Metro Office Supply", "77 Commerce Plaza", "Vancouver", "WA", "98660", 5, ELECTRONICS),
                    customer("Brightway Electronics", "500 Circuit Drive", "Salem", "OR", "97301", 4, ELECTRONICS))),
            new Segment(0.08, List.of(
                    new Customer("Harbor Cafe", ship("Harbor Cafe", "14 Pier Street", "Astoria", "OR", "97103"), 4, true, CAFE),
                    new Customer("Pine Street Deli", ship("Pine Street Deli", "230 Pine Street", "Olympia", "WA", "98501"), 4, true, CAFE),
                    new Customer("Riverside Coffee Roasters", ship("Riverside Coffee Roasters", "8 River Road", "Hood River", "OR", "97031"),
                            5, true, CAFE))));

    private static Customer customer(String name, String line1, String city, String state, String zip, int priority, List<Want> wants) {
        return new Customer(name, ship(name, line1, city, state, zip), priority, false, wants);
    }

    private static ShipTo ship(String name, String line1, String city, String state, String zip) {
        return new ShipTo(name, line1, null, city, state, zip, "US");
    }

    // ---------- Collaborators ----------

    private final JdbcTemplate db;
    private final ItemRepository items;
    private final LocationRepository locations;
    private final AppUserRepository users;
    private final RoleRepository roles;
    private final PinHasher hasher;
    private final ObjectProvider<DemoPutawayRuleLoader> putawayRules;
    private final ReplenishmentRuleService replenishmentRules;
    private final AsnService asns;
    private final ReceivingService receiving;
    private final PutawayService putaway;
    private final OrderService orders;
    private final PickingService picking;
    private final PackingService packing;
    private final ShippingService shipping;
    private final ReplenishmentRun replenishmentRun;
    private final ReplenishmentService replenishment;
    private final CountService counts;
    private final AdjustmentService adjustments;
    private final HoldService holds;
    private final DeviceSessionService devices;
    private final int days;
    private final String pin;
    private final ZoneId zone;
    private final AtomicBoolean loaded = new AtomicBoolean();

    public DemoHistoryLoader(JdbcTemplate db, ItemRepository items, LocationRepository locations, AppUserRepository users,
                             RoleRepository roles, PinHasher hasher, ObjectProvider<DemoPutawayRuleLoader> putawayRules,
                             ReplenishmentRuleService replenishmentRules, AsnService asns, ReceivingService receiving,
                             PutawayService putaway, OrderService orders, PickingService picking,
                             PackingService packing, ShippingService shipping, ReplenishmentRun replenishmentRun,
                             ReplenishmentService replenishment, CountService counts, AdjustmentService adjustments,
                             HoldService holds, DeviceSessionService devices,
                             @Value("${wms.demo-data.history-days:0}") int days,
                             @Value("${wms.demo-data.user-pin:}") String pin,
                             @Value("${wms.time-zone:}") String zone) {
        this.db = db;
        this.items = items;
        this.locations = locations;
        this.users = users;
        this.roles = roles;
        this.hasher = hasher;
        this.putawayRules = putawayRules;
        this.replenishmentRules = replenishmentRules;
        this.asns = asns;
        this.receiving = receiving;
        this.putaway = putaway;
        this.orders = orders;
        this.picking = picking;
        this.packing = packing;
        this.shipping = shipping;
        this.replenishmentRun = replenishmentRun;
        this.replenishment = replenishment;
        this.counts = counts;
        this.adjustments = adjustments;
        this.holds = holds;
        this.devices = devices;
        this.days = days;
        this.pin = pin;
        this.zone = zone == null || zone.isBlank() ? ZoneId.systemDefault() : ZoneId.of(zone);
    }

    /** Whether the history was made during this start, so the demo orders and ASNs of today still come on top. */
    public boolean loadedThisStart() {
        return loaded.get();
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        if (days <= 0) {
            return;
        }
        if (pin.isBlank() || count("SELECT COUNT(*) FROM outbound_orders") > 0 || count("SELECT COUNT(*) FROM asns") > 0
                || items.findByItemId("SKU-10001").isEmpty() || locations.findByLocationId("DC1-RCV-01").isEmpty()
                || locations.findByLocationId("DC1-BK-03-01-A-01").isEmpty()) {
            return;
        }
        DemoPutawayRuleLoader rules = putawayRules.getIfAvailable();
        if (rules != null) {
            rules.run(args);
        }
        long started = System.nanoTime();
        log.info("Making {} days of demo warehouse history; this takes a few minutes the first time", days);
        try {
            // The WMS's background work would otherwise run at moments that belong to other work: it is done here, step by step.
            Automation.pausedWhile(() -> {
                new Run().all();
                return null;
            });
        } catch (RuntimeException e) {
            log.warn("Demo history could not be made in full", e);
        }
        loaded.set(true);
        log.info("Made the demo warehouse history in {} s", (System.nanoTime() - started) / 1_000_000_000);
    }

    private long count(String sql, Object... args) {
        Long n = db.queryForObject(sql, Long.class, args);
        return n == null ? 0 : n;
    }

    /** One making of the history. */
    private final class Run {

        private final Random random = new Random(20_261_208L);
        private final LocalDate today = LocalDate.now(zone);
        private final LocalDate first = today.minusDays(days);
        private final Instant began = Instant.ofEpochMilli(ManagementFactory.getRuntimeMXBean().getStartTime()).minusSeconds(5);
        private final Timeline timeline = new Timeline(began, at(first.minusDays(2), LocalTime.of(9, 0)),
                at(first.minusDays(1), LocalTime.of(16, 0)));

        private final Map<String, Person> crew = new LinkedHashMap<>();
        private final Map<String, Supply> supply = new LinkedHashMap<>();
        private final Map<String, Item> itemsById = new HashMap<>();
        private final Map<String, UUID> types = new HashMap<>();
        private final Map<String, UUID> services = new HashMap<>();
        private final Map<String, UUID> carriers = new HashMap<>();
        private final Map<String, Integer> serials = new HashMap<>();
        private final Map<String, Deque<Integer>> ordered = new HashMap<>();
        private final Map<String, Integer> orderedToday = new HashMap<>();
        private final Set<LocalDate> holidays = new HashSet<>();

        /** When an order could first be picked: received and all of it allocated. */
        private final Map<UUID, Instant> ready = new HashMap<>();
        /** When each order came in. */
        private final Map<UUID, Instant> received = new HashMap<>();
        private final Map<UUID, LocalDate> arrivals = new HashMap<>();
        private final List<PutJob> toPutAway = new ArrayList<>();
        private final List<PackJob> toPack = new ArrayList<>();
        private final List<LoadJob> toLoad = new ArrayList<>();
        private final Deque<UUID> toApprove = new ArrayDeque<>();
        private final Map<String, LocalDate> held = new LinkedHashMap<>();
        private final Map<String, Integer> failures = new TreeMap<>();
        private final Map<UUID, Instant> busy = new HashMap<>();
        private final Map<String, String> tokens = new HashMap<>();
        private int lpn;
        private int tracking = 4_400_000;
        private int station;
        private Shift shift;

        private record PutJob(String lpnId, Instant ready) {
        }

        private record PackJob(String lpnId, String station, Instant ready, int units) {
        }

        private record LoadJob(UUID shipmentId, String carrier, Instant ready) {
        }

        /** A working day, and up to when work is done in it: today only up to now. */
        private record Shift(LocalDate day, Instant start, Instant end, Instant cutoff, boolean saturday) {
            Instant at(double part) {
                return start.plusMillis((long) (part * Duration.between(start, end).toMillis()));
            }
        }

        void all() {
            setUp();
            for (LocalDate day = first; !day.isAfter(today); day = day.plusDays(1)) {
                try {
                    day(day);
                } catch (RuntimeException e) {
                    // The rest of the history is still worth having.
                    log.warn("Demo history: part of {} was left out", day, e);
                }
            }
            leaveForToday();
            List<String> overlaps = timeline.overlaps();
            if (!overlaps.isEmpty()) {
                log.debug("Demo history: {} windows overlap, such as {}", overlaps.size(), overlaps.getFirst());
            }
            long rewriting = System.nanoTime();
            long moved = timeline.rewrite(db);
            log.debug("Demo history: moving time stamps took {} ms", (System.nanoTime() - rewriting) / 1_000_000);
            log.info("Demo history: {} pieces of work, {} time stamps moved into the past{}", timeline.windows(), moved,
                    failures.isEmpty() ? "" : "; skipped " + failures);
        }

        // ---------- Setting up ----------

        private void setUp() {
            SUPPLY.forEach(s -> supply.put(s.itemId(), s));
            for (Supply s : SUPPLY) {
                itemsById.put(s.itemId(), items.findByItemId(s.itemId()).orElseThrow());
            }
            db.query("SELECT container_type_id, id FROM container_types", rs -> {
                types.put(rs.getString(1), rs.getObject(2, UUID.class));
            });
            db.query("SELECT c.carrier_code, s.service_code, s.id, c.id FROM carrier_services s JOIN carriers c ON c.id = s.carrier_id", rs -> {
                services.put(rs.getString(1) + "/" + rs.getString(2), rs.getObject(3, UUID.class));
                carriers.put(rs.getString(1), rs.getObject(4, UUID.class));
            });
            for (int year = first.getYear(); year <= today.getYear(); year++) {
                holidays.add(LocalDate.of(year, 9, 1).with(TemporalAdjusters.firstInMonth(DayOfWeek.MONDAY)));
                holidays.add(LocalDate.of(year, 11, 1).with(TemporalAdjusters.dayOfWeekInMonth(4, DayOfWeek.THURSDAY)));
                holidays.add(LocalDate.of(year, 12, 25));
                holidays.add(LocalDate.of(year, 1, 1));
            }
            holidays.remove(today);

            String hash = hasher.hash(pin);
            Role operator = roles.findById(Role.OPERATOR).orElseThrow();
            Role supervisor = roles.findById(SUPERVISOR).orElseThrow();
            for (String[] p : CREW) {
                if (users.findByUserCode(p[0]).isEmpty()) {
                    AppUser user = users.save(new AppUser(UUID.randomUUID(), p[0], p[1], hash));
                    for (Role role : p[0].startsWith("SUPV") ? List.of(supervisor, operator) : List.of(operator)) {
                        db.update("INSERT INTO user_roles (user_id, role_id) VALUES (?, ?)", user.getId(), role.getId());
                    }
                }
            }
            db.query("SELECT user_code, display_name, id FROM app_users", rs -> {
                crew.put(rs.getString(1), new Person(rs.getString(1), rs.getString(2), rs.getObject(3, UUID.class)));
            });

            for (Object[] face : PICK_FACES) {
                attempt("replenishment rule", () -> replenishmentRules.create(new ReplenishmentRuleService.RuleRequest(
                        itemsById.get((String) face[0]).getId(), locations.findByLocationId((String) face[1]).orElseThrow().getId(),
                        (Integer) face[2], (Integer) face[3], null, null, true, ActiveStatus.ACTIVE, null)));
            }
        }

        // ---------- A day ----------

        private void day(LocalDate day) {
            boolean isToday = day.equals(today);
            boolean closed = !isToday && (day.getDayOfWeek() == DayOfWeek.SUNDAY || holidays.contains(day));
            shift = closed ? null : shiftOf(day, isToday);
            busy.clear();
            orderedToday.clear();

            takeOrders(day);
            if (shift != null) {
                if (isToday || !today.minusDays(5).isAfter(day)) {
                    signIn(day);
                }
                buy(day);
                receive(day);
                putAway();
                allocateWaiting(lastPutAway());
                replenish(0.02, 0.45);
                pick(day);
                pack();
                replenish(0.5, 0.85);
                count(day);
                adjust(day);
                hold(day);
                load(MORNING_DOOR, "DPARCEL", 0.45);
                load(FREIGHT_DOOR, "DFREIGHT", 0.70);
                load(PARCEL_DOOR, "DPARCEL", 0.90);
                approve(day);
                if (!isToday) {
                    signOut();
                }
            }
            for (Supply s : SUPPLY) {
                Deque<Integer> d = ordered.computeIfAbsent(s.itemId(), k -> new ArrayDeque<>());
                d.addLast(orderedToday.getOrDefault(s.itemId(), 0));
                while (d.size() > 14) {
                    d.removeFirst();
                }
            }
        }

        private Shift shiftOf(LocalDate day, boolean isToday) {
            boolean saturday = day.getDayOfWeek() == DayOfWeek.SATURDAY;
            if (!isToday) {
                return saturday ? new Shift(day, at(day, LocalTime.of(7, 0)), at(day, LocalTime.of(13, 0)), Instant.MAX, true)
                        : new Shift(day, at(day, LocalTime.of(6, 0)), at(day, LocalTime.of(18, 0)), Instant.MAX, false);
            }
            // Today: the usual shift if now is well inside it, so the morning pickups have gone and the last are still to
            // come. Outside it, a shift with now a little past its middle, so every area has work done, under way and waiting.
            Instant now = Instant.now().minus(3, ChronoUnit.MINUTES);
            Shift usual = shiftOf(day, false);
            if (now.isAfter(usual.start().plus(2, ChronoUnit.HOURS)) && now.isBefore(usual.end().minus(1, ChronoUnit.HOURS))) {
                return new Shift(day, usual.start(), usual.end(), now, saturday);
            }
            LocalTime clock = LocalTime.ofInstant(now, zone);
            Instant start = clock.isAfter(LocalTime.of(8, 0)) ? at(day, LocalTime.of(6, 0))
                    : max(at(day, LocalTime.of(0, 10)), now.minus(2, ChronoUnit.HOURS));
            Instant end = start.plusMillis((long) (Duration.between(start, now).toMillis() / 0.55));
            return new Shift(day, start, end, now, saturday);
        }

        private Instant at(LocalDate day, LocalTime time) {
            return day.atTime(time).atZone(zone).toInstant();
        }

        private boolean workday(LocalDate day) {
            return day.getDayOfWeek() != DayOfWeek.SUNDAY && !holidays.contains(day);
        }

        private LocalDate nextWorkday(LocalDate day) {
            LocalDate next = day.plusDays(1);
            while (!workday(next)) {
                next = next.plusDays(1);
            }
            return next;
        }

        /** Who works today in a role, from those who can. */
        private List<Person> rota(String... codes) {
            List<Person> people = new ArrayList<>();
            for (String code : codes) {
                Person p = crew.get(code);
                if (p != null) {
                    people.add(p);
                }
            }
            if (people.size() > 2) {
                // One of them has the day off, a different one each day.
                people.remove((int) Math.floorMod(shift.day().toEpochDay(), people.size()));
            }
            if (shift.saturday() && people.size() > 1) {
                people = people.subList(0, 1);
            }
            return people;
        }

        // ---------- Time slots ----------

        /** When someone can start something that takes {@code minutes}, from {@code earliest}. */
        private Instant slot(Person p, Instant earliest, Duration length) {
            Instant free = busy.getOrDefault(p.id(), shift.start().plus(random.nextInt(10), ChronoUnit.MINUTES));
            Instant start = max(free, earliest);
            busy.put(p.id(), start.plus(length).plus(1 + random.nextInt(3), ChronoUnit.MINUTES));
            return start;
        }

        /** The one of them free first. */
        private Person first(List<Person> people) {
            return people.stream().min(Comparator.comparing(p -> busy.getOrDefault(p.id(), shift.start()))).orElseThrow();
        }

        private boolean done(Instant start, Duration length) {
            return !start.plus(length).isAfter(shift.cutoff());
        }

        private boolean started(Instant start) {
            return start.isBefore(shift.cutoff());
        }

        private Duration minutes(double from, double to) {
            return Duration.ofSeconds((long) ((from + random.nextDouble() * (to - from)) * 60));
        }

        private void attempt(String what, Runnable work) {
            try {
                work.run();
            } catch (RuntimeException e) {
                failures.merge(what, 1, Integer::sum);
                log.debug("Demo history: {} skipped: {}", what, e.getMessage());
            }
        }

        // ---------- Orders ----------

        private void takeOrders(LocalDate day) {
            int n = orderCount(day);
            Instant from = at(day, LocalTime.of(0, 0));
            Instant to = workday(day) ? (shift != null ? shift.at(0.8) : at(day, LocalTime.of(16, 0))) : at(day, LocalTime.of(20, 0));
            Instant sameDay = shift == null ? from : shift.at(0.42);
            List<Instant> times = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                times.add(from.plusMillis((long) (Math.pow(random.nextDouble(), 0.8) * Duration.between(from, to).toMillis())));
            }
            times.sort(Comparator.naturalOrder());
            List<UUID> batch = new ArrayList<>();
            Instant batchAt = null;
            for (Instant when : times) {
                if (shift != null && !when.isBefore(shift.cutoff())) {
                    continue;
                }
                Customer c = customer();
                LocalDate shipDate = shift != null && when.isBefore(sameDay) ? day : nextWorkday(day);
                List<OrderRequest.Line> lines = lines(c);
                OrderRequest request = new OrderRequest(null, c.name(), shipDate, c.priority(), lines, c.shipTo());
                boolean batched = c.batched() && shift != null && when.isBefore(sameDay);
                UUID[] made = new UUID[1];
                attempt("order", () -> timeline.at(when, Duration.ofSeconds(20), () -> {
                    var order = orders.create(request, !batched);
                    made[0] = order.id();
                    lines.forEach(l -> orderedToday.merge(l.itemId(), l.quantity(), Integer::sum));
                    if (batched) {
                        batch.add(order.id());
                    }
                    ready.put(order.id(), order.status().name().equals("ALLOCATED") ? when : null);
                    received.put(order.id(), when);
                }));
                // Now and then a customer calls it off soon after.
                if (made[0] != null && !batched && random.nextDouble() < 0.012
                        && (shift == null || when.plus(35, ChronoUnit.MINUTES).isBefore(shift.cutoff()))) {
                    attempt("cancellation", () -> timeline.at(when.plus(35, ChronoUnit.MINUTES), Duration.ofSeconds(30),
                            () -> orders.cancel(made[0])));
                }
                if (batched) {
                    batchAt = when;
                }
            }
            Instant allocatedAt = batchAt == null ? null : batchAt.plus(5, ChronoUnit.MINUTES);
            if (batch.size() >= 2) {
                attempt("batch allocation", () -> timeline.at(allocatedAt, Duration.ofSeconds(30),
                        () -> orders.allocateBatch(batch)));
            } else if (batch.size() == 1) {
                attempt("allocation", () -> timeline.at(allocatedAt, Duration.ofSeconds(20),
                        () -> orders.allocate(batch.getFirst())));
            }
            if (allocatedAt != null) {
                noteAllocated(allocatedAt);
            }
        }

        /** Orders that have all their stock now, and had not before, are ready to pick from {@code at}. */
        private void noteAllocated(Instant at) {
            db.query("SELECT id FROM outbound_orders WHERE status = 'ALLOCATED'", rs -> {
                UUID id = rs.getObject(1, UUID.class);
                if (ready.containsKey(id) && ready.get(id) == null) {
                    ready.put(id, at);
                }
            });
        }

        private int orderCount(LocalDate day) {
            double perDay = 12;
            double weekday = switch (day.getDayOfWeek()) {
                case MONDAY -> 1.3;
                case TUESDAY -> 1.1;
                case WEDNESDAY, THURSDAY -> 1.0;
                case FRIDAY -> 0.9;
                case SATURDAY -> 0.45;
                case SUNDAY -> 0.3;
            };
            double trend = 0.9 + 0.2 * ChronoUnit.DAYS.between(first, day) / Math.max(1, days);
            // The run-up to the holidays: from the week before Thanksgiving, busier still on Cyber Monday's week.
            LocalDate thanksgiving = LocalDate.of(day.getYear(), 11, 1).with(TemporalAdjusters.dayOfWeekInMonth(4, DayOfWeek.THURSDAY));
            double season = !day.isBefore(thanksgiving.minusDays(10)) && !day.isAfter(LocalDate.of(day.getYear(), 12, 22))
                    ? (!day.isBefore(thanksgiving.plusDays(4)) && !day.isAfter(thanksgiving.plusDays(8)) ? 1.5 : 1.3) : 1.0;
            double mean = perDay * weekday * trend * season;
            return Math.max(0, (int) Math.round(mean + random.nextGaussian() * Math.sqrt(mean)));
        }

        private Customer customer() {
            double r = random.nextDouble();
            for (Segment s : SEGMENTS) {
                if ((r -= s.share()) < 0) {
                    return s.customers().get(random.nextInt(s.customers().size()));
                }
            }
            return SEGMENTS.getFirst().customers().getFirst();
        }

        private List<OrderRequest.Line> lines(Customer c) {
            List<OrderRequest.Line> lines = new ArrayList<>();
            for (Want w : c.wants()) {
                if (random.nextDouble() < w.chance()) {
                    lines.add(new OrderRequest.Line(w.itemId(), w.min() + random.nextInt(w.max() - w.min() + 1), null));
                }
            }
            if (lines.isEmpty()) {
                Want w = c.wants().getFirst();
                lines.add(new OrderRequest.Line(w.itemId(), w.min(), null));
            }
            return lines;
        }

        /**
         * Orders short of stock get it once it is there, as the WMS does by itself: here only for orders already in by
         * then, as later ones are in the database too, though meant to come later.
         */
        private void allocateWaiting(Instant at) {
            List<UUID> waitingOrders = db.query("""
                    SELECT id FROM outbound_orders WHERE status IN ('BACKORDERED', 'PARTIALLY_ALLOCATED') ORDER BY priority, created_at""",
                    (rs, i) -> rs.getObject(1, UUID.class));
            for (UUID id : waitingOrders) {
                Instant in = received.get(id);
                if (in != null && in.isBefore(at)) {
                    attempt("waiting order", () -> timeline.at(at, Duration.ofSeconds(20), () -> orders.allocate(id)));
                }
            }
            noteAllocated(at);
        }

        // ---------- Buying and receiving ----------

        /** The buyer's morning look at stock: what runs low is ordered from its vendor. */
        private void buy(LocalDate day) {
            Map<String, Long> available = sums("""
                    SELECT it.item_id, SUM(i.quantity) FROM inventory i JOIN items it ON it.id = i.item_id
                    WHERE i.status = 'AVAILABLE' GROUP BY it.item_id""");
            Map<String, Long> allocated = sums("""
                    SELECT it.item_id, SUM(a.quantity) FROM allocations a JOIN inventory i ON i.id = a.inventory_id
                    JOIN items it ON it.id = i.item_id GROUP BY it.item_id""");
            Map<String, Long> coming = sums("""
                    SELECT it.item_id, SUM(l.expected_quantity - l.received_quantity) FROM asn_lines l JOIN asns a ON a.id = l.asn_id
                    JOIN items it ON it.id = l.item_id WHERE a.status IN ('EXPECTED', 'RECEIVING') GROUP BY it.item_id""");
            Map<String, Long> wanted = sums("""
                    SELECT it.item_id, SUM(l.ordered_quantity - l.allocated_quantity) FROM order_lines l
                    JOIN outbound_orders o ON o.id = l.order_id JOIN items it ON it.id = l.item_id
                    WHERE o.status NOT IN ('SHIPPED', 'CANCELLED') GROUP BY it.item_id""");
            Map<String, List<AsnRequest.Line>> byVendor = new LinkedHashMap<>();
            boolean opening = day.equals(first);
            for (Supply s : SUPPLY) {
                Deque<Integer> past = ordered.getOrDefault(s.itemId(), new ArrayDeque<>());
                double rate = past.size() < 5 ? nominal(s) : Math.max(nominal(s) * 0.4,
                        past.stream().mapToInt(Integer::intValue).sum() / (double) past.size());
                long projected = available.getOrDefault(s.itemId(), 0L) - allocated.getOrDefault(s.itemId(), 0L)
                        + coming.getOrDefault(s.itemId(), 0L) - wanted.getOrDefault(s.itemId(), 0L);
                if (projected < rate * (s.leadDays() + 6)) {
                    long quantity = Math.round(rate * (opening ? 20 : 14)) - Math.min(0, projected);
                    int lpns = (int) Math.max(1, Math.ceil((double) quantity / s.perLpn()));
                    for (int n = 0; n < lpns; n++) {
                        byVendor.computeIfAbsent(s.vendor(), v -> new ArrayList<>())
                                .add(new AsnRequest.Line(s.itemId(), s.perLpn(), null, null, null));
                    }
                }
            }
            Instant at = shift.start().minus(30, ChronoUnit.MINUTES);
            for (Map.Entry<String, List<AsnRequest.Line>> v : byVendor.entrySet()) {
                int lead = opening ? 0 : supply.values().stream().filter(s -> s.vendor().equals(v.getKey()))
                        .mapToInt(Supply::leadDays).max().orElse(3);
                LocalDate expected = day;
                for (int i = 0; i < lead; i++) {
                    expected = nextWorkday(expected);
                }
                // Most come on the day; some a day late, a few much later.
                double r = random.nextDouble();
                LocalDate arrives = opening || r < 0.86 ? expected : r < 0.97 ? nextWorkday(expected) : expected.plusDays(6 + random.nextInt(4));
                LocalDate due = expected;
                String reference = "PO-%s-%02d".formatted(day.format(DateTimeFormatter.ofPattern("yyMMdd")), byVendor.size() > 1
                        ? new ArrayList<>(byVendor.keySet()).indexOf(v.getKey()) + 1 : 1);
                Instant when = at;
                at = at.plus(4, ChronoUnit.MINUTES);
                attempt("ASN", () -> timeline.at(when, Duration.ofSeconds(30), () -> {
                    UUID id = asns.create(new AsnRequest(null, v.getKey(), reference, due, merge(v.getValue()))).id();
                    arrivals.put(id, arrives);
                }));
            }
        }

        private double nominal(Supply s) {
            return Math.max(2, s.perLpn() / 8.0);
        }

        /** One line an item, however many LPNs it comes on. */
        private List<AsnRequest.Line> merge(List<AsnRequest.Line> lines) {
            Map<String, Integer> total = new LinkedHashMap<>();
            lines.forEach(l -> total.merge(l.itemId(), l.quantity(), Integer::sum));
            return total.entrySet().stream().map(e -> new AsnRequest.Line(e.getKey(), e.getValue(), null, null, null)).toList();
        }

        private Map<String, Long> sums(String sql) {
            Map<String, Long> result = new HashMap<>();
            db.query(sql, rs -> {
                result.put(rs.getString(1), rs.getLong(2));
            });
            return result;
        }

        private void receive(LocalDate day) {
            record Due(UUID id, String vendor, UUID lineItem, String itemId, int remaining) {
            }
            List<UUID> arriving = arrivals.entrySet().stream().filter(e -> !e.getValue().isAfter(day)).map(Map.Entry::getKey)
                    .sorted().toList();
            List<Person> receivers = rota("RECV1", "RECV2");
            int dock = 0;
            for (UUID asnId : arriving) {
                List<Due> lines = db.query("""
                        SELECT a.id, a.vendor_name, l.id, it.item_id, l.expected_quantity - l.received_quantity
                        FROM asns a JOIN asn_lines l ON l.asn_id = a.id JOIN items it ON it.id = l.item_id
                        WHERE a.id = ? AND a.status IN ('EXPECTED', 'RECEIVING') ORDER BY l.line_number""",
                        (rs, i) -> new Due(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class), rs.getString(4),
                                rs.getInt(5)), asnId);
                if (lines.isEmpty()) {
                    arrivals.remove(asnId);
                    continue;
                }
                Person person = first(receivers);
                String door = RECEIVING[dock++ % RECEIVING.length];
                boolean all = true;
                Instant last = shift.start();
                for (Due line : lines) {
                    Supply s = supply.get(line.itemId());
                    int left = line.remaining();
                    while (left > 0) {
                        int quantity = Math.min(left, s.perLpn());
                        left -= quantity;
                        // Now and then the vendor sends a little less.
                        int sent = random.nextDouble() < 0.04 ? Math.max(1, (int) (quantity * (0.7 + random.nextDouble() * 0.25))) : quantity;
                        Duration length = minutes(4, 8);
                        Instant start = slot(person, shift.start().plus(5, ChronoUnit.MINUTES), length);
                        if (!done(start, length) || start.isAfter(shift.at(0.6))) {
                            all = false;
                            left = 0;
                            continue;
                        }
                        String lpnId = receiveLpn(asnId, door, person, s, sent, start, length);
                        if (lpnId != null) {
                            toPutAway.add(new PutJob(lpnId, start.plus(length)));
                            last = start.plus(length);
                        }
                    }
                    if (!all) {
                        break;
                    }
                }
                if (all) {
                    Instant at = last.plus(2, ChronoUnit.MINUTES);
                    if (done(at, Duration.ofMinutes(1))) {
                        attempt("ASN close", () -> timeline.at(at, Duration.ofMinutes(1), () -> receiving.close(person.id(), asnId, true)));
                        arrivals.remove(asnId);
                    }
                }
            }
        }

        private String receiveLpn(UUID asnId, String door, Person person, Supply s, int quantity, Instant start, Duration length) {
            Item item = itemsById.get(s.itemId());
            String[] made = new String[1];
            attempt("receipt", () -> timeline.at(start, length, () -> {
                String lpnId = receiving.checkLpn(asnId, door, null).lpnId();
                LocalDate day = shift.day();
                String lot = item.isLotControlled() ? s.code() + day.format(DateTimeFormatter.ofPattern("yyMMdd")) + (char) ('A' + random.nextInt(3)) : null;
                LocalDate expiry = item.isExpiryControlled() && item.getShelfLifeDays() != null
                        ? day.plusDays(item.getShelfLifeDays() - 10 - random.nextInt(30)) : null;
                List<String> serialNumbers = null;
                if (item.isSerialControlled()) {
                    serialNumbers = new ArrayList<>();
                    for (int n = 0; n < quantity; n++) {
                        serialNumbers.add("%s-%06d".formatted(s.code(), serials.merge(s.itemId(), 1, Integer::sum) + 100_000));
                    }
                }
                receiving.receive(person.id(), asnId, new ReceivingService.Receive(UUID.randomUUID(), door, lpnId,
                        types.get(s.lpnType()), s.itemId(), quantity, lot, expiry, serialNumbers, null, true));
                made[0] = lpnId;
            }));
            return made[0];
        }

        private void putAway() {
            List<Person> people = rota("PUT1", "PUT2");
            toPutAway.sort(Comparator.comparing(PutJob::ready));
            for (PutJob job : new ArrayList<>(toPutAway)) {
                Person person = first(people);
                Duration length = minutes(3, 7);
                Instant start = slot(person, job.ready().plus(5, ChronoUnit.MINUTES), length);
                if (!started(start) || start.isAfter(shift.at(0.95))) {
                    continue;
                }
                boolean whole = done(start, length);
                toPutAway.remove(job);
                attempt("put-away", () -> timeline.at(start, length, () -> {
                    PutawayState state = putaway.start(person.id(), job.lpnId(), false);
                    if (!whole || state.task() == null) {
                        return;
                    }
                    UUID taskId = state.task().id();
                    String to = state.task().directedLocation() == null ? null : state.task().directedLocation().locationId();
                    if (to == null) {
                        putaway.release(person.id(), taskId);
                        return;
                    }
                    try {
                        putaway.confirm(person.id(), taskId, new PutawayService.Confirm(to, null, null, null));
                    } catch (RuntimeException e) {
                        try {
                            putaway.confirm(person.id(), taskId, new PutawayService.Confirm(to, null, true, null));
                        } catch (RuntimeException again) {
                            putaway.release(person.id(), taskId);
                            throw again;
                        }
                    }
                }));
            }
        }

        private Instant lastPutAway() {
            return busy.entrySet().stream().filter(e -> List.of("PUT1", "PUT2").stream().map(crew::get)
                            .anyMatch(p -> p != null && p.id().equals(e.getKey())))
                    .map(Map.Entry::getValue).max(Comparator.naturalOrder()).orElse(shift.at(0.2));
        }

        // ---------- Replenishment ----------

        private void replenish(double run, double until) {
            Instant at = shift.at(run);
            if (!started(at)) {
                return;
            }
            attempt("replenishment run", () -> timeline.at(at, Duration.ofMinutes(1), replenishmentRun::all));
            List<UUID> open = db.query("SELECT id FROM replenishment_tasks WHERE status = 'OPEN' ORDER BY created_at",
                    (rs, i) -> rs.getObject(1, UUID.class));
            List<Person> people = rota("PUT2", "PUT1");
            Person person = people.getLast();
            for (UUID taskId : open) {
                Duration length = minutes(4, 9);
                Instant start = slot(person, at.plus(5, ChronoUnit.MINUTES), length);
                if (!started(start) || start.isAfter(shift.at(until))) {
                    return;
                }
                boolean whole = done(start, length);
                attempt("replenishment", () -> timeline.at(start, length, () -> {
                    DeviceState state = replenishment.start(person.id(), taskId);
                    var t = state.task();
                    if (!whole || t == null) {
                        return;
                    }
                    try {
                        replenishment.confirm(person.id(), t.id(), new ReplenishmentService.Confirm(t.movedQuantity(),
                                t.fromLocation().locationId(), t.fromLpn(), t.item().itemId(), t.quantity() - t.movedQuantity(), false,
                                t.toLocation().locationId(), true));
                    } catch (RuntimeException e) {
                        replenishment.release(person.id(), t.id());
                        throw e;
                    }
                }));
            }
            allocateWaiting(shift.at(until));
        }

        // ---------- Picking ----------

        private void pick(LocalDate day) {
            record Task(UUID id, String method, List<UUID> orders, int details, int units, int priority, LocalDate due) {
            }
            // Orders to ship today first; in the afternoon, those for the next working day too.
            LocalDate ahead = nextWorkday(day);
            Map<UUID, Task> tasks = new LinkedHashMap<>();
            Set<UUID> notReady = new HashSet<>();
            db.query("""
                    SELECT t.id, t.pick_method, d.order_id, d.quantity, o.priority, o.status, o.requested_ship_date
                    FROM pick_tasks t JOIN pick_task_details d ON d.pick_task_id = t.id JOIN outbound_orders o ON o.id = d.order_id
                    WHERE t.status = 'OPEN' ORDER BY t.task_number""", rs -> {
                UUID id = rs.getObject(1, UUID.class);
                UUID order = rs.getObject(3, UUID.class);
                LocalDate due = rs.getObject(7, LocalDate.class);
                if (!"ALLOCATED".equals(rs.getString(6)) || due == null || due.isAfter(ahead) || ready.get(order) == null) {
                    notReady.add(id);
                }
                Task t = tasks.get(id);
                List<UUID> orderIds = t == null ? new ArrayList<>() : new ArrayList<>(t.orders());
                if (!orderIds.contains(order)) {
                    orderIds.add(order);
                }
                tasks.put(id, new Task(id, rs.getString(2), orderIds, (t == null ? 0 : t.details()) + 1,
                        (t == null ? 0 : t.units()) + rs.getInt(4), Math.min(t == null ? 9 : t.priority(), rs.getInt(5)),
                        t == null || due != null && due.isAfter(t.due()) ? due : t.due()));
            });
            List<Task> todo = tasks.values().stream().filter(t -> !notReady.contains(t.id()))
                    .sorted(Comparator.comparing(Task::due).thenComparingInt(Task::priority).thenComparing(t -> readyOf(t.orders()))).toList();
            List<Person> pickers = rota("PICKER1", "PICKER2", "PICKER3", "PICKER4");
            List<String> totes = db.query("""
                    SELECT c.lpn_id FROM containers c JOIN container_types t ON t.id = c.container_type_id
                    WHERE t.container_type_id = 'TOTE-STD' AND c.status = 'AVAILABLE' ORDER BY c.lpn_id""", (rs, i) -> rs.getString(1));
            int tote = 0;
            for (Task t : todo) {
                Person person = first(pickers);
                Duration length = minutes(2 + 1.2 * t.details(), 5 + 1.8 * t.details());
                Instant earliest = max(readyOf(t.orders()).plus(10, ChronoUnit.MINUTES), shift.at(t.due().isAfter(day) ? 0.5 : 0.02));
                Instant start = slot(person, earliest, length);
                if (!started(start) || start.isAfter(shift.at(0.85))) {
                    continue;
                }
                boolean batch = "BATCH".equals(t.method()) && !totes.isEmpty();
                String lpnId = batch ? totes.get(tote++ % totes.size()) : "OB%07d".formatted(++lpn);
                String type = batch ? null : t.units() > 40 ? "CTN-L" : t.units() > 12 ? "CTN-M" : "CTN-S";
                String to = STATIONS[station++ % STATIONS.length];
                boolean whole = done(start, length);
                attempt("pick", () -> timeline.at(start, length, () -> {
                    PickingState state = picking.start(person.id(), lpnId, type == null ? null : types.get(type), false, null, t.id());
                    int picks = 0;
                    try {
                        while (state.step() == Step.PICK) {
                            if (!whole && picks > 0) {
                                return;
                            }
                            PickDirective p = state.pick();
                            state = picking.confirm(person.id(), new PickingService.Confirm(p.detailId(), p.pickedQuantity(), p.locationId(),
                                    p.fromLpnId(), p.item().itemId(), p.serialNumber(), p.remaining(), false));
                            picks++;
                        }
                    } catch (RuntimeException e) {
                        recoverPick(person);
                        throw e;
                    }
                    if (whole && state.step() == Step.DROP) {
                        picking.drop(person.id(), to);
                        toPack.add(new PackJob(lpnId, to, start.plus(length), t.units()));
                    }
                }));
            }
        }

        private Instant readyOf(List<UUID> orderIds) {
            return orderIds.stream().map(ready::get).filter(java.util.Objects::nonNull).max(Comparator.naturalOrder()).orElse(shift.start());
        }

        /** A pick that went wrong: what is left is closed short, so the picker is free again. */
        private void recoverPick(Person person) {
            try {
                PickingState state = picking.state(person.id());
                if (state.task() == null) {
                    return;
                }
                try {
                    picking.release(person.id());
                    return;
                } catch (RuntimeException e) {
                    // Something is picked already.
                }
                while (state.step() == Step.PICK) {
                    PickDirective p = state.pick();
                    state = picking.confirm(person.id(), new PickingService.Confirm(p.detailId(), p.pickedQuantity(), p.locationId(),
                            p.fromLpnId(), p.item().itemId(), p.serialNumber(), 0, true));
                }
                if (state.step() == Step.DROP) {
                    picking.drop(person.id(), STATIONS[0]);
                }
            } catch (RuntimeException e) {
                failures.merge("pick recovery", 1, Integer::sum);
            }
        }

        // ---------- Packing and shipping ----------

        private void pack() {
            List<Person> packers = rota("PACK1", "PACK2");
            toPack.sort(Comparator.comparing(PackJob::ready));
            for (PackJob job : new ArrayList<>(toPack)) {
                Person person = first(packers);
                Duration length = minutes(3 + job.units() / 25.0, 6 + job.units() / 15.0);
                Instant start = slot(person, job.ready().plus(3, ChronoUnit.MINUTES), length);
                if (!started(start) || start.isAfter(shift.at(0.97))) {
                    continue;
                }
                boolean whole = done(start, length);
                toPack.remove(job);
                attempt("pack", () -> timeline.at(start, length, () -> {
                    PackTaskView task = packing.start(person.id(), job.station(), job.lpnId(), false);
                    if (!whole) {
                        return;
                    }
                    if (task.canPackAsIs()) {
                        packing.packAsIs(person.id(), task.id(), weight(task.details(), null), WeightUom.LB);
                    } else {
                        for (var order : task.orders()) {
                            packOrder(person, task.id(), order.id());
                        }
                    }
                    for (var order : task.orders()) {
                        ship(order.id(), start.plus(length));
                    }
                }));
            }
        }

        private void packOrder(Person person, UUID taskId, UUID orderId) {
            PackTaskView view = packing.openCarton(person.id(), taskId, orderId, types.get("CTN-M"), null);
            UUID carton = view.cartons().stream().filter(c -> c.order().id().equals(orderId) && c.status().name().equals("OPEN"))
                    .map(CartonView::id).findFirst().orElseThrow();
            for (PackDetailView d : view.details()) {
                if (!d.order().id().equals(orderId) || d.remaining() <= 0) {
                    continue;
                }
                view = packing.get(taskId);
                packing.pack(person.id(), taskId, new PackingService.Pack(carton, view.packedQuantity(), d.item().itemId(),
                        d.serialNumber(), d.lotNumber(), d.remaining()));
            }
            view = packing.get(taskId);
            packing.closeCarton(person.id(), taskId, carton, weight(view.details(), orderId), WeightUom.LB);
        }

        private BigDecimal weight(List<PackDetailView> details, UUID orderId) {
            BigDecimal total = new BigDecimal("0.9");
            for (PackDetailView d : details) {
                if (orderId != null && !d.order().id().equals(orderId)) {
                    continue;
                }
                Item item = itemsById.get(d.item().itemId());
                BigDecimal each = item == null || item.getWeight() == null ? BigDecimal.ONE : item.getWeight();
                total = total.add(each.multiply(BigDecimal.valueOf(d.quantity())));
            }
            return total.setScale(1, RoundingMode.HALF_UP);
        }

        /** Chooses how a packed order goes: freight when it is big, else parcel, 2-day when it is urgent. */
        private void ship(UUID orderId, Instant packed) {
            for (ShipmentView s : shipping.forOrder(orderId)) {
                if (!s.status().name().equals("OPEN")) {
                    continue;
                }
                ShipmentView view = s;
                boolean freight = s.totalQuantity() > 90;
                if (s.service() == null) {
                    Integer priority = db.queryForObject("SELECT priority FROM outbound_orders WHERE id = ?", Integer.class, orderId);
                    String service = freight ? "DFREIGHT/LTL" : priority != null && priority <= 2 ? "DPARCEL/2DAY" : "DPARCEL/GROUND";
                    view = shipping.setService(s.id(), services.get(service), s.version());
                } else {
                    freight = s.service().serviceCode().equals("LTL");
                }
                if (!freight) {
                    for (CartonView c : view.cartons()) {
                        if (c.trackingNumber() == null) {
                            shipping.setTracking(s.id(), c.id(), "DP%010d".formatted(++tracking));
                        }
                    }
                }
                toLoad.add(new LoadJob(s.id(), freight ? "DFREIGHT" : "DPARCEL", packed));
            }
        }

        /** The carrier's pickup: everything packed for it by then is loaded and the trailer leaves. */
        private void load(String door, String carrier, double at) {
            Instant pickup = shift.at(at);
            Instant open = pickup.minus(45, ChronoUnit.MINUTES);
            List<LoadJob> going = toLoad.stream().filter(j -> j.carrier().equals(carrier) && j.ready().isBefore(pickup.minus(15, ChronoUnit.MINUTES)))
                    .toList();
            if (going.isEmpty() || !started(open)) {
                return;
            }
            Person loader = rota(shift.saturday() ? "PUT2" : "LOAD1").getFirst();
            UUID[] manifest = new UUID[1];
            attempt("manifest", () -> timeline.at(open, Duration.ofMinutes(1), () -> {
                shipping.openManifest(loader.id(), door, carriers.get(carrier));
                manifest[0] = db.queryForObject("SELECT m.id FROM manifests m JOIN locations l ON l.id = m.open_door_id WHERE l.location_id = ?",
                        UUID.class, door);
            }));
            if (manifest[0] == null) {
                return;
            }
            Instant next = open.plus(3, ChronoUnit.MINUTES);
            for (LoadJob job : going) {
                List<String> cartons = db.query("""
                        SELECT c.lpn_id FROM pack_cartons pc JOIN containers c ON c.id = pc.container_id
                        WHERE pc.shipment_id = ? AND pc.status = 'CLOSED' AND pc.loaded_at IS NULL""", (rs, i) -> rs.getString(1), job.shipmentId());
                for (String lpnId : cartons) {
                    Duration length = minutes(1, 2.5);
                    Instant start = next;
                    next = next.plus(length);
                    if (!done(start, length)) {
                        return;
                    }
                    attempt("load", () -> timeline.at(start, length, () -> shipping.load(loader.id(), manifest[0], lpnId)));
                }
                toLoad.remove(job);
            }
            Instant close = max(next, pickup.minus(5, ChronoUnit.MINUTES));
            if (done(close, Duration.ofMinutes(3))) {
                String trailer = (carrier.equals("DFREIGHT") ? "TRL" : "PKG") + "%05d".formatted(10_000 + random.nextInt(90_000));
                String seal = "SL%06d".formatted(random.nextInt(1_000_000));
                attempt("manifest close", () -> timeline.at(close, Duration.ofMinutes(3),
                        () -> shipping.close(loader.id(), manifest[0], trailer, seal, true)));
            }
        }

        // ---------- Inventory control ----------

        private record Stock(UUID id, String itemId, int quantity, String lot, String serial, String lpn) {
        }

        private List<Stock> stockAt(String locationId) {
            return db.query("""
                    SELECT i.id, it.item_id, i.quantity, i.lot_number, i.serial_number, c.lpn_id
                    FROM inventory i JOIN items it ON it.id = i.item_id
                    LEFT JOIN containers c ON c.id = i.container_id LEFT JOIN containers p ON p.id = c.parent_container_id
                    JOIN locations l ON l.id = COALESCE(i.location_id, c.current_location_id, p.current_location_id)
                    WHERE l.location_id = ?""", (rs, i) -> new Stock(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3),
                    rs.getString(4), rs.getString(5), rs.getString(6)), locationId);
        }

        /** Cycle counts on weekdays: planned in the morning, counted through the day, differences put right or reviewed. */
        private void count(LocalDate day) {
            if (shift.saturday()) {
                return;
            }
            Person planner = crew.get("SUPV1");
            Person counter = crew.get("COUNT1");
            List<String> places = db.query("""
                    SELECT DISTINCT l.location_id FROM inventory i
                    LEFT JOIN containers c ON c.id = i.container_id LEFT JOIN containers p ON p.id = c.parent_container_id
                    JOIN locations l ON l.id = COALESCE(i.location_id, c.current_location_id, p.current_location_id)
                    WHERE l.location_type = 'STORAGE' AND NOT EXISTS (
                        SELECT 1 FROM inventory s LEFT JOIN containers sc ON sc.id = s.container_id
                        LEFT JOIN containers sp ON sp.id = sc.parent_container_id
                        WHERE s.serial_number IS NOT NULL AND COALESCE(s.location_id, sc.current_location_id, sp.current_location_id) = l.id)
                    ORDER BY l.location_id""", (rs, i) -> rs.getString(1));
            if (places.isEmpty()) {
                return;
            }
            int n = 2 + random.nextInt(3);
            List<String> chosen = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                String place = places.get(random.nextInt(places.size()));
                if (!chosen.contains(place)) {
                    chosen.add(place);
                }
            }
            Instant planned = shift.at(0.08);
            if (!started(planned)) {
                return;
            }
            for (String place : chosen) {
                attempt("count plan", () -> timeline.at(planned, Duration.ofSeconds(40),
                        () -> counts.plan(planner.actor(), new CountService.Plan(place, null, null, null, null, null, false))));
            }
            for (String place : chosen) {
                Duration length = minutes(4, 9);
                Instant start = slot(counter, shift.at(0.15), length);
                if (!started(start) || start.isAfter(shift.at(0.7))) {
                    continue;
                }
                boolean whole = done(start, length);
                attempt("count", () -> timeline.at(start, length, () -> {
                    var state = counts.start(counter.actor(), place, false);
                    if (state.counting() == null) {
                        return;
                    }
                    UUID id = state.counting().id();
                    Map<String, int[]> found = new LinkedHashMap<>();
                    Map<String, Stock> of = new HashMap<>();
                    for (Stock s : stockAt(place)) {
                        String key = s.lpn() + "|" + s.itemId() + "|" + s.lot();
                        found.computeIfAbsent(key, k -> new int[1])[0] += s.quantity();
                        of.put(key, s);
                    }
                    double r = random.nextDouble();
                    int entered = 0;
                    for (Map.Entry<String, int[]> e : found.entrySet()) {
                        if (!whole && entered > 0) {
                            return;
                        }
                        int quantity = e.getValue()[0];
                        if (entered == 0 && r < 0.12) {
                            quantity = Math.max(1, quantity + (random.nextBoolean() ? 1 : -1) * (1 + random.nextInt(3)));
                        } else if (entered == 0 && r < 0.17 && quantity > 40) {
                            quantity -= 26 + random.nextInt(10);
                        }
                        Stock s = of.get(e.getKey());
                        counts.enter(counter.actor(), id, new CountService.Entry(UUID.randomUUID(), s.lpn(), s.itemId(), null, quantity,
                                s.lot(), null));
                        entered++;
                    }
                    if (whole) {
                        counts.finish(counter.actor(), id);
                    }
                }));
            }
        }

        /** Damage found on the shelves, now and then something not found, and once in a while a big one to approve. */
        private void adjust(LocalDate day) {
            if (shift.saturday() || random.nextDouble() > 0.55) {
                return;
            }
            Person who = crew.get("COUNT1");
            List<Object[]> candidates = db.query("""
                    SELECT i.id, i.quantity FROM inventory i JOIN items it ON it.id = i.item_id
                    WHERE i.status = 'AVAILABLE' AND i.serial_number IS NULL AND i.quantity >= 8
                      AND NOT EXISTS (SELECT 1 FROM allocations a WHERE a.inventory_id = i.id)
                      AND NOT EXISTS (SELECT 1 FROM replenishment_tasks r WHERE r.inventory_id = i.id AND r.status IN ('OPEN', 'IN_PROGRESS'))""",
                    (rs, i) -> new Object[] {rs.getObject(1, UUID.class), rs.getInt(2)});
            if (candidates.isEmpty()) {
                return;
            }
            Object[] pick = candidates.get(random.nextInt(candidates.size()));
            int quantity = (Integer) pick[1];
            double r = random.nextDouble();
            int change = r < 0.08 && quantity > 40 ? -(26 + random.nextInt(12)) : r < 0.2 ? 1 + random.nextInt(3) : -(1 + random.nextInt(3));
            UUID reason = change > 0 ? ADJUST_FOUND : r < 0.6 ? ADJUST_DAMAGED : ADJUST_LOST;
            String note = change > 0 ? "Found during a walk of the aisle" : reason == ADJUST_DAMAGED ? "Crushed packaging" : "Not found at the location";
            Duration length = minutes(2, 4);
            Instant start = slot(who, shift.at(0.3 + random.nextDouble() * 0.4), length);
            if (!done(start, length)) {
                return;
            }
            attempt("adjustment", () -> timeline.at(start, length, () -> {
                var a = adjustments.change(who.actor(), new AdjustmentService.Change((UUID) pick[0], quantity, quantity + change, reason, note));
                if (a.status().name().equals("PENDING")) {
                    toApprove.add(a.id());
                }
            }));
        }

        /** A lot put on hold for a quality check every couple of weeks, and let go a few days later. */
        private void hold(LocalDate day) {
            Person supervisor = crew.get("SUPV1");
            for (Map.Entry<String, LocalDate> h : new ArrayList<>(held.entrySet())) {
                Instant at = shift.at(0.35);
                if (!h.getValue().isAfter(day) && started(at)) {
                    String[] key = h.getKey().split("\\|");
                    List<UUID> ids = db.query("""
                            SELECT i.id FROM inventory i JOIN items it ON it.id = i.item_id
                            WHERE it.item_id = ? AND i.lot_number = ? AND i.status = 'ON_HOLD'""", (rs, i) -> rs.getObject(1, UUID.class), key[0], key[1]);
                    if (!ids.isEmpty()) {
                        attempt("release", () -> timeline.at(at, Duration.ofMinutes(2), () -> holds.release(supervisor.actor(),
                                new HoldService.Release(ids, HOLD_CHECKED, "Quality check passed"))));
                    }
                    held.remove(h.getKey());
                }
            }
            if (shift.saturday() || random.nextDouble() > 0.08) {
                return;
            }
            List<String[]> lots = db.query("""
                    SELECT it.item_id, i.lot_number FROM inventory i JOIN items it ON it.id = i.item_id
                    WHERE i.lot_number IS NOT NULL AND i.status = 'AVAILABLE'
                      AND NOT EXISTS (SELECT 1 FROM allocations a JOIN inventory x ON x.id = a.inventory_id
                                      WHERE x.item_id = i.item_id AND x.lot_number = i.lot_number)
                      AND NOT EXISTS (SELECT 1 FROM replenishment_tasks r JOIN inventory x ON x.id = r.inventory_id
                                      WHERE x.item_id = i.item_id AND x.lot_number = i.lot_number AND r.status IN ('OPEN', 'IN_PROGRESS'))
                    GROUP BY it.item_id, i.lot_number""",
                    (rs, i) -> new String[] {rs.getString(1), rs.getString(2)});
            if (lots.isEmpty()) {
                return;
            }
            String[] lot = lots.get(random.nextInt(lots.size()));
            Instant at = shift.at(0.25);
            if (!started(at)) {
                return;
            }
            attempt("hold", () -> timeline.at(at, Duration.ofMinutes(2), () -> {
                holds.hold(supervisor.actor(), new HoldService.Hold(new HoldService.Scope(null, null, lot[0], lot[1], null), false,
                        HOLD_QUALITY, "Vendor quality alert on lot " + lot[1]));
                held.put(lot[0] + "|" + lot[1], nextWorkday(nextWorkday(day)));
            }));
        }

        /** The supervisor goes through counts to review and adjustments to approve. */
        private void approve(LocalDate day) {
            Person supervisor = crew.get(shift.saturday() ? "SUPV2" : "SUPV1");
            Instant at = shift.at(0.8);
            if (!done(at, Duration.ofMinutes(10))) {
                return;
            }
            List<UUID> reviews = db.query("SELECT id FROM count_tasks WHERE status = 'REVIEW'", (rs, i) -> rs.getObject(1, UUID.class));
            for (UUID id : reviews) {
                attempt("count approval", () -> timeline.at(at, Duration.ofMinutes(3), () -> counts.approve(supervisor.actor(), id)));
            }
            while (!toApprove.isEmpty()) {
                UUID id = toApprove.poll();
                attempt("adjustment approval", () -> timeline.at(at.plus(4, ChronoUnit.MINUTES), Duration.ofMinutes(2),
                        () -> adjustments.approve(supervisor.actor(), id)));
            }
        }

        // ---------- Devices ----------

        private void signIn(LocalDate day) {
            Set<String> working = new HashSet<>();
            for (String[] p : CREW) {
                working.add(p[0]);
            }
            working.add("PICKER1");
            working.add("PICKER2");
            for (String code : working) {
                Person p = crew.get(code);
                if (p == null || code.startsWith("SUPV")) {
                    continue;
                }
                Instant at = shift.start().plus(random.nextInt(12), ChronoUnit.MINUTES);
                if (!started(at)) {
                    continue;
                }
                attempt("sign-in", () -> timeline.at(at, Duration.ofSeconds(10), () -> tokens.put(code, devices.signIn(code, pin).token())));
            }
        }

        private void signOut() {
            Instant at = shift.end().plus(10, ChronoUnit.MINUTES);
            tokens.values().forEach(token -> attempt("sign-out", () -> timeline.at(at, Duration.ofSeconds(10), () -> devices.signOut(token))));
            tokens.clear();
        }

        // ---------- Today ----------

        /**
         * Work under way right now in every area, whatever the hour: a truck half received with its pallets waiting for
         * put-away, picks and a pack started, a replenishment being done, counts planned, counted and waiting for review,
         * a big adjustment waiting for approval and a trailer being loaded.
         */
        private void underway() {
            shift = shiftOf(today, true);
            Instant now = shift.cutoff();
            Person receiver = crew.get("RECV1");
            Person putter = crew.get("PUT1");
            Person replenisher = crew.get("PUT2");
            Person supervisor = crew.get("SUPV1");
            Person counter = crew.get("COUNT1");

            // A truck from Sunrise Foods: two of its four pallets are in.
            UUID[] asn = new UUID[1];
            attempt("today's ASN", () -> timeline.at(now.minus(3, ChronoUnit.HOURS), Duration.ofSeconds(30), () -> asn[0] = asns.create(
                    new AsnRequest(null, "Sunrise Foods", "PO-%s-07".formatted(today.minusDays(2).format(DateTimeFormatter.ofPattern("yyMMdd"))),
                            today, List.of(new AsnRequest.Line("SKU-20002", 192, null, null, null),
                                    new AsnRequest.Line("SKU-20001", 192, null, null, null)))).id()));
            List<String> received = new ArrayList<>();
            if (asn[0] != null) {
                for (int n = 0; n < 2; n++) {
                    Instant start = now.minus(48 - n * 14L, ChronoUnit.MINUTES);
                    String lpnId = receiveLpn(asn[0], RECEIVING[0], receiver, supply.get("SKU-20002"), 96, start, Duration.ofMinutes(6));
                    if (lpnId != null) {
                        received.add(lpnId);
                    }
                }
            }
            if (!received.isEmpty()) {
                attempt("put-away under way", () -> timeline.at(now.minus(6, ChronoUnit.MINUTES), Duration.ofMinutes(1),
                        () -> putaway.start(putter.id(), received.getFirst(), false)));
            }

            // Orders that came in this last hour: some being picked, one being packed.
            List<UUID> fresh = new ArrayList<>();
            for (int n = 0; n < 5; n++) {
                Customer c = customer();
                Instant when = now.minus(70 - n * 12L, ChronoUnit.MINUTES);
                List<OrderRequest.Line> lines = lines(c);
                attempt("order", () -> timeline.at(when, Duration.ofSeconds(20), () -> {
                    var made = orders.create(new OrderRequest(null, c.name(), today, Math.min(c.priority(), 4), lines, c.shipTo()), true);
                    fresh.add(made.id());
                    ready.put(made.id(), when);
                }));
            }
            List<UUID> tasks = new ArrayList<>();
            for (UUID order : fresh) {
                tasks.addAll(db.query("""
                        SELECT DISTINCT t.id FROM pick_tasks t JOIN pick_task_details d ON d.pick_task_id = t.id
                        WHERE d.order_id = ? AND t.status = 'OPEN'""", (rs, i) -> rs.getObject(1, UUID.class), order));
            }
            String[] pickers = {"PICKER1", "PICKER2", "PICKER3"};
            for (int n = 0; n < Math.min(3, tasks.size()); n++) {
                Person picker = crew.get(pickers[n]);
                UUID taskId = tasks.get(n);
                boolean all = n == 0;
                String lpnId = "OB%07d".formatted(++lpn);
                Instant start = now.minus(all ? 35 : 7, ChronoUnit.MINUTES);
                attempt("pick under way", () -> timeline.at(start, Duration.ofMinutes(all ? 12 : 5), () -> {
                    if (picking.state(picker.id()).task() != null) {
                        return;
                    }
                    PickingState state = picking.start(picker.id(), lpnId, types.get("CTN-M"), false, null, taskId);
                    while (state.step() == Step.PICK) {
                        PickDirective p = state.pick();
                        state = picking.confirm(picker.id(), new PickingService.Confirm(p.detailId(), p.pickedQuantity(), p.locationId(),
                                p.fromLpnId(), p.item().itemId(), p.serialNumber(), p.remaining(), false));
                        if (!all) {
                            return;
                        }
                    }
                    picking.drop(picker.id(), STATIONS[1]);
                }));
                if (all) {
                    Person packer = crew.get("PACK1");
                    attempt("pack under way", () -> timeline.at(now.minus(4, ChronoUnit.MINUTES), Duration.ofMinutes(1),
                            () -> packing.start(packer.id(), STATIONS[1], lpnId, false)));
                }
            }

            // Replenishment.
            attempt("replenishment run", () -> timeline.at(now.minus(20, ChronoUnit.MINUTES), Duration.ofMinutes(1), replenishmentRun::all));
            List<UUID> open = db.query("SELECT id FROM replenishment_tasks WHERE status = 'OPEN' ORDER BY created_at",
                    (rs, i) -> rs.getObject(1, UUID.class));
            if (!open.isEmpty()) {
                attempt("replenishment under way", () -> timeline.at(now.minus(8, ChronoUnit.MINUTES), Duration.ofMinutes(1),
                        () -> replenishment.start(replenisher.id(), open.getFirst())));
            }

            // Counts: one waiting for review, one being counted, the rest to do.
            List<String> places = db.query("""
                    SELECT l.location_id FROM inventory i JOIN locations l ON l.id = i.location_id
                    WHERE l.location_type = 'STORAGE' AND i.serial_number IS NULL AND i.status = 'AVAILABLE' AND i.quantity > 40
                      AND NOT EXISTS (SELECT 1 FROM count_tasks t WHERE t.location_id = l.id AND t.status IN ('OPEN', 'COUNTING', 'RECOUNT', 'REVIEW'))
                      AND NOT EXISTS (SELECT 1 FROM inventory s WHERE s.location_id = l.id AND s.serial_number IS NOT NULL)
                    GROUP BY l.location_id ORDER BY l.location_id""", (rs, i) -> rs.getString(1));
            List<String> planned = new ArrayList<>();
            for (int n = 0; n < Math.min(5, places.size()); n++) {
                String place = places.get(n * places.size() / 5);
                attempt("count plan", () -> timeline.at(now.minus(90, ChronoUnit.MINUTES), Duration.ofSeconds(40), () -> {
                    counts.plan(supervisor.actor(), new CountService.Plan(place, null, null, null, null, null, false));
                    planned.add(place);
                }));
            }
            // One counted with a difference to review, one being counted; where a pick or move is under way, the next.
            for (int which = 0, next = 0; which < 2 && next < planned.size(); next++) {
                String place = planned.get(next);
                boolean review = which == 0;
                Instant start = now.minus(review ? 50 : 4, ChronoUnit.MINUTES);
                try {
                    timeline.at(start, Duration.ofMinutes(review ? 7 : 2), () -> {
                        UUID id = counts.start(counter.actor(), place, false).counting().id();
                        Stock s = stockAt(place).getFirst();
                        int counted = review ? Math.max(1, s.quantity() - 30) : s.quantity();
                        counts.enter(counter.actor(), id, new CountService.Entry(UUID.randomUUID(), s.lpn(), s.itemId(), null, counted, s.lot(), null));
                        if (review) {
                            counts.finish(counter.actor(), id);
                        }
                    });
                    which++;
                } catch (RuntimeException e) {
                    log.debug("Demo history: no count at {}: {}", place, e.getMessage());
                }
            }

            // A big write-off waiting for a second person.
            List<Object[]> big = db.query("""
                    SELECT i.id, i.quantity FROM inventory i WHERE i.status = 'AVAILABLE' AND i.serial_number IS NULL AND i.quantity > 60
                      AND NOT EXISTS (SELECT 1 FROM allocations a WHERE a.inventory_id = i.id)
                      AND NOT EXISTS (SELECT 1 FROM count_tasks t JOIN locations l ON l.id = t.location_id
                                      WHERE l.id = i.location_id AND t.status IN ('OPEN', 'COUNTING', 'REVIEW'))""",
                    (rs, i) -> new Object[] {rs.getObject(1, UUID.class), rs.getInt(2)});
            if (!big.isEmpty()) {
                Object[] r = big.getFirst();
                int quantity = (Integer) r[1];
                attempt("adjustment to approve", () -> timeline.at(now.minus(25, ChronoUnit.MINUTES), Duration.ofMinutes(2),
                        () -> adjustments.change(counter.actor(), new AdjustmentService.Change((UUID) r[0], quantity, quantity - 30, ADJUST_DAMAGED,
                                "Forklift damage, one layer crushed"))));
            }

            // The parcel trailer is being loaded.
            List<LoadJob> parcels = toLoad.stream().filter(j -> j.carrier().equals("DPARCEL")).limit(4).toList();
            if (!parcels.isEmpty()) {
                Person loader = crew.get("LOAD1");
                if (DemoHistoryLoader.this.count("SELECT COUNT(*) FROM manifests m JOIN locations l ON l.id = m.open_door_id WHERE l.location_id = ?", PARCEL_DOOR) == 0) {
                    attempt("loading under way", () -> timeline.at(now.minus(30, ChronoUnit.MINUTES), Duration.ofMinutes(1),
                            () -> shipping.openManifest(loader.id(), PARCEL_DOOR, carriers.get("DPARCEL"))));
                }
                UUID manifest = db.query("SELECT m.id FROM manifests m JOIN locations l ON l.id = m.open_door_id WHERE l.location_id = ?",
                        (rs, i) -> rs.getObject(1, UUID.class), PARCEL_DOOR).stream().findFirst().orElse(null);
                Instant at = now.minus(25, ChronoUnit.MINUTES);
                for (LoadJob job : parcels.subList(0, Math.max(1, parcels.size() - 1))) {
                    for (String lpnId : db.query("""
                            SELECT c.lpn_id FROM pack_cartons pc JOIN containers c ON c.id = pc.container_id
                            WHERE pc.shipment_id = ? AND pc.status = 'CLOSED' AND pc.loaded_at IS NULL""", (rs, i) -> rs.getString(1), job.shipmentId())) {
                        Instant when = at;
                        at = at.plus(3, ChronoUnit.MINUTES);
                        if (manifest != null) {
                            attempt("load", () -> timeline.at(when, Duration.ofMinutes(2), () -> shipping.load(loader.id(), manifest, lpnId)));
                        }
                    }
                }
            }
        }

        /** An ASN well past its date, so the late list has something on it. */
        private void leaveForToday() {
            underway();
            Instant at = at(today.minusDays(6), LocalTime.of(5, 40));
            LocalDate due = today.minusDays(2);
            attempt("late ASN", () -> timeline.at(at, Duration.ofSeconds(30), () -> asns.create(new AsnRequest(null, "Brightline Electronics",
                    "PO-%s-09".formatted(today.minusDays(6).format(DateTimeFormatter.ofPattern("yyMMdd"))), due,
                    List.of(new AsnRequest.Line("SKU-40002", 200, null, null, null), new AsnRequest.Line("SKU-40001", 30, null, null, null))))));
        }

        private static Instant max(Instant a, Instant b) {
            return a.isAfter(b) ? a : b;
        }
    }
}
