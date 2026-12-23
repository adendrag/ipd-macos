# Shared by build-ipd-macos.sh and update-ipd.sh. Expects info() to be defined.

is_ipd_install() {
  [ -f "$1/IPDesigner.cfg" ] && [ -f "$1/configuration/config.ini" ] \
    && ls "$1"/plugins/com.lawson.bpm.designer*.jar >/dev/null 2>&1
}

# The launcher starts java with "-install <root> -configuration ...".
ipd_running() {
  ps -axww -o command= 2>/dev/null | grep -F -- "-install $1 -configuration" | grep -qv grep
}

# carry_over FROM TO LABEL -- copy what the user put in one install into another:
# every top-level entry TO does not have, and every process saved inside a folder it
# does. A process that differs (an edited sample, or one Infor updated) is copied
# as "name (LABEL).lpd", so nothing is overwritten and nothing is lost.
carry_over() {
  local from="$1" to="$2" label="$3" kept=0 f n rel stem i
  for f in "$from"/* "$from"/.[!.]*; do
    n="$(basename "$f")"
    [ -e "$f" ] || continue
    case "$n" in .DS_Store|.ipd-macos-build|windows-only|install|bpm.properties.bak|IPDesigner.app*|*.exe|*.ini) continue;; esac
    [ -e "$to/$n" ] || { cp -Rp "$f" "$to/$n"; kept=$((kept + 1)); info "kept $n"; }
  done
  while IFS= read -r f; do
    rel="${f#"$from"/}"
    if [ ! -e "$to/$rel" ]; then
      mkdir -p "$(dirname "$to/$rel")"; cp -p "$f" "$to/$rel"
    elif ! cmp -s "$f" "$to/$rel"; then
      stem="${rel%.*} ($label"; i=2; rel="$stem).lpd"
      while [ -e "$to/$rel" ] || [ -e "$from/$rel" ]; do rel="$stem $i).lpd"; i=$((i + 1)); done
      cp -p "$f" "$to/$rel"
    else
      continue
    fi
    kept=$((kept + 1)); info "kept $rel"
  done < <(find "$from" -path "$from/workspace" -prune -o -type f -name '*.lpd' -print)
  info "$kept item(s) carried over"
}
