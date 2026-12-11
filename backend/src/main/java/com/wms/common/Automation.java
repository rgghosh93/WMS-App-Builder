package com.wms.common;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Whether the WMS's own background work (allocating waiting orders, planning replenishment) may run. It is paused only
 * while something does that work itself, step by step, such as making the demo history at start-up; once resumed, the
 * next regular run catches up on whatever was left.
 */
public final class Automation {

    private static final AtomicInteger PAUSED = new AtomicInteger();

    private Automation() {
    }

    public static boolean paused() {
        return PAUSED.get() > 0;
    }

    /** Does the work with background work paused. */
    public static <T> T pausedWhile(Supplier<T> work) {
        PAUSED.incrementAndGet();
        try {
            return work.get();
        } finally {
            PAUSED.decrementAndGet();
        }
    }
}
