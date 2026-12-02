# Battery regression: GSI on factory kernel vs. LieppOS on rebuilt GKI

Offline audit. No phone commands, reboots or flashes in this pass.

## Historical comparison

- GSI: archived `bugreport-GQ5012BF1_EEA-BP4A.251205.006-2026-05-14-02-19-07.zip` identifies **LieppOS-23-20260513-VANILLA-EROFS-GSI** on slot A. Its runtime kernel banner matches the kernel extracted from the archived slot-A `boot_a.img`: `6.1.115-android14-11-g6b18f0b574ab-ab12901745`. Ulefone Android 15 vendor fingerprint; Android 16 userspace. The later slot-A module images are a factory-stack reference, not a byte-level record of May's loaded modules.
- Rebuilt stack: November 16–26 BatteryStats history captures LieppOS **before** the November 26 FT3680 VDDI fix; it spans multiple builds. The current slot-B boot artifact carries `6.1.115-mt6878-gq5012bf1-c29+`.
- May's longest uninterrupted unplugged screen-off window: **1 percentage point in 6.58 h** (54% to 53%). November screen-off windows at least 5 h: **25 points in 51.4 h**, seven windows, median **0.50 points/h**. The November phone was generally asleep through these periods. Both are observational; usage, radios, temperature, battery age and gauge calibration were not controlled. In particular, the single May overnight run is quantized to whole percentage points.
- Do **not** directly compare historical Android charge counters in mAh: the May report's learned capacity was **2946 mAh** versus **8917 mAh** in November. The change in reported scale is large enough to invalidate raw cross-build mAh ratios. The displayed percentages and the same-build pack-current A/B below are separate evidence.

## Confirmed regression: FT3680 screen-off I/O supply

The factory `focaltech_touch_spi_ft3680.ko` in slot-A `vendor_dlkm` (`6629ec6148ac…`) recognizes `vddi-gpio`, the board DT's GPIO183 binding. The reconstructed H8 driver loaded early from slot-B `vendor_boot` before the fix (`197625c2da32…`) recognized only `focaltech,dvdd-gpio`. An on-disk copy under slot-B `/vendor_dlkm` was **not** the module being tested. GKI's no-gesture suspend drove touchscreen reset low and cut main VDD, but left the unowned I/O supply high.

On the phone, four alternating GPIO183 trials at fixed screen-off state measured **62 mA high vs. 26 mA low** on the same pack gauge (roughly 270 mW difference at 7.5 V). The SoC was awake for those tests, not suspended. This is a proven driver-related power penalty large enough to explain much of the historical gap, but the exact deep-sleep contribution has not been measured.

The November 26 test flashed the binding fix (`b13f13d7be7d…`) without replacing the rest of the kernel; boot and touch suspend/resume were checked. GPIO183 is now owned by the touchscreen and goes low in ordinary screen-off suspend, then comes back up before firmware recovery on wake. The next test is to verify how much standby drain remains, **not** to reintroduce the leak immediately. A matched test cannot be completed offline.

## What else changed in the boot stack?

Compared the archived slot-A `boot`/`vendor_boot`/`dtbo`/`vendor_dlkm` artifacts with slot-B `build/slotb-bundle-20261111/verify` and the last flashed vendor-boot package. `dtbo` is byte-identical. `vendor_boot` base DT differs by two bytes, only the two main-panel brightness ceilings (`0x7ff` → `0xfff`); normal brightness and HDR limits are handled by the framework config. That is not a screen-off explanation. Core `CONFIG_NO_HZ_IDLE`, `HZ=250`, suspend, preemption, menu idle governor and default schedutil agree.

Compared ELF executable sections and their relocations, not just whole-file hashes (repackaging, ABI metadata and build IDs can change those). Current counts matching these two checks: **126/195** shared vendor-boot entries and **137/215** shared vendor-DLKM entries. These are image inventories, not counts of loaded modules. Matching code/relocations does not establish identical firmware, data, DT, or behaviour through dependencies.

| Area | Evidence | Investigation priority if drain remains |
| --- | --- | --- |
| MT6878 low power | `mtk-lpm`, its platform/debug modules and `lpm-gov-MHSP` match code + relocations; new stack reached deep VCORE suspend in earlier captures | Compare actual VCORE/26M residency and wake sources; no reason to replace this whole stack first |
| Peripheral power | FT3680 confirmed; reconstructed rear panel and rear touch differ; toggling rear-touch VDD, panel power GPIO and camera enable did not show a repeatable screen-off-awake saving | Inspect actual residual rail states first, rather than turning off other devices speculatively |
| CPU/memory | CPU frequency hardware driver matches; `cpufreq_sugov_ext`, `scheduler` and generic `mtk-scpsys` differ in code | Check clock/rail retention if deep sleep is healthy; if awake time or active energy is high, trace CPU frequency floors and app-launch boosts |
| GPU | MT6878 GPU frequency driver matches; Mali and its wrapper differ. Live Settings A/B sampled 265 MHz under normal DVFS and found no repeatable benefit to capping it | No permanent GPU cap; defer unless a captured workload points at GPU duty cycle |
| Metering/radios | Gauge and charger modules changed; raw historical charge scales differ. November airplane-mode run still drew about 54 mA before the touch fix | Use same-gauge measurements for changes on GKI; compare radio-off/on again only if residual drain warrants it |

Local audit outputs: `LieppOS_kernel/build/gsi-power-regression/{history-summary.txt,modules.tsv,config.delta,base-dtb.diff}` and the two Python tools used to regenerate them. No raw user logs were copied into the device source.

## November 29: post-fix overnight result

- Full logger interval: 241 mAh over 11.06 h (21.8 mA), 57% → 53%. Android history records about 13 minutes of screen use early in that interval, so do not treat it as a pure standby result.
- From the first sample after that screen use through the last unplugged sample: **182 mAh over 9.70 h = 18.8 mA**, 56% → 53%, **99.2%** application-processor suspend and **87.9%** VCORE suspend by wall time. Android records no screen-on events between those endpoints. The plug-in endpoint was excluded.
- Compared with the previous 45–55 mA runs, this is roughly **58–66% lower**. The remaining draw is uneven (6.6 mA across the last 1.51 h, but about 32–37 mA over two middle intervals). The data do not yet distinguish real load changes from gauge corrections. Ordinary suspend is not being blocked; investigate residual rail/radio load or gauge behavior before tuning CPU/GPU clocks.
- Local evidence: `build/gsi-power-regression/post-fix-20261129-standby.txt` and `post-fix-20261129-battery-history.txt`.

## Distinguish gauge corrections from real discharge

Android's `battery/charge_counter` is **not an independent coulomb counter** on this build. The deployed `mt6375-battery` module matches the work build in `build/driver-audit-20261121`: it calculates that value as UI SoC × learned FCC, so every percentage-point transition can look like a ~90 mAh jump in BatteryStats. Do not use those jumps to locate bursts of drain.

The overnight logger's `rc` instead comes from the SH366003 pack gauge's remaining-capacity register (`0x10`, cached by the driver). That value can move as the gauge updates its estimate. A raw `power_now` read bypasses the cache, but reads the *same* estimate. For a separate check, the logger now also records the MT6375 PMIC's hardware charge accumulator as `pmic_car`, and the pack's average current, learned capacity, and gauging status. Compare changes between valid unplugged timestamps; keep the raw PMIC reading and establish its usable scale on this board before treating it as a reference meter.

Short connected cross-check with USB power temporarily disabled: 74 samples over 155 s. The pack current averaged **100.8 mA discharge**; the separate PMIC accumulator changed by **45 units**, equivalent to **104.5 mA** at 0.1 mAh/unit. Pack `rc` dropped **5 mAh**. Charging was restored afterward. This corroborates the current scale while awake; it does not establish accuracy in deep sleep or invalidate the previous overnight reading.

If `rc` drops quickly without a corresponding PMIC accumulator change, investigate gauge estimation rather than blaming another peripheral. If both show an interval of increased discharge, look for real load, even if AP suspend time stays high.

## November 29: unplugged dual-gauge check

- The clean comparison is M1–M2 (15:29:48–16:02:56 local), **33 min 8 s**. M0 and M1 are only eight seconds apart after the shell logger woke late; they are not two independent standby intervals. There is no valid sample for the last ~54 minutes before replug. BatteryStats shows the screen was on for the final nine seconds of M1–M2, so the endpoint's instantaneous current is not a standby reading. The AP was suspended **97.6%** of the interval.
- The PMIC hardware accumulator fell 49 units (**about 4.9 mAh, 8.9 mA average**, using the scale corroborated while awake). The SH366003 remaining-capacity estimate fell only **1 mAh** in the same interval. Android's synthetic charge counter fell **90.8 mAh**, exactly 1% of the pack's 9080 mAh learned capacity. The Android history placed that step at 15:49, with the screen still off. The step was a reporting artifact, not a 90.8 mAh discharge event; the remaining-capacity estimate also did not track the PMIC closely over this interval.
- This is evidence of low drain for one short mostly-suspended interval, not a full-night measurement. It does not establish whether the previous overnight spikes were gauge corrections or real load. No firmware or calibration change is justified by this result. Local evidence: `build/gsi-power-regression/dual-gauge-standby.txt`.

## November 29–30: scheduled-wake dual-gauge run

- All 17 samples arrived on schedule, 1809 s apart. The usable hardware-counter window was 17:47:16–01:49:40 (8 h 2 min 24 s), with Bluetooth on and airplane mode off. The AP was suspended 98.8% of elapsed time; VCORE suspend was 87.5%. Android history shows about 13 seconds of screen use near the final sample.
- The PMIC hardware accumulator fell 688 units, about **68.8 mAh / 8.56 mA** using the scale cross-checked while awake. Individual half-hour averages stayed within **8.2–9.8 mA**. No high-drain intervals like the ones suggested by the earlier pack-only log appeared on this counter.
- The pack estimate fell **93 mAh**, including three consecutive intervals with no change, then uneven steps, despite steady PMIC discharge. Displayed SoC was **54% → 53%**, still 53% just before the 06:30 replug. The scheduled logger ended at 01:49, so there is no independent hardware-counter measurement for those final morning hours.
- This supports keeping the touchscreen fix as installed and treating short-term pack-capacity jumps cautiously. It does not establish the cause of any particular step in the earlier run, and it does not justify a calibration or firmware change. Local evidence: `build/gsi-power-regression/20261130-wake-alarm-dual-gauge.txt`.

## November 30: 16-hour normal-use run

- 2,673 samples over 15 h 59 min, unplugged. Displayed charge **53% → 41%**. The PMIC measured about **1154 mAh** (~8.9 Wh); the pack estimate fell 1047 mAh. Android history recorded **2 h 29 min** screen-on time.
- Intervals fully screen-on averaged **201 mA** (2.17 h). Intervals fully screen-off accounted for **594 mAh** (12.28 h), about **51%** of total discharge before counting mixed intervals. The active-use logger runs every 15 seconds when awake and does not hold a wakelock; this is not a controlled standby benchmark.
- **19:00–20:30, screen continuously off:** about **195 mAh / 130 mA** on the PMIC, corroborated by the pack estimate (187 mAh across the recorded endpoints). BatteryStats marked the processor running for about 88 of 90 minutes. Wi-Fi was on throughout; modem receive wake events and some messaging activity were also logged. Fully screen-off samples averaged **113 mA with Wi-Fi on vs. 31 mA with it off**, but workloads, location, and radio conditions differed. This identifies a window to reproduce, not a proven Wi-Fi driver fault.
- Next discriminating test: repeat a screen-off Wi-Fi off/on/off sequence at the same location with cellular settings untouched, using PMIC and SPM snapshots plus before/after wake-source counters. If reproduced, separate a Wi-Fi-specific issue from network-triggered app sync or modem traffic before changing a driver. The measured 60/120 Hz rates from this day are also workload-confounded.
- Local summary and parser: `build/gsi-power-regression/20261130-active-use-summary.txt` and `analyze-active-use.py`.

## Controlled test plan

1. On the currently flashed fix, re-arm `standby-check.sh` once USB is back. Run unplugged overnight using normal settings, ideally starting near 55% and logging several completed samples. Record `rc_mah`, voltage, temperature, SPM residency, and sleep/wake time. Use elapsed timestamps; discard samples after charging and segments with visible use. Keep the charge-path override off the experiment (normal charger config). No flash or wipe for this step.
2. Compare with the same-gauge November runs and repeat once if noisy. If the corrected setup is close to the GSI's historical percentage rate, the regression is mostly accounted for. If it is still near the previous GKI rate, distinguish lost sleep residency from high draw **despite** good residency before touching more drivers. Compare at similar state of charge and temperature.
3. If isolating a remaining software effect is necessary, test one compatible change on the current GKI at a time, with an authenticated rollback pair. Do not load a raw factory `.ko` on this kernel (vermagic/ABI differ) or boot the older slot against the current shared userdata as a shortcut. A true GSI/factory-stack replay requires a separate data-safe setup and explicit approval.
