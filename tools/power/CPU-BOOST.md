# CPU boost power audit — GQ5012BF1

## Why not cap the GPU?

In a Settings scrolling A/B at fixed 60 Hz and brightness, the normal Mali
policy already reported its 265 MHz minimum at the sampled points. Temporary
265 MHz and 508 MHz ceilings did not show a repeatable pack-current benefit
outside run-to-run variation. This does not rule out a different result in a
heavier app or at 120 Hz. Leave normal GPU DVFS enabled.

## Candidate: app-start CPU boost tail

The shipped `vendor/etc/powerscntbl.xml` maps `MTKPOWER_HINT_PROCESS_CREATE`
to 3 GHz minimum requests on both CPU clusters, a top-app utilization floor of
100%, a DRAM OPP request and task turbo. It declares a 6000 ms hold and a separate
extended hint hold of 30000 ms. These are **configuration requests**, not
measured frequencies or proof the extended hint holds the CPU floor. Confirm
that LieppOS actually issues the hint and how the vendor Power HAL applies it.

The kernel `touch_boost` path is a separate candidate: the source default is
100 ms with no configured CPU OPP floor (the vendor can override it at runtime).
It already has a handoff to FPSGO. Don't remove both mechanisms or cap CPU
clocks globally to test just one of these policies.

## Next connected test

1. Capture `cpu-boost-trace.pbtxt` with Perfetto (text config). Keep brightness
   and refresh fixed; capture a quiet baseline, then launch one test app cold
   and leave it still for at least 32 s. Compare with a warm launch. Inspect CPU
   policy minimum/maximum limits, actual frequencies, idle transitions, and
   ActivityManager launch markers. The config needs no edits to power policy.
2. If the trace confirms a repeatable post-launch frequency floor, make a test
   build reducing **only** the process-create main hold (6000 → 1500 ms as a
   first candidate). Keep the extended hint, launch policy, and thermal/battery
   controls unchanged. Do not ship the experiment before profiling it.
3. Compare pack energy over equal-length launch-and-idle runs (not just peak
   current), along with launch latency and frame timing. Repeat before making
   any policy change permanent. If no persistent floor is seen, don't change
   this timeout; inspect actual touch/FPSGO settings instead.

Separately, confirm the FT3680 fix with at least two completed samples from
`standby-check.sh`, using actual elapsed timestamps. A sample taken after
replugging can include charging and is not a standby endpoint.
