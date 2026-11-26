#!/system/bin/sh
# LieppOS standby check: after unplug, settle, then log the SH366003 remaining
# capacity (1 mAh steps) and SPM sleep stats every hour until replug.
#   adb push standby-check.sh /data/local/tmp/ && adb shell 'setsid nohup sh /data/local/tmp/standby-check.sh >/dev/null 2>&1 &'
# Result: /data/local/tmp/standby-check/result (pack mA = mAh delta / hours).
SETTLE=${SETTLE:-20}; STEP=${STEP:-60}
O=/data/local/tmp/standby-check; mkdir -p $O; R=$O/result
CHG=/sys/class/power_supply/mtk-master-charger/online
plugged() { [ "$(cat $CHG)" = 1 ]; }
rc() { sed -n 's/^rc_mah=//p' /sys/class/3rd-gauge/battery_info; }
mark() {
  echo lieppos_chk > /sys/power/wake_lock; sleep 7
  echo "$1 epoch=$(date +%s) rc=$(rc) volt=$(sed -n 's/^voltage_mv=//p' /sys/class/3rd-gauge/battery_info) | $(tr '\n' ' ' < /proc/mtk_lpm/spm/system_stat | cut -c1-200)" >> $R
  echo lieppos_chk > /sys/power/wake_unlock
}
echo "start $(date) airplane=$(settings get global airplane_mode_on) bt=$(settings get global bluetooth_on)" > $R
echo "waiting for unplug $(date)" > $O/status
while plugged; do sleep 10; done
echo "running since $(date)" > $O/status
T=$(date +%s); n=0
while [ $(date +%s) -lt $((T+SETTLE*60)) ]; do plugged && { echo "replugged during settle" >> $R; exit 0; }; sleep 10; done
mark M0
while true; do
  n=$((n+1)); E=$((T+(SETTLE+n*STEP)*60))
  while [ $(date +%s) -lt $E ]; do plugged && { mark END; echo "done (replug) $(date)" > $O/status; exit 0; }; sleep 10; done
  mark M$n
done
