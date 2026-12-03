#!/usr/bin/env bash
# Tests the /usr/local/bin/polarmanager wrapper that install.sh writes (fake java, runuser and id).
set -euo pipefail
cd "$(dirname "$0")/../.."
T="$(mktemp -d)"; trap 'rm -rf "$T"' EXIT
mkdir -p "$T/bin"
JAVA_BIN="$T/bin/java" WRAPPER_MARK=mark bash -c "cat <<WRAPPER
$(sed -n '/<<WRAPPER$/,/^WRAPPER$/p' deploy/polarmanager/install.sh | sed '1d;$d')
WRAPPER" >"$T/pm"
sed -i "s#^JAR=.*#JAR=$T/jar#; s#/usr/local/lib/polarsystems/instances.sh#$T/instances.sh#" "$T/pm"
cat >"$T/bin/java" <<'J'
#!/bin/sh
echo "JAVA $*"; for a in "$@"; do [ -f "$a" ] && case $a in */icon) echo "ICON=$(cat "$a")";; esac; done; exit 0
J
printf '#!/bin/sh\necho "INSTANCES $*"\n' >"$T/instances.sh"
printf '#!/bin/sh\necho "RUNUSER $*"; shift 3; exec "$@"\n' >"$T/bin/runuser"
cat >"$T/bin/id" <<'J'
#!/bin/sh
[ "$1" = -u ] && echo "${FAKE_UID:-0}" || echo "${FAKE_USER:-root}"
J
printf "#!/bin/sh\nexit 0\n" >"$T/bin/chown"
chmod +x "$T"/bin/* "$T/instances.sh"
touch "$T/jar"
run() { PATH="$T/bin:$PATH" sh "$T/pm" "$@" 2>&1 || true; }
fail() { echo "FAIL: $*"; exit 1; }
has() { grep -q -- "$2" <<<"$1" || fail "expected '$2' in: $1"; }
hasnt() { ! grep -q -- "$2" <<<"$1" || fail "unexpected '$2' in: $1"; }

for c in "backup now" "log --since 1h" "server set x --address a" "links" "unlink" "link bot --local" "futurecmd x"; do
  o="$(run $c)"; has "$o" "RUNUSER -u polarmanager -- $T/bin/java -jar $T/jar $c"
done
for c in help manual "help backup"; do o="$(run $c)"; has "$o" "JAVA -jar $T/jar $c"; hasnt "$o" RUNUSER; done
o="$(run update mc3)"; has "$o" "INSTANCES update mc3"
o="$(run --bogus)"; has "$o" "unknown option --bogus"
o="$(run --help)"; has "$o" "polarmanager update NAME|all"; has "$o" "JAVA -jar $T/jar --help"
o="$(FAKE_UID=1000 FAKE_USER=filip run backup now)"; has "$o" "run it with sudo"; hasnt "$o" JAVA
o="$(FAKE_UID=1000 FAKE_USER=polarmanager run backup now)"; has "$o" "JAVA -jar $T/jar backup now"; hasnt "$o" RUNUSER

# icon: read as root, copy handed over, spool removed afterwards
printf PNGDATA >"$T/my icon.png"
o="$(run server set mc3 --icon "$T/my icon.png" --address a)"
has "$o" "ICON=PNGDATA"; has "$o" "server set mc3 --icon /tmp/polarmanager-icon\..*/icon --address a"
[ -z "$(ls -d /tmp/polarmanager-icon.* 2>/dev/null)" ] || fail "spool left behind"
o="$(run server set mc3 --icon /nonexistent.png)"; has "$o" "--icon /nonexistent.png"; hasnt "$o" ICON=
echo "wrapper tests ok"
