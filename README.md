# XFM Naga

Android radio app for the XFM Naga stream (Kotlin, Jetpack Compose, Media3).

## Build

Use `./release.sh`. It bumps the patch version, builds a signed release APK and
writes two files into the project root:

- `XFM-Naga-<versionName>.apk` — archive copy
- `android-latest.apk` — fixed name the app checks for updates

```sh
./release.sh                 # bump patch, e.g. 1.1.5 -> 1.1.6
./release.sh --bump=minor    # bump minor
./release.sh --no-bump       # rebuild the current version
```

## Toolchain

The JDK and Android SDK ship inside the project, so nothing needs to be installed
system-wide:

- `.tools/jdk` — JDK
- `.tools/android-sdk` — Android SDK

`release.sh` sets `JAVA_HOME`, `ANDROID_HOME` and `GRADLE_USER_HOME` (`./.gradle-home`)
when they are not exported. Both `.tools/` and `.gradle-home/` are git-ignored.

For a plain debug build, export them yourself first:

```sh
export JAVA_HOME="$PWD/.tools/jdk"
export ANDROID_HOME="$PWD/.tools/android-sdk"
export PATH="$JAVA_HOME/bin:$PATH"
./gradlew :app:assembleDebug
```

## Signing key (stays local)

These files are git-ignored and must never be committed:

- `keystore/xfm-release.jks` — the release key
- `keystore.properties` — key path and passwords

Restore both from `XFM-signing-key.zip` before the first release build. Without
them `release.sh` stops. Losing them means existing installs will reject updates.

## Publishing the update

`release.sh` writes `XFM-Naga-<versionName>.apk` and `android-latest.apk`, then
attaches the APK to a GitHub Release tagged `v<versionName>`. The release page
makes the build downloadable from the repo.

This step needs `gh` (GitHub CLI) and a login (`gh auth login`). If `gh` is
missing or not logged in, the script warns and continues. If the tag already
exists, the script replaces the APK in that release. Set `SKIP_GITHUB_RELEASE=1`
to skip the step.

The app still checks this URL for updates:

```
https://xfmnaga.impnlee.com/android-latest.apk
```

Upload `android-latest.apk` there by hand. The app compares `versionCode` and
only offers an update when the uploaded build has a higher `versionCode` than the
installed one.
