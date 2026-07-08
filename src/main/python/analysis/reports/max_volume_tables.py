"""
analysis/reports/max_volume_tables.py
=======================================
Export an interactive HTML report showing the maximum accepted volume
per (operating_mode, building_block), one table per use case.

"Max accepted volume" = the highest volume of the *contiguous* accepted run
starting at the lowest tested volume. A pass that reappears above a failure
(non-monotonic noise) does not count — degradation is assumed monotonic, so
the first failure caps the result.
"""

from __future__ import annotations

from collections.abc import Mapping
from pathlib import Path

import pandas as pd

from analysis.reports.common import render_page, resolve_threshold, write_report

UTILISATION_KPIS = {"utilisation_theoretical", "utilization_median"}

# Cell styles: interior max (grey), accepted at highest tested volume (amber —
# the true max may be higher, test more), nothing accepted (red).
_STYLE_INTERIOR = ("#f1f5f9", "#475569")
_STYLE_CENSORED = ("#fef3c7", "#92400e")
_STYLE_NONE = ("#fee2e2", "#991b1b")


def max_accepted_volume(group: pd.DataFrame, kpi: str, threshold: float) -> float | None:
    """Highest volume of the contiguous accepted run from the lowest tested volume.

    Walks volumes in ascending order and stops at the first failure (NaN counts
    as failure). Returns None when the lowest tested volume already fails.
    """
    ordered = group.sort_values("volume")
    max_vol = None
    for _, row in ordered.iterrows():
        value = row[kpi]
        if pd.isna(value) or value > threshold:
            break
        max_vol = row["volume"]
    return max_vol


_FILTER_SCRIPT = """
<script>
function applyFilters() {
  const uc = document.getElementById("filter-uc").value;
  const blocks = document.querySelectorAll(".report-card");
  let visible = 0;
  blocks.forEach(b => {
    const match = uc === "all" || b.querySelector(".tag-uc").textContent.trim() === uc;
    b.style.display = match ? "" : "none";
    if (match) visible++;
  });
  const container = document.getElementById("tables");
  const existing = container.querySelector(".no-results");
  if (visible === 0) {
    if (!existing) {
      const div = document.createElement("div");
      div.className = "no-results";
      div.textContent = "No results match the selected filters.";
      container.appendChild(div);
    }
  } else if (existing) existing.remove();
}
</script>"""


def export_max_volume_tables_html(
    df: pd.DataFrame,
    run_id: str,
    *,
    kpi: str = "q5",
    threshold: float = 5.0,
    thresholds_by_operating_mode: Mapping[str, float] | None = None,
    default_utilisation_threshold: float = 0.7,
    output_path: str | Path = "max_volume_tables.html",
) -> None:
    """Export an HTML report with the maximum accepted volume per scenario.

    Parameters
    ----------
    df:
        DataFrame with columns: use_case, building_block, operating_mode, volume, {kpi}.
    run_id:
        Run identifier shown in the page title.
    kpi:
        KPI column to evaluate (default: "q5").
    threshold:
        Threshold for delay-based KPIs (default: 5.0 s).
    thresholds_by_operating_mode:
        Optional dict mapping operating_mode → utilisation threshold.
        Only used when *kpi* is a utilisation column.
    default_utilisation_threshold:
        Fallback utilisation threshold (default: 0.7).
    output_path:
        Destination path for the HTML file.
    """

    def _get_threshold(om: str) -> float:
        if kpi in UTILISATION_KPIS:
            return resolve_threshold(
                om, thresholds_by_operating_mode, default_utilisation_threshold
            )
        return threshold

    use_cases = sorted(df["use_case"].unique())
    sections = []

    for uc in use_cases:
        uc_df = df[df["use_case"] == uc]
        building_blocks = sorted(uc_df["building_block"].unique())
        operating_modes = sorted(uc_df["operating_mode"].unique())

        rows_html = ""
        for om in operating_modes:
            thr = _get_threshold(om)
            cells_html = ""
            for bb in building_blocks:
                subset = uc_df[
                    (uc_df["operating_mode"] == om) & (uc_df["building_block"] == bb)
                ]
                if subset.empty:
                    cells_html += """
                    <td style="background:#f1f5f9;color:#94a3b8;text-align:center;
                               padding:12px 16px;border:1px solid #e5e7eb;
                               font-size:13px;font-style:italic;">—</td>"""
                else:
                    max_vol = max_accepted_volume(subset, kpi, thr)
                    if max_vol is None:
                        (bg, text), value = _STYLE_NONE, "None"
                    else:
                        is_censored = max_vol == subset["volume"].max()
                        (bg, text) = _STYLE_CENSORED if is_censored else _STYLE_INTERIOR
                        value = str(int(max_vol))

                    cells_html += f"""
                    <td style="background:{bg};color:{text};text-align:center;
                               padding:12px 16px;border:1px solid #e5e7eb;
                               font-size:15px;font-weight:700;font-family:monospace;">
                      {value}
                    </td>"""

            rows_html += f"""
            <tr>
              <td style="background:#f8fafc;color:#334155;padding:10px 16px;
                         border:1px solid #e5e7eb;font-size:13px;font-weight:600;
                         white-space:nowrap;">
                {om}
                <span style="font-size:11px;color:#94a3b8;font-weight:400;margin-left:6px;">
                  (≤ {thr})
                </span>
              </td>
              {cells_html}
            </tr>"""

        header_cells = "".join(
            f"""
            <th style="background:#1e293b;color:white;text-align:center;padding:10px 16px;
                       border:1px solid #2d3f55;font-size:12px;font-weight:700;
                       min-width:110px;">{bb}</th>"""
            for bb in building_blocks
        )

        sections.append(
            f"""
    <div class="report-card export-target">
      <div class="card-header">
        <div class="tag"><span class="tag-label">Use Case</span>
          <span class="tag-value tag-uc">{uc}</span></div>
        <div class="tag"><span class="tag-label">Metric</span>
          <span class="tag-value tag-scope">Max volume where {kpi} ≤ {threshold}</span></div>
        <button class="export-btn" onclick="exportTable(this, 'max_volume_table.png')"
          style="margin-left:auto;background:transparent;color:white;border-color:#475569;">
          ⬇ Export PNG
        </button>
      </div>
      <div style="overflow-x:auto;">
        <table style="width:100%;border-collapse:collapse;">
          <thead>
            <tr>
              <th style="background:#1e293b;color:#94a3b8;text-align:left;padding:10px 16px;
                         border:1px solid #2d3f55;font-size:11px;font-weight:700;
                         text-transform:uppercase;letter-spacing:0.07em;white-space:nowrap;">
                Mode \\ Block
              </th>
              {header_cells}
            </tr>
          </thead>
          <tbody>{rows_html}</tbody>
        </table>
      </div>
      <div class="legend">
        <div class="legend-item">
          <div class="legend-dot" style="background:{_STYLE_INTERIOR[0]};border:1.5px solid #94a3b8;"></div>
          Max accepted volume (a higher tested volume fails)
        </div>
        <div class="legend-item">
          <div class="legend-dot" style="background:{_STYLE_CENSORED[0]};border:1.5px solid #d97706;"></div>
          Accepted up to the highest tested volume — true max may be higher
        </div>
        <div class="legend-item">
          <div class="legend-dot" style="background:{_STYLE_NONE[0]};border:1.5px solid #ef4444;"></div>
          No volume accepted (lowest tested volume already fails)
        </div>
      </div>
    </div>"""
        )

    all_sections = "\n".join(sections)

    body = f"""
<div class="filters">
  <div class="filter-group">
    <label>Use Case</label>
    <select id="filter-uc" onchange="applyFilters()">
      <option value="all">All</option>
      {"".join(f'<option value="{v}">{v}</option>' for v in use_cases)}
    </select>
  </div>
</div>

<div class="report-sections" id="tables">
{all_sections}
</div>"""

    html = render_page(
        f"RailSim — {run_id} — Max Accepted Volume",
        f"Maximum contiguous volume where <strong>{kpi} ≤ {threshold}</strong>, "
        "per operating mode and building block",
        body,
        extra_scripts=_FILTER_SCRIPT,
    )
    write_report(html, output_path, f"max_volume_tables_{kpi}.html")
