#!/system/bin/sh
# LieppOS standby A/B test: screen-off drain per radio configuration, measured with
# the SH366003 coulomb counter (remaining capacity, 1 mAh) plus SPM sleep stats.
#   adb push standby-ab.sh /data/local/tmp/ && adb shell 'setsid nohup sh /data/local/tmp/standby-ab.sh >/dev/null 2>&1 &'
# Then unplug, screen off, don't touch. Phases (wall-clock minutes, boundaries land
# on the phone's next natural wakeup, exact times are logged):
#   settle (not counted) | A: as configured | B: Bluetooth + NFC off | C: + airplane mode
# Everything is restored at the end (or on replug). Result: /data/local/tmp/standby-ab/result.
SETTLE=${SETTLE:-20}; PHASE=${PHASE:-40}
O=/data/local/tmp/standby-ab; mkdir -p $O; R=$O/result
CHG=/sys/class/power_supply/mtk-master-charger/online
plugged() { [ "$(cat $CHG)" = 1 ]; }
lock() { echo lieppos_ab > /sys/power/wake_lock; }
unlock() { echo lieppos_ab > /sys/power/wake_unlock; }
rc() { sed -n 's/^rc_mah=//p' /sys/class/3rd-gauge/battery_info; }
stat() { tr '\n' ' ' < /proc/mtk_lpm/spm/system_stat; }
mark() { # name ; waits 7 s awake so the driver's 5 s monitor refreshes RC
  lock; sleep 7
  echo "$1 epoch=$(date +%s) rc=$(rc) volt=$(sed -n 's/^voltage_mv=//p' /sys/class/3rd-gauge/battery_info) temp=$(sed -n 's/^temp_dc=//p' /sys/class/3rd-gauge/battery_info) susp_ok=$(cat /sys/power/suspend_stats/success) | $(stat)" >> $R
  unlock
}
BT0=$(settings get global bluetooth_on); NFC0=$(dumpsys nfc | grep -m1 -c 'mState=on'); AP0=$(settings get global airplane_mode_on)
restore() {
  lock
  [ "$AP0" = 1 ] || cmd connectivity airplane-mode disable
  [ "$BT0" = 1 ] && cmd bluetooth_manager enable
  [ "$NFC0" = 1 ] && svc nfc enable
  echo "restored $(date)" >> $R; unlock
}
wait_until() { # epoch ; returns 1 if replugged
  while [ $(date +%s) -lt $1 ]; do plugged && return 1; sleep 10; done; return 0
}
echo "config bt=$BT0 nfc=$NFC0 airplane=$AP0 wifi=$(settings get global wifi_on) data=$(settings get global mobile_data) location=$(settings get secure location_mode)" > $R
echo "waiting for unplug $(date)" > $O/status
while plugged; do sleep 10; done
echo "running since $(date)" > $O/status
T=$(date +%s)
wait_until $((T+SETTLE*60)) || { echo "replugged during settle" >> $R; exit 0; }
mark A_start
wait_until $((T+(SETTLE+PHASE)*60)) || { mark END_replug; restore; exit 0; }
mark A_end
lock; cmd bluetooth_manager disable; svc nfc disable; sleep 3; unlock
mark B_start
wait_until $((T+(SETTLE+2*PHASE)*60)) || { mark END_replug; restore; exit 0; }
mark B_end
lock; cmd connectivity airplane-mode enable; sleep 3; unlock
mark C_start
wait_until $((T+(SETTLE+3*PHASE)*60)) || { mark END_replug; restore; exit 0; }
mark C_end
restore
echo "done $(date)" > $O/status
