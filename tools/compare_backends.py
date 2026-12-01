#!/usr/bin/env python3
"""Compare deterministic KataGo raw heads on shared test positions."""
import argparse
import json
import math
import subprocess
from pathlib import Path


def invoke(engine, model, positions):
    body = "\n".join(json.dumps({"action": "raw", "position": position}) for position in positions)
    result = subprocess.run([engine.resolve(), model.resolve()], text=True, input=body + "\n",
                            check=True, stdout=subprocess.PIPE, timeout=900)
    rows = [json.loads(line) for line in result.stdout.splitlines()]
    if len(rows) != len(positions):
        raise RuntimeError("The engine returned an incomplete result set")
    return rows


def positions():
    for size in (9, 13, 19):
        width = size // 2
        points = [(2, 2), (size-3, size-3), (2, size-3), (size-3, 2),
                  (width, width), (width-1, width), (width+1, width), (width, width-1),
                  (width, width+1), (3, 3), (size-4, size-4), (1, 1)]
        moves = [["BW"[i % 2], y * size + x] for i, (x, y) in enumerate(points)]
        for count in (0, 6, 12):
            yield {"size": size, "rules": "chinese", "komi": 7.5, "start": "B",
                   "setup": [], "moves": moves[:count]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("reference_engine", type=Path)
    parser.add_argument("reference_model", type=Path)
    parser.add_argument("candidate_engine", type=Path)
    parser.add_argument("candidate_model", type=Path)
    parser.add_argument("--max-prob-error", type=float, default=0.002)
    parser.add_argument("--max-score-error", type=float, default=0.05)
    args = parser.parse_args()
    sample = list(positions())
    reference = invoke(args.reference_engine, args.reference_model, sample)
    candidate = invoke(args.candidate_engine, args.candidate_model, sample)
    report = {"positions": len(sample)}
    for name in ("policy", "value", "score", "ownership"):
        differences = []
        for original, measured in zip(reference, candidate, strict=True):
            for left, right in zip(original[name], measured[name], strict=True):
                if not math.isfinite(left) or not math.isfinite(right):
                    raise ValueError(f"{name} contains a non-finite value")
                differences.append(abs(left - right))
        report[name] = {"max": max(differences), "mean": sum(differences) / len(differences)}
    print(json.dumps(report, indent=2))
    if any(report[field]["max"] > args.max_prob_error for field in ("policy", "value", "ownership")) or \
       report["score"]["max"] > args.max_score_error:
        raise SystemExit("Backend exceeded the configured numerical tolerance")


if __name__ == "__main__":
    main()
