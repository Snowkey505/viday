#!/usr/bin/env python3
"""Insert a validated full LR6 matrix into the lab report (no invented conclusions)."""
import argparse
import json
from pathlib import Path
import runpy


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--report", required=True, type=Path)
    parser.add_argument("--doc", default="docs/lr6.md", type=Path)
    args = parser.parse_args()
    report = json.loads(args.report.read_text(encoding="utf-8"))
    runs = report.get("runs", [])
    expected = {(s, v) for s in ("smoke", "ramp", "stress", "soak", "soak-10pct", "soak-20pct")
                for v in ("off-default", "on-default", "off-extended", "on-extended")}
    if len(runs) != 24 or {(r["scenario"], r["variant"]) for r in runs if r.get("validated")} != expected:
        raise SystemExit("Not a complete validated 24-run matrix")
    render = runpy.run_path(str(Path(__file__).with_name("lr6-report.py")))["markdown"]
    text = args.doc.read_text(encoding="utf-8")
    start, end = "<!-- RESULTS_START -->", "<!-- RESULTS_END -->"
    a, b = text.index(start) + len(start), text.index(end)
    args.doc.write_text(text[:a] + "\n" + render(report) + "\n" + text[b:], encoding="utf-8")
    print(f"Updated {args.doc}")


if __name__ == "__main__":
    main()
