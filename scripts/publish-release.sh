#!/bin/bash
set -euo pipefail

repo=${MYDOUYIN_REPO:-$(cd "$(dirname "$0")/.." && pwd)}
build_root="$repo/build.noindex"
bucket=${R2_BUCKET:-almago-releases}
prefix=${R2_PREFIX:-mydouyin}
public_url=${R2_PUBLIC_URL:-https://dl.imclawd.tech/mydouyin}
gh_repo=${GH_REPO:-margbug01/MyDouyin}

release_dir=""
r2_only=0
github_only=0
dry_run=0
site=1
version_override=""
r2_jobs=${R2_JOBS:-8}

die() { printf 'publish-release: %s\n' "$*" >&2; exit 1; }

usage() {
  cat <<'EOF'
Usage: scripts/publish-release.sh [options] [release-dir]

Dual-publishes a MyDouyin release built by scripts/build-release.sh:
  1. Uploads artifacts to Cloudflare R2 (almago-releases/mydouyin) via wrangler
     (immutable installers/archives/deltas first, then no-cache manifests/scripts).
  2. Creates or updates the corresponding GitHub Release v<version> so older
     clients and GitHub visitors stay seamlessly bridged.
  3. Deploys the site (docs/) to Cloudflare Pages with this version stamped
     in (scripts/publish-site.sh), unless only R2 or only GitHub is published.

Options:
  --version <ver>   Override release version (default: inferred from manifest/mygo.json)
  --r2-only         Upload to Cloudflare R2 only (skip GitHub Releases)
  --github-only     Upload to GitHub Releases only (skip Cloudflare R2)
  --jobs <N>        Max concurrent R2 uploads per phase (default: R2_JOBS or 8)
  --dry-run         Print planned uploads without mutating R2 or GitHub
  --no-site         Skip deploying the site to Cloudflare Pages
  -h, --help        Show this help
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    -h|--help) usage; exit 0 ;;
    --r2-only) r2_only=1 ;;
    --github-only) github_only=1 ;;
    --dry-run) dry_run=1 ;;
    --no-site) site=0 ;;
    --version)
      [[ $# -ge 2 ]] || die "missing value for --version"
      version_override=$2; shift ;;
    --version=*)
      version_override=${1#*=} ;;
    --jobs)
      [[ $# -ge 2 ]] || die "missing value for --jobs"
      r2_jobs=$2; shift ;;
    --jobs=*)
      r2_jobs=${1#*=} ;;
    -*)
      die "unknown option: $1" ;;
    *)
      [[ -z $release_dir ]] || die "unexpected extra argument: $1"
      release_dir=$1 ;;
  esac
  shift
done

if [[ $r2_only -eq 1 && $github_only -eq 1 ]]; then
  die "--r2-only and --github-only cannot be used together"
fi
[[ $r2_jobs =~ ^[1-9][0-9]*$ ]] || die "--jobs must be a positive integer: $r2_jobs"

if [[ -z $release_dir ]]; then
  release_dir=$(ls -dt "$build_root"/release-* 2>/dev/null | head -n 1 || true)
fi
[[ -n $release_dir && -d $release_dir ]] || die "release directory not found (pass a path or run ./scripts/build-release.sh first)"

# Collect publishable files from the release output directory (both root and platform subdirs).
immutable_files=()
mutable_files=()
github_files=() # unversioned build output (MyDouyin.exe): GitHub Release only
all_files=()

collect_file() {
  local f=$1
  local base seen
  base=$(basename "$f")
  # Both darwin-arm64 and darwin-amd64 get the same install.sh; R2 and GitHub
  # assets are keyed by name, so publish one and refuse names that differ.
  for seen in ${all_files[@]+"${all_files[@]}"}; do
    [[ $(basename "$seen") == "$base" ]] || continue
    cmp -s "$seen" "$f" || die "$base differs between $seen and $f"
    return 0
  done
  case "$base" in
    SOURCE_COMMIT|.DS_Store|*.app|*.exe.sig) return 0 ;;
    update-*.json|SHA256SUMS|install.sh|install.ps1)
      mutable_files+=("$f")
      all_files+=("$f")
      ;;
    *.dmg|*.exe|*.tar.gz|*.delta|*.zip|*.deb|*.rpm|*.apk)
      # R2 caches these for a year as immutable, which only a name that
      # changes every release can bear. The bare build, as MyDouyin.exe,
      # keeps its name: on R2 it would stay the version first cached, and
      # nothing (updater, install scripts, README) fetches it from there.
      case "$base" in
        *[0-9].[0-9]*) immutable_files+=("$f") ;;
        *) github_files+=("$f") ;;
      esac
      all_files+=("$f")
      ;;
  esac
}

while IFS= read -r -d '' f; do
  collect_file "$f"
done < <(find "$release_dir" -maxdepth 2 -type f -print0 | sort -z)

[[ ${#all_files[@]} -gt 0 ]] || die "no release artifacts found in $release_dir"

detect_version() {
  if [[ -n $version_override ]]; then
    printf '%s\n' "${version_override#v}"
    return
  fi
  local m
  for m in "${mutable_files[@]}"; do
    if [[ $(basename "$m") == update-*.json ]]; then
      python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["version"])' "$m"
      return
    fi
  done
  python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["version"])' "$repo/mygo.json"
}

version=$(detect_version)
[[ -n $version ]] || die "could not determine release version"
tag="v${version}"

content_type_for() {
  case "$(basename "$1")" in
    *.json) echo "application/json; charset=utf-8" ;;
    *.sh|*.ps1|SHA256SUMS) echo "text/plain; charset=utf-8" ;;
    *.tar.gz) echo "application/gzip" ;;
    *.dmg) echo "application/x-apple-diskimage" ;;
    *.exe) echo "application/vnd.microsoft.portable-executable" ;;
    *.deb) echo "application/vnd.debian.binary-package" ;;
    *.rpm) echo "application/x-rpm" ;;
    *.apk) echo "application/vnd.android.package-archive" ;;
    *) echo "application/octet-stream" ;;
  esac
}

upload_r2_file() {
  local file=$1
  local cache_control=$2
  local base key ct
  base=$(basename "$file")
  key="${prefix}/${base}"
  ct=$(content_type_for "$file")
  if [[ $dry_run -eq 1 ]]; then
    printf '[dry-run] R2 put %s/%s (%s, %s)\n' "$bucket" "$key" "$ct" "$cache_control"
    return 0
  fi
  printf 'R2 uploading %s -> %s/%s\n' "$base" "$bucket" "$key"
  wrangler r2 object put "${bucket}/${key}" \
    --remote \
    --file "$file" \
    --content-type "$ct" \
    --cache-control "$cache_control" >/dev/null
}

upload_r2_batch() {
  local cache_control=$1
  shift
  [[ $# -gt 0 ]] || return 0
  if [[ $dry_run -eq 1 || $r2_jobs -le 1 ]]; then
    local f
    for f in "$@"; do
      upload_r2_file "$f" "$cache_control"
    done
    return 0
  fi
  local pids=()
  local f pid rc=0
  for f in "$@"; do
    upload_r2_file "$f" "$cache_control" &
    pids+=("$!")
    if [[ ${#pids[@]} -ge $r2_jobs ]]; then
      for pid in "${pids[@]}"; do
        wait "$pid" || rc=1
      done
      pids=()
      [[ $rc -eq 0 ]] || return "$rc"
    fi
  done
  for pid in ${pids[@]+"${pids[@]}"}; do
    wait "$pid" || rc=1
  done
  return "$rc"
}

publish_r2() {
  command -v wrangler >/dev/null 2>&1 || die "wrangler not found (install via brew install cloudflare-wrangler)"
  if [[ $dry_run -eq 0 && $r2_jobs -gt 1 && -z ${CLOUDFLARE_API_TOKEN:-} ]]; then
    wrangler whoami >/dev/null
  fi
  upload_r2_batch "public, max-age=31536000, immutable" ${immutable_files[@]+"${immutable_files[@]}"}
  upload_r2_batch "no-cache" ${mutable_files[@]+"${mutable_files[@]}"}
  if [[ $dry_run -eq 0 ]]; then
    printf 'Cloudflare R2 updated: %s/\n' "$public_url"
  fi
}

publish_github() {
  command -v gh >/dev/null 2>&1 || die "gh CLI not found"
  if [[ $dry_run -eq 1 ]]; then
    printf '[dry-run] GitHub Release %s (%s): %d files\n' "$tag" "$gh_repo" "${#all_files[@]}"
    return 0
  fi
  if gh release view "$tag" -R "$gh_repo" >/dev/null 2>&1; then
    printf 'Updating existing GitHub Release %s...\n' "$tag"
    gh release upload "$tag" -R "$gh_repo" --clobber "${all_files[@]}"
  else
    local notes_file
    notes_file=$(mktemp "${TMPDIR:-/tmp}/mydouyin-notes.XXXXXX")
    python3 - "$repo/CHANGELOG.md" "$version" "$public_url" > "$notes_file" <<'PY'
import re, sys, pathlib
changelog = pathlib.Path(sys.argv[1]).read_text() if pathlib.Path(sys.argv[1]).exists() else ""
ver, url = sys.argv[2], sys.argv[3]
m = re.search(rf'^##\s+\[?v?{re.escape(ver)}\]?.*?\n(.*?)(?=^##\s+|\Z)', changelog, re.M | re.S)
body = m.group(1).strip() if m else f"MyDouyin v{ver}"
print(body)
print(f"\n---\nCloudflare R2 加速源：`{url}/`")
PY
    printf 'Creating GitHub Release %s...\n' "$tag"
    local gh_rc=0
    gh release create "$tag" -R "$gh_repo" --title "MyDouyin ${tag}" --notes-file "$notes_file" "${all_files[@]}" || gh_rc=$?
    rm -f "$notes_file"
    [[ $gh_rc -eq 0 ]] || return "$gh_rc"
  fi
}

printf 'Publishing MyDouyin %s from %s\n' "$tag" "$release_dir"
printf '  Immutable files: %d\n' "${#immutable_files[@]}"
printf '  Mutable files:   %d\n' "${#mutable_files[@]}"
printf '  GitHub only:     %d\n' "${#github_files[@]}"

if [[ $dry_run -eq 0 && $github_only -eq 0 && $r2_only -eq 0 ]]; then
  publish_r2 &
  r2_pid=$!
  publish_github &
  gh_pid=$!
  pub_rc=0
  wait "$r2_pid" || pub_rc=1
  wait "$gh_pid" || pub_rc=1
  [[ $pub_rc -eq 0 ]] || exit "$pub_rc"
else
  if [[ $github_only -eq 0 ]]; then
    publish_r2
  fi
  if [[ $r2_only -eq 0 ]]; then
    publish_github
  fi
fi

if [[ $site -eq 1 && $r2_only -eq 0 && $github_only -eq 0 ]]; then
  if [[ $dry_run -eq 1 ]]; then
    printf '[dry-run] Pages deploy docs/ stamped v%s\n' "$version"
  else
    "$repo/scripts/publish-site.sh" "$version"
  fi
fi

printf 'Done publishing %s\n' "$tag"
