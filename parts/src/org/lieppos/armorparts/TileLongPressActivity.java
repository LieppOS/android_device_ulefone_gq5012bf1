package org.lieppos.armorparts;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;

/**
 * Long-press on one of this app's Quick Settings tiles. SystemUI starts the package's
 * QS_TILE_PREFERENCES activity with the tile's component; this one shows no UI.
 *   Red / Blue light: police (the driver's red/blue flash) on, or red/blue off.
 *   Any other ArmorParts tile: App info, what long-press opened before.
 */
public class TileLongPressActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        ComponentName tile = getIntent().getParcelableExtra(Intent.EXTRA_COMPONENT_NAME,
                ComponentName.class);
        String cls = tile == null ? "" : tile.getClassName();
        if (RedLightTile.class.getName().equals(cls) || BlueLightTile.class.getName().equals(cls)) {
            LightApi.togglePolice();
        } else {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getPackageName(), null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
        finish();
    }
}
