"""Tests for the theoretical utilisation computation.

The dwell-time tests are regressions for a real bug: flow names containing
underscores (e.g. "A_B") were never matched against the transit route ids,
so stop times silently contributed 0 to the utilisation.
"""

from __future__ import annotations

import pytest

from analysis.zugfolgezeit.gzb_theoretical_utilisation import (
    compute_theoretical_utilisation_df,
    read_periods_by_use_case,
)
from conftest import build_use_case, make_plan

CAPACITY = {"uc0_bb1": 1}


def _compute(root, **kwargs):
    return compute_theoretical_utilisation_df(
        root, capacity_by_building_block=CAPACITY, **kwargs
    )


def test_dwell_times_counted_for_underscored_flows(tmp_path):
    """Flow 'A_B' contains an underscore — dwell must still be found and counted."""
    root = tmp_path / "results"
    root.mkdir()
    build_use_case(root)  # plan flow A_B, schedule routes FV_A_B_r1 / RV_A_B_r1

    df = _compute(root)
    row = df[df["volume"] == 2].iloc[0]

    # Volume 2, period 1800 s → 1 FV + 1 RV departure, scaled ×2 to per-hour:
    # transit = (120 s + 90 s) / 60 × 2 = 7 min/h
    # stop    = (60 s dwell FV + 30 s minimumStopDuration RV) / 60 × 2 = 3 min/h
    assert row["transit_time_min"] == pytest.approx(7.0)
    assert row["stop_time_min"] == pytest.approx(3.0)
    assert row["total_time_min"] == pytest.approx(10.0)
    assert row["utilisation_theoretical"] == pytest.approx(10.0 / 60.0)
    assert row["period_s"] == 1800


def test_compact_route_ids_match_underscored_plan_flows(tmp_path):
    """Real uc_2 data: plan flow 'A_B' vs route ids 'FV_AB_…' — must match."""
    root = tmp_path / "results"
    root.mkdir()
    build_use_case(root, schedule_flow="AB")  # plan flows stay A_B

    df = _compute(root)
    row = df[df["volume"] == 2].iloc[0]
    # Same expectation as the canonical test: dwell found via compact matching.
    assert row["stop_time_min"] == pytest.approx(3.0)


def test_reverse_direction_routes_are_ignored(tmp_path):
    """Schedules carry both directions (AB and BA); plan flow A_B only takes AB."""
    import gzip

    root = tmp_path / "results"
    root.mkdir()
    build_use_case(root)
    ts = (
        root / "uc_0" / "uc0_bb1" / "01_train_run_calculation"
        / "train_run_calculation.output_transitschedule.xml.gz"
    )
    xml = """<?xml version="1.0" encoding="UTF-8"?>
<transitSchedule>
  <transitLine id="FV">
    <transitRoute id="FV_AB">
      <routeProfile>
        <stop refId="a" departureOffset="00:00:00"/>
        <stop refId="m" arrivalOffset="00:05:00" departureOffset="00:06:00"/>
        <stop refId="b" arrivalOffset="00:10:00"/>
      </routeProfile>
    </transitRoute>
    <transitRoute id="FV_BA">
      <routeProfile>
        <stop refId="b" departureOffset="00:00:00"/>
        <stop refId="m" arrivalOffset="00:05:00" departureOffset="00:15:00"/>
        <stop refId="a" arrivalOffset="00:20:00"/>
      </routeProfile>
    </transitRoute>
  </transitLine>
  <transitLine id="RV">
    <transitRoute id="RV_AB">
      <routeProfile>
        <stop refId="a" departureOffset="00:00:00"/>
        <stop refId="m" arrivalOffset="00:04:00" minimumStopDuration="00:00:30"/>
        <stop refId="b" arrivalOffset="00:09:00"/>
      </routeProfile>
    </transitRoute>
  </transitLine>
</transitSchedule>
"""
    with gzip.open(ts, "wt") as f:
        f.write(xml)

    df = _compute(root)
    row = df[df["volume"] == 2].iloc[0]
    # FV dwell = 60 s from FV_AB only; the 10 min dwell of FV_BA must not leak in.
    assert row["stop_time_min"] == pytest.approx(3.0)


def test_unmatched_schedule_flows_raise(tmp_path):
    """Schedule route ids that match no plan flow must fail loudly, not yield 0."""
    root = tmp_path / "results"
    root.mkdir()
    build_use_case(root, schedule_flow="X_Y")  # plan flows: A_B

    with pytest.raises(ValueError, match=r"no route matching.*A_B"):
        _compute(root)


def test_read_periods_by_use_case(tmp_path):
    root = tmp_path / "results"
    root.mkdir()
    build_use_case(root, uc="uc_0", plan=make_plan(period=1800))
    build_use_case(root, uc="uc_1", bb="uc1_bb1", plan=make_plan(period=3600))

    periods = read_periods_by_use_case(root)
    assert periods == {"uc_0": 1800, "uc_1": 3600}


def test_headway_override_applied(tmp_path):
    root = tmp_path / "results"
    root.mkdir()
    build_use_case(root)

    df = _compute(root, headway_overrides={"uc_0": {"FV": {"A_B": 240.0}}})
    row = df[df["volume"] == 2].iloc[0]

    # FV headway 240 s instead of 120 s: transit = (240 + 90) / 60 × 2 = 11 min/h
    assert row["transit_time_min"] == pytest.approx(11.0)


def test_unknown_override_flow_raises(tmp_path):
    """A typo in the override keys used to be silently ignored."""
    root = tmp_path / "results"
    root.mkdir()
    build_use_case(root)

    with pytest.raises(ValueError, match="unknown flow 'A_C'"):
        _compute(root, headway_overrides={"uc_0": {"FV": {"A_C": 240.0}}})

    with pytest.raises(ValueError, match="unknown product 'IC'"):
        _compute(root, headway_overrides={"uc_0": {"IC": {"A_B": 240.0}}})


def test_duplicate_mix_in_modes_raises(tmp_path):
    """Two mode entries with the same mix used to silently drop the first one."""
    root = tmp_path / "results"
    root.mkdir()
    plan = make_plan()
    plan["patterns"]["paty"] = plan["patterns"]["patx"]
    plan["modes"] = [
        {"mix": "mixa", "patterns": ["patx"]},
        {"mix": "mixa", "patterns": ["paty"]},
    ]
    build_use_case(root, plan=plan)

    with pytest.raises(ValueError, match="Duplicate mix 'mixa'"):
        _compute(root)


def test_missing_capacity_raises(tmp_path):
    root = tmp_path / "results"
    root.mkdir()
    build_use_case(root, bb="uc0_bb9")

    with pytest.raises(KeyError, match="uc0_bb9"):
        _compute(root)
