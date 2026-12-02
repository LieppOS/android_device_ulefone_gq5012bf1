/* SPDX-License-Identifier: Apache-2.0 */
package org.lieppos.armorparts;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.Log;

/**
 * Hold F1 and chop once: toggles the super flashlight, screen on or off.
 *
 * system_server's KeyHandler (keyhandler/) reports F1 press and release. The
 * accelerometer only runs while F1 is held, under a wake lock, so nothing
 * listens or drains the battery otherwise. One toggle per hold.
 */
final class F1Flashlight implements SensorEventListener {
    private static final String TAG = "ArmorF1Flashlight";
    static final String ACTION = "org.lieppos.armorparts.action.F1_HOLD";
    private static final int SAMPLE_US = 10_000;
    private static final long MAX_HOLD_MS = 15_000;

    private static F1Flashlight sInstance;

    private final SensorManager mSensors;
    private final Sensor mAccel;
    private final Vibrator mVibrator;
    private final PowerManager.WakeLock mWake;
    private final Handler mH;
    private final ChopDetector mDetector = new ChopDetector();
    private final Runnable mTimeout = this::release;
    private boolean mHeld;

    private final BroadcastReceiver mReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (i.getBooleanExtra("down", false)) press();
            else release();
        }
    };

    static void start(Context ctx) {
        if (sInstance != null) return;
        SensorManager sm = ctx.getSystemService(SensorManager.class);
        Sensor accel = sm == null ? null : sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        if (accel == null) {
            Log.w(TAG, "no accelerometer");
            return;
        }
        sInstance = new F1Flashlight(ctx, sm, accel);
    }

    private F1Flashlight(Context ctx, SensorManager sm, Sensor accel) {
        mSensors = sm;
        mAccel = accel;
        mVibrator = ctx.getSystemService(Vibrator.class);
        mWake = ctx.getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ArmorParts:f1Chop");
        mWake.setReferenceCounted(false);
        HandlerThread t = new HandlerThread(TAG, Process.THREAD_PRIORITY_FOREGROUND);
        t.start();
        mH = new Handler(t.getLooper());
        // Same UID as the sender (system_server), so not exported.
        ctx.registerReceiver(mReceiver, new IntentFilter(ACTION), null, mH,
                Context.RECEIVER_NOT_EXPORTED);
    }

    private void press() {
        if (mHeld) return;
        mHeld = true;
        mWake.acquire(MAX_HOLD_MS + 1000);
        mDetector.arm(SystemClock.elapsedRealtimeNanos());
        if (!mSensors.registerListener(this, mAccel, SAMPLE_US, 0, mH)) {
            Log.w(TAG, "could not register accelerometer");
            release();
            return;
        }
        mH.postDelayed(mTimeout, MAX_HOLD_MS);
    }

    private void release() {
        if (!mHeld) return;
        mHeld = false;
        mH.removeCallbacks(mTimeout);
        mSensors.unregisterListener(this);
        mWake.release();
    }

    @Override
    public void onSensorChanged(SensorEvent e) {
        if (!mHeld) return;
        if (mDetector.sample(e.timestamp, e.values[0], e.values[1], e.values[2])) {
            LightApi.toggleFlashlightFromGesture(on -> {
                if (mVibrator != null) {
                    mVibrator.vibrate(VibrationEffect.createPredefined(on
                            ? VibrationEffect.EFFECT_HEAVY_CLICK
                            : VibrationEffect.EFFECT_DOUBLE_CLICK));
                }
            });
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}
}
