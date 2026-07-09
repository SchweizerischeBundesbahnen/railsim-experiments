"""Theoretical utilisation from GZB operational plans.

Reads each use case's ``*_operational_plan.json`` (headways, mixes, patterns,
modes, volume range) and the per-building-block transit schedule (dwell times),
then computes the theoretical track occupation per
(use_case, building_block, operating_mode, volume).

Fail-loudly policy: any mismatch between the flow names used in the plan
(pattern shares, headway overrides) and the flows found in the transit
schedule raises immediately instead of silently contributing 0.
"""

from __future__ import annotations

import gzip
import json
import math
import time
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Mapping

import pandas as pd


# ── Small parsing helpers ─────────────────────────────────────────────────────


def _fmt_hms(seconds: float) -> str:
    seconds = max(0, int(seconds))
    h = seconds // 3600
    m = (seconds % 3600) // 60
    s = seconds % 60
    return f"{h:d}:{m:02d}:{s:02d}" if h > 0 else f"{m:02d}:{s:02d}"


def _hhmmss_to_seconds(value: str) -> int:
    h, m, s = map(int, value.split(":"))
    return h * 3600 + m * 60 + s


def _largest_remainder_allocate(total: int, weights: Mapping[str, float]) -> dict[str, int]:
    """Allocate ``total`` integer departures proportionally to ``weights``."""
    w = {k: float(v) for k, v in weights.items() if float(v) > 0}
    s = sum(w.values())
    if total == 0 or s <= 0:
        return {k: 0 for k in weights.keys()}

    w = {k: v / s for k, v in w.items()}
    raw = {k: total * w.get(k, 0.0) for k in weights.keys()}
    base = {k: int(math.floor(raw[k])) for k in raw.keys()}
    rem = total - sum(base.values())

    frac = sorted(
        ((k, raw[k] - base[k]) for k in base.keys()),
        key=lambda x: x[1],
        reverse=True,
    )
    for i in range(rem):
        base[frac[i % len(frac)][0]] += 1
    return base


def _parse_flow_from_route_id(
    line_id: str,
    route_id: str,
    known_flows: frozenset[str] | set[str],
) -> str | None:
    """Extract the flow name from a transit route id.

    Route ids look like ``<product>_<flow>`` or ``<product>_<flow>_<suffix>``.
    The route id is matched against the flow names declared in the plan
    patterns (longest match wins). Two spellings of each plan flow are
    accepted, because plans and schedules differ on real data:

    - as-is (plan ``A_B`` ↔ route ``FV_A_B_r1``)
    - compact, underscores stripped (plan ``A_B`` ↔ route ``FV_AB``)

    Direction matters: a reverse-direction route (``FV_BA``) does not match
    the plan flow ``A_B``.

    Returns None when no known flow matches (caller decides how to react).
    """
    prefix = f"{line_id}_"
    rest = route_id[len(prefix):] if route_id.startswith(prefix) else route_id

    matches = []
    for flow in known_flows:
        for candidate in {flow, flow.replace("_", "")}:
            if rest == candidate or rest.startswith(candidate + "_"):
                matches.append(flow)
                break
    if matches:
        return max(matches, key=len)
    return None


def _dwell_minutes_for_route(route_elem: ET.Element) -> float:
    """Total dwell time (minutes) at intermediate stops of one transit route."""
    rp = route_elem.find("routeProfile")
    if rp is None:
        return 0.0

    stops = rp.findall("stop")
    if len(stops) <= 2:
        return 0.0

    total_sec = 0
    for st in stops[1:-1]:
        msd = st.attrib.get("minimumStopDuration")
        if msd:
            total_sec += _hhmmss_to_seconds(msd)
        else:
            arr = st.attrib.get("arrivalOffset")
            dep = st.attrib.get("departureOffset")
            if arr and dep:
                total_sec += max(0, _hhmmss_to_seconds(dep) - _hhmmss_to_seconds(arr))
    return total_sec / 60.0


def _stop_times_by_product_and_flow(
    transitschedule_path: Path,
    known_flows_by_product: Mapping[str, frozenset[str]],
) -> dict[str, dict[str, float]]:
    """Mean dwell minutes per (product, flow) from one transit schedule file.

    Routes whose id does not match any known flow of their product are
    collected under their raw route id remainder so that the later validation
    can produce a helpful error message.
    """
    if not transitschedule_path.exists():
        raise FileNotFoundError(f"Transit schedule not found: {transitschedule_path}")

    if transitschedule_path.suffix == ".gz":
        with gzip.open(transitschedule_path, "rb") as f:
            tree = ET.parse(f)
    else:
        tree = ET.parse(transitschedule_path)

    root = tree.getroot()
    acc: dict[str, dict[str, list[float]]] = {}
    for line in root.findall("transitLine"):
        prod = line.attrib["id"]
        known = known_flows_by_product.get(prod, frozenset())
        for route in line.findall("transitRoute"):
            route_id = route.attrib["id"]
            flow = _parse_flow_from_route_id(prod, route_id, known)
            if flow is None:
                # Keep the unmatched remainder visible for error reporting.
                prefix = f"{prod}_"
                flow = route_id[len(prefix):] if route_id.startswith(prefix) else route_id
            dwell = _dwell_minutes_for_route(route)
            acc.setdefault(prod, {}).setdefault(flow, []).append(dwell)

    out: dict[str, dict[str, float]] = {}
    for prod, by_flow in acc.items():
        out[prod] = {flow: sum(vals) / len(vals) for flow, vals in by_flow.items()}
    return out


# ── Plan loading and validation ───────────────────────────────────────────────


def _discover_use_case_dirs(output_root: str | Path, use_case: str | None = None) -> list[Path]:
    root = Path(output_root).resolve()
    if not root.exists():
        raise FileNotFoundError(f"Output root not found: {root}")

    if use_case is None:
        use_case_dirs = sorted(
            p for p in root.iterdir() if p.is_dir() and any(p.glob("*_operational_plan.json"))
        )
        if not use_case_dirs:
            raise FileNotFoundError(
                f"No use case folders with '*_operational_plan.json' found in {root}"
            )
        return use_case_dirs

    uc_dir = root / use_case
    if not uc_dir.exists():
        raise FileNotFoundError(f"Use case folder not found: {uc_dir}")
    return [uc_dir]


def _load_plan(use_case_dir: Path) -> tuple[dict, Path]:
    plan_files = sorted(use_case_dir.glob("*_operational_plan.json"))
    if not plan_files:
        raise FileNotFoundError(f"No '*_operational_plan.json' found in {use_case_dir}")
    with plan_files[0].open("r", encoding="utf-8") as f:
        return json.load(f), plan_files[0]


def read_periods_by_use_case(
    output_root: str | Path,
    use_case: str | None = None,
) -> dict[str, int]:
    """Period (seconds) per use case, read from the operational plan JSONs.

    Keys are lowercased use case folder names (matching the pipeline's
    normalised ``use_case`` column).
    """
    periods: dict[str, int] = {}
    for uc_dir in _discover_use_case_dirs(output_root, use_case):
        plan, _ = _load_plan(uc_dir)
        periods[uc_dir.name.lower()] = int(plan["volumes"]["period"])
    return periods


def _mix_to_patterns(plan: dict, plan_path: Path) -> dict[str, list[str]]:
    """Map mix → patterns from the plan's modes, rejecting silent duplicates."""
    mapping: dict[str, list[str]] = {}
    for mode in plan["modes"]:
        mix = mode["mix"]
        if mix in mapping:
            raise ValueError(
                f"Duplicate mix '{mix}' in modes of {plan_path} — "
                "each mix must appear in exactly one mode entry."
            )
        patterns = list(mode["patterns"])
        if len(patterns) != len(set(patterns)):
            raise ValueError(
                f"Duplicate pattern in mode for mix '{mix}' of {plan_path}: {patterns}"
            )
        mapping[mix] = patterns
    return mapping


def _known_flows_by_product(plan: dict) -> dict[str, frozenset[str]]:
    """All flow names per product declared across the plan's patterns."""
    flows: dict[str, set[str]] = {}
    for pattern in plan["patterns"].values():
        for prod, flow_weights in pattern["shares"].items():
            flows.setdefault(prod, set()).update(flow_weights.keys())
    return {prod: frozenset(fl) for prod, fl in flows.items()}


def _validate_headway_overrides(
    use_case: str,
    overrides: Mapping[str, Mapping[str, float]],
    products: Mapping[str, dict],
    known_flows: Mapping[str, frozenset[str]],
) -> None:
    """Reject overrides that reference unknown products or flows.

    Without this check a typo in the override keys is silently ignored and the
    plan headways are used instead.
    """
    for prod, by_flow in overrides.items():
        if prod not in products:
            raise ValueError(
                f"Headway override for use case '{use_case}' references unknown "
                f"product '{prod}'. Plan products: {sorted(products)}"
            )
        for flow in by_flow:
            if flow not in known_flows.get(prod, frozenset()):
                raise ValueError(
                    f"Headway override for use case '{use_case}', product '{prod}' "
                    f"references unknown flow '{flow}'. "
                    f"Flows in plan patterns: {sorted(known_flows.get(prod, frozenset()))}"
                )


def _validate_stop_times_cover_required_flows(
    stop_min: Mapping[str, Mapping[str, float]],
    plan: dict,
    mix_to_patterns: Mapping[str, list[str]],
    ts_path: Path,
) -> None:
    """Every (product, flow) with a positive pattern share must have a dwell entry.

    A missing entry means the transit schedule route ids could not be matched to
    the plan's flow names — previously this silently contributed 0 stop time.
    """
    required: set[tuple[str, str]] = set()
    for pat_list in mix_to_patterns.values():
        for pat_name in pat_list:
            for prod, flow_weights in plan["patterns"][pat_name]["shares"].items():
                for flow, weight in flow_weights.items():
                    if float(weight) > 0:
                        required.add((prod, flow))

    missing = sorted(
        (prod, flow) for prod, flow in required if flow not in stop_min.get(prod, {})
    )
    if missing:
        available = {prod: sorted(flows) for prod, flows in stop_min.items()}
        raise ValueError(
            f"Transit schedule {ts_path} has no route matching these plan "
            f"(product, flow) pairs: {missing}. "
            f"Flows found in the schedule: {available}. "
            "Plan flows are matched as-is and in compact form (A_B ↔ AB), "
            "same direction only. Check the flow naming convention between "
            "the operational plan and the transit route ids."
        )


# ── Main computation ──────────────────────────────────────────────────────────


def compute_theoretical_utilisation_df(
    output_root: str | Path,
    use_case: str | None = None,
    *,
    capacity_by_building_block: Mapping[str, float],
    headway_overrides: Mapping[str, Mapping[str, Mapping[str, float]]] | None = None,
    # e.g. {"uc_2": {"FV": {"A_C": 210.0}, "RV": {"A_C": 210.0}}} — values in seconds
    print_every_s: int = 30,
) -> pd.DataFrame:
    """Compute theoretical utilisation for one or all use cases.

    Parameters
    ----------
    output_root:
        Root folder that contains ``<use_case>/`` with plan and building blocks.
    use_case:
        Use case folder name (e.g. ``"uc_1"``). If ``None``, all use cases under
        ``output_root`` that contain ``*_operational_plan.json`` are processed.
    capacity_by_building_block:
        Capacity per building block used for utilisation normalisation.
    headway_overrides:
        Optional ``use_case → product → flow → headway_s`` overrides. Overrides
        are validated against the plan; unknown products/flows raise.
    print_every_s:
        Progress print interval in seconds.

    Returns
    -------
    pd.DataFrame
        One row per (use_case, building_block, operating_mode, volume) with
        ``period_s, departures, transit_time_min, stop_time_min, total_time_min,
        utilisation_theoretical``. Time columns are scaled to per-hour values.
    """
    use_case_dirs = _discover_use_case_dirs(output_root, use_case)

    discovered_building_blocks = sorted(
        {bb_dir.name for uc_dir in use_case_dirs for bb_dir in uc_dir.iterdir() if bb_dir.is_dir()}
    )
    missing_caps = [bb for bb in discovered_building_blocks if bb not in capacity_by_building_block]
    if missing_caps:
        raise KeyError(
            "Missing capacity for building blocks: "
            f"{missing_caps}. Add each building block to capacity_by_building_block."
        )

    t_global_start = time.time()
    t_last_print = t_global_start
    ema_sec_per_block: float | None = None
    alpha = 0.2
    rows_done = 0

    rows: list[dict] = []
    expected_rows_total = 0

    for use_case_dir in use_case_dirs:
        current_use_case = use_case_dir.name

        plan, plan_path = _load_plan(use_case_dir)

        volumes = plan["volumes"]
        period_s = int(volumes["period"])
        vmin = int(volumes["min"])
        vmax = int(volumes["max"])
        vstep = int(volumes.get("step", 1))

        products = plan["products"]
        known_flows = _known_flows_by_product(plan)

        uc_overrides = (headway_overrides or {}).get(current_use_case, {})
        if uc_overrides:
            _validate_headway_overrides(current_use_case, uc_overrides, products, known_flows)

        # Base headway per product from the plan (minutes), plus per-flow overrides.
        min_headway_min: dict[str, dict[str, float]] = {}
        for product, product_data in products.items():
            base = float(product_data["minHeadway"]) / 60.0
            min_headway_min[product] = {"__default__": base}
            for flow, hw_s in uc_overrides.get(product, {}).items():
                min_headway_min[product][flow] = float(hw_s) / 60.0

        mixes = plan["mixes"]
        patterns = plan["patterns"]
        mix_to_patterns = _mix_to_patterns(plan, plan_path)

        building_blocks = sorted([path for path in use_case_dir.iterdir() if path.is_dir()])
        if not building_blocks:
            raise FileNotFoundError(f"No building block folders found in {use_case_dir}")

        volumes_list = list(range(vmin, vmax + 1, vstep))
        expected_rows = (
            sum(len(pats) for pats in mix_to_patterns.values())
            * len(volumes_list)
            * len(building_blocks)
        )
        expected_rows_total += expected_rows

        print(
            f"[INFO] use_case='{current_use_case}' | plan='{plan_path.name}' | "
            f"period_s={period_s} | volumes={vmin}..{vmax} step={vstep} | "
            f"building_blocks={len(building_blocks)} | expected_rows~={expected_rows}"
        )

        for b_idx, bb_dir in enumerate(building_blocks, start=1):
            t0 = time.time()

            ts_path = bb_dir / "01_train_run_calculation" / "train_run_calculation.output_transitschedule.xml.gz"
            stop_min = _stop_times_by_product_and_flow(ts_path, known_flows)
            _validate_stop_times_cover_required_flows(stop_min, plan, mix_to_patterns, ts_path)

            for mix_name, pat_list in mix_to_patterns.items():
                mix_shares = mixes[mix_name]["shares"]

                for pat_name in pat_list:
                    pat_shares = patterns[pat_name]["shares"]
                    operating_mode = f"{mix_name}:{pat_name}"

                    for volume in volumes_list:
                        dep_prod = _largest_remainder_allocate(volume, mix_shares)

                        dep_prod_flow: dict[str, dict[str, int]] = {}
                        for prod, ndep in dep_prod.items():
                            flow_weights = pat_shares.get(prod, {})
                            if not flow_weights:
                                dep_prod_flow[prod] = {}
                                continue
                            dep_prod_flow[prod] = _largest_remainder_allocate(ndep, flow_weights)

                        transit_total = 0.0
                        stop_total = 0.0
                        departures_total = 0

                        for prod, ndep in dep_prod.items():
                            departures_total += int(ndep)
                            for flow, nflow in dep_prod_flow.get(prod, {}).items():
                                hw = min_headway_min.get(prod, {})
                                headway = hw.get(flow, hw.get("__default__", 0.0))
                                transit_total += float(nflow) * headway
                                stop_total += float(nflow) * float(stop_min.get(prod, {}).get(flow, 0.0))

                        # Products without any flow allocation still occupy headway.
                        for prod, ndep in dep_prod.items():
                            if not dep_prod_flow.get(prod):
                                hw = min_headway_min.get(prod, {})
                                headway = hw.get("__default__", 0.0)
                                transit_total += float(ndep) * headway

                        rows.append(
                            {
                                "use_case": current_use_case,
                                "building_block": bb_dir.name,
                                "operating_mode": operating_mode,
                                "mix": mix_name,
                                "pattern": pat_name,
                                "period_s": period_s,
                                "volume": volume,
                                "departures": departures_total,
                                "transit_time_min": transit_total,
                                "stop_time_min": stop_total,
                                "total_time_min": transit_total + stop_total,
                            }
                        )
                        rows_done += 1

            dt = time.time() - t0
            ema_sec_per_block = (
                dt if ema_sec_per_block is None else (alpha * dt + (1 - alpha) * ema_sec_per_block)
            )

            now = time.time()
            if (now - t_last_print) >= print_every_s or b_idx == len(building_blocks):
                elapsed = now - t_global_start
                print(
                    f"[PROGRESS] use_case={current_use_case} | blocks {b_idx}/{len(building_blocks)} | "
                    f"last_block={dt:.2f}s | avg~={ema_sec_per_block:.2f}s/block | "
                    f"rows={rows_done}/{expected_rows_total} | elapsed={_fmt_hms(elapsed)} | "
                    f"bb='{bb_dir.name}'"
                )
                t_last_print = now

    result = pd.DataFrame(rows)

    # Scale per-period quantities to per-hour using each use case's own period.
    scale = 3600.0 / result["period_s"]
    for col in ["departures", "transit_time_min", "stop_time_min", "total_time_min"]:
        result[col] = result[col] * scale

    result["_capacity"] = result["building_block"].map(capacity_by_building_block)
    if result["_capacity"].isna().any():
        missing = result[result["_capacity"].isna()]["building_block"].unique().tolist()
        raise KeyError(f"Missing capacity for building blocks: {missing}")

    result["utilisation_theoretical"] = result["total_time_min"] / (result["_capacity"] * 60.0)
    result.drop(columns=["_capacity"], inplace=True)

    # Group to the pipeline granularity. operating_mode is unique per
    # (mix, pattern) — validated above — so groups contain exactly one row.
    grouped = result.groupby(
        ["use_case", "building_block", "operating_mode", "volume"], as_index=False
    ).agg(
        period_s=("period_s", "first"),
        departures=("departures", "sum"),
        transit_time_min=("transit_time_min", "sum"),
        stop_time_min=("stop_time_min", "sum"),
        total_time_min=("total_time_min", "sum"),
        utilisation_theoretical=("utilisation_theoretical", "sum"),
    )

    return grouped
