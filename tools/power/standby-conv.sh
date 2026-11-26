#!/system/bin/sh
# LieppOS standby test: does the 2S->1S converter's "audio mode" (SC8510 reg 0x06
# bit 2, stock DT audio-en=1: keeps the switching frequency above the audible
# range at light load) raise the sleep floor? A/B/A/B with the SH366003 coulomb
# counter (remaining capacity, 1 mAh) plus SPM sleep stats.
#   adb push standby-conv.sh /data/local/tmp/ && adb shell 'setsid nohup sh /data/local/tmp/standby-conv.sh >/dev/null 2>&1 &'
# Then unplug, screen off, don't touch. Phases: settle | A stock | B audio off | A | B.
# Stock value is restored at the end or on replug. Result: /data/local/tmp/standby-conv/result.
SETTLE=${SETTLE:-20}; PHASE=${PHASE:-45}
O=/data/local/tmp/standby-conv; mkdir -p $O; R=$O/result
CHG=/sys/class/power_supply/mtk-master-charger/online
REG=/sys/devices/platform/soc/11e01000.i2c/i2c-6/6-0069/registers
plugged() { [ "$(cat $CHG)" = 1 ]; }
lock() { echo lieppos_conv > /sys/power/wake_lock; }
unlock() { echo lieppos_conv > /sys/power/wake_unlock; }
rc() { sed -n 's/^rc_mah=//p' /sys/class/3rd-gauge/battery_info; }
r06() { sed -n 's/^Reg\[06\] = //p' $REG; }
stat() { tr '\n' ' ' < /proc/mtk_lpm/spm/system_stat; }
mark() { # name ; waits 7 s awake so the gauge driver's 5 s monitor refreshes RC
  lock; sleep 7
  echo "$1 epoch=$(date +%s) rc=$(rc) volt=$(sed -n 's/^voltage_mv=//p' /sys/class/3rd-gauge/battery_info) temp=$(sed -n 's/^temp_dc=//p' /sys/class/3rd-gauge/battery_info) reg06=$(r06) | $(stat)" >> $R
  unlock
}
STOCK=$(r06)
setaudio() { lock; if [ "$1" = off ]; then echo "06 $(printf '%x' $((STOCK & ~4)))" > $REG; else echo "06 $(printf '%x' $STOCK)" > $REG; fi; sleep 1; unlock; }
restore() { setaudio on; echo "restored reg06=$(r06) $(date)" >> $R; }
wait_until() { while [ $(date +%s) -lt $1 ]; do plugged && return 1; sleep 10; done; return 0; }
echo "stock reg06=$STOCK airplane=$(settings get global airplane_mode_on) bt=$(settings get global bluetooth_on)" > $R
case "$STOCK" in 0x??) ;; *) echo "cannot read SC8510 reg06" >> $R; exit 1;; esac
echo "waiting for unplug $(date)" > $O/status
while plugged; do sleep 10; done
echo "running since $(date)" > $O/status
T=$(date +%s)
wait_until $((T+SETTLE*60)) || { echo "replugged during settle" >> $R; exit 0; }
n=0
for ph in A B A B; do
  [ $ph = B ] && setaudio off || setaudio on
  mark ${ph}${n}_start
  n=$((n+1))
  wait_until $((T+(SETTLE+n*PHASE)*60)) || { mark END_replug; restore; exit 0; }
  mark ${ph}$((n-1))_end
done
restore
echo "done $(date)" > $O/status
