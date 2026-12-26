# Experiments: analysis

The thesis tables and charts of the evaluation (KPI-1 to KPI-4). The experiments themselves run with
[`testing/experiments/kpi.py`](../testing/experiments/README.md), which also describes their design; the
notebook here only reads the CSV files that script wrote.

```
experiments/
├─ notebooks/evaluation.ipynb   # one section per KPI: table, chart, room for the interpretation
├─ ltp_experiments/analysis.py  # what the notebook calls: shares with confidence intervals, efficiency, …
├─ tests/                       # tests of analysis.py
└─ data/raw/                    # raw k6 samples and API exports, if kept (gitignored, large)
```

The results are in [`testing/experiments/results/`](../testing/experiments/results). As long as an experiment has not run for
real, the notebook takes the dry run's file from `results/dry-run/` and prints a note above the table: those
numbers show that the analysis works, nothing more.

## Setup

```sh
cd experiments
python -m venv .venv
. .venv/bin/activate          # Windows: .venv\Scripts\activate
pip install -r requirements.txt
jupyter lab                                  # open notebooks/evaluation.ipynb, Run → Run All Cells
python -m unittest discover -s tests -t .    # the tests
```

Commit the notebook without its outputs (*Edit → Clear Outputs of All Cells*), so a change stays readable.

Run experiments only against the Demo Target (or other hosts you own).
