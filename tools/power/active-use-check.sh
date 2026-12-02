#!/system/bin/sh
# Bounded, read-only use test for GQ5012BF1. No wake lock, charger override,
# foreground app names, or screen changes. Ordinary sleep is intentional:
# this is for interactive use, not deep-suspend timing.
set -u
OUT=${OUT:-/data/local/tmp/active-use-check}
USB=/sys/class/power_supply/mtk-master-charger/online
CAR=/sys/class/power_supply/mtk-gauge/coulomb_get
PACK=/sys/class/3rd-gauge/power_now
INTERVAL=15
DURATION=$((16 * 60 * 60))  # Maximum elapsed time after unplugging.

read_usb() { head -n 1 "$USB"; }
now() { awk '{printf "%d",$1}' /proc/uptime; }
record() {
    t=$(now)
    car=$(head -n 1 "$CAR") || return 1
    pack=$(head -n 1 "$PACK") || return 1
    state=$(dumpsys power | awk '/mWakefulness=/ && !seen {sub(/^.*mWakefulness=/, ""); print $1; seen=1}')
    hz=na; brightness=na
    if [ "$state" = Awake ]; then
        hz=$(cmd display get-active-mode 0 | awk '/Refresh Rate:/ {print $(NF-1)}')
        brightness=$(cmd display get-brightness)
    fi
    [ "${car#-}" != '' ] && [ -n "$pack" ] || return 1
    printf 't=%s epoch=%s state=%s pmic_car=%s hz=%s brightness=%s %s\n' \
        "$t" "$(date +%s)" "${state:-unknown}" "$car" "${hz:-na}" "${brightness:-na}" "$pack"
}

if [ "${1:-}" = --probe ]; then record; exit $?; fi
[ -r "$USB" ] && [ -r "$CAR" ] && [ -r "$PACK" ] || exit 1
umask 077
mkdir -p "$OUT" || exit 1
status() { printf '%s: %s\n' "$1" "$(date)" > "$OUT/status"; }
finish() { status "$1"; exit "$2"; }
trap 'finish stopped 0' HUP INT TERM
: > "$OUT/result" || exit 1
status 'waiting for unplug'
while :; do
    case $(read_usb) in
        0) break;;
        1) sleep 2;;
        *) finish 'error reading USB state' 1;;
    esac
done
status running
start=$(now)
while [ "$(now)" -lt "$((start+DURATION))" ]; do
    case $(read_usb) in
        0) ;;
        1) finish 'done (replugged)' 0;;
        *) finish 'error reading USB state' 1;;
    esac
    sample=$(record) || finish 'error reading gauges' 1
    case $(read_usb) in
        0) printf '%s\n' "$sample" >> "$OUT/result" || finish 'error saving sample' 1;;
        1) finish 'done (replugged during sample)' 0;;
        *) finish 'error reading USB state' 1;;
    esac
    sleep "$INTERVAL"
done
finish 'done (time limit)' 0
