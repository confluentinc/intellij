#!/usr/bin/env bash
# Runs "$@" (from the worktree root), first starting a shared virtual display when something needs one:
# E2E_ENABLE_DISPLAY=1 (live VNC view) or E2E_VIDEO set (per-test recordings, see E2eVideo.kt). Otherwise IDE
# Starter starts a private Xvfb per IDE. The Docker image's entrypoint, and the wrapper for CI's test step.
set -uo pipefail
display="${E2E_ENABLE_DISPLAY:-}"
video="$(echo "${E2E_VIDEO:-}" | tr -d '[:space:]')"
video="${video:-off}"
# kept on the build dir, which outlives the Docker container and is archived on CI
logs=build/reports/e2e/display
pids=()
# installed before any helper starts, so every exit below stops them; on Ctrl-C keep going so this still runs
stop_helpers() { for p in ${pids[@]+"${pids[@]}"}; do kill "$p" 2>/dev/null; done; }
trap stop_helpers EXIT
trap : INT TERM

# $1: what is starting; $2: its log; the rest: a command that succeeds once it is ready
wait_for() {
  local what="$1" log="$2"
  shift 2
  for _ in $(seq 50); do "$@" >/dev/null 2>&1 && return 0; sleep 0.1; done
  echo "E2E: $what did not start; its log:" >&2
  cat "$log" >&2
  return 1
}

# ours, not another X server already on :99, which may be a different size: Xvfb writes its pid to the lock file
xvfb_ready() { [ "$(tr -d ' \n' </tmp/.X99-lock 2>/dev/null)" = "$1" ] && xdpyinfo -display :99; }

# helpers run in their own session (setsid), so Ctrl-C reaches only the tests
if [ "$display" = "1" ] || [ "${video,,}" != "off" ]; then
  for tool in Xvfb xdpyinfo; do
    command -v "$tool" >/dev/null || { echo "E2E: $tool is not installed; see testUi/docker/apt-packages.txt" >&2; exit 1; }
  done
  mkdir -p "$logs"
  # E2eVideo records at this size
  setsid Xvfb :99 -screen 0 1920x1080x24 -ac -nolisten tcp >"$logs/xvfb.log" 2>&1 & pids+=($!)
  export DISPLAY=:99
  wait_for Xvfb "$logs/xvfb.log" xvfb_ready "$!" || exit 1
fi
if [ "$display" = "1" ]; then
  setsid x11vnc -display :99 -viewonly -forever -shared -passwd e2e -rfbport 5900 >"$logs/x11vnc.log" 2>&1 & pids+=($!)
  wait_for x11vnc "$logs/x11vnc.log" grep -q "PORT=5900" "$logs/x11vnc.log" || exit 1
  echo "E2E display: open vnc://localhost:5900 (password: e2e)"
fi

"$@"
