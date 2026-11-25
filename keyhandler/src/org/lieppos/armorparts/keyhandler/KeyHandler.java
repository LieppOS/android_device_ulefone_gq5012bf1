/* SPDX-License-Identifier: Apache-2.0 */
package org.lieppos.armorparts.keyhandler;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.PowerManager;
import android.os.UserHandle;
import android.view.KeyEvent;

import com.android.internal.os.BackgroundThread;
import com.android.internal.os.DeviceKeyHandler;

/**
 * Loaded into system_server by PhoneWindowManager (config_deviceKeyHandlerLibs).
 * Reports F1 press/release to ArmorParts, also with the screen off, and never
 * consumes the key, so apps such as Key Mapper still receive it. Kept minimal:
 * all gesture logic runs in the ArmorParts process.
 */
public final class KeyHandler implements DeviceKeyHandler {
    private static final String ACTION = "org.lieppos.armorparts.action.F1_HOLD";
    private static final String PACKAGE = "org.lieppos.armorparts";

    private final Context mContext;
    private final Handler mHandler = BackgroundThread.getHandler();
    private final PowerManager.WakeLock mWake;
    // PhoneWindowManager offers the same event before queueing and again before dispatch.
    private int mLastAction = -1;
    private long mLastTime = -1;

    public KeyHandler(Context context) {
        mContext = context;
        mWake = context.getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ArmorParts:F1");
        mWake.setReferenceCounted(false);
    }

    @Override
    public KeyEvent handleKeyEvent(KeyEvent event) {
        if (event.getKeyCode() != KeyEvent.KEYCODE_F1 || event.getRepeatCount() != 0) return event;
        int action = event.getAction();
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) return event;
        synchronized (this) {
            if (action == mLastAction && event.getEventTime() == mLastTime) return event;
            mLastAction = action;
            mLastTime = event.getEventTime();
        }
        boolean down = action == KeyEvent.ACTION_DOWN;
        // Bridge until ArmorParts takes its own wake lock (screen off, CPU may suspend).
        if (down) mWake.acquire(3000);
        mHandler.post(() -> {
            Intent intent = new Intent(ACTION)
                    .setPackage(PACKAGE)
                    .putExtra("down", down)
                    .addFlags(Intent.FLAG_RECEIVER_FOREGROUND
                            | Intent.FLAG_RECEIVER_REGISTERED_ONLY);
            mContext.sendBroadcastAsUser(intent, UserHandle.SYSTEM);
        });
        return event;
    }
}
