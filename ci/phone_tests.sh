#!/usr/bin/env bash
# Both tests on the running emulator. The second one also runs if the first one fails.
#
#     ci/phone_tests.sh <folder with the APKs> <folder for screenshots and logs>
set -uo pipefail
cd "$(dirname "$0")/.." || exit
apks=${1:?}
out=${2:?}
failed=0

mkdir -p "$out"
ci/smoke_test.py --out "$out/smoke" --launcher "$apks/launcher.apk" "$apks/new.apk" || failed=1
adb logcat -b all -d > "$out/smoke.log"
ci/update_test.py --out "$out/update" --old-resources "$apks/old-resources" "$apks/old.apk" "$apks/new.apk" || failed=1
adb logcat -b all -d > "$out/update.log"
exit "$failed"
