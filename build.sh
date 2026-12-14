#!/usr/bin/env bash
#
# Build LieppOS / LineageOS 24 for the Ulefone Armor 29 Pro (gq5012bf1),
# then print where the built images are.
#
# Kept in device/ulefone/gq5012bf1/build.sh; the top of the LineageOS 24 tree
# has a symlink to it (ln -s ../LieppOS_kernel/android/device/ulefone/gq5012bf1/build.sh
# build.sh). Run it through that symlink: the tree top is where it is called.
#
# Usage:
#   ./build.sh                       # full build (m droid) of the personal flavor
#   FLAVOR=vanilla ./build.sh        # another flavor
#   ./build.sh systemimage           # any extra args are passed to `m`
#
# Flavors (vendor/lieppos/config/common_full_phone.mk):
#   personal  complete microG + Aurora Store (owner build)
#   semi      complete microG + Aurora Store
#   vanilla   no microG, no Google apps
#
# Environment overrides:
#   FLAVOR    LieppOS flavor          (default: personal)
#   OS_ROOT   LieppOS Android repos   (default: ../LieppOS_kernel/android)
#   PRODUCT   lunch product           (default: lineage_gq5012bf1)
#   RELEASE   release config          (default: cp2a)
#   VARIANT   build variant           (default: user; VARIANT=userdebug for adb root
#             and the debug-only tools)
#   JOBS      parallel jobs           (default: number of CPUs selected below)
#
# Run from a terminal, it asks two questions (Enter = default):
#   1. NUMA nodes: 0+1 (32 threads, default), 0+1+2 (48) or all four (64)
#   2. clean: incremental (default), installclean, or full clean (rm out/)
# Without a terminal (nohup, agents, CI) it never asks: nodes 0+1 and an
# incremental build, unless set explicitly by the owner with
#   LIEPPOS_NODES=01|012|0123|3       NUMA nodes to build on (3 = node 3's CPUs
#                                     only, memory from node 0; owner's choice)
#   LIEPPOS_CLEAN=none|installclean|full
# Owner rule (AGENTS.md): agents use nodes 0 and 1 only; nodes 2 and 3 are for
# the owner to choose here. The script re-executes itself under numactl.
#   SKIP_FLAVOR_CHECK=1               skip the post-build flavor verification
#   LIEPPOS_CCACHE_DIR                ccache dir (default /mnt/SamsungSSD/.ccache-lieppos)
#   LIEPPOS_NO_CCACHE=1               build without ccache (costs a full native rebuild)
#
set -euo pipefail

TOP="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
[ -f "$TOP/build/envsetup.sh" ] || {
    echo "ERROR: run ./build.sh from the top of the LineageOS 24 tree (symlink to device/ulefone/gq5012bf1/build.sh)" >&2
    exit 1
}
OS_ROOT="${OS_ROOT:-$(cd "$TOP/.." && pwd)/LieppOS_kernel/android}"
PRODUCT="${PRODUCT:-lineage_gq5012bf1}"
RELEASE="${RELEASE:-cp2a}"
VARIANT="${VARIANT:-user}"
FLAVOR="${FLAVOR:-personal}"
DEVICE="gq5012bf1"

# LieppOS-owned repos that live outside this checkout. Each one is
# bind-mounted into the source tree at the same relative path (Soong does not
# scan symlinked directories). Mounts last until reboot or `umount`; without
# passwordless sudo they are made in a private mount namespace for this run.
LINKS=(
    "device/ulefone/$DEVICE"
    "vendor/ulefone/$DEVICE"
    "vendor/lieppos"
)

log()  { printf '\033[1;32m==>\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33m!!\033[0m %s\n' "$*" >&2; }
die()  { printf '\033[1;31mERROR:\033[0m %s\n' "$*" >&2; exit 1; }

# --- Questions: NUMA nodes and cleaning (asked once, before re-executing) ----
node_cpus() { cat "/sys/devices/system/node/node$1/cpulist"; }

if [ -z "${LIEPPOS_NUMA:-}" ]; then
    if [ -t 0 ] && [ -r /dev/tty ]; then
        if [ -z "${LIEPPOS_NODES:-}" ]; then
            {
                echo
                echo "NUMA nodes to build on:"
                echo "  1) nodes 0+1      32 threads, memory node 0   (default)"
                echo "  2) nodes 0+1+2    48 threads, memory nodes 0+2"
                echo "  3) all 4 nodes    64 threads, memory nodes 0+2"
            } >/dev/tty
            read -r -p "choice [1]: " a </dev/tty
            case "${a:-1}" in
                1) LIEPPOS_NODES=01 ;; 2) LIEPPOS_NODES=012 ;; 3) LIEPPOS_NODES=0123 ;;
                *) die "invalid choice '$a'" ;;
            esac
        fi
        if [ -z "${LIEPPOS_CLEAN:-}" ]; then
            {
                echo
                echo "Clean before building?"
                echo "  1) no, incremental build                                    (default)"
                echo "  2) installclean: drop staged partitions/images, keep compiled code"
                echo "  3) full clean: delete out/ and rebuild everything (hours)"
            } >/dev/tty
            read -r -p "choice [1]: " a </dev/tty
            case "${a:-1}" in
                1) LIEPPOS_CLEAN=none ;; 2) LIEPPOS_CLEAN=installclean ;;
                3) read -r -p "Delete all of out/ ($(du -sh "$TOP/out" 2>/dev/null | cut -f1))? type yes: " c </dev/tty
                   [ "$c" = yes ] || die "full clean not confirmed"
                   LIEPPOS_CLEAN=full ;;
                *) die "invalid choice '$a'" ;;
            esac
        fi
    fi
    export LIEPPOS_NODES="${LIEPPOS_NODES:-01}" LIEPPOS_CLEAN="${LIEPPOS_CLEAN:-none}"
fi
case "${LIEPPOS_CLEAN:-none}" in none|installclean|full) ;; *)
    die "LIEPPOS_CLEAN must be none, installclean or full" ;;
esac

# --- NUMA binding ----------------------------------------------------------
# Nodes 1 and 3 have CPUs but no memory, and libnuma rejects memoryless nodes
# in --cpunodebind, so bind to the selected nodes' CPUs explicitly and take
# memory from the memory nodes among them (0, and 2 when selected).
case "${LIEPPOS_NODES:-01}" in
    01)   NUMA_CPUS="$(node_cpus 0),$(node_cpus 1)"; NUMA_MEM=0 ;;
    012)  NUMA_CPUS="$(node_cpus 0),$(node_cpus 1),$(node_cpus 2)"; NUMA_MEM=0,2 ;;
    0123) NUMA_CPUS="$(node_cpus 0),$(node_cpus 1),$(node_cpus 2),$(node_cpus 3)"; NUMA_MEM=0,2 ;;
    3)    NUMA_CPUS="$(node_cpus 3)"; NUMA_MEM=0 ;;  # node 3 has no local memory
    *)    die "LIEPPOS_NODES must be 01, 012, 0123 or 3" ;;
esac
if [ -z "${LIEPPOS_NUMA:-}" ]; then
    command -v numactl >/dev/null || die "numactl is required"
    export LIEPPOS_NUMA=1
    exec numactl --physcpubind="$NUMA_CPUS" --membind="$NUMA_MEM" -- "$TOP/build.sh" "$@"
fi
# Verify the binding really is the selected set (nothing outside it).
outside=$(python3 -c 'import os,sys
def r(s): return {c for p in s.split(",") for c in (range(int(p.split("-")[0]),int(p.split("-")[-1])+1))}
print(sorted(os.sched_getaffinity(0) - r(sys.argv[1])))' "$NUMA_CPUS")
[ "$outside" = "[]" ] || die "running on CPUs outside NUMA nodes $LIEPPOS_NODES: $outside"
JOBS="${JOBS:-$(nproc)}"      # nproc honours the binding: 32, 48 or 64
log "NUMA nodes $(echo "$LIEPPOS_NODES" | sed 's/./&+/g; s/+$//'): $(nproc) CPUs, memory node(s) $NUMA_MEM, -j$JOBS; clean: $LIEPPOS_CLEAN"

cd "$TOP"
[ -f build/envsetup.sh ] || die "$TOP is not an Android source tree"
[ -d "$OS_ROOT" ]        || die "OS_ROOT not found: $OS_ROOT"
case "$FLAVOR" in personal|semi|vanilla) ;; *)
    die "unknown FLAVOR '$FLAVOR' (personal, semi, vanilla)" ;;
esac

# --- Bind-mount LieppOS repos into the tree ---------------------------------
same_dir() { [ "$(stat -c %d:%i "$1")" = "$(stat -c %d:%i "$2")" ]; }

if [ -z "${LIEPPOS_MOUNT_NS:-}" ]; then
    need_mount=0
    for rel in "${LINKS[@]}"; do
        [ -d "$TOP/$rel" ] && same_dir "$TOP/$rel" "$(readlink -f "$OS_ROOT/$rel")" 2>/dev/null || need_mount=1
    done
    if [ "$need_mount" = 1 ] && ! sudo -n true 2>/dev/null; then
        # No persistent mounts and no passwordless sudo: rerun this script in a
        # private user+mount namespace. Inside it the bind mounts need no root,
        # files are still created with the caller's uid, and the mounts vanish
        # when the build ends.
        log "bind mounts missing and sudo needs a password; using a private mount namespace"
        export LIEPPOS_MOUNT_NS=1
        # Inside the namespace the caller is uid 0; keep the build identity.
        export BUILD_USERNAME="${BUILD_USERNAME:-$(id -un)}"
        exec unshare --map-root-user --mount --propagation private -- "$TOP/build.sh" "$@"
    fi
fi
MOUNT=(sudo mount)
[ -n "${LIEPPOS_MOUNT_NS:-}" ] && MOUNT=(mount)

RETIRED="$TOP.retired/$(date +%Y%m%dT%H%M%S)"
for rel in "${LINKS[@]}"; do
    src="$(readlink -f "$OS_ROOT/$rel")"         # OS_ROOT entries may be symlinks
    dst="$TOP/$rel"
    [ -d "$src" ] || die "missing source repo: $src"

    if [ -L "$dst" ]; then
        rm "$dst"                                  # old symlink only
    elif [ -d "$dst" ] && same_dir "$dst" "$src"; then
        log "mounted $rel"; continue
    elif [ -d "$dst" ] && mountpoint -q "$dst"; then
        die "$dst is a mount of something else; unmount it first"
    elif [ -e "$dst" ] && [ -n "$(ls -A "$dst" 2>/dev/null)" ]; then
        # An old real copy would shadow/duplicate the LieppOS repo. Move it
        # out of the source tree (never delete it) so Soong cannot see it.
        mkdir -p "$(dirname "$RETIRED/$rel")"
        mv "$dst" "$RETIRED/$rel"
        warn "moved old copy $rel -> $RETIRED/$rel"
    fi
    mkdir -p "$dst"
    "${MOUNT[@]}" --bind "$src" "$dst"
    same_dir "$dst" "$src" || die "bind mount failed for $rel"
    log "mounted $rel <- $src"
done

# What is being built: branch and commit of each LieppOS repo.
for rel in "${LINKS[@]}"; do
    g=(git -c safe.directory='*' -C "$TOP/$rel")
    dirty=""; [ -n "$("${g[@]}" status --porcelain 2>/dev/null | head -1)" ] && dirty=" +uncommitted changes"
    log "$rel: $("${g[@]}" rev-parse --abbrev-ref HEAD 2>/dev/null) $("${g[@]}" log -1 --format='%h %s' 2>/dev/null | cut -c1-70)$dirty"
done

# --- LieppOS flavor: patches + pinned, verified prebuilts ---------------------
log "LieppOS flavor: $FLAVOR"
vendor/lieppos/tools/lieppos-prepare.sh "$FLAVOR" "device/ulefone/$DEVICE"
export LIEPPOS_FLAVOR="$FLAVOR"

# --- Pinned build environment --------------------------------------------------
# Soong bakes some environment variables into every command line, so a build
# started from a different shell (e.g. one without ~/.zshrc) changes the
# commands and siso rebuilds everything that depends on them. USE_CCACHE=1
# adds -Wno-unused-command-line-argument to every C/C++ compile (it does not
# enable ccache: that needs CC_WRAPPER), so toggling it recompiles all native
# code and then everything built by the relinked host tools. Pin these so
# every build of this tree agrees. Change them only deliberately: each change
# costs one full rebuild.
export USE_CCACHE=1
unset RBE_CXX_POOL USE_RBE

# ccache for C/C++ compiles (soong runs it via CC_WRAPPER; USE_CCACHE alone
# does nothing). Cache on the Samsung SSD; size and hashing settings are in
# $LIEPPOS_CCACHE_DIR/ccache.conf (max_size 60G, compiler_check content).
# Keep CC_WRAPPER identical between builds: it is part of every compile command.
LIEPPOS_CCACHE_DIR="${LIEPPOS_CCACHE_DIR:-/mnt/SamsungSSD/.ccache-lieppos}"
if [ -z "${LIEPPOS_NO_CCACHE:-}" ]; then
    command -v ccache >/dev/null || die "ccache not installed (or set LIEPPOS_NO_CCACHE=1)"
    [ -d "$LIEPPOS_CCACHE_DIR" ] && [ -w "$LIEPPOS_CCACHE_DIR" ] \
        || die "ccache dir $LIEPPOS_CCACHE_DIR missing or not writable (SSD mounted?)"
    export CC_WRAPPER="$(command -v ccache)"
    export CCACHE_EXEC="$CC_WRAPPER"
    export CCACHE_DIR="$LIEPPOS_CCACHE_DIR"
    export CCACHE_BASEDIR="$TOP"
    # ~/.zshrc sets these; let ccache.conf in the cache dir decide instead.
    unset CCACHE_MAXSIZE CCACHE_COMPRESS CCACHE_COMPRESSLEVEL CCACHE_COMPILERCHECK
    log "ccache: $CCACHE_DIR ($(ccache -k max_size) max)"
else
    unset CC_WRAPPER CCACHE_EXEC
    warn "ccache disabled (LIEPPOS_NO_CCACHE)"
fi
for v in $(env | sed -n 's/^\(ALLOW_[A-Z_]*\|AUTO_[A-Z_]*_INITIALIZE\|AUTO_UNINITIALIZE\|CLANG_DEFAULT_DEBUG_LEVEL\|DISABLE_LTO\|WITH_TIDY[A-Z_]*\|SANITIZE_[A-Z_]*\|LLVM_PREBUILTS_VERSION\|LLVM_NEXT\|ART_[A-Z_]*\)=.*/\1/p'); do
    warn "unsetting $v (changes command lines for the whole tree)"
    unset "$v"
done
export BUILD_USERNAME="${BUILD_USERNAME:-$(id -un)}"

# --- Build -------------------------------------------------------------------
log "lunch $PRODUCT-$RELEASE-$VARIANT"
set +u                        # envsetup.sh is not nounset-clean
# shellcheck disable=SC1091
source build/envsetup.sh >/dev/null
lunch "$PRODUCT-$RELEASE-$VARIANT"
set -u

PRODUCT_OUT="${ANDROID_PRODUCT_OUT:-$TOP/out/target/product/$DEVICE}"

case "$LIEPPOS_CLEAN" in
    full)
        log "full clean: m clean (deletes out/)"
        m clean ;;
    installclean)
        log "installclean: dropping staged partitions and images"
        m installclean ;;
esac

# All flavors share one product out directory. Staging directories are packed
# as they are, so switching flavors must drop the previous flavor's files.
stamp="$PRODUCT_OUT/.lieppos_flavor"
if [ "$LIEPPOS_CLEAN" = none ] && [ -d "$PRODUCT_OUT" ] && [ "$(cat "$stamp" 2>/dev/null)" != "$FLAVOR" ]; then
    log "flavor changed ($(cat "$stamp" 2>/dev/null || echo unknown) -> $FLAVOR): m installclean"
    m installclean
fi

start=$(date +%s)
log "m -j$JOBS $*"
m -j"$JOBS" "$@"
elapsed=$(( $(date +%s) - start ))
mkdir -p "$PRODUCT_OUT"
echo "$FLAVOR" > "$stamp"

# --- Report ------------------------------------------------------------------
echo
log "Build finished in $((elapsed / 60))m $((elapsed % 60))s"
log "Images in: $PRODUCT_OUT"
echo
printf '  %-5s %10s  %s\n' "" "SIZE" "IMAGE"
shopt -s nullglob
found=0
for img in "$PRODUCT_OUT"/*.img; do
    found=1
    tag="     "
    [ "$(stat -c %Y "$img")" -ge "$start" ] && tag="[new]"
    printf '  %-5s %10s  %s\n' "$tag" "$(du -h "$img" | cut -f1)" "$img"
done
[ "$found" = 1 ] || warn "no .img files found in $PRODUCT_OUT"
echo
echo "  [new] = rebuilt or updated by this run"

[ -n "${CC_WRAPPER:-}" ] && { echo; log "ccache"; ccache -s | sed -n '1,8p'; }

if [ -z "${SKIP_FLAVOR_CHECK:-}" ] && [ $# -eq 0 ]; then
    echo
    log "verifying flavor $FLAVOR"
    vendor/lieppos/tools/check-flavor.py "$FLAVOR" "$PRODUCT_OUT"
fi
