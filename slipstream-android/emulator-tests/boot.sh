#!/usr/bin/env bash
# Boots the test emulator headless as emulator-$PORT, installing the SDK and AVD where missing.
# Local runs only; CI boots its own.
set -euo pipefail

sdk=${ANDROID_HOME:?}
port=${PORT:-5560}
serial=emulator-$port
# The image's API level, as the SDK names it (36, 37.2).
api=${API:-36}
avd=slipstream-test-$api
image="system-images;android-$api;google_apis;x86_64"
adb=$sdk/platform-tools/adb
log=${LOG:-/dev/null}

if [ ! -x "$sdk/emulator/emulator" ] || [ ! -x "$adb" ] || [ ! -d "$sdk/${image//;//}" ]; then
    mkdir -p "$sdk"
    podman run --rm --userns=keep-id --security-opt label=disable -v "$sdk:/sdk" \
        localhost/slipstream-android-build sh -c "
            tools=/opt/android-sdk/cmdline-tools/latest/bin
            yes | \$tools/sdkmanager --sdk_root=/sdk --licenses >/dev/null
            \$tools/sdkmanager --sdk_root=/sdk emulator platform-tools '$image'" >&2
fi

# The host's GPU; swangle_indirect where there's none.
gpu=${GPU:-host}

# Rewritten each boot; hw.gpu keys would override -gpu.
home=${ANDROID_AVD_HOME:-$HOME/.android/avd}
mkdir -p "$home/$avd.avd"
printf 'avd.ini.encoding=UTF-8\npath=%s\ntarget=android-%s\n' "$home/$avd.avd" "${api%%.*}" > "$home/$avd.ini"
cat > "$home/$avd.avd/config.ini" <<EOF
image.sysdir.1=${image//;//}/
tag.id=google_apis
abi.type=x86_64
hw.cpu.arch=x86_64
hw.cpu.ncore=4
hw.ramSize=4096
disk.dataPartition.size=6G
hw.lcd.width=1080
hw.lcd.height=2400
hw.lcd.density=420
hw.keyboard=yes
EOF

# Wiped so every run starts fresh.
"$sdk/emulator/emulator" -avd "$avd" -port "$port" -no-window -no-audio -no-boot-anim -no-snapshot \
    -wipe-data -gpu "$gpu" ${EMULATOR_FLAGS:-} >"$log" 2>&1 &

timeout 300 "$adb" -s "$serial" wait-for-device
until [ "$("$adb" -s "$serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; do
    sleep 2
    kill -0 $! 2>/dev/null || { echo "The emulator exited" >&2; exit 1; }
done
echo "$serial booted" >&2
