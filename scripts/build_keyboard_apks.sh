#!/usr/bin/env bash
set -euo pipefail

out="build/outputs/meridian-apks"
bundle="build/outputs/bundle/phoneDebug/meridian-phone-debug.aab"
bundletool="${RUNNER_TEMP:?}/bundletool.jar"
apks="${RUNNER_TEMP}/meridian.apks"
spec="${RUNNER_TEMP}/meridian-device.json"

./gradlew bundlePhoneDebug "$@" --console=plain
test -f "$bundle"
curl --fail --silent --show-error --location --retry 3 \
  https://github.com/google/bundletool/releases/download/1.18.2/bundletool-all-1.18.2.jar \
  --output "$bundletool"
printf '%s  %s\n' 378b5434cd1378bef6b2bc527b8c7f0ff2584b273830335bce54d6d0813c8584 "$bundletool" | sha256sum --check --status

printf '%s\n' '{"supportedAbis":["arm64-v8a"],"supportedLocales":["en","vi"],"screenDensity":480,"sdkVersion":30}' > "$spec"
signing=()
if [[ -n "${SANDFLY_KEYSTORE:-}" ]]; then
  printf '%s\n' "$SANDFLY_KEY_PASSWORD" > "${RUNNER_TEMP}/meridian-bundle-key"
  chmod 600 "${RUNNER_TEMP}/meridian-bundle-key"
  trap 'rm -f "${RUNNER_TEMP}/meridian-bundle-key"' EXIT
  signing=(--ks="$SANDFLY_KEYSTORE" --ks-key-alias=sandfly --ks-pass="file:${RUNNER_TEMP}/meridian-bundle-key" --key-pass="file:${RUNNER_TEMP}/meridian-bundle-key")
fi
java -jar "$bundletool" build-apks --bundle="$bundle" --output="$apks" \
  --overwrite --device-spec="$spec" "${signing[@]}"
mkdir -p "$out"
python3 scripts/verify_keyboard_apks.py extract "$apks" "$out" build/outputs/mapping/phoneDebug/mapping.txt
