#!/usr/bin/env bash
# Builds the last release before this commit, for ci/update_test.py: the APK from GitHub has another signature than the
# builds of CI, so nothing from here could be installed over it.
#
#     ci/build_previous.sh build/phone-test
#
# writes old.apk and the texts of that version. The new release build has to be there already: it creates the debug key.
set -euo pipefail
cd "$(dirname "$0")/.." || exit
out=$(realpath -m "${1:?the folder for the result}")

# Not a tag of this commit itself: right after a release, that would compare the version with itself.
tag=$(comm -23 <(git tag --merged HEAD --list 'v[0-9]*' | sort) <(git tag --points-at HEAD | sort) | sort -V | tail -n 1)
if [ -z "$tag" ]; then
    echo "No earlier release found. The history and the tags are needed: git fetch --unshallow --tags" >&2
    exit 1
fi
echo "Building $tag"

sources=$(mktemp -d)
trap 'git worktree remove --force "$sources" || true' EXIT
git worktree add --detach "$sources" "$tag"
if [ -f local.properties ]; then cp local.properties "$sources"; fi
(cd "$sources" && ./gradlew :app:assembleRelease --console=plain)

mkdir -p "$out/old-resources/values"
cp "$sources/app/src/main/res/values/strings.xml" "$out/old-resources/values"
built=$sources/app/build/outputs/apk/release
if [ -f "$built/app-release.apk" ]; then
    cp "$built/app-release.apk" "$out/old.apk"
else
    # Up to 0.3.3, a release build without the signing key had no signature.
    tools=$(find "${ANDROID_HOME:?}/build-tools" -mindepth 1 -maxdepth 1 | sort -V | tail -n 1)
    "$tools/apksigner" sign --ks "${ANDROID_USER_HOME:-$HOME/.android}/debug.keystore" --ks-pass pass:android \
        --out "$out/old.apk" "$built/app-release-unsigned.apk"
    rm -f "$out/old.apk.idsig"
fi
