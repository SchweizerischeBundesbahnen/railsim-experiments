"""Regression tests for the contiguous max-accepted-volume rule.

The original implementation returned the highest accepted volume even when a
lower volume failed (the contiguity check was dead code), overstating capacity
whenever a KPI flickered back under the threshold at high volume.
"""

from __future__ import annotations

import numpy as np
import pandas as pd

from analysis.reports.max_volume_tables import max_accepted_volume


def _df(volumes, q5_values):
    return pd.DataFrame(
        {
            "use_case": ["u"] * len(volumes),
            "building_block": ["b"] * len(volumes),
            "operating_mode": ["m"] * len(volumes),
            "volume": volumes,
            "q5": q5_values,
        }
    )


def test_gap_caps_the_result():
    # Passes at 2, fails at 4, passes again at 6 (noise): the failure caps it.
    df = _df([2, 4, 6], [1.0, 99.0, 1.0])
    assert max_accepted_volume(df, "q5", 5.0) == 2


def test_all_pass_returns_highest_tested():
    df = _df([2, 4, 6], [1.0, 2.0, 3.0])
    assert max_accepted_volume(df, "q5", 5.0) == 6


def test_lowest_volume_fails_returns_none():
    df = _df([2, 4, 6], [99.0, 1.0, 1.0])
    assert max_accepted_volume(df, "q5", 5.0) is None


def test_nan_counts_as_failure():
    df = _df([2, 4, 6], [1.0, np.nan, 1.0])
    assert max_accepted_volume(df, "q5", 5.0) == 2


def test_unsorted_input_is_sorted_first():
    df = _df([6, 2, 4], [1.0, 1.0, 99.0])
    assert max_accepted_volume(df, "q5", 5.0) == 2
