#!/usr/bin/env bash

# --- begin runfiles.bash initialization v4 ---
# Copy-pasted from the Bazel Bash runfiles library v4.
set -uo pipefail; set +e; f=bazel_tools/tools/bash/runfiles/runfiles.bash; _rf_p=; _rf_a=
if [ -n "${AWK:-}" ] || [ "${RULES_SHELL_RUNFILES_USE_AWK:-}" != 0 ]; then _rf_a=1; fi
_rf_d() { [ -f "$1/$f" ] && _rf_p="$1/$f"; }
_rf_m() { [ -f "$1" ] || return 1; if [ -n "$_rf_a" ]; then \
  _rf_p=$(${AWK:-awk} -v k="$f " 'index($0,k)==1{print substr($0,length(k)+1);m=1;exit}END{exit !m}' < "$1" 2>/dev/null); case $? in 0) return;; 1) return 1;; esac; fi; \
  while IFS= read -r _rf_l || [ -n "$_rf_l" ]; do \
  case "$_rf_l" in "$f "*) _rf_p="${_rf_l#"$f "}"; return;; esac; done < "$1"; return 1; }
_rf_d "${RUNFILES_DIR:-/dev/null}" || _rf_m "${RUNFILES_MANIFEST_FILE:-/dev/null}" || \
  _rf_d "$0.runfiles" || _rf_m "$0.runfiles_manifest" || _rf_m "$0.exe.runfiles_manifest" || \
  { echo>&2 "ERROR: cannot find $f"; exit 1; }
# shellcheck disable=SC1090
. "$_rf_p" || { echo>&2 "ERROR: cannot source $_rf_p"; exit 1; }; f=; unset -f _rf_d _rf_m; unset _rf_l _rf_p _rf_a; set -e
# --- end runfiles.bash initialization v4 ---

adb_rlocation="$1"
apk_rlocation="$2"
activity="$3"
shift 3

adb_bin="$(rlocation "$adb_rlocation" || true)"
apk_path="$(rlocation "$apk_rlocation" || true)"

if [[ -z "$adb_bin" || ! -x "$adb_bin" ]]; then
  echo >&2 "ERROR: failed to locate executable adb at '$adb_rlocation' (resolved: '${adb_bin:-<empty>}')"
  exit 1
fi
if [[ -z "$apk_path" || ! -f "$apk_path" ]]; then
  echo >&2 "ERROR: failed to locate APK at '$apk_rlocation' (resolved: '${apk_path:-<empty>}')"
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
