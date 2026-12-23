#!/bin/bash
#
# compile-helpers.sh -- rebuild the committed resources/*.class files after editing
# their .java sources. Only needed when changing the port itself; a normal build
# uses the committed classes.
#
# Usage: ./compile-helpers.sh /path/to/an/IPDesigner/install
#
# The install supplies the Eclipse, SWT and Infor classes to compile against.
set -euo pipefail
cd "$(dirname "$0")"
INST="${1:?usage: ./compile-helpers.sh /path/to/IPDesigner}"
[ -d "$INST/plugins" ] || { echo "$INST is not an IPDesigner install" >&2; exit 1; }

OUT="$(mktemp -d)"; trap 'rm -rf "$OUT"' EXIT
CP="$(find "$INST/plugins" "$INST/lib/jar" -name '*.jar' | tr '\n' ':')"
# Without debug info the output depends only on the sources and the JDK.
javac -g:none -nowarn -source 17 -target 17 -proc:none -implicit:none \
      -cp "$CP" -d "$OUT" resources/*.java 2>&1 | grep -v '^warning:\|^[0-9]* warning' || true
for src in resources/*.java; do
  name="$(basename "$src" .java)"
  find "$OUT" -name "$name.class" | grep -q . || { echo "failed to compile $src" >&2; exit 1; }
done
rm -f resources/*.class
find "$OUT" -name '*.class' -exec cp {} resources/ \;
echo "compiled: $(ls resources/*.class | wc -l | tr -d ' ') classes"
