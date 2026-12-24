#!/bin/sh
# Usage: ./install.sh <Living Worlds server folder> [undo]
[ -n "$1" ] || { echo "Usage: $0 <Living Worlds server folder> [undo]"; exit 1; }
JAVA="$1/jre/bin/java"; [ -x "$JAVA" ] || JAVA=java
exec "$JAVA" -Dstreet.home="$(cd "$(dirname "$0")" && pwd)" "$(dirname "$0")/Install.java" "$@"
