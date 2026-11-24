#!/usr/bin/env python3
"""Check REAL exported endurance evidence. This is NOT a functional-correctness oracle."""
from __future__ import annotations
import argparse
import json
import sys
import zipfile
from pathlib import Path


def read_summary(path: Path) -> dict:
    if path.suffix.lower() == ".zip":
        with zipfile.ZipFile(path) as archive:
            matches = [x for x in archive.infolist() if x.filename == "summary.json"]
            if len(matches) != 1:
                raise ValueError("Expected one root-level summary.json in exported report ZIP")
            if matches[0].file_size > 2_000_000:
                raise ValueError("Summary too large")
            result = json.loads(archive.read(matches[0]))
    else:
        if path.stat().st_size > 2_000_000:
            raise ValueError("Summary too large")
        result = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(result, dict) or result.get("schema") not in (4, 5):
        raise ValueError("Unsupported report schema")
    return result


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("report", type=Path, help="Exported ZIP or summary.json")
    parser.add_argument("--minutes", type=int, default=120)
    parser.add_argument("--min-exploring-ratio", type=float, default=0.80)
    parser.add_argument("--min-transitions", type=int, default=100)
    parser.add_argument("--max-unobserved-seconds", type=int, default=60)
    args = parser.parse_args()
    if not 1 <= args.minutes <= 1440 or not 0 <= args.min_exploring_ratio <= 1:
        parser.error("Invalid duration or exploring ratio")
    try:
        s = read_summary(args.report)
        elapsed = int(s["elapsedBudgetMs"])
        buckets = s["timeBucketsMs"]
        exploring = int(buckets.get("EXPLORING", 0))
        ratio = exploring / max(elapsed, 1)
        checks = {
            "requested duration sufficient": int(s["requestedMinutes"]) >= args.minutes,
            "completed at configured deadline": s["finished"] is True and s["status"] == "DURATION_REACHED",
            "elapsed budget reached requested minimum": elapsed >= args.minutes * 60_000,
            "observed exploring ratio": ratio >= args.min_exploring_ratio,
            "minimum observed UI transitions": int(s["observedTransitions"]) >= args.min_transitions,
            "bounded unobserved gaps": int(buckets.get("UNOBSERVED", 0)) <= args.max_unobserved_seconds * 1000,
        }
        for label, ok in checks.items():
            print(f"{'PASS' if ok else 'FAIL'} {label}")
        print(f"Observed exploring ratio: {ratio:.1%}")
        print("These are endurance criteria only; no business correctness or total feature coverage is asserted.")
        return 0 if all(checks.values()) else 1
    except (OSError, ValueError, KeyError, TypeError, zipfile.BadZipFile) as exc:
        print(f"Cannot validate report: {exc}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
