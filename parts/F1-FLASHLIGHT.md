# F1 + chop super flashlight

Hold **F1** and make one firm chop (a quick flick of the wrist) to toggle the
super flashlight. Works with the screen on or off. Turning on uses the lowest
level and gives a heavy click; turning off gives a double click. A light turned
on this way switches itself off after 15 minutes, unless its level was changed
meanwhile (for example to maximum with the tile).

## How it works

- `keyhandler/` (`ArmorKeyHandlerGq5012bf1.jar` in /system_ext/framework) is a
  Lineage `DeviceKeyHandler`, loaded into system_server by PhoneWindowManager
  through `overlay/ArmorKeyHandlerOverlayGq5012bf1`
  (`config_deviceKeyHandlerLibs/Classes`). It sees F1 (KEY_F1, a wakeup key in
  the board DT) even with the screen off, sends press/release to ArmorParts and
  never consumes the key, so Key Mapper etc. still get it.
- `F1Flashlight` runs the accelerometer at 100 Hz only while F1 is held (max
  15 s) under a wake lock. Nothing listens otherwise, so there is no standby cost.
- `ChopDetector`: total acceleration above ~2 g for two samples, or one sample
  above ~2.8 g, after a 120 ms settle; one toggle per hold. Chops recorded on
  this phone peak at 5-7 g; holding, wrist turns and walking stay below ~1.5 g.
- Auto-off is an exact allow-while-idle alarm, so it also fires in deep sleep.

`tests/ChopDetectorTest.java` runs with plain `javac`.

If Key Mapper maps an F1 long press, that action also fires while you hold F1.
