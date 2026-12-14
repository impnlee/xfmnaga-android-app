#!/usr/bin/env bash
# Build a signed release APK, bumping the version automatically.
#
#   ./release.sh                 bump patch, e.g. 1.1.0 -> 1.1.1, then build
#   ./release.sh --bump=minor    bump minor, e.g. 1.1.0 -> 1.2.0
#   ./release.sh --bump=major    bump major, e.g. 1.1.0 -> 2.0.0
#   ./release.sh --no-bump       rebuild the current version as-is
#
# Writes XFM-Naga-<versionName>.apk (archive) and android-latest.apk (the
# permanent download name the app checks) into the project root, attaches the APK
# to a GitHub Release (needs gh, logged in), and uploads android-latest.apk to the
# website when SITE_UPLOAD_CMD is set in .deploy.env (see the end of this file).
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
  sed -n '2,12p' "$0" | sed 's/^# \{0,1\}//'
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

# gh is often installed outside PATH on Windows; add the usual install folders.
if ! command -v gh >/dev/null 2>&1; then
  for gh_dir in "/c/Program Files/GitHub CLI" "${LOCALAPPDATA:-}/Programs/GitHub CLI"; do
    if [ -d "$gh_dir" ]; then
      PATH="$gh_dir:$PATH"
      break
    fi
  done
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
echo "Built: $OUT ($(du -h "$OUT" | cut -f1 | tr -d '[:space:]'))"
echo "versionCode $VERSION_CODE, versionName $VERSION_NAME"
echo "sha256: $SHA"

# --- GitHub Release ---------------------------------------------------------
# The APK is also attached to a GitHub Release so it can be downloaded from the
# repo. This step is skipped (with a warning) when gh is missing or not logged in;
# the signed APK is already on disk at that point either way.
TAG="v$VERSION_NAME"
GH_BIN=$(command -v gh || true)
if [ -n "${SKIP_GITHUB_RELEASE:-}" ]; then
  echo "GitHub Release: skipped (SKIP_GITHUB_RELEASE is set)"
elif [ -z "$GH_BIN" ]; then
  echo "GitHub Release: skipped (gh not found)" >&2
elif ! "$GH_BIN" auth status >/dev/null 2>&1; then
  echo "GitHub Release: skipped (gh is not logged in; run: gh auth login)" >&2
elif ! git remote get-url origin >/dev/null 2>&1; then
  echo "GitHub Release: skipped (no git remote named origin)" >&2
else
  echo "Creating GitHub Release $TAG…"
  RELEASE_NOTES="XFM Naga $VERSION_NAME (versionCode $VERSION_CODE)"$'\n\n'"sha256: $SHA"
  if "$GH_BIN" release view "$TAG" >/dev/null 2>&1; then
    # Same version released before (e.g. --no-bump): replace the file.
    "$GH_BIN" release upload "$TAG" "$OUT" --clobber
    "$GH_BIN" release edit "$TAG" --title "XFM Naga $VERSION_NAME" --notes "$RELEASE_NOTES" >/dev/null
    echo "GitHub Release: $TAG updated with $OUT"
  else
    "$GH_BIN" release create "$TAG" "$OUT" \
      --title "XFM Naga $VERSION_NAME" \
      --notes "$RELEASE_NOTES" \
      --target "$(git rev-parse --abbrev-ref HEAD)"
  fi
fi

# --- Website upload --------------------------------------------------------
# The app checks https://xfmnaga.impnlee.com/android-latest.apk for updates.
# Put the upload command in .deploy.env (git-ignored, local only), for example:
#   SITE_UPLOAD_CMD='lftp -u "$SITE_USER","$SITE_PASS" ... -e "put $SITE_APK -o htdocs/android-latest.apk; bye" host'
# The command runs with SITE_APK (absolute path to android-latest.apk) and
# SITE_NAME (android-latest.apk) exported.
DEPLOY_ENV=.deploy.env
if [ -f "$DEPLOY_ENV" ]; then
  # shellcheck disable=SC1090
  . "./$DEPLOY_ENV"
fi

if [ -n "${SKIP_SITE_UPLOAD:-}" ]; then
  echo "Site upload: skipped (SKIP_SITE_UPLOAD is set)"
elif [ -z "${SITE_UPLOAD_CMD:-}" ]; then
  echo "Site upload: skipped (no SITE_UPLOAD_CMD in .deploy.env)" >&2
  echo "  Upload by hand: $LATEST -> https://xfmnaga.impnlee.com/$LATEST" >&2
else
  echo "Uploading $LATEST to the website…"
  if SITE_APK="$PWD/$LATEST" SITE_NAME="$LATEST" bash -c "$SITE_UPLOAD_CMD"; then
    echo "Site upload: done -> https://xfmnaga.impnlee.com/$LATEST"
  else
    echo "Site upload: FAILED. The APK is built; upload it by hand:" >&2
    echo "  $LATEST -> https://xfmnaga.impnlee.com/$LATEST" >&2
  fi
fi
