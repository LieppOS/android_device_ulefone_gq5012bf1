# Compass calibration guard

## Problem (measured 2026-12-03 … 12-09)

Map apps pointed the wrong way. The chain was checked piece by piece:

| Part | Result |
|---|---|
| mmc5603 axes vs. icm4n607 gyro | correct: gyro/field consistency fit 2.5 % residual for the installed mapping, 8 %+ for any flip or swap |
| Field outdoors-like (room centre) | ~51-55 uT, dip ~66-71 deg: Earth's field |
| MediaTek fusion (orientation, rotation vector) | follows the raw compass within 2-4 deg once still; 10-30 deg lag only while spinning fast |
| Hard-iron offset learned by the sensor hub (`/mnt/vendor/nvcfg/sensor/mag_cali.json`) | **the fault** |

The owner's desk has a ~250 uT local field (5x Earth's). Turning the phone
there made the hub learn (-150, -176, -32) uT instead of the real
(-88…-97, -226, -28…-43) uT, an 80 uT error, larger than Earth's whole field.
It was saved, survived reboots and was used everywhere for six days; gentle
use (maps) does not make the hub re-learn, only a vigorous figure-8 does.

## Fix

`CompassGuard` (ArmorParts) for up to 90 s after each screen-on samples the
uncalibrated magnetometer + accelerometer at 10 Hz, keeps still and varied
samples, and `CompassGuardPolicy` compares them with Earth's field at the last
known location (`GeomagneticField`: strength and dip):

- own robust fit trusted when median errors <= 6 uT and <= 8 deg;
- hub offset called wrong at >= 15 uT or >= 25 deg;
- written only if both hold and they differ by >= 20 uT;
- at most once per 30 min, never during a call; nothing at the desk
  (no offset fits a non-Earth field);
- **only within 40 uT of this phone's confirmed offset** (median of the last
  8 hub offsets seen clean, <= 8 uT / <= 15 deg; at least 3 needed), see
  below.

## Incident 2026-12-13 (fixed)

The first version wrote (55.8, -119.9, -3.6) uT around 21:05 while the
phone's offset is about (-88, -230, -38): a clean Earth-like fit around a
centre 186 uT away. The phone was unplugged, so this was a magnet moving with
the phone (mount, case, pocket); the fit described phone + magnet and was
wrong once the magnet was gone. The hub re-learned a sane offset at 00:11, so
the compass was wrong for about three hours. The phone's own offset is stable
(spread ~20 uT over two weeks), so corrections are now limited to 40 uT
around the confirmed offsets (`Verdict.IMPLAUSIBLE` otherwise, logged). The
test reproduces the case. Until a build with this rule is installed the guard
was switched off on the phone (`persist.sys.lieppos.compass_guard=false`);
set it back to `true` (or clear it) after flashing.

The fix goes through `lieppos-compass.rc`: ArmorParts sets
`sys.lieppos.mag_cali` / `sys.lieppos.mag_bias` (nT) and
`sys.lieppos.mag_cali_apply=1`; init writes both JSON files and restarts
`vendor.sensors-hal-multihal`, which reads them only at start. SensorService
reconnects its clients by itself (checked: system_server keeps running,
timestamps continuous, screen rotation keeps working).

Off switch: `setprop persist.sys.lieppos.compass_guard false`.
Log tag: `ArmorCompassGuard`.

## Verified

- Host: `tests/CompassGuardPolicyTest.java` (25 checks) on real recordings in
  `tests/compass/`: the bad desk-learned offset is corrected to within 5 uT of
  the gyro measurement, the good offset is left alone and remembered, the desk
  recording never produces a write, a synthetic offset is recovered within
  1 uT, nothing is written without a reference, and a magnet moving with the
  phone (the 12-13 case) is rejected.
- Hardware: the rc path (write + HAL restart + load) was exercised three times
  with known values and restored.

Not yet observed on hardware: a guard session correcting a bad offset by
itself in normal use.

Tip: keep the phone away from the desk's magnet when picking it up and turning
it; if the arrow is ever off, one big figure-8 away from metal re-calibrates.
