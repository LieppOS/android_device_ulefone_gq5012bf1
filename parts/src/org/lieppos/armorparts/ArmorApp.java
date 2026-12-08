package org.lieppos.armorparts;

import android.app.Application;

/**
 * Persistent process: starts the thermal camera guard, the uSmart notifier, the light intent API
 * the battery saver CPU cap, the charge limit and the compass calibration guard at boot.
 */
public class ArmorApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        // Re-attaches the saved automatic mode; full tracking itself follows GPS demand.
        PrecisionGnss.restore(this);
        ThermalGuard.start(this);
        UsmartNotifier.start(this);
        LightApi.start(this);
        F1Flashlight.start(this);
        PowerSaveCap.start(this);
        ChargeLimit.start(this);
        GloveMode.restore(this);
        CompassGuard.start(this);
    }
}
