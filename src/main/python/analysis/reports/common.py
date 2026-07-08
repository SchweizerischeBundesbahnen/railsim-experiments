"""
analysis/reports/common.py
==========================
Shared building blocks for the HTML report exporters: KPI definitions,
threshold resolution, page shell (CSS + export-to-PNG script).

The KPI definitions live here only — summary tables and confusion matrix both
consume them, so a KPI change is a single edit.
"""

from __future__ import annotations

from collections.abc import Mapping
from pathlib import Path

import pandas as pd

# Tolerance for "delay = 0" checks: quantiles are computed on divided floats,
# so exact equality would flicker on numerical noise.
EPS = 1e-9


def fmt_seconds(v: float) -> str:
    return f"{v:.1f}" if pd.notna(v) else "—"


def fmt_pct(v: float) -> str:
    return f"{v * 100:.1f}%" if pd.notna(v) else "—"


# ── KPI definitions ────────────────────────────────────────────────────────────
# Delay KPIs: green condition is fixed (independent of the utilisation threshold).
# Utilisation KPIs: green when value <= per-operating-mode threshold
#                   (marked with uses_threshold=True).
# Info rows: displayed without a green/red judgement (is_green=None).

DELAY_KPI_ROWS = [
    {
        "key": "q2",
        "label": "q2d0 — Delay 2nd pct = 0 (s)",
        "is_green": lambda v: v <= EPS,
    },
    {
        "key": "q2",
        "label": "q2d2 — Delay 2nd pct ≤ 2 (s)",
        "is_green": lambda v: v <= 2,
    },
    {
        "key": "q5",
        "label": "q5d5 — Delay 5th pct ≤ 5 (s)",
        "is_green": lambda v: v <= 5,
    },
    {
        "key": "q10",
        "label": "q10d5 — Delay 10th pct ≤ 5 (s)",
        "is_green": lambda v: v <= 5,
    },
]

INFO_ROWS = [
    {
        "key": "q90",
        "label": "q90 — Delay 90th pct (s)",
        "is_green": None,
    },
]

UTILISATION_ROWS = [
    {
        "key": "utilisation_theoretical",
        "label": "Utilisation théorique",
        "uses_threshold": True,
    },
    {
        "key": "utilization_median",
        "label": "Utilisation médiane",
        "uses_threshold": True,
    },
]


def resolve_threshold(
    operating_mode: str,
    thresholds_by_operating_mode: Mapping[str, float] | None,
    default: float,
) -> float:
    """Utilisation threshold for one operating mode, falling back to default."""
    if thresholds_by_operating_mode and operating_mode in thresholds_by_operating_mode:
        return thresholds_by_operating_mode[operating_mode]
    return default


def cell_state(row_spec: dict, value: float, threshold: float) -> str:
    """Evaluate one KPI cell: 'green', 'red' or 'neutral' (info rows)."""
    if row_spec.get("is_green", "sentinel") is None and not row_spec.get("uses_threshold"):
        return "neutral"
    if pd.isna(value):
        return "red"
    if row_spec.get("uses_threshold"):
        return "green" if value <= threshold else "red"
    return "green" if row_spec["is_green"](value) else "red"


def format_value(row_spec: dict, value: float) -> str:
    """Format one KPI value: utilisation rows as %, delay rows as seconds."""
    if row_spec.get("uses_threshold"):
        return fmt_pct(value)
    return fmt_seconds(value)


# ── Page shell ─────────────────────────────────────────────────────────────────

PAGE_CSS = """
  * { box-sizing: border-box; margin: 0; padding: 0; }
  body { font-family: 'Segoe UI', sans-serif; background: #f1f5f9; color: #0f172a; padding: 32px 24px; }
  h1 { font-size: 22px; font-weight: 700; margin-bottom: 6px; }
  .subtitle { color: #64748b; font-size: 14px; margin-bottom: 24px; }

  .filters { display: flex; gap: 16px; flex-wrap: wrap; margin-bottom: 28px; }
  .filter-group { display: flex; flex-direction: column; gap: 4px; }
  .filter-group label { font-size: 11px; font-weight: 700; text-transform: uppercase;
    letter-spacing: 0.07em; color: #64748b; }
  .filter-group select { padding: 8px 12px; border: 1px solid #cbd5e1; border-radius: 8px;
    font-size: 13px; background: white; color: #0f172a; cursor: pointer; min-width: 160px; }
  .filter-group select:focus { outline: none; border-color: #6366f1;
    box-shadow: 0 0 0 3px #6366f133; }
  .filter-group input[type=checkbox] { cursor: pointer; width: 15px; height: 15px; }
  .checkbox-label { display: flex; align-items: center; gap: 8px; font-size: 13px;
    color: #334155; cursor: pointer; padding: 8px 0; }

  .report-sections { display: flex; flex-direction: column; gap: 28px; }
  .report-card { background: white; border-radius: 12px; overflow: hidden;
    box-shadow: 0 1px 3px rgba(0,0,0,0.08), 0 4px 16px rgba(0,0,0,0.06);
    border: 1px solid #e5e7eb; }
  .card-header { background: #1e293b; padding: 14px 20px; display: flex; gap: 12px;
    align-items: center; flex-wrap: wrap; }
  .card-body { padding: 20px; display: flex; gap: 28px; flex-wrap: wrap; }

  .tag { display: flex; align-items: center; gap: 6px; }
  .tag-label { color: #94a3b8; font-size: 11px; font-weight: 600;
    letter-spacing: 0.06em; text-transform: uppercase; }
  .tag-value { border-radius: 6px; padding: 2px 10px; font-size: 13px; font-weight: 700; }
  .tag-uc    { background: #6366f122; color: #818cf8; border: 1px solid #6366f144; }
  .tag-bb    { background: #0ea5e922; color: #38bdf8; border: 1px solid #0ea5e944; }
  .tag-om    { background: #f59e0b22; color: #fbbf24; border: 1px solid #f59e0b44; }
  .tag-scope { background: #10b98122; color: #34d399; border: 1px solid #10b98144; }

  .legend { display: flex; gap: 16px; flex-wrap: wrap; padding: 10px 16px;
    background: #f8fafc; border-top: 1px solid #e5e7eb; }
  .legend-item { display: flex; align-items: center; gap: 7px; font-size: 12px; color: #475569; }
  .legend-dot { width: 14px; height: 14px; border-radius: 3px; }

  .export-btn { font-size: 11px; font-weight: 600; padding: 5px 12px; border-radius: 6px;
    border: 1px solid #cbd5e1; background: #f8fafc; color: #334155; cursor: pointer; }

  .no-results { text-align: center; padding: 48px; color: #94a3b8; font-size: 15px; }
"""

# Requires internet access; without it the report still renders, only the
# PNG export button is dead.
_HTML2CANVAS_TAG = (
    '<script src="https://cdnjs.cloudflare.com/ajax/libs/html2canvas/1.4.1/'
    'html2canvas.min.js"></script>'
)

_EXPORT_SCRIPT = """
<script>
function exportTable(btn, filename) {
  const container = btn.closest(".export-target");
  html2canvas(container, { backgroundColor: "#ffffff", scale: 2 }).then(canvas => {
    const link = document.createElement("a");
    link.download = filename || "table.png";
    link.href = canvas.toDataURL("image/png");
    link.click();
  });
}
</script>"""


def render_page(
    title: str,
    subtitle: str,
    body: str,
    *,
    extra_css: str = "",
    extra_scripts: str = "",
) -> str:
    """Wrap report body HTML in the shared page shell."""
    return f"""<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8"/>
<meta name="viewport" content="width=device-width, initial-scale=1.0"/>
<title>{title}</title>
<style>{PAGE_CSS}{extra_css}</style>
</head>
<body>

<h1>{title}</h1>
<p class="subtitle">{subtitle}</p>

{body}

{_HTML2CANVAS_TAG}{_EXPORT_SCRIPT}{extra_scripts}
</body>
</html>"""


def write_report(html: str, output_path: str | Path, report_name: str) -> None:
    Path(output_path).write_text(html, encoding="utf-8")
    print(f"  → {report_name} saved to {output_path}")
