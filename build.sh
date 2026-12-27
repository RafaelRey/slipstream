set -euo pipefail
mkdir -p "$HOME/.gradle" "$HOME/.cargo"
args=(-v "$PWD:/src" -w /src/slipstream-android -v "$HOME/.gradle:/gradle" -e GRADLE_USER_HOME=/gradle -v "$HOME/.cargo:/cargo" -e CARGO_HOME=/cargo)
keys="$HOME/.config/slipstream"
if [ -d "$keys" ]; then args+=(-v "$keys:/keys:ro" -e SLIPSTREAM_KEYS=/keys); fi
docker run --rm "${args[@]}" localhost/slipstream-android-build gradle --no-daemon -q :slipstream:assembleRelease
cp target/gradle/slipstream/outputs/apk/release/slipstream-release.apk target/Slipstream.apk
python3 - <<'PY'
from pathlib import Path
import hashlib, zipfile
p = Path('target/Slipstream.apk')
with zipfile.ZipFile(p) as z:
    assert z.testzip() is None
    assert 'AndroidManifest.xml' in z.namelist()
print(f'APK: {p} ({p.stat().st_size} bytes)')
print(f'SHA-256: {hashlib.sha256(p.read_bytes()).hexdigest()}')
PY
docker run --rm -v "$PWD/target:/target" localhost/slipstream-android-build /opt/android-sdk/build-tools/36.0.0/apksigner verify --verbose /target/Slipstream.apk