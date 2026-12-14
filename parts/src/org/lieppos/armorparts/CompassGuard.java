// SPDX-License-Identifier: Apache-2.0
package org.lieppos.armorparts;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.hardware.GeomagneticField;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.location.LocationManager;
import android.media.AudioManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.os.SystemProperties;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Compass calibration guard (see COMPASS-GUARD.md).
 *
 * For up to {@link #SESSION_MS} after each screen-on it samples the uncalibrated
 * magnetometer and the accelerometer at 10 Hz, keeps still and varied samples, and
 * asks {@link CompassGuardPolicy} whether the sensor hub's hard-iron offset still
 * matches Earth's field here. A clearly wrong offset is replaced by the own fit
 * through lieppos-compass.rc: init writes mag_cali.json / mag_bias.json and
 * restarts the sensors HAL, which loads them; SensorService reconnects its clients.
 */
final class CompassGuard {
    private static final String TAG = "ArmorCompassGuard";
    private static final String PREFS = "compass_guard";
    private static final String KEY_LAST_FIX = "last_fix_elapsed";
    private static final String KEY_LAT = "lat";
    private static final String KEY_LON = "lon";
    /** Confirmed hub offsets, "x,y,z;x,y,z;..." in uT (CompassGuardPolicy.reference). */
    private static final String KEY_CONFIRMED = "confirmed_offsets";
    /** persist.sys.lieppos.compass_guard=false switches the guard off. */
    static final String PROP_ENABLED = "persist.sys.lieppos.compass_guard";
    static final String PROP_CALI = "sys.lieppos.mag_cali";
    static final String PROP_BIAS = "sys.lieppos.mag_bias";
    static final String PROP_APPLY = "sys.lieppos.mag_cali_apply";

    static final long SESSION_MS = 90_000;
    /** After the hub's offset was confirmed, skip new sessions for a while. */
    static final long OK_COOLDOWN_MS = 10 * 60_000L;
    /** At most one correction per half hour, whatever the samples say. */
    static final long FIX_COOLDOWN_MS = 30 * 60_000L;
    private static final int SAMPLING_US = 100_000;
    private static final long EVAL_INTERVAL_MS = 2_000;

    private static Context app;
    private static Handler handler;
    private static SensorManager sensors;
    private static Sensor mag;
    private static Sensor accel;

    // Handler-thread state.
    private static boolean running;
    private static long okUntil;
    private static long lastEval;
    private static double[] hubBias;
    private static final List<CompassGuardPolicy.Sample> samples = new ArrayList<>();
    private static final float[][] accelRing = new float[5][];
    private static int accelCount;

    private CompassGuard() {}

    static void start(Context context) {
        if (app != null) return;
        app = context.getApplicationContext();
        sensors = app.getSystemService(SensorManager.class);
        mag = sensors == null ? null
                : sensors.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED);
        accel = sensors == null ? null : sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        if (mag == null || accel == null) {
            Log.i(TAG, "No uncalibrated magnetometer or accelerometer; guard off");
            return;
        }
        HandlerThread thread = new HandlerThread(TAG);
        thread.start();
        handler = new Handler(thread.getLooper());
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        app.registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent intent) {
                if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())) {
                    handler.post(CompassGuard::begin);
                } else {
                    handler.post(() -> end("screen off"));
                }
            }
        }, filter, null, handler);
    }

    private static final SensorEventListener LISTENER = new SensorEventListener() {
        @Override public void onSensorChanged(SensorEvent e) {
            if (e.sensor.getType() == Sensor.TYPE_ACCELEROMETER) {
                accelRing[accelCount++ % accelRing.length] = e.values.clone();
            } else {
                onMagnetic(e.values);
            }
        }

        @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}
    };

    private static final Runnable TIMEOUT = () -> end("timeout");

    private static void begin() {
        if (running || !SystemProperties.getBoolean(PROP_ENABLED, true)) return;
        if (SystemClock.elapsedRealtime() < okUntil) return;
        running = true;
        samples.clear();
        accelCount = 0;
        hubBias = null;
        lastEval = 0;
        sensors.registerListener(LISTENER, accel, SAMPLING_US, handler);
        sensors.registerListener(LISTENER, mag, SAMPLING_US, handler);
        handler.postDelayed(TIMEOUT, SESSION_MS);
    }

    private static void end(String why) {
        if (!running) return;
        running = false;
        sensors.unregisterListener(LISTENER);
        handler.removeCallbacks(TIMEOUT);
        Log.d(TAG, "session end (" + why + "), " + samples.size() + " samples");
        samples.clear();
    }

    private static void onMagnetic(float[] v) {
        if (!running || v.length < 6) return;
        hubBias = new double[] {v[3], v[4], v[5]};
        float[] down = stillDown();
        if (down == null) return;
        boolean added = CompassGuardPolicy.add(samples, new CompassGuardPolicy.Sample(
                new double[] {v[0], v[1], v[2]}, new double[] {down[0], down[1], down[2]}));
        long now = SystemClock.elapsedRealtime();
        if (!added || samples.size() < CompassGuardPolicy.MIN_SAMPLES
                || now - lastEval < EVAL_INTERVAL_MS) {
            return;
        }
        lastEval = now;
        evaluate(now);
    }

    /** Gravity direction if the last half second was still, else null. */
    private static float[] stillDown() {
        if (accelCount < accelRing.length) return null;
        float[] mean = new float[3];
        for (float[] a : accelRing) for (int k = 0; k < 3; k++) mean[k] += a[k] / accelRing.length;
        double norm = Math.sqrt(mean[0] * mean[0] + mean[1] * mean[1] + mean[2] * mean[2]);
        if (Math.abs(norm - SensorManager.GRAVITY_EARTH) > 0.6) return null;
        for (int k = 0; k < 3; k++) {
            double var = 0;
            for (float[] a : accelRing) var += (a[k] - mean[k]) * (a[k] - mean[k]);
            if (Math.sqrt(var / accelRing.length) > 0.4) return null;
        }
        return new float[] {(float) (-mean[0] / norm), (float) (-mean[1] / norm),
                (float) (-mean[2] / norm)};
    }

    private static void evaluate(long now) {
        GeomagneticField model = earthField();
        if (model == null) {
            end("no location for the field model");
            return;
        }
        double strength = model.getFieldStrength() / 1000.0;
        double inclination = model.getInclination();
        List<double[]> confirmed = loadConfirmed();
        CompassGuardPolicy.Result r = CompassGuardPolicy.evaluate(samples, hubBias, strength,
                inclination, CompassGuardPolicy.reference(confirmed));
        switch (r.verdict) {
            case WAIT:
                return;
            case HUB_OK:
                okUntil = now + OK_COOLDOWN_MS;
                if (CompassGuardPolicy.confirms(r)) {
                    CompassGuardPolicy.confirm(confirmed, hubBias);
                    saveConfirmed(confirmed);
                }
                end("hub offset ok: " + r.hub + ", " + confirmed.size() + " confirmed");
                return;
            case IMPLAUSIBLE:
                // A clean fit far from this phone's confirmed offset: a magnet moving with
                // the phone (mount, case). Writing it would be wrong once it is removed.
                Log.i(TAG, String.format(Locale.ROOT,
                        "not correcting: fit (%.1f, %.1f, %.1f) uT is not plausible for this "
                                + "phone (reference %s, %d confirmed); hub %s, fit %s",
                        r.bias[0], r.bias[1], r.bias[2],
                        describe(CompassGuardPolicy.reference(confirmed)), confirmed.size(),
                        r.hub, r.fit));
                end("implausible fit");
                return;
            case UNTRUSTED:
                // This place does not look like Earth's field (desk, steel): start over in
                // case the phone is carried somewhere cleaner within the session.
                Log.d(TAG, "untrusted field here, hub " + r.hub + ", fit " + r.fit);
                samples.clear();
                return;
            case CORRECT:
                correct(r, strength, now);
                return;
        }
    }

    private static void correct(CompassGuardPolicy.Result r, double strength, long now) {
        SharedPreferences prefs = prefs();
        long last = prefs.getLong(KEY_LAST_FIX, Long.MIN_VALUE / 2);
        if (now >= last && now - last < FIX_COOLDOWN_MS) {
            end("correction due, but in cooldown");
            return;
        }
        AudioManager audio = app.getSystemService(AudioManager.class);
        int mode = audio == null ? AudioManager.MODE_NORMAL : audio.getMode();
        if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION) {
            // A HAL restart would blink the proximity sensor during a call.
            end("correction due, but in a call");
            return;
        }
        long bx = Math.round(r.bias[0] * 1000), by = Math.round(r.bias[1] * 1000),
                bz = Math.round(r.bias[2] * 1000), radius = Math.round(strength * 1000);
        Log.i(TAG, String.format(Locale.ROOT,
                "hub offset (%.1f, %.1f, %.1f) uT is wrong here (%s); writing (%.1f, %.1f, %.1f) "
                        + "uT (fit %s, %d samples)",
                hubBias[0], hubBias[1], hubBias[2], r.hub, r.bias[0], r.bias[1], r.bias[2], r.fit,
                samples.size()));
        prefs.edit().putLong(KEY_LAST_FIX, now).apply();
        SystemProperties.set(PROP_CALI, bx + "," + by + "," + bz + "," + radius);
        SystemProperties.set(PROP_BIAS, bx + "," + by + "," + bz);
        SystemProperties.set(PROP_APPLY, "1");
        end("corrected");
    }

    /** Earth's field at the last known location (any provider), or the saved one. */
    private static GeomagneticField earthField() {
        Location best = null;
        LocationManager lm = app.getSystemService(LocationManager.class);
        if (lm != null) {
            for (String provider : new String[] {LocationManager.FUSED_PROVIDER,
                    LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER,
                    LocationManager.PASSIVE_PROVIDER}) {
                try {
                    Location l = lm.getLastKnownLocation(provider);
                    if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
                } catch (RuntimeException ignored) {
                    // Provider missing or not allowed.
                }
            }
        }
        SharedPreferences prefs = prefs();
        double lat, lon;
        if (best != null) {
            lat = best.getLatitude();
            lon = best.getLongitude();
            prefs.edit().putFloat(KEY_LAT, (float) lat).putFloat(KEY_LON, (float) lon).apply();
        } else if (prefs.contains(KEY_LAT)) {
            lat = prefs.getFloat(KEY_LAT, 0);
            lon = prefs.getFloat(KEY_LON, 0);
        } else {
            return null;
        }
        return new GeomagneticField((float) lat, (float) lon, 0f, System.currentTimeMillis());
    }

    private static List<double[]> loadConfirmed() {
        List<double[]> out = new ArrayList<>();
        String s = prefs().getString(KEY_CONFIRMED, "");
        for (String item : s.split(";")) {
            String[] p = item.split(",");
            if (p.length != 3) continue;
            try {
                out.add(new double[] {Double.parseDouble(p[0]), Double.parseDouble(p[1]),
                        Double.parseDouble(p[2])});
            } catch (NumberFormatException ignored) {
                // Skip a damaged entry.
            }
        }
        return out;
    }

    private static void saveConfirmed(List<double[]> confirmed) {
        StringBuilder b = new StringBuilder();
        for (double[] c : confirmed) {
            if (b.length() > 0) b.append(';');
            b.append(String.format(Locale.ROOT, "%.2f,%.2f,%.2f", c[0], c[1], c[2]));
        }
        prefs().edit().putString(KEY_CONFIRMED, b.toString()).apply();
    }

    private static String describe(double[] v) {
        return v == null ? "none"
                : String.format(Locale.ROOT, "(%.1f, %.1f, %.1f)", v[0], v[1], v[2]);
    }

    private static SharedPreferences prefs() {
        return app.createDeviceProtectedStorageContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
