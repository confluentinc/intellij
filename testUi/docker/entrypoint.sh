#!/usr/bin/env bash
# Runs "$@" (from the worktree root). With E2E_ENABLE_DISPLAY=1 (live VNC view) or E2E_ENABLE_RECORDING=1 (mp4),
# first starts a shared virtual display; otherwise IDE Starter starts a private Xvfb per IDE.
set -uo pipefail
display="${E2E_ENABLE_DISPLAY:-}"
recording="${E2E_ENABLE_RECORDING:-}"
# kept on the mounted build dir, since the container is removed on exit
logs=build/reports/e2e/display
pids=()
# helpers run in their own session (setsid), so Ctrl-C reaches only the tests and the cleanup below stops
# them in order: ffmpeg first, while its display is still up

# $1: what is starting; $2: its log; the rest: a command that succeeds once it is ready
wait_for() {
  local what="$1" log="$2"
  shift 2
  for _ in $(seq 50); do "$@" >/dev/null 2>&1 && return 0; sleep 0.1; done
  echo "E2E: $what did not start; its log:" >&2
  cat "$log" >&2
  return 1
}

if [ "$display" = "1" ] || [ "$recording" = "1" ]; then
  mkdir -p "$logs"
  setsid Xvfb :99 -screen 0 1920x1080x24 -ac -nolisten tcp >"$logs/xvfb.log" 2>&1 & pids+=($!)
  export DISPLAY=:99
  wait_for Xvfb "$logs/xvfb.log" xdpyinfo -display :99 || exit 1
fi
if [ "$display" = "1" ]; then
  setsid x11vnc -display :99 -viewonly -forever -shared -passwd e2e -rfbport 5900 >"$logs/x11vnc.log" 2>&1 & pids+=($!)
  wait_for x11vnc "$logs/x11vnc.log" grep -q "PORT=5900" "$logs/x11vnc.log" || exit 1
  echo "E2E display: open vnc://localhost:5900 (password: e2e)"
fi
rec=""
if [ "$recording" = "1" ]; then
  out=build/reports/e2e/recording.mp4
  # ultrafast at 10 fps keeps ffmpeg small; heavier settings got the IDE OOM-killed in a 4 GB Docker VM.
  # A fragmented mp4 still plays if ffmpeg is killed before it finishes the file.
  setsid ffmpeg -loglevel error -y -f x11grab -video_size 1920x1080 -framerate 10 -i :99 \
    -c:v libx264 -preset ultrafast -pix_fmt yuv420p -movflags +frag_keyframe+empty_moov "$out" </dev/null & rec=$!
  sleep 1
  if kill -0 "$rec" 2>/dev/null; then echo "E2E recording: $out"; else echo "E2E: ffmpeg exited; no recording" >&2; rec=""; fi
fi

# on Ctrl-C keep going, so the cleanup below still runs
trap : INT TERM
"$@"
status=$?
# SIGINT lets ffmpeg finish the mp4
if [ -n "$rec" ]; then
  kill -INT "$rec" 2>/dev/null
  (sleep 30 && kill -KILL "$rec" 2>/dev/null && echo "E2E: ffmpeg did not finish the recording" >&2) & watchdog=$!
  wait "$rec" 2>/dev/null
  kill "$watchdog" 2>/dev/null
fi
for p in ${pids[@]+"${pids[@]}"}; do kill "$p" 2>/dev/null; done
exit "$status"
