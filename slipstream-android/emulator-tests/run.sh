#!/usr/bin/env bash
# Slipstream's emulator tests, on the device adb picks ($ANDROID_SERIAL where there are several).
# `run.sh APK TEST_APK SCENARIOS_APK [suite...]`: suites `scenarios` (app/scenarios), `app`
# (app/android-test), a scenario Class[#method], or app:Class[#method]; scenarios and app by default.
# After a failure, the device's log, windows and screen go in $REPORT, if set.
set -uo pipefail

apk=$1 test_apk=$2 scenarios_apk=$3
shift 3
suites=${*:-scenarios app}
adb=${ADB:-adb}
pkg=io.github.cfraz89.slipstream
runner=androidx.test.runner.AndroidJUnitRunner
# Where the scenarios reinstall Slipstream from.
pushed=/data/local/tmp/slipstream.apk

# Each build may sign with a new debug key.
reinstall() {
    "$adb" uninstall "$1" >/dev/null 2>&1
    "$adb" install -t "$2" >/dev/null || { echo "Couldn't install $2" >&2; return 1; }
}

# Each test's outcome, with its stack where it failed, from am instrument -r's statuses.
report() {
    awk '
        function val(line) { return substr(line, index(line, "=") + 1) }
        /^INSTRUMENTATION_/ { inStack = 0 }
        /^INSTRUMENTATION_STATUS: class=/ { cls = val($0); sub(/.*\./, "", cls) }
        /^INSTRUMENTATION_STATUS: test=/ { name = val($0) }
        /^INSTRUMENTATION_STATUS: stack=/ { inStack = 1; stack = val($0); lines = 1; next }
        inStack { if (lines++ < 32) stack = stack "\n" $0; next }
        /^INSTRUMENTATION_STATUS_CODE: / {
            if ($2 == 1) next
            outcome = $2 == 0 ? "passed" : $2 <= -3 ? "skipped" : "FAILED"
            print "-- " cls "#" name ": " outcome
            if (outcome == "FAILED") { gsub(/\n/, "\n   | ", stack); print "   | " stack }
        }
        /^INSTRUMENTATION_RESULT: shortMsg=|^INSTRUMENTATION_FAILED|^OK \(|^FAILURES|^Tests run/
    '
}

instrument() {
    local out
    out=$("$adb" shell am instrument -w -r "$@" | tr -d '\r') || { report <<<"$out" >&2; return 1; }
    report <<<"$out" >&2
    grep -E '^OK \([1-9][0-9]* tests?\)$' <<<"$out" >/dev/null
}

# Opened up front: the app opening it restarts adbd, killing am instrument.
classic_port() {
    open() { [ "$("$adb" shell getprop service.adb.tcp.port 2>/dev/null | tr -d '\r')" = 5555 ]; }
    open && return
    # The restart can cut off tcpip's reply.
    "$adb" tcpip 5555 >/dev/null 2>&1
    sleep 2
    for _ in {1..30}; do open && return; sleep 1; done
    echo "adb didn't open port 5555" >&2
    return 1
}

scenarios() {
    classic_port || return 1
    reinstall "$pkg.scenarios" "$scenarios_apk" && "$adb" push "$apk" "$pushed" >/dev/null || return 1
    instrument -e apk "$pushed" ${1:+-e class "$pkg.scenarios.$1"} "$pkg.scenarios/$runner"
}

app() {
    reinstall "$pkg" "$apk" && reinstall "$pkg.test" "$test_apk" || return 1
    instrument ${1:+-e class "$pkg.$1"} "$pkg.test/$runner"
}

# Home's docks need freeform windows, which Android only takes up at boot.
freeform() {
    on() { [ "$("$adb" shell settings get global enable_freeform_support | tr -d '\r')" = 1 ]; }
    on && return
    "$adb" shell settings put global enable_freeform_support 1
    # Settings reach disk lazily.
    sleep 5
    "$adb" reboot
    "$adb" wait-for-disconnect
    "$adb" wait-for-device
    until [ "$("$adb" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; do sleep 2; done
    on || { echo "Freeform support didn't survive the reboot" >&2; return 1; }
}

"$adb" wait-for-device || exit 1
api=$("$adb" shell getprop ro.build.version.sdk | tr -d '\r') || exit 1
echo "Running on Android API $api" >&2
if [[ -n ${API:-} && $api != "${API%%.*}" ]]; then
    echo "Expected API $API, got $api" >&2
    exit 1
fi
# The app refuses a server that isn't the shell user's.
if [ "$("$adb" shell id -u | tr -d '\r')" = 0 ]; then
    echo "Turning adb root off" >&2
    "$adb" unroot >/dev/null
    sleep 2
    "$adb" wait-for-device
    [ "$("$adb" shell id -u | tr -d '\r')" != 0 ] || { echo "adb is still root" >&2; exit 1; }
fi
freeform || exit 1
# Another app's crash dialog would cover the screen for the rest of the run.
"$adb" shell settings put global hide_error_dialogs 1
"$adb" shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null
"$adb" logcat -G 16M
failed=()
for suite in $suites; do
    echo "== $suite" >&2
    case $suite in
        scenarios | app) "$suite" ;;
        app:*) app "${suite#app:}" ;;
        *) scenarios "$suite" ;;
    esac || failed+=("$suite")
done

if [ ${#failed[@]} -gt 0 ]; then
    "$adb" logcat -d -b crash -v time | grep -A12 "FATAL EXCEPTION" | tail -60 >&2
    if [ -n "${REPORT:-}" ]; then
        mkdir -p "$REPORT"
        "$adb" logcat -d -v threadtime >"$REPORT/logcat.txt"
        "$adb" shell dumpsys activity activities >"$REPORT/activities.txt"
        "$adb" shell dumpsys window >"$REPORT/windows.txt"
        "$adb" exec-out screencap -p >"$REPORT/screen.png"
    fi
    echo "Failed: ${failed[*]}" >&2
    exit 1
fi
echo "All passed" >&2
