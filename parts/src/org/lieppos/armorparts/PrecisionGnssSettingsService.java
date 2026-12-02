// SPDX-License-Identifier: Apache-2.0
package org.lieppos.armorparts;

import android.location.SettingInjectorService;

/** Location > Location services summary only. Reading it never changes GNSS. */
public final class PrecisionGnssSettingsService extends SettingInjectorService {
    public PrecisionGnssSettingsService() { super("PrecisionGnssSettings"); }
    @Override protected String onGetSummary() { return PrecisionGnss.summary(this); }
    @Override protected boolean onGetEnabled() { return true; }
}
