"""Shared fixtures: build a minimal synthetic RailSim run folder.

Layout produced (matches what the pipeline expects):

    <root>/
      output_run_summary.csv
      uc_0/
        uc_0_operational_plan.json
        uc0_bb1/
          01_train_run_calculation/
            train_run_calculation.output_transitschedule.xml.gz
"""

from __future__ import annotations

import gzip
import json
import random
import sys
from pathlib import Path

import pytest

# Make `import analysis` work without installing the package.
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

SUMMARY_COLUMNS = [
    "use_case",
    "building_block",
    "operating_mode",
    "train_volume",
    "analysis_window_delay_at_destination",
    "analysis_window_utilization",
]


def make_plan(
    period: int = 1800,
    vmin: int = 2,
    vmax: int = 6,
    vstep: int = 2,
    flow: str = "A_B",
) -> dict:
    """Two products (FV 120 s / RV 90 s headway), one mix, one pattern."""
    return {
        "volumes": {"period": period, "min": vmin, "max": vmax, "step": vstep},
        "products": {"FV": {"minHeadway": 120}, "RV": {"minHeadway": 90}},
        "mixes": {"mixa": {"shares": {"FV": 0.5, "RV": 0.5}}},
        "patterns": {"patx": {"shares": {"FV": {flow: 1.0}, "RV": {flow: 1.0}}}},
        "modes": [{"mix": "mixa", "patterns": ["patx"]}],
    }


def schedule_xml(flow: str = "A_B") -> str:
    """FV dwells 60 s (arrival/departure offsets), RV 30 s (minimumStopDuration)."""
    return f"""<?xml version="1.0" encoding="UTF-8"?>
<transitSchedule>
  <transitLine id="FV">
    <transitRoute id="FV_{flow}_r1">
      <routeProfile>
        <stop refId="a" departureOffset="00:00:00"/>
        <stop refId="m" arrivalOffset="00:05:00" departureOffset="00:06:00"/>
        <stop refId="b" arrivalOffset="00:10:00"/>
      </routeProfile>
    </transitRoute>
  </transitLine>
  <transitLine id="RV">
    <transitRoute id="RV_{flow}_r1">
      <routeProfile>
        <stop refId="a" departureOffset="00:00:00"/>
        <stop refId="m" arrivalOffset="00:04:00" minimumStopDuration="00:00:30"/>
        <stop refId="b" arrivalOffset="00:09:00"/>
      </routeProfile>
    </transitRoute>
  </transitLine>
</transitSchedule>
"""


def build_use_case(
    root: Path,
    uc: str = "uc_0",
    bb: str | None = None,
    plan: dict | None = None,
    schedule_flow: str | None = None,
) -> Path:
    """Write one use case folder (plan + one building block with schedule)."""
    plan = plan if plan is not None else make_plan()
    bb = bb if bb is not None else f"{uc.replace('_', '')}_bb1"
    uc_dir = root / uc
    trc = uc_dir / bb / "01_train_run_calculation"
    trc.mkdir(parents=True, exist_ok=True)

    (uc_dir / f"{uc}_operational_plan.json").write_text(json.dumps(plan, indent=2))

    if schedule_flow is None:
        # Default: schedule flows match the plan's pattern flows.
        pattern = next(iter(plan["patterns"].values()))
        schedule_flow = next(iter(next(iter(pattern["shares"].values())).keys()))
    with gzip.open(
        trc / "train_run_calculation.output_transitschedule.xml.gz", "wt"
    ) as f:
        f.write(schedule_xml(schedule_flow))
    return uc_dir


def write_summary_csv(root: Path, rows: list[dict]) -> Path:
    lines = [",".join(SUMMARY_COLUMNS)]
    for row in rows:
        lines.append(",".join(str(row[col]) for col in SUMMARY_COLUMNS))
    path = root / "output_run_summary.csv"
    path.write_text("\n".join(lines))
    return path


def sample_rows(
    uc: str = "UC_0",
    bb: str = "UC0_BB1",
    om: str = "mixa_patx",
    volumes: tuple[int, ...] = (2, 4, 6),
    n_samples: int = 20,
    seed: int = 42,
) -> list[dict]:
    """Random-but-reproducible summary rows: delay grows with volume."""
    rng = random.Random(seed)
    rows = []
    for vol in volumes:
        for _ in range(n_samples):
            rows.append(
                {
                    "use_case": uc,
                    "building_block": bb,
                    "operating_mode": om,
                    "train_volume": vol,
                    "analysis_window_delay_at_destination": round(
                        max(0.0, rng.gauss(vol * 10, 5)), 2
                    ),
                    "analysis_window_utilization": round(
                        min(1.0, vol / 8 + rng.gauss(0, 0.05)), 3
                    ),
                }
            )
    return rows


@pytest.fixture
def run_root(tmp_path: Path) -> Path:
    """A complete single-use-case run folder ready for the full pipeline."""
    root = tmp_path / "results"
    root.mkdir()
    build_use_case(root)
    write_summary_csv(root, sample_rows())
    return root
