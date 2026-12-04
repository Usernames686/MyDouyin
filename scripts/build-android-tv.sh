#!/usr/bin/env bash
# Build the Android TV APKs (tv/android): split arm64-v8a and armeabi-v7a APKs
# plus a universal one. Unless --skip-core is given, first build the Go core
# (libmydouyin_core.so) with scripts/build-android-tv-core.sh, which copies it
# into tv/android/app/src/main/jniLibs/.
#
# Usage:
#   ./scripts/build-android-tv.sh [--skip-core] [--test] [--release-dir DIR] [debug|release]
#
#   --skip-core    keep whatever .so is already in jniLibs (an APK without one
#                  starts, then shows "内核缺失" instead of the app)
#   --test         run the JVM unit tests (testDebugUnitTest) before assembling
#   --release-dir  copy the signed release APKs into DIR/android-tv as
#                  mydouyin-tv-<version>-<abi>.apk, where publish-release.sh
#                  uploads them with the desktop release built into DIR
#
# Environment: JAVA_HOME (default: Homebrew OpenJDK 21), ANDROID_HOME (default:
# /opt/homebrew/share/android-commandlinetools). A release build is signed when
# tv/android/keystore.properties names a key, and left unsigned otherwise.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APP="$ROOT/tv/android"

VARIANT=debug
SKIP_CORE=0
RUN_TESTS=0
RELEASE_DIR=""
while [[ $# -gt 0 ]]; do
	case "$1" in
	--skip-core) SKIP_CORE=1; shift ;;
	--test) RUN_TESTS=1; shift ;;
	debug|release) VARIANT="$1"; shift ;;
	--release-dir) RELEASE_DIR="$2"; shift 2 ;;
	-h|--help) sed -n '2,20p' "$0"; exit 0 ;;
	*) echo "unknown option: $1" >&2; exit 2 ;;
	esac
done
if [[ -n $RELEASE_DIR && $RELEASE_DIR != /* ]]; then
	RELEASE_DIR="$PWD/$RELEASE_DIR"
fi

export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home}"
export ANDROID_HOME="${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
[[ -x "$JAVA_HOME/bin/java" ]] || { echo "JDK not found at JAVA_HOME=$JAVA_HOME" >&2; exit 1; }
[[ -d "$ANDROID_HOME/platforms" ]] || { echo "Android SDK not found at ANDROID_HOME=$ANDROID_HOME" >&2; exit 1; }

if [[ $SKIP_CORE -eq 0 ]]; then
	echo "==> Go core (scripts/build-android-tv-core.sh)"
	"$ROOT/scripts/build-android-tv-core.sh"
fi

missing=()
for abi in arm64-v8a armeabi-v7a; do
	[[ -f "$APP/app/src/main/jniLibs/$abi/libmydouyin_core.so" ]] || missing+=("$abi")
done
if [[ ${#missing[@]} -gt 0 ]]; then
	echo "warning: no libmydouyin_core.so for: ${missing[*]} — the app will show the missing-core screen there" >&2
fi

cd "$APP"
tasks=()
[[ $RUN_TESTS -eq 1 ]] && tasks+=(testDebugUnitTest)
if [[ $VARIANT == release ]]; then tasks+=(assembleRelease); else tasks+=(assembleDebug); fi
echo "==> gradle ${tasks[*]}"
./gradlew --console=plain "${tasks[@]}"

out="$APP/app/build/outputs/apk/$VARIANT"
echo "==> APKs ($VARIANT)"
found=0
for apk in "$out"/*.apk; do
	[[ -f "$apk" ]] || continue
	found=1
	printf '  %6s MB  %s\n' "$(du -m "$apk" | cut -f1)" "${apk#"$ROOT"/}"
done
[[ $found -eq 1 ]] || { echo "no APK produced in $out" >&2; exit 1; }
if [[ $VARIANT == release ]] && ls "$out"/*-unsigned.apk >/dev/null 2>&1; then
	echo "note: release APKs are unsigned (no tv/android/keystore.properties)"
fi

if [[ -n $RELEASE_DIR ]]; then
	[[ $VARIANT == release ]] || { echo "--release-dir takes a release build" >&2; exit 2; }
	[[ -d $RELEASE_DIR ]] || { echo "no release directory $RELEASE_DIR" >&2; exit 1; }
	if ls "$out"/*-unsigned.apk >/dev/null 2>&1; then
		echo "refusing to publish unsigned APKs: a TV cannot install them" >&2
		exit 1
	fi
	version=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["version"])' "$ROOT/mygo.json")
	mkdir -p "$RELEASE_DIR/android-tv"
	for abi in arm64-v8a armeabi-v7a universal; do
		apk="$out/app-$abi-release.apk"
		[[ -f $apk ]] || { echo "missing $apk" >&2; exit 1; }
		name="mydouyin-tv-$version-$abi.apk"
		cp "$apk" "$RELEASE_DIR/android-tv/$name"
		# TV owners check the APK against SHA256SUMS before sideloading it (#93).
		if [[ -f $RELEASE_DIR/SHA256SUMS ]]; then
			grep -v "  $name\$" "$RELEASE_DIR/SHA256SUMS" > "$RELEASE_DIR/SHA256SUMS.tmp" || true
			echo "$(shasum -a 256 "$apk" | cut -d' ' -f1)  $name" >> "$RELEASE_DIR/SHA256SUMS.tmp"
			mv "$RELEASE_DIR/SHA256SUMS.tmp" "$RELEASE_DIR/SHA256SUMS"
		fi
	done
	echo "==> copied into ${RELEASE_DIR#"$ROOT"/}/android-tv"
fi
