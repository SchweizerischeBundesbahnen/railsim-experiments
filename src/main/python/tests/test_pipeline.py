"""Merge diagnostics and full end-to-end pipeline test."""

from __future__ import annotations

from types import SimpleNamespace

import pandas as pd
import pytest

from analysis.pipeline import merge_all, run_pipeline

JOIN_VALUES = {
    "use_case": "uc_0",
    "building_block": "uc0_bb1",
    "operating_mode": "mixa_patx",
}


def _keys(volumes):
    return pd.DataFrame([{**JOIN_VALUES, "volume": v} for v in volumes])


def test_merge_reports_unmatched_keys(capsys):
    df_q = _keys([2, 4, 6]).assign(q5=1.0)
    df_t = _keys([2, 4]).assign(utilisation_theoretical=0.5, period_s=1800)

    merged = merge_all(df_q, df_t)

    assert len(merged) == 2
    out = capsys.readouterr().out
    assert "matched: 2" in out
    assert "WARNING" in out and "quantile-side" in out


def test_merge_empty_result_raises():
    df_q = _keys([2]).assign(q5=1.0)
    df_t = _keys([2]).assign(
        operating_mode="other_mode", utilisation_theoretical=0.5, period_s=1800
    )

    with pytest.raises(ValueError, match="no rows"):
        merge_all(df_q, df_t)


def test_full_pipeline_end_to_end(run_root):
    """Run the whole pipeline on the synthetic run folder and check the reports."""
    cfg = SimpleNamespace(
        RUN_ID="testrun",
        OUTPUT_ROOT=run_root,
        QUANTILES_PCT=[0, 2, 5, 10, 50, 90, 100],
        CAPACITY_BY_BUILDING_BLOCK={"uc0_bb1": 1},
        HEADWAY_OVERRIDES=None,
        THRESHOLDS_BY_OPERATING_MODE={"mixa_patx": 0.70},
        DEFAULT_UTILISATION_THRESHOLD=0.70,
    )

    run_pipeline(cfg)

    summary = (run_root / "summary_tables.html").read_text()
    cm = (run_root / "confusion_matrix.html").read_text()
    mv = (run_root / "max_volume_tables_q5.html").read_text()

    # q90 appears as an informational row in the summary tables.
    assert "q90 — Delay 90th pct" in summary
    assert "Informational (no threshold)" in summary

    # Confusion matrix: corrected semantics and matching legend.
    assert "theory optimistic" in cm
    assert "Theory and simulation agree" in cm

    # Max volume report exists and carries the contiguity wording.
    assert "Max Accepted Volume" in mv
    assert "contiguous" in mv


def test_full_pipeline_missing_summary_raises(run_root):
    (run_root / "output_run_summary.csv").unlink()
    cfg = SimpleNamespace(
        RUN_ID="testrun",
        OUTPUT_ROOT=run_root,
        QUANTILES_PCT=[0, 50],
        CAPACITY_BY_BUILDING_BLOCK={"uc0_bb1": 1},
        HEADWAY_OVERRIDES=None,
        THRESHOLDS_BY_OPERATING_MODE={},
        DEFAULT_UTILISATION_THRESHOLD=0.70,
    )

    with pytest.raises(FileNotFoundError):
        run_pipeline(cfg)
