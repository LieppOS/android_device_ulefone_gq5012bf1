#!/system/bin/sh
# LieppOS standby check: after unplug, settle, then log the SH366003 remaining
# capacity (1 mAh steps), PMIC charge and SPM sleep stats for a bounded run.
# Build wake-sleep.c and install the executable as /data/local/tmp/lieppos-wake-sleep.
# Result: /data/local/tmp/standby-check/result. Compare pack RC (a learned
# estimate) with the separate MT6375 accumulated charge; keep PMIC units raw.
SETTLE=${SETTLE:-20}; STEP=${STEP:-30}; COUNT=${COUNT:-16}
WAKE_SLEEP=${WAKE_SLEEP:-/data/local/tmp/lieppos-wake-sleep}
for value in "$SETTLE" "$STEP" "$COUNT"; do
  case "$value" in ''|0*|*[!0-9]*) exit 2;; esac
  [ "$value" -le 60 ] || exit 2
done
[ -x "$WAKE_SLEEP" ] || exit 2
O=/data/local/tmp/standby-check; mkdir -p $O; R=$O/result
CHG=/sys/class/power_supply/mtk-master-charger/online
plugged() { [ "$(cat $CHG)" = 1 ]; }
mark() {
  echo 'lieppos_chk 30000000000' > /sys/power/wake_lock || return 2
  sleep 7
  gauge=$(awk -F= '{v[$1]=$2} END {printf "rc=%s volt=%s temp=%s soc=%s fcc=%s gauging=%s", v["rc_mah"], v["voltage_mv"], v["temp_dc"], v["soc"], v["fcc_mah"], v["gauging_status"]}' /sys/class/3rd-gauge/battery_info)
  direct=$(head -n 1 /sys/class/3rd-gauge/power_now 2>/dev/null) || direct='unavailable'
  car=$(head -n 1 /sys/class/power_supply/mtk-gauge/coulomb_get 2>/dev/null) || car='unavailable'
  ui_counter=$(head -n 1 /sys/class/power_supply/battery/charge_counter 2>/dev/null) || ui_counter='unavailable'
  sample="$1 epoch=$(date +%s) $gauge pmic_car=$car ui_counter_uah=$ui_counter | pack_raw: $direct | $(tr '\n' ' ' < /proc/mtk_lpm/spm/system_stat)"
  echo lieppos_chk > /sys/power/wake_unlock
  plugged && return 1
  printf '%s\n' "$sample" >> "$R"
}
finish() {
  echo "$1; use only the completed M samples" >> "$R"
  echo "$1: $(date)" > "$O/status"
  exit "$2"
}
wait_sample() {
  "$WAKE_SLEEP" "$1" || finish 'error: wake timer failed' 1
  if plugged; then finish 'done (replug before sample)' 0; fi
}
echo "start $(date) airplane=$(settings get global airplane_mode_on) bt=$(settings get global bluetooth_on) wake=boottime_alarm step_min=$STEP count=$COUNT" > "$R"
echo "waiting for unplug $(date)" > "$O/status"
while plugged; do sleep 5; done
echo "running since $(date)" > "$O/status"
wait_sample "$((SETTLE*60))"
n=0
while :; do
  mark "M$n"
  case $? in
    1) finish 'done (replug while sampling)' 0;;
    2) finish 'error: cannot acquire sampling wake lock' 1;;
  esac
  [ "$n" -lt "$COUNT" ] || break
  n=$((n+1))
  wait_sample "$((STEP*60))"
done
finish 'done (all samples captured)' 0
