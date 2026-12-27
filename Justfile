set dotenv-load

# Is the targeted device reachable?
[script('bash')]
reachable device=env('SLIPSTREAM.BLUETOOTH.DEVICE', ''):
    set -uo pipefail
    if [ -z "{{device}}" ]; then echo "no device configured" >&2; exit 2; fi
    echo "Scanning for {{device}} ..." >&2
    if timeout 25s bluetoothctl --timeout 18 scan on 2>/dev/null | grep -qiF "{{device}}"; then
        echo "present" >&2
    else
        echo "NOT present - off, asleep, or out of range" >&2
        exit 1
    fi

# Hand the hands-free gateway UUID over to slipstream, and keep the bluez monitor running on a
# headless seat - see slipstream-linux/wireplumber/.
[script]
install-hfp-config:
    dir="${XDG_CONFIG_HOME:-$HOME/.config}/wireplumber/wireplumber.conf.d"
    mkdir -p "$dir"
    for conf in slipstream-linux/wireplumber/*.conf; do
        install -m644 "$conf" "$dir/$(basename "$conf")"
        echo "Installed $dir/$(basename "$conf")"
    done
    systemctl --user restart wireplumber
    echo "Remove them and restart wireplumber to undo"

# TOOLBOX_BUILD=true builds in the default toolbox, or without toolbox, the slipstream-dev distrobox.
in_container := env('TOOLBOX_PATH', '') + env('CONTAINER_ID', '')
container_run := if shell('command -v toolbox || true') != '' { 'toolbox run ' } else { 'distrobox enter slipstream-dev -- ' }
toolbox_build := if in_container != '' { '' } else if env('TOOLBOX_BUILD', '') == 'true' { container_run } else { '' }

#Needed for nvidia zero-copy support, but also needs some extra deps
cuda := "false"
cuda_features := if cuda == 'true' { '--features cuda' } else { '' }

#run slipstream
run *flags: (build flags)
    waydroid session stop
    cargo run {{cuda_features}} {{flags}}

#Run the app until timeout, then kill it and restore the original wifi connection - networkmanager only
[script('bash')]
[arg("timeout", short="t", long)]
test-run timeout="60" *flags: (build flags)
    set -uo pipefail
    original=""
    cleanup() {
        # Anchored: unanchored, this matches *any* process whose command line merely contains the
        # path - a tail on the log, an editor, a wrapper script driving this recipe - and kills it.
        if [ -n "$original" ]; then
            current=$(nmcli -t -f NAME,ACTIVE connection show --active 2>/dev/null | awk -F: '$2=="yes"{print $1; exit}')
            if [ "$current" != "$original" ]; then
                echo "Restoring original connection: $original" >&2
                timeout --foreground --kill-after=5s 10s nmcli connection up id "$original" >/dev/null 2>&1 || true
            fi
        fi
    }
    trap cleanup EXIT
    trap cleanup ERR

    original=$(nmcli -t -f NAME,TYPE,ACTIVE connection show --active 2>/dev/null | awk -F: '$2!="loopback" && $3=="yes" {print $1; exit}')
    echo "Active connection before test: ${original:-none}" >&2

    waydroid session stop || true
    timeout --foreground --kill-after=5s "{{timeout}}s" cargo run {{cuda_features}} {{flags}} < /dev/null || true

#build slipstream
[default]
build +flags="":
    {{toolbox_build}}cargo build {{cuda_features}} {{flags}}

#run cargo install
install +flags="": (build flags)
    {{toolbox_build}}cargo install --path slipstream-linux {{cuda_features}} {{flags}}

# Install locally as a systemd *user* service, running as whoever invokes this.
[script]
install-slipstream-service: build
    sudo install -Dm755 target/debug/slipstream /usr/local/bin/slipstream
    sudo install -Dm644 slipstream-linux/slipstream.service /usr/lib/systemd/user/slipstream.service
    # The shipped unit names the deb's /usr/bin path; repoint it at the one we just wrote.
    printf '[Service]\nExecStart=\nExecStart=/usr/local/bin/slipstream\n' \
        | install -Dm644 /dev/stdin "${XDG_CONFIG_HOME:-$HOME/.config}/systemd/user/slipstream.service.d/local-path.conf"
    # The polkit rule names a user; on a dev box that is you, not "slipstream".
    sed "s/\"slipstream\"/\"$USER\"/" slipstream-linux/slipstream-polkit.rules \
        | sudo install -Dm644 /dev/stdin /etc/polkit-1/rules.d/49-slipstream.rules
    systemctl --user daemon-reload
    systemctl --user enable --now slipstream.service
    systemctl --user status slipstream.service --no-pager

#Build an arm64 deb of slipstream
deb:
    podman build -t slipstream-deb-builder -f slipstream-linux/Containerfile.deb .
    podman run --rm --security-opt label=disable \
        -v {{justfile_directory()}}:/src \
        -v {{home_directory()}}/.cargo/registry:/usr/local/cargo/registry \
        -v {{home_directory()}}/.cargo/git:/usr/local/cargo/git \
        slipstream-deb-builder cargo deb --offline -p slipstream -- {{cuda_features}}

# Run cargo tests
test +flags="":
    {{toolbox_build}}cargo test {{cuda_features}} {{flags}}

# The slipstream binary's own unit tests. 
test-bin +flags="":
    {{toolbox_build}}cargo test --bin slipstream {{cuda_features}} {{flags}} < /dev/null

# The iAP2 protocol unit tests (message encode/decode against bytes captured from a working
# iPhone session).
test-proto +flags="":
    cargo test -p iap2-proto {{flags}} < /dev/null

# The libslipstream unit tests (iAP2 session logic, against bytes captured from real devices).
test-lib +flags="":
    {{toolbox_build}}cargo test -p libslipstream --lib {{flags}} < /dev/null

# Run linters
lint:
    {{toolbox_build}}cargo clippy --workspace --all-targets -q -- -D warnings
    cd slipstream-android && mise exec -- detekt-cli --config detekt.yml --input app --excludes "**/build/**"

# Gradle tasks for the Android apps, in a container (slipstream-android/Containerfile) with the SDK,
# NDK and Rust: no Android tree needed.
[private]
[script('bash')]
_gradle +tasks:
    set -euo pipefail
    python3 slipstream-android/check-builds.py
    podman build -q -t localhost/slipstream-android-build slipstream-android >/dev/null
    # The latest CI build's number, so this installs over it and the next one updates it.
    if [ -z "${SLIPSTREAM_BUILD:-}" ]; then
        run=$(gh run list -R cfraz89/slipstream -w slipstream-release.yml -L 1 --json number --jq '.[0].number' 2>/dev/null || true)
        export SLIPSTREAM_BUILD=${run:+$((100 + run))}
    fi
    if [ -z "${SLIPSTREAM_VERSION:-}" ]; then
        version=$(sed -n 's/^ *versionName = "\(.*\)"/\1/p' slipstream-android/gradle/slipstream/build.gradle.kts)
        export SLIPSTREAM_VERSION=${version%%-*}-local
    fi
    keys=~/.config/slipstream
    mkdir -p ~/.gradle ~/.cargo
    podman run --rm --userns=keep-id --security-opt label=disable \
        -v {{justfile_directory()}}:/src -w /src/slipstream-android \
        -v ~/.gradle:/gradle -e GRADLE_USER_HOME=/gradle -v ~/.cargo:/cargo -e CARGO_HOME=/cargo \
        $([ -d $keys ] && echo "-v $keys:/keys:ro -e SLIPSTREAM_KEYS=/keys") -e SENTRY_DSN -e SLIPSTREAM_BUILD -e SLIPSTREAM_VERSION \
        localhost/slipstream-android-build gradle --no-daemon -q {{tasks}}
    # Symbols for Sentry's native crash reports, where sentry-cli is set up (~/.sentryclirc).
    if [[ "{{tasks}}" == *assembleRelease* ]] && command -v sentry-cli >/dev/null && [ -f ~/.sentryclirc ]; then
        sentry-cli debug-files upload target/gradle-cargo/aarch64-linux-android/release/libslipstream_android.so \
            || echo "Symbols not uploaded to Sentry" >&2
    fi

# Slipstream, the Android app, into target/Slipstream.apk; signed with the release key
# (~/.config/slipstream) where there is one, so local builds and releases update each other.
[script('bash')]
slipstream: (_gradle ":slipstream:assembleRelease")
    set -euo pipefail
    cp target/gradle/slipstream/outputs/apk/release/slipstream-release.apk target/Slipstream.apk
    ls -l target/Slipstream.apk
    [ -n "${SENTRY_DSN:-}" ] || echo "No SENTRY_DSN: crash reports off in this build" >&2

# Slipstream's JVM unit tests (slipstream-android/app/unit-test); reports in target/gradle/slipstream/reports/tests.
slipstream-unit-test: (_gradle ":slipstream:testDebugUnitTest")

# slipstream-android/emulator-tests on emulator-5560, booted for the run unless already up. Takes
# suites (scenarios, app), scenario classes (SetupTest, ServerTest#clearedServerRefused) or app
# classes (app:DockTest); all by default. adb gets its own server port, clear of other versions'.
# API picks the image (36 by default; 37.2 is Android 17).
[script('bash')]
slipstream-emulator-test *suites: (_gradle "-Pemulator" ":slipstream:assembleDebug" ":slipstream:assembleDebugAndroidTest" ":scenarios:assembleDebug")
    set -euo pipefail
    export ANDROID_HOME=${ANDROID_HOME:-$HOME/Android/Sdk} ANDROID_ADB_SERVER_PORT=5038
    export ANDROID_SERIAL=emulator-5560 ADB=$ANDROID_HOME/platform-tools/adb
    tests=slipstream-android/emulator-tests
    if [ "$("$ADB" get-state 2>/dev/null)" != device ]; then
        PORT=5560 LOG=target/emulator.log $tests/boot.sh
        trap '"$ADB" emu kill >/dev/null 2>&1' EXIT
    fi
    $tests/run.sh target/gradle/slipstream/outputs/apk/debug/slipstream-debug.apk \
        target/gradle/slipstream/outputs/apk/androidTest/debug/slipstream-debug-androidTest.apk \
        target/gradle/scenarios/outputs/apk/debug/scenarios-debug.apk {{suites}}

# Slipstream released: tags HEAD slipstream-v<versionName> and pushes the tag, and GitHub Actions
# (.github/workflows/slipstream-release.yml) builds, signs and publishes it, where the app's update
# check picks it up. Set versionName in slipstream-android/gradle/slipstream/build.gradle.kts to the
# release's (0.10.0, no -dev) first; commit and push. CI numbers the build.
[script('bash')]
slipstream-release:
    set -euo pipefail
    [ -z "$(git status --porcelain)" ] || { echo "slipstream has uncommitted changes" >&2; exit 1; }
    commit=$(git rev-parse HEAD)
    git branch -r --contains "$commit" | grep -q . || { echo "HEAD isn't pushed" >&2; exit 1; }
    version=$(sed -n 's/^ *versionName = "\(.*\)"/\1/p' slipstream-android/gradle/slipstream/build.gradle.kts)
    case "$version" in *-*) echo "versionName $version isn't a release: drop its suffix" >&2; exit 1 ;; esac
    tag=slipstream-v$version
    if git ls-remote --exit-code --tags origin "refs/tags/$tag" >/dev/null; then
        echo "$tag is already released: bump the version" >&2
        exit 1
    fi
    git tag "$tag" "$commit"
    git push -q origin "$tag"
    echo "Pushed $tag: https://github.com/cfraz89/slipstream/actions"

# The pushed HEAD released by GitHub Actions as test build <version>-<name>.<n>, with the notes in file [notes].
[script('bash')]
slipstream-test name notes:
    set -euo pipefail
    name="{{name}}"
    [[ "$name" =~ ^[a-z0-9-]+$ ]] || { echo "Name it in lowercase letters, digits and dashes" >&2; exit 1; }
    [ -s "{{notes}}" ] || { echo "No release notes in {{notes}}" >&2; exit 1; }
    [ -z "$(git status --porcelain)" ] || { echo "slipstream has uncommitted changes" >&2; exit 1; }
    commit=$(git rev-parse HEAD)
    git branch -r --contains "$commit" | grep -q . || { echo "HEAD isn't pushed" >&2; exit 1; }
    # GitHub runs the workflow as it is in the tagged commit.
    grep -q '"slipstream-test-\*"' .github/workflows/slipstream-release.yml \
        || { echo "This branch's release workflow doesn't build test tags: merge main" >&2; exit 1; }
    last=$(git ls-remote --tags --refs origin "refs/tags/slipstream-test-$name.*" | sed 's/.*\.//' | sort -n | tail -1)
    tag=slipstream-test-$name.$(( ${last:-0} + 1 ))
    git tag -a "$tag" "$commit" --cleanup=verbatim -F "{{notes}}"
    git push -q origin "$tag"
    echo "Pushed $tag from ${commit:0:7}: https://github.com/cfraz89/slipstream/actions"

# Slipstream beta: dev build [build](the latest by default) rebuilt by GitHub Actions as
# <version>-beta.<n>, keeping its build number, for the beta channel.
[script('bash')]
slipstream-beta build="":
    set -euo pipefail
    repo=cfraz89/slipstream
    build="{{build}}"
    if [ -z "$build" ]; then
        build=$(gh release view slipstream-dev -R $repo --json name --jq .name | sed -n 's/.*(build \([0-9]*\))$/\1/p')
        [ -n "$build" ] || { echo "No dev build to make a beta of" >&2; exit 1; }
    fi
    commit=$(gh api "repos/$repo/actions/workflows/slipstream-release.yml/runs?event=push&branch=main&per_page=100" \
        --jq ".workflow_runs[] | select(.run_number == $((build - 100)) and .conclusion == \"success\") | .head_sha")
    [ -n "$commit" ] || { echo "No successful dev build $build" >&2; exit 1; }
    git fetch -q origin main --tags
    version=$(git show "$commit:slipstream-android/gradle/slipstream/build.gradle.kts" | sed -n 's/^ *versionName = "\(.*\)"/\1/p')
    case "$version" in *-*) ;; *) echo "Build $build is $version, released already" >&2; exit 1 ;; esac
    base=${version%%-*}
    last=$(git tag -l "slipstream-v$base-beta.*" | sed 's/.*-beta\.//' | sort -n | tail -1)
    tag=slipstream-v$base-beta.$(( ${last:-0} + 1 ))
    git tag -a "$tag" "$commit" -m "build $build"
    git push -q origin "$tag"
    echo "Pushed $tag, build $build from ${commit:0:7}: https://github.com/$repo/actions"

install-cuda-dmabuf-deps:
    {{toolbox_build}}sudo dnf install -y libEGL-devel libgbm-devel gstreamer1-plugins-bad-free-devel

# Install dependencies on a fedora system - possibly in toolbox
install-deps:
    {{toolbox_build}}sudo dnf install gcc g++ gstreamer1-devel gstreamer1-plugins-base-devel pipewire-gstreamer dbus-devel \
    openssl-devel mesa-libgbm-devel libdrm-devel libxkbcommon-devel mesa-libEGL-devel mesa-libGLES-devel \
    libacl-devel
