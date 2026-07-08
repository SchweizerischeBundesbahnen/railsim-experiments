#!/usr/bin/env python3
"""
run_analysis.py
===============
Command-line entry point for the RailSim analysis pipeline.

Usage
-----
    python run_analysis.py                      # use analysis/config.py as-is
    python run_analysis.py --run-id output_20260409_it6_uc3_period3600_n1000
    python run_analysis.py --filer /Volumes/SAM.A13783/04_projects/42_gzb_railsim \\
                           --run-id output_20260409_it6_uc3_period3600_n1000

--run-id / --filer override the values in analysis/config.py for this
invocation only, so switching runs no longer requires editing (and dirtying)
config.py. Capacities, quantiles and thresholds still live in config.py.

What it produces (in OUTPUT_ROOT)
----------------------------------
  summary_tables.html          — KPI status per (use case, building block, operating mode, volume)
  confusion_matrix.html        — theoretical utilisation vs simulated KPIs
  max_volume_tables_q5.html    — maximum contiguous volume satisfying q5 ≤ 5 s
"""

import argparse
import sys
from pathlib import Path

# Make sure the script works when launched from outside the python/ directory.
sys.path.insert(0, str(Path(__file__).parent))

import analysis.config as config
from analysis.pipeline import run_pipeline


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Run the RailSim analysis pipeline.")
    parser.add_argument(
        "--run-id",
        help="Run folder name to analyse (overrides config.RUN_ID).",
    )
    parser.add_argument(
        "--filer",
        type=Path,
        help="Base folder containing the run output directories (overrides config.FILER).",
    )
    return parser.parse_args()


def apply_overrides(args: argparse.Namespace) -> None:
    if args.filer is not None:
        config.FILER = args.filer
    if args.run_id is not None:
        config.RUN_ID = args.run_id
    if args.filer is not None or args.run_id is not None:
        config.OUTPUT_ROOT = config.FILER / config.RUN_ID
        config.SUMMARY_RUNS_CSV = config.OUTPUT_ROOT / "output_run_summary.csv"


if __name__ == "__main__":
    apply_overrides(parse_args())
    run_pipeline(config)
