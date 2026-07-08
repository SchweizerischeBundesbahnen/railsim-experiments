"""
analysis/pipeline.py
====================
Orchestrates the full RailSim analysis pipeline.

Steps
-----
1. Read the simulation period per use case from the operational plan JSONs.
2. Compute theoretical utilisation from the operational plans.
3. Compute delay quantiles from the summary CSV.
4. Merge both datasets (with join-coverage diagnostics).
5. Export three HTML reports:
   - summary_tables.html          — KPI status table per (uc, bb, om, volume)
   - confusion_matrix.html        — theoretical vs simulated KPIs
   - max_volume_tables_<kpi>.html — max volume satisfying the chosen KPI

Usage
-----
    from analysis.pipeline import run_pipeline
    from analysis import config

    run_pipeline(config)

Or directly from the command line via run_analysis.py.
"""

from __future__ import annotations

from pathlib import Path
from types import ModuleType

import pandas as pd

from analysis.delay_quantiles.gzb_delay_quantiles import compute_summary_runs_delay_quantiles
from analysis.zugfolgezeit.gzb_theoretical_utilisation import (
    compute_theoretical_utilisation_df,
    read_periods_by_use_case,
)

from analysis.reports.confusion_matrix import export_confusion_matrix_html
from analysis.reports.max_volume_tables import export_max_volume_tables_html
from analysis.reports.summary_tables import export_summary_tables_html

# Columns used to join the data sources.
JOIN_COLS = ["use_case", "building_block", "operating_mode", "volume"]


# ── Individual pipeline steps ─────────────────────────────────────────────────


def load_summary_runs(csv_path: Path) -> pd.DataFrame:
    """Read and normalise the simulation summary CSV.

    Returns a DataFrame with lowercase use_case / building_block columns
    and the train_volume column renamed to 'volume'.
    """
    if not csv_path.exists():
        raise FileNotFoundError(
            f"Summary CSV not found: {csv_path}\n"
            "Make sure OUTPUT_ROOT and RUN_ID in config.py are correct."
        )
    df = pd.read_csv(csv_path)
    df = df.rename(columns={"train_volume": "volume"})
    df["use_case"] = df["use_case"].str.lower()
    df["building_block"] = df["building_block"].str.lower()
    return df


def compute_theoretical(
    output_root: Path,
    capacity_by_building_block: dict[str, float],
    headway_overrides: dict | None = None,
) -> pd.DataFrame:
    """Compute theoretical utilisation from operational plan JSON files.

    Returns a DataFrame with columns including utilisation_theoretical and
    period_s. use_case / building_block are lowercased and operating_mode is
    normalised to lowercase with ':' → '_', to match the summary CSV.
    """
    df = compute_theoretical_utilisation_df(
        output_root,
        capacity_by_building_block=capacity_by_building_block,
        headway_overrides=headway_overrides,
    )
    df["use_case"] = df["use_case"].astype(str).str.lower()
    df["building_block"] = df["building_block"].astype(str).str.lower()
    df["operating_mode"] = (
        df["operating_mode"]
        .astype(str)
        .str.lower()
        .str.replace(":", "_", regex=False)
    )
    return df


def compute_delay_quantiles(
    output_root: Path,
    quantiles_pct: list[int],
    period_by_use_case: dict[str, float] | None = None,
) -> pd.DataFrame:
    """Compute delay quantiles from the simulation summary CSV.

    The period used to normalise volumes is read per use case from the
    operational plans unless ``period_by_use_case`` is passed explicitly.

    Returns a DataFrame with columns q0, q2, … (one per requested quantile),
    plus utilization_mean and utilization_median.
    """
    if period_by_use_case is None:
        period_by_use_case = read_periods_by_use_case(output_root)

    df = compute_summary_runs_delay_quantiles(
        output_root=output_root,
        period_by_use_case=period_by_use_case,
        quantiles_pct=quantiles_pct,
    )
    df = df.rename(columns={"train_volume": "volume"})
    df["use_case"] = df["use_case"].str.lower()
    df["building_block"] = df["building_block"].str.lower()
    return df


def merge_all(
    df_q: pd.DataFrame,
    df_theoretical: pd.DataFrame,
) -> pd.DataFrame:
    """Merge delay quantiles with theoretical utilisation on JOIN_COLS.

    Only rows present in both DataFrames are kept (inner join). Join coverage
    is printed, unmatched keys are listed, and an empty result raises — a
    silent mismatch (e.g. operating-mode spelling) would otherwise produce
    empty reports.
    """
    missing_left = set(JOIN_COLS) - set(df_q.columns)
    missing_right = set(JOIN_COLS) - set(df_theoretical.columns)
    if missing_left or missing_right:
        raise ValueError(
            f"Missing join columns — left: {missing_left}, right: {missing_right}"
        )

    df = df_q.merge(df_theoretical, on=JOIN_COLS, how="inner")

    left_keys = df_q[JOIN_COLS].drop_duplicates()
    right_keys = df_theoretical[JOIN_COLS].drop_duplicates()
    matched_keys = df[JOIN_COLS].drop_duplicates()

    print(
        f"  [merge] quantile keys: {len(left_keys)} | theoretical keys: {len(right_keys)} "
        f"| matched: {len(matched_keys)}"
    )

    for name, keys in (("quantile", left_keys), ("theoretical", right_keys)):
        unmatched = keys.merge(matched_keys, on=JOIN_COLS, how="left", indicator=True)
        unmatched = unmatched[unmatched["_merge"] == "left_only"][JOIN_COLS]
        if not unmatched.empty:
            examples = unmatched.head(5).to_dict("records")
            print(
                f"  [merge] WARNING: {len(unmatched)} {name}-side keys have no match. "
                f"Examples: {examples}"
            )

    if df.empty:
        raise ValueError(
            "Merge produced no rows — the quantile and theoretical datasets share "
            "no (use_case, building_block, operating_mode, volume) keys. "
            "Check the operating-mode naming on both sides."
        )

    return df


# ── Full pipeline ─────────────────────────────────────────────────────────────


def run_pipeline(cfg: ModuleType) -> None:
    """Run the complete analysis pipeline using the given config module.

    Parameters
    ----------
    cfg:
        The ``analysis.config`` module (or any object with the same attributes).
    """
    print("── RailSim Analysis Pipeline ────────────────")
    print(f"   Run   : {cfg.RUN_ID}")
    print(f"   Root  : {cfg.OUTPUT_ROOT}")
    print()

    # Step 1 – periods from the operational plans (one per use case)
    periods = read_periods_by_use_case(cfg.OUTPUT_ROOT)
    print(f"[1/5] Periods from operational plans: {periods}")

    # Step 2 – theoretical utilisation
    print("[2/5] Computing theoretical utilisation …")
    df_theoretical = compute_theoretical(
        cfg.OUTPUT_ROOT,
        capacity_by_building_block=cfg.CAPACITY_BY_BUILDING_BLOCK,
        headway_overrides=cfg.HEADWAY_OVERRIDES,
    )

    # Step 3 – delay quantiles
    print("[3/5] Computing delay quantiles …")
    df_q = compute_delay_quantiles(
        cfg.OUTPUT_ROOT,
        quantiles_pct=cfg.QUANTILES_PCT,
        period_by_use_case=periods,
    )

    # Step 4 – merge
    print("[4/5] Merging data …")
    df = merge_all(df_q, df_theoretical)

    # Convert volume from veh/period to veh/h using each use case's own period.
    df["volume"] = df["volume"] * (3600.0 / df["period_s"])

    # Step 5 – export reports
    print("[5/5] Exporting HTML reports …")

    export_summary_tables_html(
        df,
        cfg.RUN_ID,
        thresholds_by_operating_mode=cfg.THRESHOLDS_BY_OPERATING_MODE,
        default_utilisation_threshold=cfg.DEFAULT_UTILISATION_THRESHOLD,
        output_path=cfg.OUTPUT_ROOT / "summary_tables.html",
    )

    export_confusion_matrix_html(
        df,
        cfg.RUN_ID,
        thresholds_by_operating_mode=cfg.THRESHOLDS_BY_OPERATING_MODE,
        default_utilisation_threshold=cfg.DEFAULT_UTILISATION_THRESHOLD,
        output_path=cfg.OUTPUT_ROOT / "confusion_matrix.html",
    )

    kpi = "q5"
    export_max_volume_tables_html(
        df,
        run_id=cfg.RUN_ID,
        kpi=kpi,
        threshold=5,
        thresholds_by_operating_mode=cfg.THRESHOLDS_BY_OPERATING_MODE,
        default_utilisation_threshold=cfg.DEFAULT_UTILISATION_THRESHOLD,
        output_path=cfg.OUTPUT_ROOT / f"max_volume_tables_{kpi}.html",
    )

    print()
    print("Done. Reports written to:", cfg.OUTPUT_ROOT)
