#!/usr/bin/env python3
"""Regenerate LR6 reports from saved data, never start tests or Docker.

From vidayapi:
  python3 scripts/lr6-refresh-mb.py docs/lr6-results/lr6-v2-...
  python3 scripts/lr6-refresh-mb.py --ci-dir presentation/build/lr6
  python3 scripts/lr6-refresh-mb.py docs/lr6-results/lr6-v2-... --update-doc
  python3 scripts/lr6-refresh-mb.py  # latest v2 series; no mixing with legacy
"""
import argparse
import json
from pathlib import Path
import runpy
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
SCRIPTS = ROOT / "scripts"


def execute(script, *args):
    subprocess.run([sys.executable, str(SCRIPTS / script), *map(str, args)],
                   cwd=ROOT, check=True)


def refresh_series(series, update_doc):
    runs = sorted(p for p in series.iterdir() if p.is_dir() and (p / "metadata.json").is_file())
    if not runs:
        raise SystemExit(f"No saved runs: {series}")
    # Require each saved run's existing reports; don't fabricate missing data.
    for run in runs:
        for name in ("report.json", "resource-summary.json", "monitoring-summary.json"):
            if not (run / name).is_file():
                raise SystemExit(f"Incomplete saved run: {run / name}")
    execute("lr6-report.py", "--results-dir", series, "--out", series / "report.json",
            "--markdown", series / "report.md")
    writer = runpy.run_path(str(SCRIPTS / "analyze-loadtest.py"))["write_markdown"]
    for run in runs:
        data = json.loads((run / "report.json").read_text(encoding="utf-8"))
        writer(data, str(run / "report.md"))
        # Also update the working copy of a saved run if available; keep JSON intact.
        local = ROOT / "loadtest" / "results" / run.name
        if (local / "report.json").is_file():
            raw = json.loads((local / "report.json").read_text(encoding="utf-8"))
            writer(raw, str(local / "report.md"))
    if update_doc:
        execute("lr6-doc-results.py", "--report", series / "report.json")
    print(f"Updated {len(runs)} saved run reports; raw JSON not modified.")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("series", nargs="?", type=Path)
    parser.add_argument("--ci-dir", type=Path, help="Unpacked current CI artifact or presentation/build/lr6")
    parser.add_argument("--update-doc", action="store_true", help="Update docs/lr6.md only for a complete validated matrix")
    args = parser.parse_args()
    series = args.series
    if series is None and args.ci_dir is None:
        series = max((p for p in (ROOT / "docs/lr6-results").glob("lr6-v2-*") if p.is_dir()), default=None)
        if series is None:
            parser.error("No lr6-v2 series; specify a results directory or --ci-dir")
    if args.update_doc and series is None:
        parser.error("--update-doc requires a load-test series")
    if series is not None:
        refresh_series(series.resolve(), args.update_doc)
    if args.ci_dir is not None:
        ci = args.ci_dir.resolve()
        execute("lr6-report.py", "--results-dir", ci, "--out", ci / "lr6-ci-report.json",
                "--markdown", ci / "lr6-ci-report.md", "--ci")
    execute("generate-lr6-dashboard.py")
    print("Dashboard JSON regenerated. To reload live Grafana: bash scripts/reload-lr6-dashboard.sh")


if __name__ == "__main__":
    main()
