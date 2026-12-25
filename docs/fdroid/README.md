# Allo on F-Droid

<p align="center">
  <a href="README.md">English</a> |
  <a href="README.es.md">Español</a>
</p>

Notes for getting Allo into the main F-Droid repository (#341): what was
changed in this repository and why, what was checked, and what is left.

Until then the app is served from the F-Droid repository of the cloudless.club
apps, https://fdroid.cloudless.club/repo, maintained in
[gnacho/cloudless-fdroid](https://github.com/gnacho/cloudless-fdroid).

## Sources

- Inclusion Policy: https://f-droid.org/docs/Inclusion_Policy/
- Anti-Features: https://f-droid.org/docs/Anti-Features/
- Build Metadata Reference: https://f-droid.org/docs/Build_Metadata_Reference/
- Reproducible Builds: https://f-droid.org/docs/Reproducible_Builds/
- Descriptions, graphics and screenshots: https://f-droid.org/docs/All_About_Descriptions_Graphics_and_Screenshots/
- fdroidserver scanner: https://gitlab.com/fdroid/fdroidserver/-/blob/master/fdroidserver/scanner.py

## Two flavours

The Android app is built in two flavours of one `distribution` dimension, with
the same application id:

| Flavour  | Command                    | In-app updater |
|----------|----------------------------|----------------|
| `github` | `assembleGithubRelease`    | yes (#333)     |
| `fdroid` | `assembleFdroidRelease`    | no             |

Why the F-Droid build cannot keep the updater:

1. The Inclusion Policy says an app "must not download additional executable
   binary files (e.g. add-ons, auto-updates, etc.) without explicit user
   consent", and the consent has to say that this bypasses F-Droid's checks.
2. Anti-Features lists "Checking for updates without your knowledge or
   permission" under Tracking. The updater asks `api.github.com`.
3. F-Droid signs what it builds with its own key, so a GitHub APK installed
   over it is refused by Android anyway. The updater could only fail.

The updater lives in `composeApp/src/androidGithub/` (code, manifest with
`REQUEST_INSTALL_PACKAGES` and the `FileProvider`, `update_paths.xml`), so none
of it reaches the fdroid APK. `androidFdroid/Distribution.kt` returns no
updater, and the settings screen then shows only the version.
`tools/check-the-fdroid-build-has-no-updater.py` holds this from the source,
and in CI also from the built APKs through `aapt2`.

Checked on the release builds (`unzip -p <apk> 'classes*.dex' | grep -ac ...`
and `aapt2 dump`):

| In the APK                       | fdroid | github |
|----------------------------------|--------|--------|
| `REQUEST_INSTALL_PACKAGES`       | 0      | 1      |
| `UpdateFileProvider`             | 0      | 1      |
| `api.github.com` in the dex      | 0      | 1      |
| `com/google/android/gms`, `firebase`, `play`, `mlkit` | 0 | - |

The fdroid *debug* APK still has the `api.github.com` string: it is
`Updates.RELEASES_URL` in `shared`, which nothing calls in that flavour, and
only R8 (release builds, which is what F-Droid makes) takes it out.

## Reproducibility

- Two clean clones of the same commit, in different directories, built with
  `./gradlew :composeApp:assembleFdroidRelease --no-build-cache` gave the same
  unsigned APK, byte for byte (same SHA-256). Same machine and JDK
  (OpenJDK 17.0.21, Gradle 8.14.3, AGP 8.12.3), so this shows the build does not
  depend on the path or the time, not that F-Droid's buildserver will match.
- `META-INF/version-control-info.textproto` records the git revision. Build
  from the tag with a clean tree, or the file differs.
- `assets/dexopt/baseline.prof(m)` were identical in this test. If they ever
  are not, the Reproducible Builds page suggests disabling the `ArtProfile`
  tasks for the release.
- The debug build's version suffix comes from `git rev-parse`; release builds
  do not use it.
- AGP's dependency metadata block (encrypted for Google Play, reported by
  fdroidserver's scanner) is turned off with `dependenciesInfo`.
- If the developer's own signed fdroid APK is ever published for F-Droid to
  verify, sign it with apksigner 34 or older: APKs signed by 35 and newer are
  not verified by apksigcopier.
- Dependencies come only from `google()`, `mavenCentral()` and
  `gradlePluginPortal()`.

## Store listing

`fastlane/metadata/android/{en-US,es-ES}/`: title, short and full description,
`changelogs/<versionCode>.txt`, `images/icon.png` (512x512, rendered from
`icon.svg`, which redraws the adaptive launcher icon) and four phone
screenshots. F-Droid reads these from the tag it builds, so a changelog for
the next versionCode has to be added before tagging.

The screenshots were taken on an emulator from a made-up backup:
`python3 docs/fdroid/demo-backup.py en|es`, then More -> Restore a backup on a
fresh install of the fdroid debug APK.

## What is left

v0.3.0 (code 3) is tagged with the flavours and `changelogs/3.txt`, and the
draft already carries the full hash of that tag (`8cd05d6`). Meanwhile the app
is served from the self-hosted repository of the cloudless.club apps,
https://fdroid.cloudless.club/repo ([gnacho/cloudless-fdroid](https://github.com/gnacho/cloudless-fdroid)).

1. Open a merge request to https://gitlab.com/fdroid/fdroiddata with that file
   as `metadata/club.cloudless.allo.yml`, following their CONTRIBUTING, and
   run `fdroid lint` / `fdroid build` there if a local fdroidserver is at hand.
