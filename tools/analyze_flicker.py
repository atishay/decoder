#!/usr/bin/env python3
"""Find synchronized screen flicker in a recording using per-frame YUV averages.

Requires ffmpeg and ffprobe. It deliberately measures the complete recorded screen,
so camera-tile changes and full-grid flashes can be distinguished by their timing.
"""
import argparse
import os
import re
import subprocess
import sys


def run(cmd, *, capture=False):
    return subprocess.run(cmd, check=True, text=True,
                          stdout=subprocess.PIPE if capture else None)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("video")
    ap.add_argument("--threshold", type=float, default=18.0,
                    help="YUV color-distance threshold between adjacent frames")
    ap.add_argument("--out", default="flicker-frames",
                    help="directory for frames around detected hotspots")
    args = ap.parse_args()

    os.makedirs(args.out, exist_ok=True)
    meta = os.path.join(args.out, "signalstats.txt")
    run(["ffmpeg", "-y", "-hide_banner", "-loglevel", "error", "-i", args.video,
         "-vf", "signalstats,metadata=print:file=" + meta, "-f", "null", "/dev/null"])

    values = []
    current = {}
    pattern = re.compile(r"lavfi\.signalstats\.(YAVG|UAVG|VAVG)=(.+)")
    time_pattern = re.compile(r"pts_time:([0-9.]+)")
    current_time = None
    for line in open(meta, encoding="utf-8"):
        time_match = time_pattern.search(line)
        if time_match:
            current_time = float(time_match.group(1))
        match = pattern.search(line)
        if match:
            current[match.group(1)] = float(match.group(2))
        if len(current) == 3:
            values.append((current_time, current["YAVG"], current["UAVG"], current["VAVG"]))
            current = {}

    hits = []
    for before, after in zip(values, values[1:]):
        distance = sum((after[i] - before[i]) ** 2 for i in range(1, 4)) ** 0.5
        if distance >= args.threshold:
            hits.append((after[0], distance))

    duration = values[-1][0] if values and values[-1][0] is not None else 0
    print(f"frames={len(values)} duration={duration:.2f}s")
    print(f"threshold={args.threshold:.2f} hits={len(hits)}")
    for timestamp, distance in hits:
        print(f"hotspot={timestamp:.3f}s color_delta={distance:.2f}")
        stem = os.path.join(args.out, f"hotspot-{timestamp:.3f}s")
        run(["ffmpeg", "-y", "-hide_banner", "-loglevel", "error", "-ss",
             f"{max(0, timestamp - 0.5):.3f}", "-i", args.video, "-frames:v", "1",
             stem + "-before.jpg"])
        run(["ffmpeg", "-y", "-hide_banner", "-loglevel", "error", "-ss",
             f"{timestamp + 0.5:.3f}", "-i", args.video, "-frames:v", "1",
             stem + "-after.jpg"])

    if not hits:
        print("No color-change hotspots exceeded the threshold.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
