#!/usr/bin/env python3
"""
The F-Droid build cannot install anything on its own (#341).

Since #333 the app can download a release's APK from GitHub and hand it to the
system installer. F-Droid's inclusion policy says an app "must not download
additional executable binary files (e.g. add-ons, auto-updates, etc.) without
explicit user consent", consent that has to say the person is bypassing
F-Droid's checks (https://f-droid.org/docs/Inclusion_Policy/). And F-Droid
signs what it builds with its own key, so a GitHub APK offered over an F-Droid
install is refused by Android anyway. So there are two flavours, and the
`fdroid` one has no updater at all.

It is a promise that breaks quietly. One line moved back into
`src/androidMain` - the permission, the provider, a call to `ApkUpdater` -
and the F-Droid build carries it again, builds fine, and is found out by an
F-Droid reviewer or by somebody reading the permissions on the store page.

What this checks, from the source:

  - the shared manifest has no REQUEST_INSTALL_PACKAGES and no update
    provider; both are in `src/androidGithub/AndroidManifest.xml`, and still
    are, since without them the GitHub build's updater fails at the end;
  - nothing compiled into the F-Droid build names the updater's parts:
    `ApkUpdater`, `UpdateFileProvider`, the unknown-sources setting;
  - the F-Droid `appUpdater` answers null, which is what hides the row;
  - `build.gradle.kts` still declares both flavours, and still points AGP at
    the `androidGithub` / `androidFdroid` folders. Measured without that
    mapping: AGP read `src/github`, and the GitHub APK came out with no
    permission and no provider while Kotlin compiled the updater into it.

With `--apk-dir DIR` (the CI Android job) it also reads the APKs that were
built under DIR with `aapt2`, which is the proof rather than the intention:
every `fdroid` APK without the permission or the provider, every `github`
APK with both.
"""

import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
APP = ROOT / "composeApp"
SRC = APP / "src"
MAIN_MANIFEST = SRC / "androidMain/AndroidManifest.xml"
GITHUB_MANIFEST = SRC / "androidGithub/AndroidManifest.xml"
FDROID_DISTRIBUTION = SRC / "androidFdroid/kotlin/club/cloudless/allo/app/Distribution.kt"
GRADLE = APP / "build.gradle.kts"

# Source sets that end up in the F-Droid APK.
FDROID_SETS = ("androidMain", "androidFdroid", "commonMain", "debug", "release")
# What the updater is made of. Any of these in a shared source set means it is
# in the F-Droid build too.
UPDATER_PARTS = (
    "ApkUpdater",
    "UpdateFileProvider",
    "ACTION_MANAGE_UNKNOWN_APP_SOURCES",
    "canRequestPackageInstalls",
    "PackageInstaller",
    "REQUEST_INSTALL_PACKAGES",
)

problems = []


def without_comments(text: str) -> str:
    """The code, not the explanation of it."""
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    text = re.sub(r"<!--.*?-->", "", text, flags=re.S)
    return re.sub(r"//.*", "", text)


main_manifest = without_comments(MAIN_MANIFEST.read_text(encoding="utf-8"))
for part in ("REQUEST_INSTALL_PACKAGES", "UpdateFileProvider", "update_paths"):
    if part in main_manifest:
        problems.append(
            f"`{part}` is in the shared manifest, so the F-Droid build has it too. It belongs in "
            f"{GITHUB_MANIFEST.relative_to(ROOT)}"
        )

if not GITHUB_MANIFEST.exists():
    problems.append(f"{GITHUB_MANIFEST.relative_to(ROOT)} is gone, and the GitHub build's updater needs it")
else:
    github_manifest = without_comments(GITHUB_MANIFEST.read_text(encoding="utf-8"))
    for part in ("REQUEST_INSTALL_PACKAGES", "UpdateFileProvider", "update_paths"):
        if part not in github_manifest:
            problems.append(
                f"`{part}` is missing from the GitHub manifest: the updater would download a release and "
                "then fail to hand it to the installer (#333)"
            )

for source_set in FDROID_SETS:
    base = SRC / source_set
    if not base.exists():
        continue
    for path in sorted(base.rglob("*")):
        if path.suffix not in (".kt", ".xml") or not path.is_file():
            continue
        code = without_comments(path.read_text(encoding="utf-8"))
        for part in UPDATER_PARTS:
            if re.search(rf"\b{part}\b", code):
                problems.append(
                    f"{path.relative_to(ROOT)} names `{part}`, and that file is part of the F-Droid build. "
                    "The updater lives in src/androidGithub only (#341)"
                )

if not FDROID_DISTRIBUTION.exists():
    problems.append(f"{FDROID_DISTRIBUTION.relative_to(ROOT)} is gone, so nothing says the F-Droid build has no updater")
else:
    code = without_comments(FDROID_DISTRIBUTION.read_text(encoding="utf-8"))
    if not re.search(r"fun appUpdater\([^)]*\)\s*:\s*Updater\?\s*=\s*null\b", code):
        problems.append("the F-Droid `appUpdater` no longer answers null, which is what keeps the row and the updater out")

gradle = without_comments(GRADLE.read_text(encoding="utf-8"))
for flavor in ("github", "fdroid"):
    if not re.search(rf'create\("{flavor}"\)', gradle):
        problems.append(f"the `{flavor}` flavour is no longer declared in {GRADLE.relative_to(ROOT)}")
if '"src/android"' not in gradle or "manifest.srcFile" not in gradle:
    problems.append(
        "build.gradle.kts no longer points AGP at src/androidGithub and src/androidFdroid. Without it AGP reads "
        "src/github, and the GitHub APK ships with no permission and no provider"
    )


def aapt2() -> str | None:
    """The newest aapt2 in the SDK the build used."""
    found = shutil.which("aapt2")
    if found:
        return found
    for var in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        sdk = os.environ.get(var)
        if not sdk:
            continue
        tools = sorted((Path(sdk) / "build-tools").glob("*/aapt2"), key=lambda p: [int(x) if x.isdigit() else 0 for x in re.split(r"[.-]", p.parent.name)])
        if tools:
            return str(tools[-1])
    props = ROOT / "local.properties"
    if props.exists():
        m = re.search(r"^sdk\.dir=(.*)$", props.read_text(), re.M)
        if m:
            tools = sorted((Path(m.group(1).strip()) / "build-tools").glob("*/aapt2"))
            if tools:
                return str(tools[-1])
    return None


apks_checked = 0
if "--apk-dir" in sys.argv:
    apk_dir = Path(sys.argv[sys.argv.index("--apk-dir") + 1])
    tool = aapt2()
    apks = sorted(apk_dir.rglob("*.apk"))
    if not tool:
        problems.append("--apk-dir was given and no aapt2 was found (ANDROID_HOME, ANDROID_SDK_ROOT or local.properties)")
    elif not any("fdroid" in a.name for a in apks) or not any("github" in a.name for a in apks):
        problems.append(f"--apk-dir {apk_dir}: expected both a github and an fdroid APK, found {[a.name for a in apks]}")
    else:
        for apk in apks:
            perms = subprocess.run([tool, "dump", "permissions", str(apk)], capture_output=True, text=True, check=True).stdout
            manifest = subprocess.run(
                [tool, "dump", "xmltree", "--file", "AndroidManifest.xml", str(apk)],
                capture_output=True, text=True, check=True,
            ).stdout
            has_permission = "REQUEST_INSTALL_PACKAGES" in perms
            has_provider = "UpdateFileProvider" in manifest
            if "fdroid" in apk.name and (has_permission or has_provider):
                problems.append(f"{apk.name} carries the updater (permission: {has_permission}, provider: {has_provider})")
            if "github" in apk.name and not (has_permission and has_provider):
                problems.append(f"{apk.name} lost the updater (permission: {has_permission}, provider: {has_provider})")
            apks_checked += 1

if problems:
    print("check-the-fdroid-build-has-no-updater: FAIL")
    for p in problems:
        print(f"  - {p}")
    sys.exit(1)

extra = f", {apks_checked} APKs read with aapt2" if apks_checked else ""
print(f"check-the-fdroid-build-has-no-updater: OK (the updater is only in the GitHub build{extra})")
