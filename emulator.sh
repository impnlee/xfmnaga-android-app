#!/usr/bin/env bash
# Run the Android emulator with every large file kept inside this project.
#
#   ./emulator.sh env            print the paths that will be used
#   ./emulator.sh create [name]  create an AVD (needs emulator + system image)
#   ./emulator.sh start  [name]  boot it
#   ./emulator.sh list           list the AVDs in .tools/avd
#
# AVD disk images (userdata-qemu.img, snapshots, caches) are several GB each and
# default to ~/.android/avd on C:. They are redirected to .tools/avd here, and
# the emulator's own config and scratch space to .tools/emulator-home and
# .tools/emulator-tmp. Only adb keys and the debug keystore (a few KB) stay in
# the default location; see the note on ANDROID_USER_HOME below.
set -euo pipefail
cd "$(dirname "$0")"

SYSIMG="system-images;android-34;default;x86_64"
# Same package id, in directory form: system-images/android-34/default/x86_64
SYSIMG_DIR="${SYSIMG//;/\/}"
DEFAULT_AVD="xfm34"

TOOLS="$PWD/.tools"
AVD_DIR="$TOOLS/avd"
EMU_HOME="$TOOLS/emulator-home"
EMU_TMP="$TOOLS/emulator-tmp"

# emulator.exe and its qemu child process do not accept MSYS paths like
# /z/XFM-Naga/..., so everything exported to them must be in Windows form.
winpath() {
  if command -v cygpath >/dev/null 2>&1; then
    cygpath -w "$1"
  elif [ -n "$(pwd -W 2>/dev/null)" ]; then
    printf '%s' "$1" | sed 's#^/\([a-zA-Z]\)/#\1:/#'
  else
    printf '%s' "$1"
  fi
}

mkdir -p "$AVD_DIR" "$EMU_HOME" "$EMU_TMP"

export JAVA_HOME="${JAVA_HOME:-$PWD/.tools/jdk}"
export ANDROID_HOME="${ANDROID_HOME:-$PWD/.tools/android-sdk}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"

# Location of every AVD: <name>.ini plus <name>.avd/ with the big images.
# The emulator searches ANDROID_AVD_HOME, then ANDROID_USER_HOME/avd, then
# $HOME/.android/avd, so setting this is enough to keep C: clean.
export ANDROID_AVD_HOME="$(winpath "$AVD_DIR")"

# Emulator-specific user config (default $ANDROID_USER_HOME, i.e. ~/.android).
export ANDROID_EMULATOR_HOME="$(winpath "$EMU_HOME")"

# QEMU scratch files, crash dumps and temp images. Deliberately not
# ANDROID_USER_HOME: that would move adb's key pair and Gradle's debug keystore
# too, invalidating existing debug signatures for no space saving.
export TEMP="$(winpath "$EMU_TMP")"
export TMP="$TEMP"
export TMPDIR="$EMU_TMP"

export PATH="$JAVA_HOME/bin:$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$PATH"

AVDMANAGER="$ANDROID_HOME/cmdline-tools/latest/bin/avdmanager"
EMULATOR="$ANDROID_HOME/emulator/emulator.exe"
ADB="$ANDROID_HOME/platform-tools/adb.exe"

avdmanager_run() {
  case "$(uname -s)" in
    MSYS* | MINGW* | CYGWIN*) "$AVDMANAGER.bat" "$@" ;;
    *) "$AVDMANAGER" "$@" ;;
  esac
}

usage() {
  sed -n '2,8p' "$0" | sed 's/^# \{0,1\}//'
}

need_system_image() {
  if [ ! -d "$ANDROID_HOME/$SYSIMG_DIR" ]; then
    echo "Missing the emulator or the system image. Install both with:" >&2
    echo "  \"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager.bat\" --install \"emulator\" \"$SYSIMG\"" >&2
    exit 1
  fi
}

cmd_create() {
  local name="${1:-$DEFAULT_AVD}"
  need_system_image
  if [ -f "$AVD_DIR/$name.ini" ]; then
    echo "AVD '$name' already exists in $AVD_DIR." >&2
    exit 1
  fi
  # "no" answers the interactive "custom hardware profile?" prompt.
  echo no | avdmanager_run create avd --name "$name" --package "$SYSIMG" --device pixel_7
  echo "Created '$name' in $ANDROID_AVD_HOME"
}

cmd_start() {
  local name="${1:-$DEFAULT_AVD}"
  need_system_image
  if [ ! -f "$AVD_DIR/$name.ini" ]; then
    echo "AVD '$name' not found - run: ./emulator.sh create $name" >&2
    exit 1
  fi
  echo "ANDROID_AVD_HOME=$ANDROID_AVD_HOME"
  exec "$EMULATOR" -avd "$name" -gpu host -memory 3072 -no-boot-anim
}

cmd_list() {
  avdmanager_run list avd
}

cmd_env() {
  printf 'ANDROID_AVD_HOME      = %s\n' "$ANDROID_AVD_HOME"
  printf 'ANDROID_EMULATOR_HOME = %s\n' "$ANDROID_EMULATOR_HOME"
  printf 'TEMP / TMP / TMPDIR   = %s\n' "$TEMP"
  printf 'ANDROID_HOME          = %s\n' "$ANDROID_HOME"
  printf 'system image          = %s\n' "$SYSIMG"
  echo
  echo "Contents (AVD images appear here after 'create'):"
  du -sh "$AVD_DIR" "$EMU_HOME" "$EMU_TMP" 2>/dev/null || true
}

case "${1:-}" in
  env) cmd_env ;;
  create) shift; cmd_create "${1:-}" ;;
  start) shift; cmd_start "${1:-}" ;;
  list) cmd_list ;;
  -h | --help | "") usage ;;
  *)
    echo "Unknown command: $1 (try --help)" >&2
    exit 2
    ;;
esac
