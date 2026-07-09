# RailSim Analysis Pipeline

Python analysis pipeline for RailSim simulation outputs.
Reads a run's output CSV and operational plans, computes theoretical
utilisation and delay quantiles, and exports three interactive HTML reports.

---

## Quick start

```bash
cd src/main/python

# One-time environment setup (uses pinned versions from pyproject.toml)
uv venv && uv pip install -e ".[dev]"

# Run the pipeline on the run configured in analysis/config.py …
python run_analysis.py

# … or point it at another run without editing config.py:
python run_analysis.py --run-id output_20260409_it6_uc3_period3600_n1000 \
                       --filer /Volumes/SAM.A13783/04_projects/42_gzb_railsim
```

Three HTML reports are written to the run folder:

| Report | Content |
|--------|---------|
| `summary_tables.html` | KPI status (green / red) per use case, building block, operating mode and volume. Includes q90 as an informational (uncoloured) row. |
| `confusion_matrix.html` | Theoretical utilisation (prediction) vs simulated KPIs (observation). Green = both agree, red = disagreement (FP = theory optimistic, FN = theory pessimistic). |
| `max_volume_tables_q5.html` | Maximum *contiguous* volume satisfying q5 ≤ 5 s per scenario — a pass that reappears above a failure does not count. Amber cells = accepted up to the highest tested volume (true max may be higher). |

---

## Folder structure

```
src/main/python/
│
├── run_analysis.py              ← Entry point (supports --run-id / --filer overrides)
│
├── analysis/                    ← All analysis code lives here
│   ├── config.py                ← Configuration (paths, capacities, thresholds)
│   ├── pipeline.py              ← Orchestrates the pipeline steps
│   ├── reports/                 ← HTML report generators
│   │   ├── common.py            ← Shared KPI definitions + page shell (edit KPIs HERE)
│   │   ├── summary_tables.py
│   │   ├── confusion_matrix.py
│   │   └── max_volume_tables.py
│   ├── zugfolgezeit/            ← Theoretical utilisation from operational plans
│   │   └── gzb_theoretical_utilisation.py
│   └── delay_quantiles/         ← Delay quantile computation from summary CSV
│       └── gzb_delay_quantiles.py
│
├── tests/                       ← pytest suite (synthetic run-folder fixture)
│
├── notebooks/
│   └── run_python_analysis_summary_runs.ipynb   ← Interactive pipeline trace
│
└── pyproject.toml               ← Pinned dependencies + dev tools
```

---

## Configuration (`analysis/config.py`)

All standing parameters live in one file. The most common edits:

```python
# Which run to analyse (both overridable via CLI flags, see above)
FILER = Path(r"/Volumes/SAM.A13783/04_projects/42_gzb_railsim")
RUN_ID = "output_20260409_it6_uc3_period3600_n1000"

# Normalised track capacity per building block (1 = single track, 2 = double, …)
CAPACITY_BY_BUILDING_BLOCK = {"uc0_bb1": 1, "uc1_bb2": 2, ...}

# Utilisation thresholds per operating mode (used to colour-code report cells)
THRESHOLDS_BY_OPERATING_MODE = {"express_pass": 0.70, "metro_balanced": 0.70, ...}
```

The simulation **period is not configured** — it is read per use case from each
operational plan JSON (`volumes.period`), so runs mixing 1800 s and 3600 s
periods are normalised correctly.

`HEADWAY_OVERRIDES` are validated against the plan: an override referencing an
unknown product or flow raises instead of being silently ignored.

---

## Pipeline steps (`analysis/pipeline.py`)

```
[1] read_periods_by_use_case()  Reads volumes.period from each plan JSON
                                 → {"uc_0": 1800, "uc_3": 3600, …}

[2] compute_theoretical()       Reads operational_plan.json + transit schedules
                                 → df_theoretical (incl. period_s,
                                   utilisation_theoretical)

[3] compute_delay_quantiles()   Reads output_run_summary.csv, normalises with
                                 the per-use-case period
                                 → df_q: q0, q2, q5, q10, q50, q90, q100,
                                   utilization_mean, utilization_median

[4] merge_all()                 Inner-join on (use_case, building_block,
                                 operating_mode, volume). Prints join coverage,
                                 lists unmatched keys, raises if empty.

[5] export reports              summary_tables.html
                                 confusion_matrix.html
                                 max_volume_tables_q5.html
```

KPI definitions (q2d0, q2d2, q5d5, q10d5, utilisation rows) live once in
[analysis/reports/common.py](analysis/reports/common.py) and are shared by the
summary tables and the confusion matrix.

---

## Notebook

Open [notebooks/run_python_analysis_summary_runs.ipynb](notebooks/run_python_analysis_summary_runs.ipynb)
to run the same pipeline interactively and explore scatter plots comparing
theoretical vs actual utilisation.

The notebook is **exploration-only**: it computes and plots but never writes
the HTML reports — exporting is the CLI's job (`python run_analysis.py`).
It imports from the `analysis/` package, so it always stays in sync with the
CLI.

```python
# Override the run from inside the notebook without editing config.py:
run_id = "output_20260224_it5_n1000"
OUTPUT_ROOT = config.FILER / run_id
```

---

## Expected run folder structure

```
<OUTPUT_ROOT>/                          e.g. output_20260223_it5_n100/
  output_run_summary.csv                ← required for delay quantiles
  <use_case>/                           e.g. uc_0/
    <name>_operational_plan.json        ← required (period, headways, mixes,
                                           patterns, modes, volume range)
    <building_block>/                   e.g. uc0_bb1/
      01_train_run_calculation/
        train_run_calculation.output_transitschedule.xml.gz
                                        ← required (dwell times per route)
```

The flow names used in the plan's pattern shares must match the transit route
ids (`<product>_<flow>_<suffix>`); any mismatch raises with the list of
unmatched (product, flow) pairs instead of silently dropping stop times.

---

## Tests

```bash
cd src/main/python
.venv/bin/python -m pytest
```

The suite builds a synthetic run folder (plan + transit schedule + summary CSV)
and covers the theoretical utilisation maths, per-use-case period
normalisation, merge diagnostics, the contiguous max-volume rule, and a full
end-to-end pipeline run.

## Keeping notebooks small

Notebook outputs are stripped by a pre-commit hook ([.pre-commit-config.yaml](../../../.pre-commit-config.yaml)
at the repo root). One-time setup:

```bash
pip install pre-commit && pre-commit install
```
