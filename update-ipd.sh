#!/bin/bash
#
# update-ipd.sh -- rebuild your IPDesigner install from the newest Infor installer.
#
# Usage:
#   ./update-ipd.sh             update to the newest IPD_*.jar found
#   ./update-ipd.sh --check     only say what is installed and what is available
#   ./update-ipd.sh --rollback  swap back to the install from before the last build
#   ./update-ipd.sh --force     rebuild even if that version is already installed
#
# Options:
#   --dest DIR   the install to work on (default: the one found in /Applications,
#                ~/Applications or this folder)
#   --jar FILE   use this installer instead of searching this folder, the folder
#                above it and ~/Downloads
#   --swt-zip FILE, --arch ARCH   passed on to build-ipd-macos.sh
#
# Connections, workspace and your own files carry over; see build-ipd-macos.sh.
#
set -euo pipefail

say()  { printf '\033[1;34m==>\033[0m %s\n' "$*"; }
info() { printf '    %s\n' "$*"; }
die()  { printf '\033[1;31m[x]\033[0m %s\n' "$*" >&2; exit 1; }

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MODE=update; FORCE=0; DEST=""; JAR=""; SWTZIP=""; EXTRA=()
while [ $# -gt 0 ]; do
  case "$1" in
    --check)     MODE=check; shift;;
    --rollback)  MODE=rollback; shift;;
    --force)     FORCE=1; shift;;
    --dest|--jar|--swt-zip|--arch)
      [ $# -ge 2 ] || die "$1 needs a value"
      case "$1" in
        --dest) DEST="$2";; --jar) JAR="$2";; --swt-zip) SWTZIP="$2";;
        --arch) EXTRA+=(--arch "$2");;
      esac
      shift 2;;
    -h|--help)   sed -n '3,22p' "$0"; exit 0;;
    *) die "unknown option: $1 (try --help)";;
  esac
done

. "$HERE/install-lib.sh"
marker() { sed -n "s/^$1=//p" "$DEST/.ipd-macos-build" 2>/dev/null | head -1 || true; }

# --------------------------------------------------------------- install ---
if [ -z "$DEST" ]; then
  FOUND=()
  for d in /Applications/IPDesigner "$HOME/Applications/IPDesigner" "$HERE/IPDesigner"; do
    if is_ipd_install "$d"; then FOUND+=("$d"); fi
  done
  [ "${#FOUND[@]}" -gt 0 ] || die "no IPDesigner install found -- pass --dest DIR"
  if [ "${#FOUND[@]}" -gt 1 ]; then
    printf '    %s\n' "${FOUND[@]}" >&2
    die "more than one install found (above) -- choose one with --dest DIR"
  fi
  DEST="${FOUND[0]}"
fi
[ -d "$DEST" ] || die "$DEST does not exist"
DEST="$(cd "$DEST" && pwd)"
is_ipd_install "$DEST" || die "$DEST is not an IPDesigner install"

# -------------------------------------------------------------- rollback ---
if [ "$MODE" = rollback ]; then
  PREV="$DEST.previous"
  is_ipd_install "$PREV" || die "nothing to roll back to: $PREV is not an IPDesigner install"
  if ipd_running "$DEST"; then die "IPDesigner is running -- quit it first (nothing was changed)"; fi
  say "Carrying over what you added since the update"
  carry_over "$DEST" "$PREV" newer
  # Settings changed since the update belong to you, not to the build.
  if [ -f "$DEST/bpm.properties" ]; then cp -p "$DEST/bpm.properties" "$PREV/bpm.properties"; fi
  if [ -d "$DEST/workspace" ]; then
    cp -Rp "$DEST/workspace" "$PREV/workspace.new"
    rm -rf "$PREV/workspace"; mv "$PREV/workspace.new" "$PREV/workspace"
  fi
  SWAP="$DEST.swap.$$"
  mv "$DEST" "$SWAP" || die "could not move $DEST (nothing was changed)"
  if ! mv "$PREV" "$DEST"; then mv "$SWAP" "$DEST"; die "could not restore $PREV (nothing was changed)"; fi
  mv "$SWAP" "$PREV"
  [ ! -d "$DEST/IPDesigner.app.off" ] || mv "$DEST/IPDesigner.app.off" "$DEST/IPDesigner.app"
  [ ! -d "$PREV/IPDesigner.app" ] || mv "$PREV/IPDesigner.app" "$PREV/IPDesigner.app.off"
  say "Rolled back $DEST to $(marker installer | grep . || echo 'the previous build')"
  info "the build you just left is at $PREV; run --rollback again to return to it"
  exit 0
fi

# ------------------------------------------------------------- installer ---
# IPD_2026.10.05..1083.jar -> 2026 10 05 1083, compared number by number.
version_key() { basename "$1" | sed -e 's/^IPD_//' -e 's/\.jar$//' -e 's/[^0-9]\{1,\}/ /g' \
                | awk '{ for (i = 1; i <= 6; i++) printf "%08d", $i; print "" }'; }
if [ -z "$JAR" ]; then
  BEST=""
  for j in "$HERE"/IPD_*.jar "$HERE"/../IPD_*.jar "$HOME"/Downloads/IPD_*.jar; do
    [ -f "$j" ] || continue
    k="$(version_key "$j")"
    if [ -z "$BEST" ] || [[ "$k" > "$BEST" ]]; then BEST="$k"; JAR="$j"; fi
  done
  [ -n "$JAR" ] || die "no IPD_*.jar in $HERE, the folder above it or ~/Downloads -- download one from Infor, or pass --jar"
fi
[ -f "$JAR" ] || die "$JAR does not exist"

HAVE="$(marker installer)"
if [ -z "$HAVE" ]; then      # built before .ipd-macos-build existed
  v="$(unzip -p "$DEST/lib/jar/bpm-commons.jar" META-INF/MANIFEST.MF 2>/dev/null \
       | tr -d '\r' | sed -n 's/^Landmark-Version: *//p' | head -1 || true)"
  [ -z "$v" ] || HAVE="IPD_$v.jar"
fi
NEW="$(basename "$JAR")"
say "IPDesigner at $DEST"
info "installed : ${HAVE:-unknown}"
info "available : $NEW"
OLDER=0; SAME=0
if [ -n "$HAVE" ]; then
  if [ "$(version_key "$HAVE")" = "$(version_key "$NEW")" ]; then SAME=1
  elif [[ "$(version_key "$HAVE")" > "$(version_key "$NEW")" ]]; then OLDER=1; fi
fi

if [ "$MODE" = check ]; then
  if [ "$SAME" = 1 ]; then info "up to date"
  elif [ "$OLDER" = 1 ]; then info "the installed version is newer"
  else info "run ./update-ipd.sh to install it"; fi
  exit 0
fi
if [ "$FORCE" = 0 ] && [ "$SAME" = 1 ]; then info "already up to date (--force rebuilds it anyway)"; exit 0; fi
if [ "$FORCE" = 0 ] && [ "$OLDER" = 1 ]; then die "$NEW is older than what is installed -- use --rollback, or --force to go ahead"; fi

# Stay on the SWT this install was built with unless told otherwise.
if [ -z "$SWTZIP" ]; then
  z="$(marker swtzip)"
  if [ -n "$z" ] && [ -f "$HERE/vendor/$z" ]; then SWTZIP="$HERE/vendor/$z"; fi
fi
if [ -n "$SWTZIP" ]; then EXTRA+=(--swt-zip "$SWTZIP"); fi

exec "$HERE/build-ipd-macos.sh" --jar "$JAR" --dest "$DEST" ${EXTRA[@]+"${EXTRA[@]}"}
