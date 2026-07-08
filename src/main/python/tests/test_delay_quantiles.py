"""Tests for the delay-quantile computation, in particular per-use-case periods."""

from __future__ import annotations

import pytest

from analysis.delay_quantiles.gzb_delay_quantiles import (
    compute_summary_runs_delay_quantiles,
)
from conftest import write_summary_csv


def _row(uc, volume, delay, util=0.5):
    return {
        "use_case": uc,
        "building_block": "BB1",
        "operating_mode": "mixa_patx",
        "train_volume": volume,
        "analysis_window_delay_at_destination": delay,
        "analysis_window_utilization": util,
    }


def test_per_use_case_periods_normalise_independently(tmp_path):
    """Same raw delay and volume, different periods → different normalisation."""
    write_summary_csv(tmp_path, [_row("UC_0", 2, 100.0), _row("UC_1", 2, 100.0)])

    out = compute_summary_runs_delay_quantiles(
        tmp_path,
        period_by_use_case={"uc_0": 1800, "uc_1": 3600},
        quantiles_pct=[50],
    )

    q50 = out.set_index("use_case")["q50"]
    # uc_0: 2 veh / 1800 s → 4 veh/h → 100 / 4 = 25
    # uc_1: 2 veh / 3600 s → 2 veh/h → 100 / 2 = 50
    assert q50["UC_0"] == pytest.approx(25.0)
    assert q50["UC_1"] == pytest.approx(50.0)
    tvph = out.set_index("use_case")["train_volume_per_hour"]
    assert tvph["UC_0"] == pytest.approx(4.0)
    assert tvph["UC_1"] == pytest.approx(2.0)


def test_unknown_use_case_period_raises(tmp_path):
    write_summary_csv(tmp_path, [_row("UC_0", 2, 100.0)])

    with pytest.raises(KeyError, match="uc_0"):
        compute_summary_runs_delay_quantiles(
            tmp_path,
            period_by_use_case={"uc_9": 1800},
            quantiles_pct=[50],
        )


def test_scalar_period_still_supported(tmp_path):
    write_summary_csv(tmp_path, [_row("UC_0", 2, 100.0)])

    out = compute_summary_runs_delay_quantiles(tmp_path, 1800, quantiles_pct=[50])
    assert out["q50"].iloc[0] == pytest.approx(25.0)


def test_period_and_map_are_mutually_exclusive(tmp_path):
    write_summary_csv(tmp_path, [_row("UC_0", 2, 100.0)])

    with pytest.raises(ValueError, match="exactly one"):
        compute_summary_runs_delay_quantiles(
            tmp_path, 1800, period_by_use_case={"uc_0": 1800}, quantiles_pct=[50]
        )


def test_missing_required_column_raises(tmp_path):
    (tmp_path / "output_run_summary.csv").write_text(
        "use_case,building_block,train_volume\nUC_0,BB1,2"
    )

    with pytest.raises(KeyError, match="operating_mode"):
        compute_summary_runs_delay_quantiles(tmp_path, 1800, quantiles_pct=[50])
