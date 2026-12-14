// SPDX-License-Identifier: Apache-2.0
package org.lieppos.armorparts;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Host tests of the compass calibration check. The fixtures are real GQ5012BF1
 * recordings (tests/compass/*.txt). Run from parts/:
 *   javac -d /tmp/cg src/org/lieppos/armorparts/CompassGuardPolicy.java tests/CompassGuardPolicyTest.java
 *   java -cp /tmp/cg org.lieppos.armorparts.CompassGuardPolicyTest tests/compass
 */
public final class CompassGuardPolicyTest {
    // Lithuania, roughly what android.hardware.GeomagneticField reports there.
    private static final double F = 51.5;
    private static final double I = 71.0;
    // This phone's offsets confirmed in clean places (2026-12-03 gyro fit, 12-09 and
    // 12-14 hub calibrations); their median is the plausibility reference.
    private static final List<double[]> CONFIRMED = new ArrayList<>(List.of(
            new double[] {-88, -226, -28}, new double[] {-97.2, -226.7, -43.1},
            new double[] {-87.5, -236.7, -39.8}));
    private static final double[] REF = CompassGuardPolicy.reference(CONFIRMED);
    private static int checks;

    private static void check(boolean condition, String message) {
        ++checks;
        if (!condition) throw new AssertionError(message);
    }

    private static final class Fixture {
        double[] hub;
        final List<CompassGuardPolicy.Sample> samples = new ArrayList<>();
    }

    private static Fixture load(Path dir, String name) throws IOException {
        Fixture f = new Fixture();
        for (String line : Files.readAllLines(dir.resolve(name + ".txt"))) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] p = line.split("\\s+");
            if (p[0].equals("hub")) {
                f.hub = new double[] {Double.parseDouble(p[1]), Double.parseDouble(p[2]),
                        Double.parseDouble(p[3])};
                continue;
            }
            double[] v = new double[6];
            for (int i = 0; i < 6; i++) v[i] = Double.parseDouble(p[i]);
            CompassGuardPolicy.add(f.samples, new CompassGuardPolicy.Sample(
                    new double[] {v[0], v[1], v[2]}, new double[] {v[3], v[4], v[5]}));
        }
        return f;
    }

    public static void main(String[] args) throws IOException {
        Path dir = Paths.get(args.length > 0 ? args[0] : "tests/compass");

        // Wrong hub offset (learned at the desk), clean room: correct it, close to the
        // independent gyro-consistency measurement (-88, -226, -28) of the same recording.
        Fixture bad = load(dir, "bad-hub-room");
        CompassGuardPolicy.Result r = CompassGuardPolicy.evaluate(bad.samples, bad.hub, F, I, REF);
        check(r.verdict == CompassGuardPolicy.Verdict.CORRECT, "bad hub: " + r.verdict);
        check(CompassGuardPolicy.distance(r.bias, new double[] {-88, -226, -28}) < 5,
                "bad hub: fit far from the gyro truth: " + java.util.Arrays.toString(r.bias));
        check(r.fit.field < 4 && r.fit.dip < 6, "bad hub: fit errors " + r.fit);
        check(r.hub.field > 30, "bad hub: hub errors " + r.hub);

        // No confirmed offset yet, or a reference far away: never write.
        r = CompassGuardPolicy.evaluate(bad.samples, bad.hub, F, I, null);
        check(r.verdict == CompassGuardPolicy.Verdict.IMPLAUSIBLE, "bad hub, no reference: " + r.verdict);
        r = CompassGuardPolicy.evaluate(bad.samples, bad.hub, F, I, new double[] {55.8, -119.9, -3.6});
        check(r.verdict == CompassGuardPolicy.Verdict.IMPLAUSIBLE, "bad hub, far reference: " + r.verdict);

        // Same samples with a plausible location error (strength and dip off a little).
        for (double[] fi : new double[][] {{50.0, 69.0}, {53.0, 73.0}}) {
            CompassGuardPolicy.Result s = CompassGuardPolicy.evaluate(bad.samples, bad.hub, fi[0], fi[1], REF);
            check(s.verdict == CompassGuardPolicy.Verdict.CORRECT, "bad hub, model " + fi[0] + "/" + fi[1]);
        }

        // reference(): needs MIN_REFERENCE_COUNT entries, component-wise median, capped list.
        check(CompassGuardPolicy.reference(CONFIRMED.subList(0, 2)) == null, "reference needs 3");
        check(CompassGuardPolicy.distance(REF, new double[] {-88, -226.7, -39.8}) < 1e-9,
                "reference median " + java.util.Arrays.toString(REF));
        List<double[]> capped = new ArrayList<>();
        for (int i = 0; i < 20; i++) CompassGuardPolicy.confirm(capped, new double[] {i, 0, 0});
        check(capped.size() == CompassGuardPolicy.MAX_REFERENCE_COUNT && capped.get(0)[0] == 12, "confirm cap");

        // Correct hub offset: leave it alone.
        Fixture good = load(dir, "good-hub-room");
        r = CompassGuardPolicy.evaluate(good.samples, good.hub, F, I, REF);
        check(r.verdict == CompassGuardPolicy.Verdict.HUB_OK, "good hub: " + r.verdict + " " + r.hub);
        check(CompassGuardPolicy.confirms(r), "good hub must be remembered as confirmed: " + r.hub);

        // Turned at the desk (strong local field): never write anything there,
        // whichever offset the hub holds.
        Fixture desk = load(dir, "desk");
        r = CompassGuardPolicy.evaluate(desk.samples, desk.hub, F, I, REF);
        check(r.verdict != CompassGuardPolicy.Verdict.CORRECT, "desk: " + r.verdict);
        r = CompassGuardPolicy.evaluate(desk.samples, good.hub, F, I, REF);
        check(r.verdict != CompassGuardPolicy.Verdict.CORRECT, "desk, good hub: " + r.verdict);

        // Too few or too similar samples: wait.
        List<CompassGuardPolicy.Sample> few = new ArrayList<>(bad.samples.subList(0, 8));
        check(CompassGuardPolicy.evaluate(few, bad.hub, F, I, REF).verdict
                == CompassGuardPolicy.Verdict.WAIT, "few samples must wait");
        List<CompassGuardPolicy.Sample> still = new ArrayList<>();
        Random rnd = new Random(1);
        CompassGuardPolicy.Sample first = bad.samples.get(0);
        for (int i = 0; i < 30; i++) {
            double[] m = first.field.clone();
            for (int k = 0; k < 3; k++) m[k] += rnd.nextGaussian() * 6;
            still.add(new CompassGuardPolicy.Sample(m, first.down));
        }
        check(CompassGuardPolicy.evaluate(still, bad.hub, F, I, REF).verdict
                == CompassGuardPolicy.Verdict.WAIT, "one orientation must wait");

        // add(): near-duplicates are skipped, the list is capped.
        List<CompassGuardPolicy.Sample> list = new ArrayList<>();
        double[] down = {0, 0, -1};
        check(CompassGuardPolicy.add(list, new CompassGuardPolicy.Sample(new double[] {0, 0, 0}, down)), "add first");
        check(!CompassGuardPolicy.add(list, new CompassGuardPolicy.Sample(new double[] {3, 0, 0}, down)), "skip near");
        for (int i = 1; i <= 60; i++) {
            CompassGuardPolicy.add(list, new CompassGuardPolicy.Sample(new double[] {10.0 * i, 0, 0}, down));
        }
        check(list.size() == CompassGuardPolicy.MAX_SAMPLES, "cap " + list.size());

        // Synthetic: ideal Earth field around a known offset is recovered exactly.
        double[] truth = {-120, -200, -40};
        List<CompassGuardPolicy.Sample> synth = new ArrayList<>();
        double incl = Math.toRadians(I);
        for (int i = 0; i < 40; i++) {
            // Random phone attitude: world field (north, down) rotated into the device frame.
            double[][] rot = randomRotation(rnd);
            double[] world = {F * Math.cos(incl), 0, F * Math.sin(incl)};   // x north, z down
            double[] worldDown = {0, 0, 1};
            double[] m = mul(rot, world);
            double[] d = mul(rot, worldDown);
            for (int k = 0; k < 3; k++) m[k] += truth[k] + rnd.nextGaussian() * 0.5;
            CompassGuardPolicy.add(synth, new CompassGuardPolicy.Sample(m, d));
        }
        List<double[]> synthConfirmed = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            CompassGuardPolicy.confirm(synthConfirmed, new double[] {truth[0] + i, truth[1] - i, truth[2] + 2 * i});
        }
        double[] synthRef = CompassGuardPolicy.reference(synthConfirmed);
        r = CompassGuardPolicy.evaluate(synth, new double[] {-60, -260, 10}, F, I, synthRef);
        check(r.verdict == CompassGuardPolicy.Verdict.CORRECT, "synthetic: " + r.verdict);
        check(CompassGuardPolicy.distance(r.bias, truth) < 1, "synthetic fit " + java.util.Arrays.toString(r.bias));
        r = CompassGuardPolicy.evaluate(synth, truth, F, I, synthRef);
        check(r.verdict == CompassGuardPolicy.Verdict.HUB_OK, "synthetic, right hub: " + r.verdict);

        // 2026-12-13 false write: a magnet moving with the phone adds a constant offset, so
        // the samples are a clean Earth sphere around (true offset + magnet). The fit is
        // good and the hub (holding the true offset) looks wrong, but the fit is ~186 uT
        // from this phone's confirmed offset: it must not be written.
        double[] magnet = {146, 110, 34};
        double[] phone = {-90, -230, -38};
        List<CompassGuardPolicy.Sample> mounted = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            double[][] rot = randomRotation(rnd);
            double[] world = {F * Math.cos(incl), 0, F * Math.sin(incl)};
            double[] m = mul(rot, world);
            double[] d = mul(rot, new double[] {0, 0, 1});
            for (int k = 0; k < 3; k++) m[k] += phone[k] + magnet[k] + rnd.nextGaussian() * 0.5;
            CompassGuardPolicy.add(mounted, new CompassGuardPolicy.Sample(m, d));
        }
        r = CompassGuardPolicy.evaluate(mounted, phone, F, I, REF);
        check(r.verdict == CompassGuardPolicy.Verdict.IMPLAUSIBLE, "magnet with the phone: " + r.verdict);
        check(r.fit.field < 2, "magnet with the phone: the fit itself is clean " + r.fit);

        System.out.println("CompassGuardPolicyTest: " + checks + " checks passed");
    }

    private static double[][] randomRotation(Random rnd) {
        double a = rnd.nextDouble() * 2 * Math.PI, b = Math.acos(2 * rnd.nextDouble() - 1),
                c = rnd.nextDouble() * 2 * Math.PI;
        double[][] rz = {{Math.cos(a), -Math.sin(a), 0}, {Math.sin(a), Math.cos(a), 0}, {0, 0, 1}};
        double[][] rx = {{1, 0, 0}, {0, Math.cos(b), -Math.sin(b)}, {0, Math.sin(b), Math.cos(b)}};
        double[][] rz2 = {{Math.cos(c), -Math.sin(c), 0}, {Math.sin(c), Math.cos(c), 0}, {0, 0, 1}};
        return mul(rz2, mul(rx, rz));
    }

    private static double[][] mul(double[][] a, double[][] b) {
        double[][] r = new double[3][3];
        for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) for (int k = 0; k < 3; k++) r[i][j] += a[i][k] * b[k][j];
        return r;
    }

    private static double[] mul(double[][] a, double[] v) {
        return new double[] {a[0][0] * v[0] + a[0][1] * v[1] + a[0][2] * v[2],
                a[1][0] * v[0] + a[1][1] * v[1] + a[1][2] * v[2],
                a[2][0] * v[0] + a[2][1] * v[1] + a[2][2] * v[2]};
    }
}
