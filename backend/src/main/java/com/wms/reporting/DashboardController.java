package com.wms.reporting;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The operational dashboards, for anyone on the desktop, in the facility they are working in. */
@RestController
@RequestMapping("/api/dashboards")
public class DashboardController {

    private final DashboardService service;

    public DashboardController(DashboardService service) {
        this.service = service;
    }

    /** Which dashboards there are, in the order they are shown. */
    public record Listed(String id, String title) {
    }

    @GetMapping
    public List<Listed> list() {
        return List.of(new Listed("inbound", "Inbound"), new Listed("outbound", "Outbound"),
                new Listed("inventory", "Inventory Control"), new Listed("replenishment", "Replenishment"));
    }

    /** @param days how many days the day-by-day charts cover: 14, 30 or 90 */
    @GetMapping("/{id}")
    public Dashboard dashboard(@PathVariable String id, @RequestParam(defaultValue = "14") int days) {
        return service.dashboard(id, days);
    }
}
