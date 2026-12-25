# Self-hosted F-Droid repository

`https://allo.cloudless.club/fdroid/repo` is an F-Droid repository with one
app, Allo, built and signed by its developer (#351). It exists because the
main F-Droid catalogue asks for six months of public development first (#341).

- Fingerprint of the repository key:
  `7D195F722D85E391C0668D75112C7AB51E700B04BB111A2AB27007FE30946B94`
- One-tap link for a phone:
  `fdroidrepos://allo.cloudless.club/fdroid/repo?fingerprint=7d195f722d85e391c0668d75112c7ab51e700b04bb111a2ab27007fe30946b94`

The APK it serves is the `fdroid` flavour signed with the app's release key,
the same certificate as the GitHub releases
(`38869c15f1a548ad2440a617bf5a7f47941d41c3e8d989132d27c71675b81844`), so a
phone can move between this repository, Obtainium and the GitHub APK without
reinstalling. The repository key only signs the index; it is a different key.

## What is here

- `config.yml`: fdroidserver configuration. No secrets: the keystore path and
  its passwords are read from the environment.
- `metadata/club.cloudless.allo.yml`: categories, licence and links. The
  texts, icon, screenshots and changelogs come from `fastlane/metadata/android/`,
  which the script copies next to it.

## Publishing a release

After the GitHub release of the same version:

```sh
uv tool install fdroidserver            # once
tools/publish-fdroid-repo.sh            # builds assembleFdroidRelease, runs fdroid update
tools/publish-fdroid-repo.sh --no-build --deploy   # uploads repo/ and archive/
```

The script refuses an APK that is not signed with the release key, and a
versionCode that is already in the repository with a different file (clients
that have the first one would never see the second). It needs, outside git:

| What | Default |
|------|---------|
| App release key | `keystore.properties`, as for the GitHub release |
| Repository keystore | `~/.android-keys/allo-fdroid-repo.jks` (`ALLO_FDROID_KEYSTORE`) |
| Its passwords | `~/.android-keys/allo-fdroid-repo.secrets` (`ALLO_FDROID_SECRETS`), exporting `FDROID_KEY_STORE_PASS` and `FDROID_KEY_PASS` |
| Working directory with every APK served | `~/.local/share/allo-fdroid` (`ALLO_FDROID_STATE`) |

Losing the repository key means every client has to remove the repository and
add it again with a new fingerprint, so keep a copy of the keystore and its
passwords somewhere other than this computer.

## Where it is served

CT 2111 on nodo2, under `/opt/allo-fdroid/`, through the `handle_path
/fdroid/*` block of `allo.cloudless.club` in the Caddyfile. `--deploy` unpacks
the upload next to the live copy and swaps it in, so a client never reads an
index that names an APK not uploaded yet.

## Checked

0.3.0 (versionCode 3) was added on 25 December 2026 from the official F-Droid
client 2.0.3 on an Android 17 (API 37) emulator: the repository was added through the
`fdroidrepos://` link with its fingerprint, Allo was listed with its
description, screenshots and categories, and it installed with
`installerPackageName=org.fdroid.fdroid`.
