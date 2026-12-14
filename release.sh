#!/usr/bin/env bash
# Build a signed release APK, bumping the version automatically.
#
#   ./release.sh                 bump patch, e.g. 1.1.0 -> 1.1.1, then build
#   ./release.sh --bump=minor    bump minor, e.g. 1.1.0 -> 1.2.0
#   ./release.sh --bump=major    bump major, e.g. 1.1.0 -> 2.0.0
#   ./release.sh --no-bump       rebuild the current version as-is
#
# Writes XFM-Naga-<versionName>.apk (archive) and android-latest.apk (the
# permanent download name the app checks) into the project root.
set -euo pipefail
cd "$(dirname "$0")"

# Keep Gradle's user home (downloaded dependencies + build caches) inside the
# project so the system drive does not keep filling up.
# Override by exporting GRADLE_USER_HOME before running this.
if [ -z "${GRADLE_USER_HOME:-}" ]; then
  export GRADLE_USER_HOME="$PWD/.gradle-home"
fi

GRADLE_FILE=app/build.gradle.kts
APK_BUILT=app/build/outputs/apk/release/app-release.apk
PREFIX=XFM-Naga

usage() {
  sed -n '2,10p' "$0" | sed 's/^# \{0,1\}//'
}

# Releases bump the version by default: the app only installs a build whose versionCode is
# higher, so a rebuild without a bump would never be offered as an update.
BUMP=patch
for arg in "$@"; do
  case "$arg" in
    --bump) BUMP=patch ;;
    --no-bump) BUMP="" ;;
    --bump=patch | --bump=minor | --bump=major) BUMP="${arg#--bump=}" ;;
    -h | --help)
      usage
      exit 0
      ;;
    *)
      echo "Unknown argument: $arg (try --help)" >&2
      exit 2
      ;;
  esac
done

if [ ! -f "$GRADLE_FILE" ]; then
  echo "Run this from the app project: $GRADLE_FILE not found." >&2
  exit 1
fi

if [ ! -f keystore.properties ] || [ ! -f keystore/xfm-release.jks ]; then
  echo "Missing signing key: expected keystore/xfm-release.jks and keystore.properties." >&2
  echo "Restore both from XFM-signing-key.zip before building a release." >&2
  exit 1
fi

# Reads versionCode / versionName out of the defaultConfig block.
read_setting() {
  grep -oE "$1[[:space:]]*=[[:space:]]*\"?[^\"[:space:]]+\"?" "$GRADLE_FILE" |
    head -1 | sed -E "s/.*=[[:space:]]*\"?//; s/\"$//"
}

VERSION_CODE=$(read_setting versionCode)
VERSION_NAME=$(read_setting versionName)

if [ -n "$BUMP" ]; then
  IFS=. read -r v_major v_minor v_patch <<<"$VERSION_NAME"
  v_major=${v_major:-0}
  v_minor=${v_minor:-0}
  v_patch=${v_patch:-0}
  case "$BUMP" in
    major)
      v_major=$((v_major + 1))
      v_minor=0
      v_patch=0
      ;;
    minor)
      v_minor=$((v_minor + 1))
      v_patch=0
      ;;
    patch) v_patch=$((v_patch + 1)) ;;
  esac

  NEW_CODE=$((VERSION_CODE + 1))
  NEW_NAME="$v_major.$v_minor.$v_patch"
  perl -pi -e "s/^(\s*versionCode\s*=\s*)\d+/\${1}$NEW_CODE/" "$GRADLE_FILE"
  perl -pi -e "s/^(\s*versionName\s*=\s*)\"[^\"]*\"/\${1}\"$NEW_NAME\"/" "$GRADLE_FILE"
  echo "Bumped version: $VERSION_CODE/$VERSION_NAME -> $NEW_CODE/$NEW_NAME"
  VERSION_CODE=$NEW_CODE
  VERSION_NAME=$NEW_NAME
fi

# Prefer an explicit GRADLE, then the local toolchain, then the wrapper.
if [ -z "${GRADLE:-}" ]; then
  if [ -x "$HOME/tools/gradle-8.9/bin/gradle" ]; then
    GRADLE="$HOME/tools/gradle-8.9/bin/gradle"
  elif [ -x ./gradlew ]; then
    GRADLE=./gradlew
  else
    GRADLE=gradle
  fi
fi

# First existing directory among the arguments.
first_dir() {
  for candidate in "$@"; do
    if [ -d "$candidate" ]; then
      printf '%s' "$candidate"
      return 0
    fi
  done
  return 1
}

# An exported JAVA_HOME / ANDROID_HOME wins; otherwise use the toolchain that
# ships inside the project (./.tools), then the one under the home directory.
if [ -z "${JAVA_HOME:-}" ] && jdk_home=$(first_dir "$PWD/.tools/jdk" "$HOME/tools/jdk17"); then
  export JAVA_HOME="$jdk_home"
fi
if [ -z "${ANDROID_HOME:-}" ] && sdk_home=$(first_dir "$PWD/.tools/android-sdk" "$HOME/tools/android-sdk"); then
  export ANDROID_HOME="$sdk_home"
  export ANDROID_SDK_ROOT="$ANDROID_HOME"
fi
if [ -n "${JAVA_HOME:-}" ]; then
  export PATH="$JAVA_HOME/bin:$PATH"
fi

if [ -z "${JAVA_HOME:-}" ] && ! command -v java >/dev/null 2>&1; then
  echo "No JDK found. Export JAVA_HOME, or install one at ./.tools/jdk or ~/tools/jdk17." >&2
  exit 1
fi
if [ -z "${ANDROID_HOME:-}" ] && [ ! -f local.properties ]; then
  echo "No Android SDK found. Export ANDROID_HOME, or install one at ./.tools/android-sdk or ~/tools/android-sdk." >&2
  exit 1
fi

echo "Building signed release $VERSION_NAME (versionCode $VERSION_CODE)…"
"$GRADLE" --console=plain assembleRelease

OUT="$PREFIX-$VERSION_NAME.apk"
LATEST=android-latest.apk
cp "$APK_BUILT" "$OUT"
# Fixed name so the download link never changes between releases.
cp "$APK_BUILT" "$LATEST"

SHA=$( (sha256sum "$OUT" 2>/dev/null || shasum -a 256 "$OUT") | cut -d' ' -f1)
echo
echo "Done: $OUT ($(du -h "$OUT" | cut -f1 | tr -d '[:space:]'))"
echo "      $LATEST -> upload this to https://xfmnaga.impnlee.com/$LATEST"
echo "versionCode $VERSION_CODE, versionName $VERSION_NAME"
echo "sha256: $SHA"
