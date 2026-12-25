#!/bin/bash
# Adds the current release of the fdroid flavour to the self-hosted F-Droid
# repository (#351) and, with --deploy, publishes it at
# https://allo.cloudless.club/fdroid/repo.
#
#   tools/publish-fdroid-repo.sh [--no-build] [--deploy]
#
# Needs: fdroidserver (`uv tool install fdroidserver`), the Android SDK
# (ANDROID_HOME or local.properties), keystore.properties for the app's own
# release key, and the repository key with its passwords:
#   ALLO_FDROID_KEYSTORE  default ~/.android-keys/allo-fdroid-repo.jks
#   ALLO_FDROID_SECRETS   default ~/.android-keys/allo-fdroid-repo.secrets
#                         (exports FDROID_KEY_STORE_PASS and FDROID_KEY_PASS)
#   ALLO_FDROID_STATE     default ~/.local/share/allo-fdroid
#
# The working directory (ALLO_FDROID_STATE) holds every APK the repository
# has served, which is why it lives outside git and outside any build tree:
# losing it means older versions disappear from the archive, nothing worse.
# The server keeps a copy of the same files.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
STATE=${ALLO_FDROID_STATE:-$HOME/.local/share/allo-fdroid}
export ALLO_FDROID_KEYSTORE=${ALLO_FDROID_KEYSTORE:-$HOME/.android-keys/allo-fdroid-repo.jks}
SECRETS=${ALLO_FDROID_SECRETS:-$HOME/.android-keys/allo-fdroid-repo.secrets}
# The certificate every Allo release is signed with. An APK signed with
# anything else (a debug key, a forgotten keystore.properties) is refused
# here, because once a client has installed it no later release would update it.
RELEASE_CERT=38869c15f1a548ad2440a617bf5a7f47941d41c3e8d989132d27c71675b81844
APP=club.cloudless.allo
HOST=root@nodo2.domatix.cloud
PORT=22222
CT=2111
DEST=/opt/allo-fdroid

build=1 deploy=0
for a in "$@"; do
    case $a in
        --no-build) build=0 ;;
        --deploy) deploy=1 ;;
        *) echo "unknown option: $a" >&2; exit 2 ;;
    esac
done

[ -f "$SECRETS" ] || { echo "missing $SECRETS" >&2; exit 1; }
[ -f "$ALLO_FDROID_KEYSTORE" ] || { echo "missing $ALLO_FDROID_KEYSTORE" >&2; exit 1; }
# shellcheck disable=SC1090
. "$SECRETS"
command -v fdroid >/dev/null || { echo "fdroid not found: uv tool install fdroidserver" >&2; exit 1; }

SDK=${ANDROID_HOME:-$(sed -n 's/^sdk\.dir=//p' "$ROOT/local.properties" 2>/dev/null)}
BT=$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)
export ANDROID_HOME=$SDK

cd "$ROOT"
if [ $build = 1 ]; then
    [ -f keystore.properties ] || { echo "keystore.properties missing: the APK would be unsigned" >&2; exit 1; }
    ./gradlew :composeApp:assembleFdroidRelease --console=plain -q
fi
APK=composeApp/build/outputs/apk/fdroid/release/composeApp-fdroid-release.apk
[ -f "$APK" ] || { echo "no signed fdroid release APK at $APK" >&2; exit 1; }

cert=$("$BT/apksigner" verify --print-certs "$APK" | sed -n 's/.*certificate SHA-256 digest: //p' | head -1)
[ "$cert" = "$RELEASE_CERT" ] || { echo "APK signed with $cert, not the release key" >&2; exit 1; }
code=$("$BT/aapt2" dump badging "$APK" | sed -n "s/.*versionCode='\([0-9]*\)'.*/\1/p")
name=$("$BT/aapt2" dump badging "$APK" | sed -n "s/.*versionName='\([^']*\)'.*/\1/p")
echo "adding $APP $name ($code)"

mkdir -p "$STATE/repo" "$STATE/metadata"
cp fdroid/config.yml "$STATE/config.yml"
chmod 600 "$STATE/config.yml"
cp fdroid/metadata/$APP.yml "$STATE/metadata/"
# fdroidserver only reads changelogs/<code>.txt for the CurrentVersionCode, so
# the working copy is told which version this is, read from the APK itself.
printf '\nCurrentVersion: %s\nCurrentVersionCode: %s\n' "$name" "$code" >> "$STATE/metadata/$APP.yml"
rm -rf "$STATE/metadata/$APP"
cp -R fastlane/metadata/android "$STATE/metadata/$APP"
# repo_icon is read relative to the working directory, and copied into
# repo/icons/ by `fdroid update`; anywhere else it is replaced by a placeholder.
rm -f "$STATE/repo/icon.png"
cp fastlane/metadata/android/en-US/images/icon.png "$STATE/icon.png"
target="$STATE/repo/${APP}_$code.apk"
if [ -f "$target" ] && ! cmp -s "$APK" "$target"; then
    # Same versionCode, different file: clients that already have the first
    # one would never see the second. Bump the versionCode instead.
    echo "$target already exists with different contents" >&2; exit 1
fi
cp "$APK" "$target"

(cd "$STATE" && fdroid update --pretty)
fp=$(keytool -list -keystore "$ALLO_FDROID_KEYSTORE" -storepass "$FDROID_KEY_STORE_PASS" -alias allo-fdroid-repo 2>/dev/null \
    | sed -n 's/.*SHA-256): //p' | tr -d ': ' | tr 'A-F' 'a-f')
echo "repository fingerprint: $fp"

if [ $deploy = 1 ]; then
    # Unpacked next to the live copy and swapped in with two renames, so a
    # client never reads an index that names an APK not uploaded yet.
    tar -C "$STATE" -czf - repo archive | ssh -p $PORT $HOST \
        "pct exec $CT -- bash -c 'rm -rf $DEST.new && mkdir -p $DEST.new && tar -xzf - -C $DEST.new && chown -R www-data:www-data $DEST.new && chmod -R a+rX $DEST.new && { [ ! -d $DEST ] || mv $DEST $DEST.old; } && mv $DEST.new $DEST && rm -rf $DEST.old'"
    echo "deployed to $DEST on CT $CT"
fi
