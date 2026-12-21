#!/usr/bin/env bash
# Static F-Droid readiness checks (issue #34). No network and no Gradle, so it runs in a second.
# Exit status 1 when a check fails. docs/FDROID.md lists what it does not cover (the real
# `fdroid build`, reproducibility, anti-feature review).
set -euo pipefail
cd "$(dirname "$0")/.."
export LC_ALL=C.UTF-8

failures=0
ok() { printf 'ok    %s\n' "$1"; }
bad() {
  printf 'FAIL  %s\n' "$1"
  failures=$((failures + 1))
}
skip() { printf 'skip  %s\n' "$1"; }

# 1. No proprietary SDKs or tracking libraries in the dependency declarations.
proprietary='play-services|com\.google\.android\.gms|com\.google\.android\.play|firebase|crashlytics|mlkit|billingclient|appcenter|sentry|bugsnag|amplitude|mixpanel'
if grep -Eiq "$proprietary" gradle/libs.versions.toml app/build.gradle.kts build.gradle.kts settings.gradle.kts; then
  bad "dependency declarations mention a proprietary SDK ($proprietary)"
else
  ok "no proprietary SDK or tracker in the Gradle dependency declarations"
fi

# 2. The updater-free build type: no self-update, no REQUEST_INSTALL_PACKAGES.
if awk '/create\("play"\)/,/^        }/' app/build.gradle.kts | grep -q '"SELF_UPDATE_ENABLED", "false"'; then
  ok "build type play sets SELF_UPDATE_ENABLED=false"
else
  bad "build type play does not set SELF_UPDATE_ENABLED=false"
fi
if grep -q 'REQUEST_INSTALL_PACKAGES' app/src/play/AndroidManifest.xml &&
  grep -q 'tools:node="remove"' app/src/play/AndroidManifest.xml; then
  ok "src/play/AndroidManifest.xml removes REQUEST_INSTALL_PACKAGES"
else
  bad "src/play/AndroidManifest.xml does not remove REQUEST_INSTALL_PACKAGES"
fi

# 3. No signed dependency-metadata block in the APK (F-Droid rejects it).
if grep -Eq 'includeInApk\s*=\s*false' app/build.gradle.kts; then
  ok "dependenciesInfo.includeInApk = false"
else
  bad "dependenciesInfo.includeInApk is not false"
fi

# 4. No prebuilt binaries in the repository except the verified Gradle wrapper and the debug keystore.
unexpected="$(git ls-files | grep -E '\.(jar|aar|so|a|apk|aab|dex|class|dll|exe|jks|keystore)$' |
  grep -vxE 'gradle/wrapper/gradle-wrapper\.jar|app/debug\.keystore' || true)"
if [ -z "$unexpected" ]; then
  ok "no unexpected prebuilt binaries in the tree"
else
  bad "unexpected prebuilt binaries: $(echo "$unexpected" | tr '\n' ' ')"
fi
if grep -q '^distributionSha256Sum=' gradle/wrapper/gradle-wrapper.properties; then
  ok "Gradle distribution is pinned by checksum"
else
  bad "gradle-wrapper.properties has no distributionSha256Sum"
fi

# 5. License.
if [ -f LICENSE ] && grep -q 'Apache License' LICENSE; then
  ok "LICENSE is Apache-2.0"
else
  bad "LICENSE missing or not Apache-2.0"
fi

# 6. Fastlane metadata per locale, within the store limits.
meta=fastlane/metadata/android
for locale in en-US de-DE; do
  d="$meta/$locale"
  for f in title.txt short_description.txt full_description.txt images/icon.png images/featureGraphic.png; do
    [ -f "$d/$f" ] || bad "$d/$f is missing"
  done
  [ "$(wc -m <"$d/title.txt")" -le 31 ] || bad "$d/title.txt is longer than 30 characters"
  [ "$(wc -m <"$d/short_description.txt")" -le 81 ] || bad "$d/short_description.txt is longer than 80 characters"
  [ "$(wc -m <"$d/full_description.txt")" -le 4001 ] || bad "$d/full_description.txt is longer than 4000 characters"
  for c in "$d"/changelogs/*.txt; do
    [ "$(wc -m <"$c")" -le 501 ] || bad "$c is longer than 500 characters"
  done
done
shots="$(find "$meta/en-US/images/phoneScreenshots" -name '*.png' 2>/dev/null | wc -l)"
if [ "$shots" -ge 2 ]; then
  ok "en-US has $shots phone screenshots"
else
  bad "en-US needs at least 2 phone screenshots (has $shots)"
fi
if [ -d "$meta/de-DE/images/phoneScreenshots" ]; then
  ok "de-DE has its own phone screenshots"
else
  skip "de-DE has no phoneScreenshots yet (F-Droid falls back to en-US; tracked in #112)"
fi

# 7. A changelog exists for the latest release tag (versionCode = MAJOR*10000 + MINOR*100 + PATCH).
tag="$(git tag --list 'v[0-9]*.[0-9]*.[0-9]*' --sort=-v:refname | grep -vE -- '-' | head -1 || true)"
if [ -z "$tag" ]; then
  skip "no release tag in this checkout"
else
  IFS=. read -r major minor patch <<<"${tag#v}"
  code=$((10#$major * 10000 + 10#$minor * 100 + 10#$patch))
  if [ -f "$meta/en-US/changelogs/$code.txt" ] && [ -f "$meta/de-DE/changelogs/$code.txt" ]; then
    ok "changelogs/$code.txt exists in en-US and de-DE for $tag"
  else
    bad "changelogs/$code.txt is missing in en-US or de-DE for $tag"
  fi
fi

if [ "$failures" -gt 0 ]; then
  printf '\n%d check(s) failed.\n' "$failures"
  exit 1
fi
printf '\nAll static checks passed.\n'
