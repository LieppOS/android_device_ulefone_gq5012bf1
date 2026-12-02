# Automatic Precision GNSS

Implementation status: **automatic mode implemented and offline-validated**
(host policy tests, glove regressions, real `ArmorPartsGq5012bf1` build). It
replaces the earlier timed 15-minute session (device main `f5d8eed`).

**Hardware-validated 2026-12-03** (slot B, chop-only system_ext repack,
OsmAnd as the GPS client, indoors; dumpsys location + `ArmorPrecisionGnss` log):

| Check | Result |
|---|---|
| Mode On, no GPS demand | waiting, GPS provider OFF, no measurement request |
| OsmAnd foreground (1 s, HIGH_ACCURACY) | `FullTracking` registered within 6 ms of the request |
| OsmAnd to background | released 10.003 s after the GPS request went OFF |
| Return within the grace (4 s gap) | no release, no re-registration |
| Mode switched Off while active | released immediately |
| Location switched off while active | released immediately; re-armed when Location returned |
| Crashes / ArmorParts restarts | none |

Not tested: the known limit below, long navigation sessions, battery impact.

## Behavior

**Settings > Location > Location services > Precision GNSS** (Android
`SettingInjectorService`), plus an optional user-added QS tile, toggle one saved
choice: **Full tracking during navigation**. Default Off.

When On, full GNSS tracking is requested only while the merged **GPS provider
request**, i.e. other apps' real GPS location demand, is:

- active and not low-power;
- at an interval of 10 s or faster, the framework's
  `GPS_POLLING_THRESHOLD_INTERVAL`, above which the engine hibernates between fixes,
  so full tracking would defeat that power saving;
- not batched (`maxUpdateDelay / 2 < max(interval, 1 s)`, the framework's batching
  boundary).

Full tracking starts immediately when such demand appears and is released 10 s
after it ends. Returning demand cancels a pending release. Turning the mode Off
or disabling Location releases immediately. Slow background requests such as
weather updates, passive listeners and batched requests never trigger it.

Known limit: Android provides a change listener but no getter for the current
provider request. If navigation is already running when the mode is turned On,
the boost begins at the app's next GPS-request change, such as a restart,
foreground/background transition or rate change.

## Why it cannot keep itself alive

ArmorParts never requests location. Its full-tracking request is a
`GnssMeasurementRequest` merged by `GnssMeasurementsProvider`, which is separate from
the GPS `LocationProviderManager` request that it watches, so the boost cannot
create the demand that sustains it. Measurement payloads are ignored: no
coordinates, NMEA, ranges, clocks or samples are processed, logged or saved.
The only extra log lines are boost requested/released.

## Process model

- Runs in the existing persistent, platform-signed `android.uid.system`
  ArmorParts process. `GnssListenerMultiplexer` exempts SYSTEM_UID from background
  restriction, so no foreground service, notification, alarm or wakelock is used.
- `ArmorApp.onCreate` re-attaches only the saved mode and never restores a
  boost. It also deletes the old timed-session notification channel.
- If the process dies, the framework drops the Binder-registered listener and
  measurement request. This removes the stale foreground-service failure class
  found while testing the timed version.
- Failed registration holds nothing and retries on the next demand change.
  Failed release keeps the callback reference and retries every second, never
  forgetting a request that may still be held.
- `addProviderRequestChangedListener` is a `@SystemApi` marked deprecated by the
  `deprecate_provider_request_apis` flag. In this tree it remains implemented,
  covering every visible provider manager with FgThread delivery. Re-check it on
  framework rebases.
- Permissions: coarse/fine location, `LOCATION_HARDWARE` and
  `INTERACT_ACROSS_USERS`, signature permissions held by the platform-signed
  system UID. The foreground-service permissions and service were removed. No
  SELinux change, root helper or global developer-setting change.

## Power and accuracy

Full tracking disables receiver duty cycling, so navigation sessions use more
power. A prior warm-up-confounded comparison showed more L5-family participation
and lower *reported* uncertainty, not proven lower true error. Carrier phase, RTK
readiness and 5/10 Hz operation are not established.

## Validation

Host: compile `PrecisionGnssPolicy.java` with `tests/PrecisionGnssPolicyTest.java`
and run it under the workspace CPU/NUMA binding. It covers demand classification,
threshold boundaries, batching boundaries, start, grace, cancel, immediate stop and
failure retry. Re-run the glove tests and build the real target.

Hardware validation needs fresh owner approval for the staged persistent-app update
and its apply reboot:

1. Mode Off, then navigation: no ArmorParts measurement registration in
   `dumpsys location`.
2. Mode On, then start navigation: registration with fullTracking appears.
3. Stop navigation: registration disappears after about 10 s.
4. A slow background request does not trigger the boost.
5. Location Off releases immediately.
6. App-process restart restores only the mode, without a boost.

Record untested paths explicitly.
