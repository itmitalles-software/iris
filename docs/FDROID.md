# F-Droid readiness

Issue [#34](https://github.com/itmitalles-software/iris/issues/34). This page records what the repository already provides for
an F-Droid listing, what is checked automatically, and what is still open. Nothing has been submitted to F-Droid: that is
the owner's decision (see "Decisions").

## What F-Droid builds

F-Droid builds from source and signs with its own key, so the APK must not contain a self-updater.
The existing `play` build type is exactly that variant (`BuildConfig.SELF_UPDATE_ENABLED = false`, no
`REQUEST_INSTALL_PACKAGES`, guarded by `checkPlayPermissions`; see [BUILD.md](../BUILD.md)). The only
hard-wired network host in the sources is `api.github.com/repos/itmitalles-software/iris`, which only the
self-updater uses, and every use of it returns early when `selfUpdateAvailable` is false.
The F-Droid build is therefore `./gradlew assemblePlay -PversionName=<x.y.z> -PversionCode=<code>` with
`versionCode = MAJOR * 10000 + MINOR * 100 + PATCH`; unsigned output:
`app/build/outputs/apk/play/app-play-unsigned.apk`.

## Checklist

| Requirement | State | Evidence |
| --- | --- | --- |
| Free license | done | `LICENSE` (Apache-2.0), `NOTICE` names the upstream Hermes Mobile |
| Updater-free variant, no `REQUEST_INSTALL_PACKAGES` | done | `play` build type, `app/src/play/AndroidManifest.xml`, `checkPlayPermissions` |
| No proprietary SDK or tracker in the declared dependencies | done | `scripts/check-fdroid-readiness.sh` greps the declarations; transitive dependencies are not scanned |
| No signed dependency-metadata block in the APK | done | `dependenciesInfo { includeInApk = false }` |
| No prebuilt binaries in the source tree | done | only `gradle/wrapper/gradle-wrapper.jar` (checksum-pinned distribution) and `app/debug.keystore` |
| Fastlane metadata, EN and DE | done | `fastlane/metadata/android/{en-US,de-DE}`: title, descriptions, icon, feature graphic, changelogs within the limits |
| Phone screenshots | EN done, DE open | DE falls back to EN; recapturing is [#112](https://github.com/itmitalles-software/iris/issues/112) |
| Build tools F-Droid can reproduce | to verify | needs JDK 21 and Android SDK 37 on the buildserver; see "Open" |
| Reproducible build | to verify | VCS info is emptied and the git SHA prefix fixed in `app/build.gradle.kts`; no double-build comparison has been run for Iris |
| Anti-features | to confirm | none expected: no ads, tracking or non-free network service; the app only talks to the server the user enters. F-Droid reviews this |

Run the static checks (no network, no Gradle) before a release or when touching the metadata or the build types:

```bash
scripts/check-fdroid-readiness.sh
```

It also fails when a store text exceeds its limit (title 30, short description 80, full description 4000, changelog 500 characters)
or when the latest release tag has no changelog in both locales.

## Recipe draft for fdroiddata

Untested. It still has to pass `fdroid lint`, `fdroid rewritemeta` and `fdroid build -v -l io.wutz.apollo` in an
fdroiddata checkout before a merge request is opened. In particular, check which JDK the buildserver offers (the project needs 21),
that the `build`/`output` pair is accepted for a build type instead of a flavor, and whether F-Droid's scanner objects to the prebuilt
native code inside the SQLCipher AAR (other F-Droid apps use it).

```yaml
Categories:
  - Development
License: Apache-2.0
AuthorName: wutz.io
WebSite: https://wutz.io
SourceCode: https://github.com/itmitalles-software/iris
IssueTracker: https://github.com/itmitalles-software/iris/issues
Changelog: https://github.com/itmitalles-software/iris/blob/HEAD/CHANGELOG.md

AutoName: Iris

RepoType: git
Repo: https://github.com/itmitalles-software/iris.git

Builds:
  - versionName: 0.2.0
    versionCode: 200
    commit: v0.2.0
    sudo:
      - apt-get update
      - apt-get install -y openjdk-21-jdk-headless
      - update-java-alternatives -a
    build: ./gradlew assemblePlay -PversionName=$$VERSION$$ -PversionCode=$$VERCODE$$
    output: app/build/outputs/apk/play/app-play-unsigned.apk

AutoUpdateMode: None
UpdateCheckMode: None
CurrentVersion: 0.2.0
CurrentVersionCode: 200
```

### Version detection (open)

F-Droid's `UpdateCheckMode: Tags` reads `versionName` and `versionCode` from the Gradle files at the tag, but Iris takes both from
`-PversionName`/`-PversionCode` (defaults `1.0-dev` and `1`), so it cannot see them. Two ways out:

- Add every release to the recipe by hand (`None` above). Releases are rare, and the code is derived from the tag.
- Commit a small file with both values that `UpdateCheckData` reads; the release workflow would have to keep it current (the
  upstream project published a `version.txt` for this).

Recommended: start by hand, and automate only if releases become frequent.

## Decisions (owner)

1. **Signature lineage.** Recommended: let F-Droid sign its own build. Users then cannot update between the GitHub APK and the F-Droid
   app without reinstalling. The alternative is reproducible builds with the upstream signature: CI would also have to publish an
   updater-free APK signed with the release key, and the double build must match byte for byte.
2. **Whether to submit at all**, and when. A submission is a public merge request in `fdroiddata`; the metadata above must be
   current for the release that is submitted.

## Open

- Run the real `fdroid build` and the reproducibility comparison (two clean builds of the same tag, compared with `diffoscope`).
- Validate the recipe draft; open the fdroiddata merge request after the owner's decision.
- DE phone screenshots with the Iris look (#112).
