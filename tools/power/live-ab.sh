#!/system/bin/sh
# LieppOS live A/B current test while USB is plugged: charger power path is
# disabled so the system runs from the battery, then the SH366003 pack current
# is averaged per phase. Usage: live-ab.sh "<cmd A>" "<cmd B>" [rounds] [samples]
# Power path is always re-enabled on exit.
P=/sys/devices/platform/charger/enable_power_path
A="$1"; B="$2"; ROUNDS=${3:-3}; N=${4:-25}
trap 'echo 1 > $P' EXIT INT TERM HUP
cur() { sed -n 's/^current_ma=//p' /sys/class/3rd-gauge/battery_info; }
avg() { s=0; i=0; while [ $i -lt $N ]; do s=$((s + $(cur))); i=$((i+1)); sleep 1; done; echo $((s / N)); }
echo 0 > $P; sleep 6
r=0; ta=0; tb=0
while [ $r -lt $ROUNDS ]; do
  eval "$A"; sleep 3; a=$(avg)
  eval "$B"; sleep 3; b=$(avg)
  echo "round $r: A=${a}mA B=${b}mA"
  ta=$((ta+a)); tb=$((tb+b)); r=$((r+1))
done
eval "$A"
echo "mean A=$((ta/ROUNDS))mA B=$((tb/ROUNDS))mA delta(B-A)=$(((tb-ta)/ROUNDS))mA (pack, negative=discharge)"
