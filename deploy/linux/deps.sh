#!/usr/bin/env bash
# Install what PolarBot and PolarManager need on a Linux server. Run ON THE SERVER:
#   sudo ./deploy/linux/deps.sh [--java] [--tesseract] [--jre DIR]
# Usage:
#   --java        make sure a Java 21+ runtime is at /usr/bin/java: install
#                 openjdk-25-jre-headless (else openjdk-21-jre-headless) with apt, or
#                 java-25-openjdk-headless (else java-21-openjdk-headless) with dnf
#   --tesseract   install tesseract-ocr (apt) / tesseract (dnf): PolarBot then reads
#                 the text in screenshots (/check, /scanner analyze)
#   --jre DIR     fallback for --java when no package works: copy the JRE in DIR to
#                 /opt/polarsystems/jre (the install scripts use it when /usr/bin/java
#                 is missing)
# It also checks that systemctl and systemd-creds (systemd >= 250) exist and exits 1,
# naming what is missing, if they do not. Supported: apt (Debian, Ubuntu) and dnf (Fedora).
set -euo pipefail

DO_JAVA=
DO_TESSERACT=
JRE_DIR=
while [[ $# -gt 0 ]]; do
  case "$1" in
    --java) DO_JAVA=1; shift ;;
    --tesseract) DO_TESSERACT=1; shift ;;
    --jre)
      [[ -n "${2:-}" ]] || { echo "--jre needs a path" >&2; exit 1; }
      JRE_DIR="$2"; shift 2 ;;
    -h | --help) sed -n '2,14p' "$0"; exit 0 ;;
    *) echo "unknown option: $1 (see --help)" >&2; exit 1 ;;
  esac
done

[[ $EUID -eq 0 ]] || { echo "run with sudo" >&2; exit 1; }

# The package manager is only needed when something must be installed (see detect_pkg).
PKG=
detect_pkg() {
  if command -v apt-get >/dev/null; then
    PKG=apt
  elif command -v dnf >/dev/null; then
    PKG=dnf
  else
    PKG=
  fi
}

# Checked first, so nothing is installed on a machine the bot cannot run on.
MISSING=()
command -v systemctl >/dev/null || MISSING+=("systemctl (systemd)")
if command -v systemd-creds >/dev/null; then
  SD_LINE="$(systemctl --version 2>/dev/null | sed -n 1p || true)"
  SD_VER="${SD_LINE#systemd }"
  SD_VER="${SD_VER%% *}"
  if [[ "$SD_VER" =~ ^[0-9]+$ ]]; then
    [[ "$SD_VER" -ge 250 ]] || MISSING+=("systemd >= 250 (found $SD_VER)")
  else
    MISSING+=("systemd version (could not parse: $SD_LINE)")
  fi
else
  MISSING+=("systemd-creds (systemd >= 250)")
fi
if [[ ${#MISSING[@]} -gt 0 ]]; then
  echo "missing: ${MISSING[*]}" >&2
  exit 1
fi
# Installs the first of the given packages that works.
install_first() {
  local pkg
  for pkg in "$@"; do
    echo "== Installing $pkg"
    if [[ "$PKG" == apt ]]; then
      DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends "$pkg" && return 0
    else
      dnf install -y "$pkg" && return 0
    fi
    echo "   $pkg failed" >&2
  done
  return 1
}

# runuser (util-linux): PolarManager and the game scripts run commands as their service users; a minimal
# Fedora has util-linux-core only.
if ! command -v runuser >/dev/null; then
  detect_pkg
  [[ -z "$PKG" ]] || install_first util-linux || echo "warning: runuser is missing; install util-linux" >&2
fi

# The major version of the java at $1 (first line of `java -version`: "21.0.x", "25"), or nothing.
java_major() {
  local line v
  line="$("$1" -version 2>&1 | sed -n 1p || true)"
  v="${line#*\"}"
  [[ "$v" != "$line" ]] || return 0
  v="${v%%\"*}"
  v="${v%%.*}"
  v="${v%%[!0-9]*}"
  printf '%s' "$v"
}

if [[ -n "$DO_JAVA" ]]; then
  MAJOR=
  [[ -x /usr/bin/java ]] && MAJOR="$(java_major /usr/bin/java)"
  if [[ -n "$MAJOR" && "$MAJOR" -ge 21 ]]; then
    echo "== Java $MAJOR at /usr/bin/java, nothing to do"
  else
    detect_pkg
    NEED_JRE=
    if [[ -z "$PKG" ]]; then
      if [[ -z "$JRE_DIR" ]]; then
        echo "unsupported distribution: install Java 21+ yourself" >&2
        exit 1
      fi
      NEED_JRE=1
    else
      [[ "$PKG" != apt ]] || apt-get update
      if [[ "$PKG" == apt ]]; then
        PACKAGES=(openjdk-25-jre-headless openjdk-21-jre-headless)
      else
        PACKAGES=(java-25-openjdk-headless java-21-openjdk-headless)
      fi
      if install_first "${PACKAGES[@]}"; then
        MAJOR=
        [[ -x /usr/bin/java ]] && MAJOR="$(java_major /usr/bin/java)"
        if [[ -z "$MAJOR" || "$MAJOR" -lt 21 ]]; then
          echo "   the installed package did not give a Java 21+ at /usr/bin/java (found: ${MAJOR:-none})" >&2
          NEED_JRE=1
        fi
      else
        NEED_JRE=1
      fi
    fi
    if [[ -n "$NEED_JRE" ]]; then
      if [[ -n "$JRE_DIR" ]]; then
        [[ -x "$JRE_DIR/bin/java" ]] || { echo "no usable Java 21+ from packages and $JRE_DIR/bin/java is not executable" >&2; exit 1; }
        EXISTING="$(java_major /opt/polarsystems/jre/bin/java 2>/dev/null || true)"
        if [[ -n "$EXISTING" && "$EXISTING" -ge 21 ]]; then
          echo "== /opt/polarsystems/jre already holds Java $EXISTING; leaving it (something may be running on it)"
        else
          echo "== No usable Java package; copying $JRE_DIR to /opt/polarsystems/jre"
          install -d -m 0755 /opt/polarsystems
          rm -rf /opt/polarsystems/jre.new
          cp -a "$JRE_DIR" /opt/polarsystems/jre.new
          chown -R root:root /opt/polarsystems/jre.new
          chmod 0755 /opt/polarsystems/jre.new
          rm -rf /opt/polarsystems/jre
          mv /opt/polarsystems/jre.new /opt/polarsystems/jre
        fi
      else
        echo "no Java 21+ at /usr/bin/java after the package install; install Java 21+ yourself or pass --jre DIR" >&2
        exit 1
      fi
    fi
  fi
fi

if [[ -n "$DO_TESSERACT" ]]; then
  if [[ -x /usr/bin/tesseract ]]; then
    echo "== tesseract at /usr/bin/tesseract, nothing to do"
  else
    detect_pkg
    if [[ -z "$PKG" ]]; then
      echo "unsupported distribution: install tesseract yourself" >&2
      exit 1
    elif [[ "$PKG" == apt ]]; then
      apt-get update
      install_first tesseract-ocr
    else
      install_first tesseract
    fi
  fi
fi

echo "== systemctl and systemd-creds present"
