/* SPDX-License-Identifier: Apache-2.0 */
package org.lieppos.armorparts;

/**
 * One chop while F1 is held: the total acceleration (gravity included) rises above
 * about 2 g for two consecutive samples, or a single sample above about 2.8 g.
 * Holding the phone, turning the wrist or walking stays near 1-1.5 g; measured
 * chops on this phone peak at 5-7 g. Pressing F1 itself is ignored for a short
 * settle time after arming.
 */
final class ChopDetector {
    private static final long SETTLE_NS = 120_000_000L;
    private static final float HIT = 20f, STRONG = 27.5f;  // m/s^2

    private long armedAt = -1;
    private int hits;
    private boolean fired;

    /** Arm at the first sample timestamp at or after {@code nowNs}. */
    void arm(long nowNs) {
        armedAt = nowNs + SETTLE_NS;
        hits = 0;
        fired = false;
    }

    /** @return true exactly once per arm, on the sample that completes a chop. */
    boolean sample(long tNs, float x, float y, float z) {
        if (fired || armedAt < 0 || tNs < armedAt) return false;
        if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) return false;
        float mag = (float) Math.sqrt(x * x + y * y + z * z);
        hits = mag >= HIT ? hits + 1 : 0;
        if (hits >= 2 || mag >= STRONG) {
            fired = true;
            return true;
        }
        return false;
    }
}
