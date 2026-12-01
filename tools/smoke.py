#!/usr/bin/env python3
"""Run native game, SGF and deterministic neural-search checks on the host."""
import argparse
import json
import math
import subprocess
import time
from pathlib import Path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("engine", type=Path)
    parser.add_argument("model", type=Path)
    parser.add_argument("--visits", type=int, default=16)
    args = parser.parse_args()

    started = time.perf_counter()
    with subprocess.Popen([args.engine.resolve(), args.model.resolve()], text=True,
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE) as engine:
        def call(action, **fields):
            engine.stdin.write(json.dumps({"action": action, **fields}) + "\n")
            engine.stdin.flush()
            response = engine.stdout.readline()
            if not response:
                raise RuntimeError(f"Engine closed while handling {action}")
            return json.loads(response)

        info = call("info")
        assert info["parameters"] > 0 and info["version"] > 0
        start_seconds = time.perf_counter() - started
        board = call("new", size=9, rules="chinese", komi=7.5)
        assert board["next"].upper() == "B" and len(board["stones"]) == 81
        pos = board["position"]
        for point in (1, 0, 9):
            board = call("play", position=pos, point=point)
            pos = board["position"]
        assert board["stones"][0] == 0 and board["blackPrisoners"] == 1
        record = call("saveSgf", position=pos)["sgf"]
        restored = call("loadSgf", sgf=record)
        assert restored["stones"] == board["stones"] and restored["position"]["moves"] == pos["moves"]
        undo = call("undo", position=pos)
        assert undo["stones"][0] == 2
        for point in (-1, -1):
            scored = call("play", position=board["position"], point=point)
            board = scored
        assert board["finished"] and board["scored"]
        handicap = call("new", size=13, rules="japanese", komi=0.5, handicap=4)
        assert handicap["stones"].count(1) == 4 and handicap["next"].upper() == "W"
        analyze = dict(position=pos, generation=1, visits=args.visits, seconds=15, ownership=True)
        first = call("analyze", **analyze)
        assert first["moveInfos"] and len(first["ownership"]) == 81 and len(first["policy"]) == 82
        assert 0 <= first["rootInfo"]["winrate"] <= 1 and math.isfinite(first["rootInfo"]["scoreLead"])
        assert first["rootInfo"]["visits"] >= 1 and first["newEvaluations"] >= 1
        second = call("analyze", **(analyze | {"generation": 2, "fresh": True}))
        assert second["rootInfo"]["visits"] > first["rootInfo"]["visits"]
        alternate = call("analyze", **(analyze | {"generation": 3, "visits": 2, "secondary": True}))
        assert alternate["rootInfo"]["visits"] < second["rootInfo"]["visits"]
        print(json.dumps({"model": info, "passed": ["capture", "SGF round trip", "undo", "score",
              "handicap", "policy/value/ownership", "tree reuse", "independent second search"],
              "loadSeconds": start_seconds, "search": {key: first[key] for key in (
                  "elapsedSeconds", "visitsPerSecond", "evaluationsPerSecond", "newEvaluations")},
              "visits": first["rootInfo"]["visits"]}, indent=2))
        engine.stdin.close()
        assert engine.wait(timeout=20) == 0


if __name__ == "__main__":
    main()
