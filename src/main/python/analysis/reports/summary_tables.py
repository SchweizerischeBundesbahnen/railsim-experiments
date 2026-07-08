"""
analysis/reports/summary_tables.py
====================================
Export an interactive HTML summary table.

One table per (use_case, building_block, operating_mode) combination.
Rows = KPI metrics; columns = tested volumes.
Cells are green (within threshold), red (exceeds threshold) or grey
(informational rows such as q90, shown without judgement).

KPI definitions live in analysis/reports/common.py.
"""

from __future__ import annotations

import json
from collections.abc import Mapping
from pathlib import Path

import pandas as pd

from analysis.reports.common import (
    DELAY_KPI_ROWS,
    INFO_ROWS,
    UTILISATION_ROWS,
    cell_state,
    format_value,
    render_page,
    resolve_threshold,
    write_report,
)

# Row order in the report: judged delay KPIs, informational quantiles,
# then the two utilisation rows.
ROW_CONFIG = DELAY_KPI_ROWS + INFO_ROWS + UTILISATION_ROWS

_EXTRA_CSS = """
  .table-wrap { overflow-x: auto; }
  table { width: 100%; border-collapse: collapse; }
  thead th { background: #f8fafc; color: #1e293b; font-size: 12px; font-weight: 700;
    text-align: center; padding: 10px 14px; border: 1px solid #e5e7eb; }
  thead th.vol-header { min-width: 90px; }
  thead th.metric-header { text-align: left; min-width: 210px; color: #64748b;
    font-size: 11px; letter-spacing: 0.08em; text-transform: uppercase; }
  tbody td { border: 1px solid #e5e7eb; padding: 10px 14px; font-size: 13px; }
  tbody td.row-label { background: #f8fafc; color: #334155; font-weight: 500; }
  tbody td.cell-green { background: #d1fae5; color: #065f46; font-weight: 700;
    text-align: center; font-family: monospace; }
  tbody td.cell-red { background: #fee2e2; color: #991b1b; font-weight: 700;
    text-align: center; font-family: monospace; }
  tbody td.cell-neutral { background: #f8fafc; color: #475569; font-weight: 600;
    text-align: center; font-family: monospace; }
"""

_FILTERS_HTML = """
<div class="filters">
  <div class="filter-group">
    <label>Use Case</label>
    <select id="filter-uc" onchange="render()"><option value="all">All</option></select>
  </div>
  <div class="filter-group">
    <label>Building Block</label>
    <select id="filter-bb" onchange="render()"><option value="all">All</option></select>
  </div>
  <div class="filter-group">
    <label>Operating Mode</label>
    <select id="filter-om" onchange="render()"><option value="all">All</option></select>
  </div>
</div>

<div class="report-sections" id="tables"></div>
"""

_SCRIPT_TEMPLATE = """
<script>
const DATA = __DATA__;
const USE_CASES = __USE_CASES__;
const BUILDING_BLOCKS = __BUILDING_BLOCKS__;
const OPERATING_MODES = __OPERATING_MODES__;

function populateSelect(id, values) {
  const sel = document.getElementById(id);
  values.forEach(v => {
    const opt = document.createElement("option");
    opt.value = v;
    opt.textContent = v;
    sel.appendChild(opt);
  });
}

function render() {
  const uc = document.getElementById("filter-uc").value;
  const bb = document.getElementById("filter-bb").value;
  const om = document.getElementById("filter-om").value;

  const filtered = DATA.filter(d =>
    (uc === "all" || d.use_case === uc) &&
    (bb === "all" || d.building_block === bb) &&
    (om === "all" || d.operating_mode === om)
  );

  const container = document.getElementById("tables");

  if (filtered.length === 0) {
    container.innerHTML = '<div class="no-results">No results match the selected filters.</div>';
    return;
  }

  container.innerHTML = filtered.map(d => `
    <div class="report-card export-target">
      <div class="card-header">
        <div class="tag"><span class="tag-label">Use Case</span>
          <span class="tag-value tag-uc">${d.use_case}</span></div>
        <div class="tag"><span class="tag-label">Building Block</span>
          <span class="tag-value tag-bb">${d.building_block}</span></div>
        <div class="tag"><span class="tag-label">Operating Mode</span>
          <span class="tag-value tag-om">${d.operating_mode}</span></div>
        <div class="tag"><span class="tag-label">Util. Threshold</span>
          <span class="tag-value tag-scope">${d.threshold}</span></div>
      </div>
      <div style="display:flex;justify-content:flex-end;padding:8px 16px;background:#f8fafc;border-bottom:1px solid #e5e7eb;">
        <button class="export-btn" onclick="exportTable(this, 'summary_table.png')">⬇ Export PNG</button>
      </div>
      <div class="table-wrap">
        <table>
          <thead>
            <tr>
              <th class="metric-header">Metric</th>
              ${d.volumes.map(v => `<th class="vol-header">
                <div style="color:#94a3b8;font-size:10px;font-weight:600;text-transform:uppercase;">Volume</div>
                <div style="font-size:15px;margin-top:2px">${v}</div>
              </th>`).join("")}
            </tr>
          </thead>
          <tbody>
            ${d.rows.map(row => `
              <tr>
                <td class="row-label">${row.label}</td>
                ${row.cells.map(cell => `<td class="cell-${cell.state}">${cell.text}</td>`).join("")}
              </tr>
            `).join("")}
          </tbody>
        </table>
      </div>
      <div class="legend">
        <div class="legend-item"><div class="legend-dot" style="background:#d1fae5;border:1.5px solid #10b981"></div>Within threshold</div>
        <div class="legend-item"><div class="legend-dot" style="background:#fee2e2;border:1.5px solid #ef4444"></div>Exceeds threshold</div>
        <div class="legend-item"><div class="legend-dot" style="background:#f8fafc;border:1.5px solid #94a3b8"></div>Informational (no threshold)</div>
      </div>
    </div>
  `).join("");
}

populateSelect("filter-uc", USE_CASES);
populateSelect("filter-bb", BUILDING_BLOCKS);
populateSelect("filter-om", OPERATING_MODES);
render();
</script>"""


def export_summary_tables_html(
    df: pd.DataFrame,
    run_id: str,
    *,
    thresholds_by_operating_mode: Mapping[str, float] | None = None,
    default_utilisation_threshold: float = 0.7,
    output_path: str | Path = "summary_tables.html",
) -> None:
    """Export an interactive HTML report with filterable summary tables.

    Parameters
    ----------
    df:
        DataFrame with columns: use_case, building_block, operating_mode,
        volume, q2, q5, q10, q90, utilisation_theoretical, utilization_median.
    run_id:
        Run identifier shown in the page title.
    thresholds_by_operating_mode:
        Optional dict mapping operating_mode → utilisation threshold.
    default_utilisation_threshold:
        Fallback threshold when the operating mode is not in the dict above.
    output_path:
        Destination path for the HTML file.
    """
    records = []
    for _, group_df in df.groupby(["use_case", "building_block", "operating_mode"]):
        group_df = group_df.sort_values("volume")
        rec = group_df.iloc[0]
        operating_mode = rec["operating_mode"]
        threshold = resolve_threshold(
            operating_mode, thresholds_by_operating_mode, default_utilisation_threshold
        )

        rows = []
        for row_conf in ROW_CONFIG:
            if row_conf["key"] not in group_df.columns:
                continue
            cells = []
            for _, r in group_df.iterrows():
                val = r[row_conf["key"]]
                cells.append(
                    {
                        "text": format_value(row_conf, val),
                        "state": cell_state(row_conf, val, threshold),
                    }
                )
            rows.append({"label": row_conf["label"], "cells": cells})

        records.append(
            {
                "use_case": rec["use_case"],
                "building_block": rec["building_block"],
                "operating_mode": operating_mode,
                "threshold": f"{threshold:.0%}",
                "volumes": group_df["volume"].tolist(),
                "rows": rows,
            }
        )

    script = (
        _SCRIPT_TEMPLATE
        .replace("__DATA__", json.dumps(records, ensure_ascii=False))
        .replace("__USE_CASES__", json.dumps(sorted(df["use_case"].unique().tolist())))
        .replace("__BUILDING_BLOCKS__", json.dumps(sorted(df["building_block"].unique().tolist())))
        .replace("__OPERATING_MODES__", json.dumps(sorted(df["operating_mode"].unique().tolist())))
    )

    html = render_page(
        f"RailSim — {run_id} — Delay & Utilisation Summary",
        "One table per (use case, building block, operating mode) combination",
        _FILTERS_HTML,
        extra_css=_EXTRA_CSS,
        extra_scripts=script,
    )
    write_report(html, output_path, "summary_tables.html")
