#!/usr/bin/env bash
set -euo pipefail

# --- begin runfiles.bash initialization v3 ---
f=bazel_tools/tools/bash/runfiles/runfiles.bash
source "${RUNFILES_DIR:-/dev/null}/$f" 2>/dev/null || \
  source "$(grep -sm1 "^$f " "${RUNFILES_MANIFEST_FILE:-/dev/null}" | cut -f2- -d' ')" 2>/dev/null || \
  source "$0.runfiles/$f" 2>/dev/null || \
  source "$(grep -sm1 "^$f " "$0.runfiles_manifest" | cut -f2- -d' ')" 2>/dev/null || \
  source "$(grep -sm1 "^$f " "$0.exe.runfiles_manifest" | cut -f2- -d' ')" 2>/dev/null || \
  { echo >&2 "ERROR: cannot find $f"; exit 1; }; f=
# --- end runfiles.bash initialization v3 ---

adb_rlocation="$1"
apk_rlocation="$2"
activity="$3"
shift 3

adb_bin="$(rlocation "$adb_rlocation")"
apk_path="$(rlocation "$apk_rlocation")"

if [[ -z "$adb_bin" || ! -x "$adb_bin" ]]; then
  echo >&2 "ERROR: failed to locate executable adb at '$adb_rlocation'"
  exit 1
fi
if [[ -z "$apk_path" || ! -f "$apk_path" ]]; then
  echo >&2 "ERROR: failed to locate APK at '$apk_rlocation'"
  exit 1
fi

adb_args=()
launch=1
dry_run=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    -h|--help)
      cat <<'EOF'
Usage: bazel run <flash-target> [-- [options]]

Options:
  -s <serial>   Target a specific ADB device serial
  --no-launch   Install the APK without launching the activity
  --dry-run     Print adb commands without executing them
  -h, --help    Show this help message
EOF
      exit 0
      ;;
    --no-launch)
      launch=0
      shift
      ;;
    --dry-run)
      dry_run=1
      shift
      ;;
    -s)
      if [[ $# -lt 2 ]]; then
        echo >&2 "ERROR: -s requires a device serial"
        exit 1
      fi
      adb_args+=(-s "$2")
      shift 2
      ;;
    *)
      adb_args+=("$1")
      shift
      ;;
  esac
done

run_cmd() {
  if [[ "$dry_run" -eq 1 ]]; then
    printf '[dry-run]'
    printf ' %q' "$@"
    printf '\n'
  else
    "$@"
  fi
}

echo "Installing ${apk_path}..."
run_cmd "$adb_bin" ${adb_args[@]+"${adb_args[@]}"} install -r "$apk_path"

if [[ "$launch" -eq 1 && -n "$activity" ]]; then
  echo "Launching ${activity}..."
  run_cmd "$adb_bin" ${adb_args[@]+"${adb_args[@]}"} shell am start -n "$activity"
fi
