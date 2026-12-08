package com.wms.marketplace;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * The marketplace: a site of its own, apart from any WMS, where R&D sees the change requests of every customer
 * environment and their final summaries. It reads each environment's marketplace feed with the key that environment was
 * given, and keeps what it read.
 */
@SpringBootApplication
@EnableScheduling
public class MarketplaceApplication {

    public static void main(String[] args) {
        SpringApplication.run(MarketplaceApplication.class, args);
    }
}
