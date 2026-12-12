package org.lieppos.armorparts;

import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import java.util.HashSet;
import java.util.Set;

/**
 * Red / blue light: off -> low -> max -> off.
 * Long-press (TileLongPressActivity) toggles police, the red/blue flash; both tiles
 * then show "Police", and a tap on either ends it with both lights off.
 */
abstract class LedTile extends TileService {
    abstract boolean red();
    private static final int POLICE = 3;
    /** Red and blue tiles shown in the open shade (main thread), so ending police clears both. */
    private static final Set<LedTile> sListening = new HashSet<>();
    private int mState = Lights.OFF;

    @Override
    public void onStartListening() {
        sListening.add(this);
        mState = LightApi.policeOn() ? POLICE : Lights.ledState(red());
        update();
    }

    @Override
    public void onStopListening() {
        sListening.remove(this);
    }

    @Override
    public void onClick() {
        if (mState == POLICE || LightApi.policeOn()) {
            LightApi.stopPolice();
            for (LedTile t : sListening) {
                t.mState = Lights.OFF;
                if (t != this) t.update();
            }
            mState = Lights.OFF;
        } else {
            mState = (mState + 1) % 3;
            Lights.setLed(red(), mState);
        }
        update();
    }

    private void update() {
        Tile t = getQsTile();
        if (t == null) return;
        t.setState(mState == Lights.OFF ? Tile.STATE_INACTIVE : Tile.STATE_ACTIVE);
        t.setSubtitle(getString(mState == POLICE ? R.string.state_police
                : mState == Lights.LOW ? R.string.state_low
                : mState == Lights.MAX ? R.string.state_max : R.string.state_off));
        t.updateTile();
    }
}
