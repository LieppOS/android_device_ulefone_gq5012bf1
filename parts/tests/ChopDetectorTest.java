/* SPDX-License-Identifier: Apache-2.0 */
package org.lieppos.armorparts;

/** Host-side test (plain javac), no Android dependencies. */
public final class ChopDetectorTest {
    private static final long MS = 1_000_000L;

    private static int run(float[][] samples) {
        ChopDetector d = new ChopDetector();
        d.arm(0);
        int fired = 0;
        long t = 0;
        for (float[] s : samples) {
            t += 10 * MS;
            if (d.sample(t, s[0], s[1], s[2])) fired++;
        }
        return fired;
    }

    private static float[][] trace(int restMs, float[]... burst) {
        int rest = restMs / 10;
        float[][] out = new float[rest + burst.length + 20][];
        for (int i = 0; i < out.length; i++) out[i] = new float[] {0f, 9.8f, 0.5f};
        System.arraycopy(burst, 0, out, rest, burst.length);
        return out;
    }

    private static void expect(String name, int want, int got) {
        if (want != got) throw new AssertionError(name + ": expected " + want + ", got " + got);
    }

    public static void main(String[] args) {
        float[] g2 = {14f, 14f, 3f};          // ~20.0 m/s^2
        float[] chop = {-48f, -17f, -30f};    // measured peak on this phone (~59 m/s^2)
        expect("one firm chop", 1, run(trace(200, chop)));
        expect("two samples above 2 g", 1, run(trace(200, g2, g2)));
        expect("single sample above 2 g is not enough", 0, run(trace(200, g2)));
        expect("only one toggle per hold", 1, run(trace(200, chop, chop, g2, g2, chop)));
        expect("press jolt during settle is ignored", 0, run(trace(50, chop)));
        expect("wrist turn / walking", 0, run(trace(200,
                new float[] {-9f, 6f, -1f}, new float[] {-14f, 4f, -6f}, new float[] {13f, 2f, 3f})));
        System.out.println("ChopDetectorTest passed");
    }
}
