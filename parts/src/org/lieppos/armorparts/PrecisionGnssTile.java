// SPDX-License-Identifier: Apache-2.0
package org.lieppos.armorparts;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.location.LocationManager;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

/** Optional user-added tile: toggles automatic mode. Enabling alone never starts GNSS. */
public final class PrecisionGnssTile extends TileService {
    private boolean listening;
    private final BroadcastReceiver changes = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { update(); }
    };

    @Override public void onStartListening() {
        if (!listening) {
            listening = true;
            IntentFilter filter = new IntentFilter(PrecisionGnss.CHANGED);
            filter.addAction(LocationManager.MODE_CHANGED_ACTION);
            registerReceiver(changes, filter, Context.RECEIVER_NOT_EXPORTED);
        }
        update();
    }

    @Override public void onStopListening() {
        if (listening) unregisterReceiver(changes);
        listening = false;
    }

    @Override public void onDestroy() { onStopListening(); super.onDestroy(); }

    @Override public void onClick() {
        try {
            PrecisionGnss.setAutomatic(this, !PrecisionGnss.automatic(this));
        } catch (RuntimeException failure) {
            Toast.makeText(this, R.string.precision_gnss_save_failed, Toast.LENGTH_LONG).show();
        }
        update();
    }

    private void update() {
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setState(PrecisionGnss.automatic(this) ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setSubtitle(PrecisionGnss.summary(this));
        tile.updateTile();
    }
}
