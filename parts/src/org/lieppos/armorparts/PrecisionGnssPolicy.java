// SPDX-License-Identifier: Apache-2.0
package org.lieppos.armorparts;

/**
 * Pure decision logic for automatic Precision GNSS (no Android types, host-tested).
 *
 * Full tracking follows other apps' real GPS demand: the merged GPS provider request.
 * ArmorParts never requests location itself, and its measurement request is merged by a
 * different multiplexer, so its own boost can never keep the GPS provider request alive.
 */
final class PrecisionGnssPolicy {
    /**
     * Same value as GnssLocationProvider.GPS_POLLING_THRESHOLD_INTERVAL. Slower requests let
     * the framework hibernate the engine between fixes; full tracking would defeat that.
     */
    static final long MAX_INTERVAL_MS = 10_000;
    /** GnssLocationProvider.MIN_BATCH_INTERVAL_MS. */
    static final long MIN_BATCH_INTERVAL_MS = 1_000;
    /** Short re-registrations (screen rotation, app restarts) must not toggle the HAL. */
    static final long STOP_GRACE_MS = 10_000;

    private PrecisionGnssPolicy() {}

    /** Whether the GPS provider request is fast, continuous navigation-class demand. */
    static boolean demand(boolean active, long intervalMs, boolean lowPower, long maxUpdateDelayMs) {
        if (!active || lowPower || intervalMs < 0 || intervalMs > MAX_INTERVAL_MS) return false;
        // The framework batches (engine off between deliveries) when
        // maxUpdateDelay / 2 >= max(interval, MIN_BATCH_INTERVAL_MS); never boost those.
        return maxUpdateDelayMs / 2 < Math.max(intervalMs, MIN_BATCH_INTERVAL_MS);
    }

    enum Action { NONE, START, STOP, SCHEDULE_STOP }

    /** Start immediately; stop after a grace period unless the stop must be immediate. */
    static final class Tracker {
        private boolean boosting;
        private long stopAt = -1;

        boolean boosting() { return boosting; }
        long stopAt() { return stopAt; }

        Action update(boolean want, boolean immediate, long now) {
            if (want) {
                stopAt = -1;
                if (boosting) return Action.NONE;
                boosting = true;
                return Action.START;
            }
            if (!boosting) {
                stopAt = -1;
                return Action.NONE;
            }
            if (immediate || (stopAt >= 0 && now >= stopAt)) {
                boosting = false;
                stopAt = -1;
                return Action.STOP;
            }
            if (stopAt >= 0) return Action.NONE;
            stopAt = now + STOP_GRACE_MS;
            return Action.SCHEDULE_STOP;
        }

        /** The request could not be registered: nothing is held. */
        void startFailed() {
            boosting = false;
            stopAt = -1;
        }
    }
}
