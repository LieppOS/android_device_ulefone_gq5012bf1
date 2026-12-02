// SPDX-License-Identifier: Apache-2.0
package org.lieppos.armorparts;

import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.location.GnssMeasurementRequest;
import android.location.GnssMeasurementsEvent;
import android.location.LocationManager;
import android.location.SettingInjectorService;
import android.location.provider.ProviderRequest;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.quicksettings.TileService;
import android.util.Log;

/**
 * Automatic Precision GNSS: request full GNSS tracking only while another app is actively
 * using GPS at navigation rates, and release it shortly after that demand ends.
 *
 * Runs in the persistent system-uid process; no foreground service. If the process dies the
 * framework drops both the provider-request listener and the measurement request. The mode
 * choice (not any active request) is saved and re-attached at process start.
 *
 * Invariant: this class must never request location updates. Its measurement request is
 * merged by GnssMeasurementsProvider, not into the GPS provider request it watches, so the
 * boost cannot keep itself alive. Measurement payloads are ignored, never stored or logged.
 */
final class PrecisionGnss {
    private static final String TAG = "ArmorPrecisionGnss";
    static final String CHANGED = "org.lieppos.armorparts.PRECISION_GNSS_CHANGED";
    private static final String PREFS = "precision_gnss";
    private static final String AUTOMATIC = "automatic";
    /** Notification channel of the removed timed-session foreground service. */
    private static final String OLD_CHANNEL = "precision_gnss";

    enum State { OFF, LOCATION_OFF, WAITING, ACTIVE, FAILED }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final PrecisionGnssPolicy.Tracker TRACKER = new PrecisionGnssPolicy.Tracker();
    private static Context app;
    private static boolean listening;
    private static ProviderRequest last;
    private static GnssMeasurementsEvent.Callback callback;
    private static boolean failed;

    private static final ProviderRequest.ChangedListener LISTENER = (provider, request) -> {
        if (!LocationManager.GPS_PROVIDER.equals(provider)) return;
        last = request;
        evaluate();
    };
    private static final BroadcastReceiver LOCATION_CHANGES = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { evaluate(); }
    };
    private static final Runnable STOP_CHECK = PrecisionGnss::evaluate;
    private static final Runnable RELEASE_RETRY = PrecisionGnss::unregister;

    private PrecisionGnss() {}

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean automatic(Context context) {
        return prefs(context).getBoolean(AUTOMATIC, false);
    }

    /** Process start (main thread): re-attach the saved mode; never restores a boost. */
    static void restore(Context context) {
        app = context.getApplicationContext();
        try {
            app.getSystemService(NotificationManager.class).deleteNotificationChannel(OLD_CHANNEL);
        } catch (RuntimeException ignored) {
            // Absent channel or early boot: nothing to remove.
        }
        if (automatic(app)) attach();
    }

    /** Main thread. Saves the choice first, then applies it. */
    static void setAutomatic(Context context, boolean enabled) {
        app = context.getApplicationContext();
        if (!prefs(app).edit().putBoolean(AUTOMATIC, enabled).commit()) {
            throw new IllegalStateException("Could not save the Precision GNSS choice");
        }
        if (enabled) attach(); else detach();
        notifyState();
    }

    static State state(Context context) {
        if (!automatic(context)) return State.OFF;
        if (!locationEnabled(context)) return State.LOCATION_OFF;
        if (failed) return State.FAILED;
        return TRACKER.boosting() ? State.ACTIVE : State.WAITING;
    }

    static String summary(Context context) {
        switch (state(context)) {
            case LOCATION_OFF: return context.getString(R.string.precision_gnss_location_off);
            case FAILED: return context.getString(R.string.precision_gnss_failed);
            case ACTIVE: return context.getString(R.string.precision_gnss_active);
            case WAITING: return context.getString(R.string.precision_gnss_waiting);
            default: return context.getString(R.string.precision_gnss_off);
        }
    }

    static boolean locationEnabled(Context context) {
        LocationManager locations = context.getSystemService(LocationManager.class);
        return locations != null && locations.isLocationEnabled();
    }

    private static void attach() {
        if (listening) return;
        LocationManager locations = app.getSystemService(LocationManager.class);
        try {
            locations.addProviderRequestChangedListener(app.getMainExecutor(), LISTENER);
        } catch (RuntimeException failure) {
            Log.w(TAG, "Cannot watch GPS provider requests", failure);
            failed = true;
            return;
        }
        app.registerReceiver(LOCATION_CHANGES,
                new IntentFilter(LocationManager.MODE_CHANGED_ACTION), Context.RECEIVER_NOT_EXPORTED);
        listening = true;
        failed = false;
        // There is no getter for the current request: the boost begins at the next change
        // of the GPS provider request (an app starting, stopping or changing its request).
        last = null;
        evaluate();
    }

    private static void detach() {
        if (listening) {
            try {
                app.getSystemService(LocationManager.class).removeProviderRequestChangedListener(LISTENER);
            } catch (RuntimeException failure) {
                Log.w(TAG, "Cannot remove the GPS provider request listener", failure);
            }
            app.unregisterReceiver(LOCATION_CHANGES);
        }
        listening = false;
        last = null;
        failed = false;
        apply(TRACKER.update(false, true, SystemClock.elapsedRealtime()));
    }

    private static void evaluate() {
        if (app == null) return;
        boolean enabled = listening && automatic(app);
        boolean location = locationEnabled(app);
        ProviderRequest request = last;
        boolean want = enabled && location && request != null && PrecisionGnssPolicy.demand(
                request.isActive(), request.getIntervalMillis(), request.isLowPower(),
                request.getMaxUpdateDelayMillis());
        apply(TRACKER.update(want, !enabled || !location, SystemClock.elapsedRealtime()));
    }

    private static void apply(PrecisionGnssPolicy.Action action) {
        switch (action) {
            case START:
                MAIN.removeCallbacks(STOP_CHECK);
                if (!register()) TRACKER.startFailed();
                break;
            case STOP:
                MAIN.removeCallbacks(STOP_CHECK);
                unregister();
                break;
            case SCHEDULE_STOP:
                MAIN.removeCallbacks(STOP_CHECK);
                MAIN.postDelayed(STOP_CHECK,
                        Math.max(0, TRACKER.stopAt() - SystemClock.elapsedRealtime()));
                break;
            default:
                if (TRACKER.stopAt() < 0) MAIN.removeCallbacks(STOP_CHECK);
                return;
        }
        notifyState();
    }

    private static boolean register() {
        MAIN.removeCallbacks(RELEASE_RETRY);
        if (callback != null) return true;
        GnssMeasurementsEvent.Callback registered = new GnssMeasurementsEvent.Callback() {
            // Payloads are ignored: the request exists only to switch off duty cycling.
        };
        try {
            app.getSystemService(LocationManager.class).registerGnssMeasurementsCallback(
                    new GnssMeasurementRequest.Builder().setFullTracking(true)
                            .setIntervalMillis(1000).build(),
                    app.getMainExecutor(), registered);
        } catch (RuntimeException failure) {
            Log.w(TAG, "Cannot request full GNSS tracking", failure);
            failed = true;
            return false;
        }
        callback = registered;
        failed = false;
        Log.i(TAG, "Full tracking requested: fast GPS demand present");
        return true;
    }

    private static void unregister() {
        MAIN.removeCallbacks(RELEASE_RETRY);
        if (callback == null) return;
        try {
            app.getSystemService(LocationManager.class).unregisterGnssMeasurementsCallback(callback);
        } catch (RuntimeException failure) {
            // Never forget a request that may still be held: retry until it is released.
            Log.w(TAG, "Cannot release full GNSS tracking; retrying", failure);
            MAIN.postDelayed(RELEASE_RETRY, 1000);
            return;
        }
        callback = null;
        Log.i(TAG, "Full tracking released: GPS demand ended");
    }

    private static void notifyState() {
        if (app == null) return;
        app.sendBroadcast(new Intent(CHANGED).setPackage(app.getPackageName()));
        SettingInjectorService.refreshSettings(app);
        try {
            TileService.requestListeningState(app, new ComponentName(app, PrecisionGnssTile.class));
        } catch (RuntimeException ignored) {
            // Tile not added.
        }
    }
}
