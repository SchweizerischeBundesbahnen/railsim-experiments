"""
analysis/reports/confusion_matrix.py
======================================
Export an interactive HTML confusion matrix report.

Semantics: the theoretical utilisation is the *prediction*, the simulated
delay/utilisation KPI is the *observation*. For each scenario row:

    TP — theory says OK,      simulation says OK      (agreement)
    FP — theory says OK,      simulation says not OK  (theory too optimistic)
    FN — theory says not OK,  simulation says OK      (theory too pessimistic)
    TN — theory says not OK,  simulation says not OK  (agreement)

Agreement cells are green, disagreement cells are red — the legend matches.
One section per use case (aggregated) and one per (use_case, building_block,
operating_mode) combination.

KPI definitions live in analysis/reports/common.py.
"""

from __future__ import annotations

from collections.abc import Mapping
from pathlib import Path

import pandas as pd

from analysis.reports.common import (
    DELAY_KPI_ROWS,
    UTILISATION_ROWS,
    cell_state,
    render_page,
    resolve_threshold,
    write_report,
)

REF_KEY = "utilisation_theoretical"
REF_LABEL = "Utilisation théorique"

# KPIs compared against the theoretical utilisation reference:
# the four delay KPIs plus the simulated median utilisation.
KPI_CONFIG = DELAY_KPI_ROWS + [
    row for row in UTILISATION_ROWS if row["key"] == "utilization_median"
]


# ── Confusion counts ───────────────────────────────────────────────────────────


def _confusion_data(df: pd.DataFrame, kpi: dict, threshold: float = 0.7) -> dict:
    """TP / FP / FN / TN counts for one KPI vs the theoretical prediction."""
    ref_ok = df[REF_KEY].apply(lambda v: pd.notna(v) and v <= threshold)
    kpi_ok = df[kpi["key"]].apply(lambda v: cell_state(kpi, v, threshold) == "green")

    tp = int((ref_ok & kpi_ok).sum())
    fp = int((ref_ok & ~kpi_ok).sum())
    fn = int((~ref_ok & kpi_ok).sum())
    tn = int((~ref_ok & ~kpi_ok).sum())
    total = tp + fp + fn + tn
    pct = lambda n: f"{100 * n / total:.1f}%" if total > 0 else "—"
    return {
        "tp": tp, "fp": fp, "fn": fn, "tn": tn,
        "tp_pct": pct(tp), "fp_pct": pct(fp),
        "fn_pct": pct(fn), "tn_pct": pct(tn),
        "total": total,
    }


def _aggregate_confusion_data(
    df: pd.DataFrame,
    kpi: dict,
    get_threshold,
) -> dict:
    """Sum TP/FP/FN/TN across operating modes, each evaluated with its own threshold."""
    tp = fp = fn = tn = 0
    for om, grp in df.groupby("operating_mode"):
        t = get_threshold(om)
        cm = _confusion_data(grp, kpi, t)
        tp += cm["tp"]
        fp += cm["fp"]
        fn += cm["fn"]
        tn += cm["tn"]
    total = tp + fp + fn + tn
    pct = lambda n: f"{100 * n / total:.1f}%" if total > 0 else "—"
    return {
        "tp": tp, "fp": fp, "fn": fn, "tn": tn,
        "tp_pct": pct(tp), "fp_pct": pct(fp),
        "fn_pct": pct(fn), "tn_pct": pct(tn),
        "total": total,
    }


# ── HTML rendering ─────────────────────────────────────────────────────────────

_GREEN_BG, _GREEN_TXT = "#d1fae5", "#065f46"
_RED_BG, _RED_TXT = "#fee2e2", "#991b1b"


def _matrix_html(cm: dict, kpi_label: str, threshold: float | str = 0.7) -> str:
    """Render one confusion matrix as an HTML snippet.

    Rows = theoretical prediction (✓/✗), columns = simulated KPI (✓/✗).
    """
    threshold_label = f"{threshold:.0%}" if isinstance(threshold, float) else str(threshold)

    def cell(count, pct, bg, text_color, sublabel):
        return f"""
        <td style="background:{bg};color:{text_color};padding:14px 18px;text-align:center;
                   border:1px solid #e5e7eb;min-width:130px;vertical-align:top;">
          <div style="font-size:11px;font-weight:700;text-transform:uppercase;
                      letter-spacing:0.07em;opacity:0.7;margin-bottom:4px;">{sublabel}</div>
          <div style="font-size:22px;font-weight:700;font-family:monospace;">{count}</div>
          <div style="font-size:12px;margin-top:3px;opacity:0.8;">{pct}</div>
        </td>"""

    def row_label(text, color):
        return f"""
              <td style="background:#f8fafc;border:1px solid #e5e7eb;padding:8px 14px;
                         font-size:11px;color:{color};font-weight:700;text-transform:uppercase;
                         letter-spacing:0.07em;white-space:nowrap;">{text}</td>"""

    return f"""
    <div class="export-target" style="margin-bottom:20px;">
      <div style="display:flex;align-items:center;justify-content:space-between;margin-bottom:8px;">
        <div style="font-size:13px;font-weight:700;color:#334155;">
          vs <span style="color:#6366f1">{kpi_label}</span>
          <span style="font-size:11px;color:#94a3b8;font-weight:400;margin-left:8px;">
            threshold = {threshold_label}
          </span>
        </div>
        <button class="export-btn" onclick="exportTable(this, 'confusion_matrix.png')">
          ⬇ Export PNG
        </button>
      </div>
      <div style="overflow-x:auto;">
        <table style="border-collapse:collapse;font-family:'Segoe UI',sans-serif;">
          <thead>
            <tr>
              <th style="background:#f8fafc;border:1px solid #e5e7eb;padding:8px 14px;
                         font-size:11px;color:#64748b;text-transform:uppercase;letter-spacing:0.07em;">
                Prédit \\ Observé
              </th>
              <th style="background:#f8fafc;border:1px solid #e5e7eb;padding:8px 14px;
                         font-size:11px;color:#065f46;text-transform:uppercase;letter-spacing:0.07em;">
                {kpi_label} ✓
              </th>
              <th style="background:#f8fafc;border:1px solid #e5e7eb;padding:8px 14px;
                         font-size:11px;color:#991b1b;text-transform:uppercase;letter-spacing:0.07em;">
                {kpi_label} ✗
              </th>
            </tr>
          </thead>
          <tbody>
            <tr>
              {row_label(f"{REF_LABEL} ✓", "#065f46")}
              {cell(cm['tp'], cm['tp_pct'], _GREEN_BG, _GREEN_TXT, 'True positive — agree')}
              {cell(cm['fp'], cm['fp_pct'], _RED_BG, _RED_TXT, 'False positive — theory optimistic')}
            </tr>
            <tr>
              {row_label(f"{REF_LABEL} ✗", "#991b1b")}
              {cell(cm['fn'], cm['fn_pct'], _RED_BG, _RED_TXT, 'False negative — theory pessimistic')}
              {cell(cm['tn'], cm['tn_pct'], _GREEN_BG, _GREEN_TXT, 'True negative — agree')}
            </tr>
          </tbody>
        </table>
      </div>
    </div>"""


_FILTER_SCRIPT = """
<script>
function applyFilters() {
  const uc = document.getElementById("filter-uc").value;
  const bb = document.getElementById("filter-bb").value;
  const om = document.getElementById("filter-om").value;
  const showUcOnly   = document.getElementById("show-uc-only").checked;
  const showDetailed = document.getElementById("show-detailed").checked;

  const sections = document.querySelectorAll(".report-card");
  let visible = 0;

  sections.forEach(s => {
    const sUc = s.dataset.uc;
    const sBb = s.dataset.bb;
    const sOm = s.dataset.om;
    const isUcLevel = sBb === "__uc__";

    const ucMatch    = uc === "all" || sUc === uc;
    const bbMatch    = isUcLevel || bb === "all" || sBb === bb;
    const omMatch    = isUcLevel || om === "all" || sOm === om;
    const scopeMatch = isUcLevel ? showUcOnly : showDetailed;

    const show = ucMatch && bbMatch && omMatch && scopeMatch;
    s.style.display = show ? "" : "none";
    if (show) visible++;
  });

  const container = document.getElementById("sections");
  const existing = container.querySelector(".no-results");
  if (visible === 0) {
    if (!existing) {
      const div = document.createElement("div");
      div.className = "no-results";
      div.textContent = "No results match the selected filters.";
      container.appendChild(div);
    }
  } else if (existing) {
    existing.remove();
  }
}
</script>"""


# ── Public function ────────────────────────────────────────────────────────────


def export_confusion_matrix_html(
    df: pd.DataFrame,
    run_id: str,
    *,
    thresholds_by_operating_mode: Mapping[str, float] | None = None,
    default_utilisation_threshold: float = 0.7,
    output_path: str | Path = "confusion_matrix.html",
) -> None:
    """Export an interactive HTML confusion matrix report.

    Parameters
    ----------
    df:
        DataFrame with columns: use_case, building_block, operating_mode,
        q2, q5, q10, utilization_median, utilisation_theoretical.
    run_id:
        Run identifier shown in the page title.
    thresholds_by_operating_mode:
        Optional dict mapping operating_mode → utilisation threshold.
    default_utilisation_threshold:
        Fallback threshold when the operating mode is not in the dict above.
    output_path:
        Destination path for the HTML file.
    """

    def _get_threshold(om: str) -> float:
        return resolve_threshold(om, thresholds_by_operating_mode, default_utilisation_threshold)

    sections_html = []

    # Aggregated section per use case
    for uc, uc_df in df.groupby("use_case"):
        matrices = "".join(
            _matrix_html(
                _aggregate_confusion_data(uc_df, kpi, _get_threshold),
                kpi["label"],
                "varies",
            )
            for kpi in KPI_CONFIG
        )
        sections_html.append(
            f"""
        <div class="report-card" data-uc="{uc}" data-bb="__uc__" data-om="__uc__">
          <div class="card-header">
            <div class="tag"><span class="tag-label">Use Case</span>
              <span class="tag-value tag-uc">{uc}</span></div>
            <div class="tag"><span class="tag-label">Scope</span>
              <span class="tag-value tag-scope">All blocks &amp; modes</span></div>
          </div>
          <div class="card-body">{matrices}</div>
        </div>"""
        )

    # Detailed section per (use_case, building_block, operating_mode)
    for (uc, bb, om), grp in df.groupby(["use_case", "building_block", "operating_mode"]):
        threshold = _get_threshold(om)
        matrices = "".join(
            _matrix_html(_confusion_data(grp, kpi, threshold), kpi["label"], threshold)
            for kpi in KPI_CONFIG
        )
        sections_html.append(
            f"""
        <div class="report-card" data-uc="{uc}" data-bb="{bb}" data-om="{om}">
          <div class="card-header">
            <div class="tag"><span class="tag-label">Use Case</span>
              <span class="tag-value tag-uc">{uc}</span></div>
            <div class="tag"><span class="tag-label">Building Block</span>
              <span class="tag-value tag-bb">{bb}</span></div>
            <div class="tag"><span class="tag-label">Operating Mode</span>
              <span class="tag-value tag-om">{om}</span></div>
            <div class="tag"><span class="tag-label">Threshold</span>
              <span class="tag-value tag-scope">{threshold:.0%}</span></div>
          </div>
          <div class="card-body">{matrices}</div>
        </div>"""
        )

    use_cases = sorted(df["use_case"].unique().tolist())
    building_blocks = sorted(df["building_block"].unique().tolist())
    operating_modes = sorted(df["operating_mode"].unique().tolist())
    all_sections = "\n".join(sections_html)

    body = f"""
<div class="filters">
  <div class="filter-group">
    <label>Use Case</label>
    <select id="filter-uc" onchange="applyFilters()">
      <option value="all">All</option>
      {"".join(f'<option value="{v}">{v}</option>' for v in use_cases)}
    </select>
  </div>
  <div class="filter-group">
    <label>Building Block</label>
    <select id="filter-bb" onchange="applyFilters()">
      <option value="all">All</option>
      {"".join(f'<option value="{v}">{v}</option>' for v in building_blocks)}
    </select>
  </div>
  <div class="filter-group">
    <label>Operating Mode</label>
    <select id="filter-om" onchange="applyFilters()">
      <option value="all">All</option>
      {"".join(f'<option value="{v}">{v}</option>' for v in operating_modes)}
    </select>
  </div>
  <div class="filter-group">
    <label>Scope</label>
    <label class="checkbox-label">
      <input type="checkbox" id="show-uc-only" onchange="applyFilters()" checked>
      Show per use case (aggregated)
    </label>
    <label class="checkbox-label">
      <input type="checkbox" id="show-detailed" onchange="applyFilters()" checked>
      Show per use case / block / mode
    </label>
  </div>
</div>

<div class="legend" style="border:1px solid #e5e7eb;border-radius:8px;margin-bottom:24px;">
  <div class="legend-item"><div class="legend-dot" style="background:{_GREEN_BG};border:1.5px solid #10b981"></div>Theory and simulation agree (TP / TN)</div>
  <div class="legend-item"><div class="legend-dot" style="background:{_RED_BG};border:1.5px solid #ef4444"></div>Theory and simulation disagree (FP: theory optimistic, FN: theory pessimistic)</div>
</div>

<div class="report-sections" id="sections">
{all_sections}
</div>"""

    html = render_page(
        f"RailSim — {run_id} — Confusion Matrices",
        f"<strong>{REF_LABEL}</strong> (prediction) vs each simulated KPI (observation) "
        "— threshold varies per operating mode",
        body,
        extra_scripts=_FILTER_SCRIPT,
    )
    write_report(html, output_path, "confusion_matrix.html")
