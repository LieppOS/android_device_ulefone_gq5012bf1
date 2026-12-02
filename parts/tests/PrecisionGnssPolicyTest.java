// SPDX-License-Identifier: Apache-2.0
package org.lieppos.armorparts;

import org.lieppos.armorparts.PrecisionGnssPolicy.Action;
import org.lieppos.armorparts.PrecisionGnssPolicy.Tracker;

/** Host test: javac/java, no Android runtime. */
public final class PrecisionGnssPolicyTest {
    private static int checks;
    private static void check(boolean ok, String what) {
        checks++;
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        // Demand classification.
        check(PrecisionGnssPolicy.demand(true, 1000, false, 0), "1 s navigation request");
        check(PrecisionGnssPolicy.demand(true, 0, false, 0), "fastest request");
        check(PrecisionGnssPolicy.demand(true, 10_000, false, 0), "threshold inclusive");
        check(!PrecisionGnssPolicy.demand(true, 10_001, false, 0), "slower than threshold: framework duty-cycles");
        check(!PrecisionGnssPolicy.demand(true, 15 * 60_000, false, 0), "background weather-style request");
        check(!PrecisionGnssPolicy.demand(false, 1000, false, 0), "inactive/EMPTY request");
        check(!PrecisionGnssPolicy.demand(true, 1000, true, 0), "low-power request");
        check(!PrecisionGnssPolicy.demand(true, -1, false, 0), "invalid interval");
        check(PrecisionGnssPolicy.demand(true, 1000, false, 1999), "small delay is not batching");
        check(!PrecisionGnssPolicy.demand(true, 1000, false, 2000), "batched at framework boundary");
        check(!PrecisionGnssPolicy.demand(true, 0, false, 2000), "batched uses 1 s minimum interval");
        check(!PrecisionGnssPolicy.demand(true, 5000, false, Long.MAX_VALUE), "max delay batched");

        // Tracker: start immediately, stop after grace, cancel on return.
        Tracker t = new Tracker();
        check(!t.boosting() && t.stopAt() == -1, "default off");
        check(t.update(false, false, 0) == Action.NONE && !t.boosting(), "no demand, nothing");
        check(t.update(true, false, 100) == Action.START && t.boosting(), "start on demand");
        check(t.update(true, false, 200) == Action.NONE, "no duplicate start");
        check(t.update(false, false, 1000) == Action.SCHEDULE_STOP, "grace scheduled");
        check(t.stopAt() == 1000 + PrecisionGnssPolicy.STOP_GRACE_MS && t.boosting(), "still boosting in grace");
        check(t.update(false, false, 5000) == Action.NONE && t.boosting(), "grace not extended or ended early");
        check(t.stopAt() == 11_000, "grace deadline unchanged");
        check(t.update(true, false, 6000) == Action.NONE && t.stopAt() == -1 && t.boosting(),
                "returning demand cancels stop without restart");
        check(t.update(false, false, 7000) == Action.SCHEDULE_STOP && t.stopAt() == 17_000, "new grace");
        check(t.update(false, false, 16_999) == Action.NONE, "before deadline");
        check(t.update(false, false, 17_000) == Action.STOP && !t.boosting() && t.stopAt() == -1, "stops at deadline");
        check(t.update(false, false, 30_000) == Action.NONE, "stays off");

        // Immediate stops: disabled by user / Location off.
        t = new Tracker();
        t.update(true, false, 0);
        check(t.update(false, true, 1) == Action.STOP && !t.boosting(), "immediate stop");
        t.update(true, false, 2);
        t.update(false, false, 3);
        check(t.update(false, true, 4) == Action.STOP && t.stopAt() == -1, "immediate stop during grace");
        check(t.update(false, true, 5) == Action.NONE, "immediate stop when already off");

        // Registration failure holds nothing and retries on the next demand change.
        t = new Tracker();
        check(t.update(true, false, 0) == Action.START, "attempt");
        t.startFailed();
        check(!t.boosting() && t.stopAt() == -1, "failure leaves off");
        check(t.update(false, false, 1) == Action.NONE, "no stop needed after failure");
        check(t.update(true, false, 2) == Action.START, "retry on next demand");

        System.out.println("PrecisionGnssPolicyTest: " + checks + " checks passed");
    }
}
