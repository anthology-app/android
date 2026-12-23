#!/usr/bin/env python3
"""Summarize fixed-label local codec trials; reject incomplete published matrices."""
import argparse
import json
import math
from pathlib import Path
import re
import statistics

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('log', type=Path)
parser.add_argument('--json', type=Path)
args = parser.parse_args()
pattern = re.compile(r'MUSIC_CODEC_BENCHMARK engine=(platform|media3) codec=(aac|opus) '
                     r'mode=(cold|server-cache-model|device-cache|prepared) repeat=(\d+) '
                     r'firstProgressMs=(\d+) readyMs=(\d+) seekMs=(-?\d+) requests=(\d+)')
groups = {}
for engine, codec, mode, repeat, first, ready, seek, requests in pattern.findall(args.log.read_text()):
    key = (engine, codec, mode)
    samples = groups.setdefault(key, {})
    if int(repeat) in samples:
        raise SystemExit(f'Duplicate sample: {key}, repetition {repeat}')
    samples[int(repeat)] = dict(firstProgressMs=int(first), readyMs=int(ready), seekMs=int(seek), requests=int(requests))
if len(groups) != 16 or any(set(samples) != set(range(20)) for samples in groups.values()):
    raise SystemExit('Expected exactly 20 repetitions for each of 16 player/codec/cache cells')
result = []
for (engine, codec, mode), samples in sorted(groups.items()):
    first = sorted(s['firstProgressMs'] for s in samples.values())
    result.append(dict(engine=engine, codec=codec, mode=mode, count=len(first),
                       medianMs=statistics.median(first), p95Ms=first[math.ceil(.95*len(first))-1],
                       medianReadyMs=statistics.median(s['readyMs'] for s in samples.values()),
                       seekMs=samples[0]['seekMs'], samples=samples))
if args.json:
    args.json.write_text(json.dumps(result, indent=2) + '\n')
print('| Player | Codec | Cache / transport | Median ms | p95 ms |')
print('|---|---|---|---:|---:|')
for row in result:
    print(f'| {row["engine"]} | {row["codec"]} | {row["mode"]} | {row["medianMs"]:g} | {row["p95Ms"]} |')
