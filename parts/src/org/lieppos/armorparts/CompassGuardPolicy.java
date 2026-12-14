// SPDX-License-Identifier: Apache-2.0
package org.lieppos.armorparts;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Pure magnetometer-calibration check (no Android types, host-tested).
 *
 * The sensor hub's own hard-iron calibration (mag_cali.json) can learn a wrong
 * offset when the phone is turned inside a strong local field (measured: about
 * 250 uT at the owner's desk, five times Earth's field) and then keeps it
 * everywhere. Here, still samples of the uncalibrated field are checked against
 * Earth's field at the current location: its strength and its dip below the
 * horizon. A correction is proposed only when an own fit matches Earth's field
 * closely while the hub's offset clearly does not.
 *
 * Units: uT, degrees. Field vectors are in the sensor frame; {@code down} is the
 * unit gravity direction (minus the normalised accelerometer reading).
 */
final class CompassGuardPolicy {
    static final int MIN_SAMPLES = 12;
    static final int MAX_SAMPLES = 48;
    /** Raw-field distance between kept samples; raw differences do not depend on the offset. */
    static final double MIN_SEPARATION_UT = 8;
    /** Orientation coverage needed for a well-conditioned fit. */
    static final double MIN_SPREAD_UT = 40;
    /** Own fit is trusted only this close to Earth's field (medians). */
    static final double FIT_MAX_FIELD_ERR_UT = 6;
    static final double FIT_MAX_DIP_ERR_DEG = 8;
    /** The hub's offset is called wrong at or above either of these (medians). */
    static final double HUB_BAD_FIELD_ERR_UT = 15;
    static final double HUB_BAD_DIP_ERR_DEG = 25;
    /** Smaller differences are left to the hub's own calibration. */
    static final double MIN_CORRECTION_UT = 20;
    /**
     * The phone's own hard-iron offset barely moves (measured spread ~20 uT over two
     * weeks). A fit farther than this from the offsets confirmed earlier describes a
     * temporary magnet moving with the phone (mount, case, magnetic plug), not the
     * phone: writing it made the compass wrong once the magnet was gone (2026-12-13,
     * fit 186 uT from the confirmed offset).
     */
    static final double MAX_FROM_REFERENCE_UT = 40;
    /** Confirmed offsets needed before any correction is written. */
    static final int MIN_REFERENCE_COUNT = 3;
    /** Confirmed offsets kept for the reference. */
    static final int MAX_REFERENCE_COUNT = 8;
    /** A hub offset is remembered as confirmed only this close to Earth's field. */
    static final double CONFIRM_MAX_FIELD_ERR_UT = 8;
    static final double CONFIRM_MAX_DIP_ERR_DEG = 15;

    /** Whether a HUB_OK result is clean enough to remember the hub offset as confirmed. */
    static boolean confirms(Result r) {
        return r.verdict == Verdict.HUB_OK && r.hub.field <= CONFIRM_MAX_FIELD_ERR_UT
                && r.hub.dip <= CONFIRM_MAX_DIP_ERR_DEG;
    }

    private CompassGuardPolicy() {}

    static final class Sample {
        final double[] field;
        final double[] down;

        Sample(double[] field, double[] down) {
            this.field = field.clone();
            this.down = down.clone();
        }
    }

    /** Median absolute errors of an offset against Earth's field. */
    static final class Errors {
        final double field;
        final double dip;

        Errors(double field, double dip) {
            this.field = field;
            this.dip = dip;
        }

        @Override public String toString() {
            return String.format(java.util.Locale.ROOT, "%.1f uT / %.1f deg", field, dip);
        }
    }

    enum Verdict {
        /** Not enough still, varied samples yet. */
        WAIT,
        /** The hub's offset matches Earth's field, or the difference is small. */
        HUB_OK,
        /** The field here does not look like Earth's field (desk, building): do nothing. */
        UNTRUSTED,
        /**
         * The hub's offset is wrong and a fit matches Earth's field, but the fit is not
         * plausible for this phone (no confirmed reference yet, or too far from it).
         */
        IMPLAUSIBLE,
        /** The hub's offset is wrong and the own fit is good: write {@link Result#bias}. */
        CORRECT
    }

    static final class Result {
        final Verdict verdict;
        final double[] bias;
        final Errors hub;
        final Errors fit;

        Result(Verdict verdict, double[] bias, Errors hub, Errors fit) {
            this.verdict = verdict;
            this.bias = bias;
            this.hub = hub;
            this.fit = fit;
        }
    }

    /** Keeps the sample if it is far enough from every kept one; drops the oldest beyond the cap. */
    static boolean add(List<Sample> samples, Sample sample) {
        for (Sample s : samples) {
            if (distance(s.field, sample.field) < MIN_SEPARATION_UT) return false;
        }
        samples.add(sample);
        if (samples.size() > MAX_SAMPLES) samples.remove(0);
        return true;
    }

    static double spread(List<Sample> samples) {
        double max = 0;
        for (int i = 0; i < samples.size(); i++) {
            for (int j = i + 1; j < samples.size(); j++) {
                max = Math.max(max, distance(samples.get(i).field, samples.get(j).field));
            }
        }
        return max;
    }

    static Errors errors(List<Sample> samples, double[] bias, double strength, double inclination) {
        int n = samples.size();
        double[] f = new double[n];
        double[] d = new double[n];
        for (int i = 0; i < n; i++) {
            Sample s = samples.get(i);
            double[] v = sub(s.field, bias);
            double norm = norm(v);
            f[i] = Math.abs(norm - strength);
            d[i] = Math.abs(Math.toDegrees(Math.asin(clamp(dot(v, s.down) / norm))) - inclination);
        }
        return new Errors(median(f), median(d));
    }

    /**
     * Component-wise median of the confirmed offsets, or null with fewer than
     * {@link #MIN_REFERENCE_COUNT}.
     */
    static double[] reference(List<double[]> confirmed) {
        if (confirmed == null || confirmed.size() < MIN_REFERENCE_COUNT) return null;
        double[] r = new double[3];
        for (int k = 0; k < 3; k++) {
            double[] c = new double[confirmed.size()];
            for (int i = 0; i < c.length; i++) c[i] = confirmed.get(i)[k];
            r[k] = median(c);
        }
        return r;
    }

    /** Adds a confirmed offset, keeping the newest {@link #MAX_REFERENCE_COUNT}. */
    static void confirm(List<double[]> confirmed, double[] bias) {
        confirmed.add(bias.clone());
        while (confirmed.size() > MAX_REFERENCE_COUNT) confirmed.remove(0);
    }

    static Result evaluate(List<Sample> samples, double[] hubBias, double strength,
            double inclination, double[] reference) {
        if (samples.size() < MIN_SAMPLES || spread(samples) < MIN_SPREAD_UT) {
            return new Result(Verdict.WAIT, null, null, null);
        }
        Errors hub = errors(samples, hubBias, strength, inclination);
        double[] fromMean = fit(samples, mean(samples), strength, inclination);
        double[] fromHub = fit(samples, hubBias, strength, inclination);
        Errors a = errors(samples, fromMean, strength, inclination);
        Errors b = errors(samples, fromHub, strength, inclination);
        boolean useMean = a.field + a.dip <= b.field + b.dip;
        double[] bias = useMean ? fromMean : fromHub;
        Errors fit = useMean ? a : b;

        boolean fitGood = fit.field <= FIT_MAX_FIELD_ERR_UT && fit.dip <= FIT_MAX_DIP_ERR_DEG;
        boolean hubBad = hub.field >= HUB_BAD_FIELD_ERR_UT || hub.dip >= HUB_BAD_DIP_ERR_DEG;
        if (fitGood && hubBad && distance(bias, hubBias) >= MIN_CORRECTION_UT) {
            if (reference == null || distance(bias, reference) > MAX_FROM_REFERENCE_UT) {
                return new Result(Verdict.IMPLAUSIBLE, bias, hub, fit);
            }
            return new Result(Verdict.CORRECT, bias, hub, fit);
        }
        if (!hubBad) return new Result(Verdict.HUB_OK, null, hub, fit);
        return new Result(Verdict.UNTRUSTED, null, hub, fit);
    }

    /**
     * Robust Gauss-Newton fit of the offset b so that every |m - b| equals Earth's field
     * strength and its angle below the horizon equals the inclination.
     */
    static double[] fit(List<Sample> samples, double[] start, double strength,
            double inclination) {
        double[] b = start.clone();
        double incl = Math.toRadians(inclination);
        for (int iter = 0; iter < 30; iter++) {
            double[][] jtj = new double[3][3];
            double[] jtr = new double[3];
            for (Sample s : samples) {
                double[] v = sub(s.field, b);
                double nv = norm(v);
                if (nv < 1e-6) continue;
                double sin = Math.max(-0.999, Math.min(0.999, dot(v, s.down) / nv));
                double cos = Math.sqrt(1 - sin * sin);
                // Field-strength row: r = |v| - F, dr/db = -v / |v|.
                double r1 = nv - strength;
                double[] j1 = new double[3];
                // Dip row (scaled to uT): r = F (asin(v.d/|v|) - I).
                double r2 = strength * (Math.asin(sin) - incl);
                double[] j2 = new double[3];
                for (int k = 0; k < 3; k++) {
                    j1[k] = -v[k] / nv;
                    j2[k] = strength * ((-s.down[k] + sin * v[k] / nv) / nv) / cos;
                }
                accumulate(jtj, jtr, j1, r1, weight(r1));
                accumulate(jtj, jtr, j2, r2, weight(r2));
            }
            double[] step = solve(jtj, new double[] {-jtr[0], -jtr[1], -jtr[2]});
            if (step == null) break;
            for (int k = 0; k < 3; k++) b[k] += step[k];
            if (norm(step) < 0.01) break;
        }
        return b;
    }

    /** Huber-like down-weighting of residuals beyond 8 uT (motion, local disturbances). */
    private static double weight(double r) {
        double w = 1 / Math.max(1, Math.abs(r) / 8);
        return w * w;
    }

    private static void accumulate(double[][] jtj, double[] jtr, double[] j, double r, double w) {
        for (int a = 0; a < 3; a++) {
            jtr[a] += w * j[a] * r;
            for (int c = 0; c < 3; c++) jtj[a][c] += w * j[a] * j[c];
        }
    }

    /** 3x3 Gaussian elimination with partial pivoting; null if singular. */
    static double[] solve(double[][] a, double[] y) {
        double[][] m = new double[3][4];
        for (int i = 0; i < 3; i++) {
            System.arraycopy(a[i], 0, m[i], 0, 3);
            m[i][3] = y[i];
        }
        for (int col = 0; col < 3; col++) {
            int pivot = col;
            for (int r = col + 1; r < 3; r++) {
                if (Math.abs(m[r][col]) > Math.abs(m[pivot][col])) pivot = r;
            }
            if (Math.abs(m[pivot][col]) < 1e-12) return null;
            double[] t = m[col];
            m[col] = m[pivot];
            m[pivot] = t;
            for (int r = 0; r < 3; r++) {
                if (r == col) continue;
                double f = m[r][col] / m[col][col];
                for (int c = col; c < 4; c++) m[r][c] -= f * m[col][c];
            }
        }
        return new double[] {m[0][3] / m[0][0], m[1][3] / m[1][1], m[2][3] / m[2][2]};
    }

    static double[] mean(List<Sample> samples) {
        double[] m = new double[3];
        for (Sample s : samples) for (int k = 0; k < 3; k++) m[k] += s.field[k];
        for (int k = 0; k < 3; k++) m[k] /= samples.size();
        return m;
    }

    static double median(double[] values) {
        double[] v = values.clone();
        Arrays.sort(v);
        int n = v.length;
        if (n == 0) return Double.NaN;
        return n % 2 == 1 ? v[n / 2] : (v[n / 2 - 1] + v[n / 2]) / 2;
    }

    static double distance(double[] a, double[] b) {
        return norm(sub(a, b));
    }

    private static double[] sub(double[] a, double[] b) {
        return new double[] {a[0] - b[0], a[1] - b[1], a[2] - b[2]};
    }

    private static double dot(double[] a, double[] b) {
        return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
    }

    private static double norm(double[] a) {
        return Math.sqrt(dot(a, a));
    }

    private static double clamp(double x) {
        return Math.max(-1, Math.min(1, x));
    }

    /** Copy of a sample list (callers keep collecting while one is evaluated). */
    static List<Sample> copy(List<Sample> samples) {
        return new ArrayList<>(samples);
    }
}
