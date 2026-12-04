#!/bin/bash
set -euo pipefail

script_dir=$(cd "$(dirname "$0")" && pwd)
build_script="$script_dir/build-release.sh"

tmp=$(mktemp -d "${TMPDIR:-/tmp}/mydouyin-test-build-release.XXXXXX")
trap 'rm -rf "$tmp"' EXIT

repo="$tmp/repo"
mkdir -p "$repo"
git -C "$repo" init -q
git -C "$repo" config user.name test
git -C "$repo" config user.email test@example.com
cat >"$repo/mygo.json" <<'EOF'
{
  "name": "MyDouyin",
  "identifier": "dev.margbug.mydouyin",
  "version": "0.2.99",
  "out": "build.noindex",
  "updates": {
    "github": "margbug01/MyDouyin"
  }
}
EOF
git -C "$repo" add mygo.json
git -C "$repo" commit -qm "init"

fake_bin="$tmp/bin"
mkdir -p "$fake_bin"
cat >"$fake_bin/go" <<'EOF'
#!/bin/bash
set -euo pipefail
out=""
prev=""
for arg in "$@"; do
  if [[ $prev == "-o" ]]; then
    out=$arg
    break
  fi
  prev=$arg
done
if [[ ${MOCK_GO_FAIL:-0} == 1 ]]; then
  mkdir -p "$out/windows-amd64"
  echo partial >"$out/windows-amd64/partial.bin"
  exit 1
fi
# Verify no external FFmpeg binaries are staged for Windows builds.
[[ ! -e resources/windows-amd64/ffmpeg.exe ]] || { echo "unexpected ffmpeg.exe in snapshot" >&2; exit 2; }
mkdir -p "$out/windows-amd64" "$out/darwin-arm64"
printf 'ok\n' >"$out/windows-amd64/MyDouyin.exe"
printf 'ok\n' >"$out/darwin-arm64/MyDouyin.app"
EOF
chmod +x "$fake_bin/go"

# Seed 3 old releases (one with a leftover src/ dir) plus an unrelated darwin-arm64 dir.
mkdir -p "$repo/build.noindex/darwin-arm64" \
         "$repo/build.noindex/release-0.2.20/src" \
         "$repo/build.noindex/release-0.2.21/src" \
         "$repo/build.noindex/release-0.2.22/src"
touch -t 202611240100 "$repo/build.noindex/release-0.2.20"
touch -t 202611240200 "$repo/build.noindex/release-0.2.21"
touch -t 202611240300 "$repo/build.noindex/release-0.2.22"

# 1. --prune-only --keep 2 keeps 0.2.21 and 0.2.22, removes 0.2.20, strips leftover src/, leaves darwin-arm64.
MYDOUYIN_REPO="$repo" "$build_script" --prune-only --keep 2
[[ ! -d "$repo/build.noindex/release-0.2.20" ]] || { echo "0.2.20 should be pruned" >&2; exit 1; }
[[ -d "$repo/build.noindex/release-0.2.21" && ! -d "$repo/build.noindex/release-0.2.21/src" ]] || { echo "0.2.21 kept without src" >&2; exit 1; }
[[ -d "$repo/build.noindex/release-0.2.22" && ! -d "$repo/build.noindex/release-0.2.22/src" ]] || { echo "0.2.22 kept without src" >&2; exit 1; }
[[ -d "$repo/build.noindex/darwin-arm64" ]] || { echo "darwin-arm64 must stay" >&2; exit 1; }

# 2. Failed build cleans up its partial output dir and leaves existing releases intact.
if PATH="$fake_bin:$PATH" MYDOUYIN_REPO="$repo" MOCK_GO_FAIL=1 \
    "$build_script" >/dev/null 2>&1; then
  echo "expected failed build to exit non-zero" >&2
  exit 1
fi
count_after_fail=$(ls -d "$repo"/build.noindex/release-* | wc -l | tr -d ' ')
[[ $count_after_fail == "2" ]] || { echo "expected 2 releases after failed build, got $count_after_fail" >&2; exit 1; }

# 3. Successful build creates new release, prunes down to default KEEP_RELEASES=1, leaves no src/.
PATH="$fake_bin:$PATH" MYDOUYIN_REPO="$repo" \
  "$build_script" >/dev/null
releases=("$repo"/build.noindex/release-*)
[[ ${#releases[@]} == 1 ]] || { echo "expected 1 release after build, got ${#releases[@]}" >&2; exit 1; }
[[ -f "${releases[0]}/SOURCE_COMMIT" ]] || { echo "missing SOURCE_COMMIT" >&2; exit 1; }
[[ ! -d "${releases[0]}/src" ]] || { echo "release must not contain src/" >&2; exit 1; }
[[ -d "$repo/build.noindex/darwin-arm64" ]] || { echo "darwin-arm64 must stay" >&2; exit 1; }

# 4. --prune-only --keep 0 clears all release-* dirs.
MYDOUYIN_REPO="$repo" "$build_script" --prune-only --keep 0
shopt -s nullglob
remaining=("$repo"/build.noindex/release-*)
[[ ${#remaining[@]} == 0 ]] || { echo "expected 0 releases after --keep 0" >&2; exit 1; }

# 5. --prune-only succeeds cleanly on an empty build.noindex (Bash 3.2 set -u safe).
MYDOUYIN_REPO="$repo" "$build_script" --prune-only

publish_script="$script_dir/publish-release.sh"
pub_rel="$tmp/release-0.2.99"
mkdir -p "$pub_rel"
for i in 1 2 3 4; do
  printf 'archive-%d\n' "$i" >"$pub_rel/mydouyin-0.2.99-part${i}.tar.gz"
done
printf '{"version":"0.2.99"}\n' >"$pub_rel/update-darwin-arm64.json"
printf 'deadbeef  mydouyin-0.2.99-part1.tar.gz\n' >"$pub_rel/SHA256SUMS"

pub_log="$tmp/publish.log"
cat >"$fake_bin/wrangler" <<'EOF'
#!/bin/bash
set -euo pipefail
[[ $1 == "whoami" ]] && exit 0
sleep 0.05
if [[ ${MOCK_WRANGLER_FAIL:-0} == 1 && "$*" == *"part2"* ]]; then
  exit 1
fi
ts=$(python3 -c 'import time; print(f"{time.time():.6f}")')
printf '%s %s\n' "$ts" "$*" >>"$MOCK_PUB_LOG"
EOF
cat >"$fake_bin/gh" <<'EOF'
#!/bin/bash
set -euo pipefail
[[ $2 == "view" ]] && exit 0
printf 'GH %s %s\n' "$1" "$2" >>"$MOCK_PUB_LOG"
EOF
chmod +x "$fake_bin/wrangler" "$fake_bin/gh"

: >"$pub_log"
if PATH="$fake_bin:$PATH" MYDOUYIN_REPO="$repo" MOCK_PUB_LOG="$pub_log" MOCK_WRANGLER_FAIL=1 \
    "$publish_script" --no-site --jobs 4 "$pub_rel" >/dev/null 2>&1; then
  echo "expected failed R2 upload to exit non-zero" >&2
  exit 1
fi
if grep -q "no-cache" "$pub_log"; then
  echo "mutable manifests must not upload when an immutable upload fails" >&2
  exit 1
fi

: >"$pub_log"
PATH="$fake_bin:$PATH" MYDOUYIN_REPO="$repo" MOCK_PUB_LOG="$pub_log" \
  "$publish_script" --no-site --jobs 4 "$pub_rel" >/dev/null
python3 - "$pub_log" <<'PY'
import sys
lines = open(sys.argv[1]).read().splitlines()
imm = [float(l.split()[0]) for l in lines if "immutable" in l]
mut = [float(l.split()[0]) for l in lines if "no-cache" in l]
gh = [l for l in lines if l.startswith("GH ")]
assert len(imm) == 4 and len(mut) == 2 and len(gh) == 1, lines
assert max(imm) <= min(mut), f"immutable {max(imm)} finished after mutable {min(mut)}"
PY

echo "PASS: test-build-release.sh"
