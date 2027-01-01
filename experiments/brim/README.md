# BRIM experiments

Experiments of the paper *BRIM: Memory-Budgeted, Fast and Plastic Model Trees for Data Stream Regression*
(`paper/brim_kdd.tex`, formatted for the KDD 2027 Research Track). BRIM (Budgeted Restructuring Incremental Model tree) is implemented in MOA as
`moa.classifiers.trees.BRIMRegressor` (module `moa/` of this repository, classes in
`moa/src/main/java/moa/classifiers/trees/BRIMRegressor.java` and `.../trees/brim_util/`). BRIM grew out of the initial
attempt to adapt the PLASTIC classifier to regression (variance reduction and E-BST observers), described in Section 3 of
the paper; `brim_util/` started as a copy of PLASTIC's `plastic_util/`. The results in `results/raw/` were produced
before the class was renamed from `PLASTICRegressor`.

## Layout

| Path | Content |
|---|---|
| `src/PrequentialBenchmark.java` | Prequential runner: accuracy, learner wall time and memory (SizeOf agent) of one run |
| `src/TraceBenchmark.java` | Traces memory and cumulative wall time along the stream (motivating experiment) |
| `src/LeafBenchmark.java` | Replays a run of BRIM and counts the leaves of its tree (small budgets) |
| `src/WindowedBenchmark.java` | Prequential runner that writes the errors of consecutive windows of 100 instances (and BRIM's drift counters) to a gzipped CSV, for the analysis of the accuracy after drifts; its windows add up to the final MAE and RMSE of `PrequentialBenchmark` |
| `scripts/env.sh` | Paths and JVM options (override with environment variables) |
| `scripts/build.sh` | Compiles MOA and the runners, writes `build/cp.txt` |
| `scripts/deploy.sh` | Copies MOA, its dependencies, the runners, scripts, configs and the given datasets to a server |
| `scripts/run.sh` | Runs all (dataset, method, seed) combinations sequentially, resumable |
| `scripts/run_main.sh`, `scripts/run_ablation.sh` | Main experiments and ablation study |
| `scripts/run_tuning.sh`, `scripts/tune_job.sh` | Hyperparameter tuning of BRIM and the baselines on the 10 streams of `configs/tuning_datasets.txt` (the ablation streams without hyperA) |
| `scripts/run_sensitivity.sh` | Sensitivity of the selected BRIM on hyperA, the one ablation stream that is not used for tuning: the selected configuration and the 14 configurations of its grid that differ from it in one hyperparameter, seeds 1–3, one run at a time (`results/raw/sensitivity_hyperA.csv`, not used by the selection); resumable |
| `scripts/run_all_single.sh` | Tuning, selection and main experiments in one unattended, resumable run (memory measured at the end of each stream) |
| `configs/tuning/*.tsv` | Tuning grids of BRIM (2,187 configurations), FIMT-DD (27), ORTO (18), AMRules (18) and SGT (18) |
| `analysis/select_baselines.py` | Selects the best configuration of BRIM and each baseline (average rank of adjusted R²), writes `configs/main_methods.tsv` and `configs/ablation_variants.tsv` |
| `analysis/tuning_tables.py` | Per tuning stream: adjusted R² and wall time, with ranks, of the most accurate, the fastest and the selected configuration of each method (`paper/tables/tuning_{best_r2,best_time,selected}.tex`, `results/summary/tuning_*.csv`) |
| `scripts/run_ensemble_tuning.sh`, `scripts/ensemble_tune_job.sh` | Tuning of the base learners (FIMT-DD, BRIM) inside OzaBag and SGBR on the 10 streams of `configs/ensemble_tuning_datasets.txt` |
| `configs/ensemble_tuning/*.tsv` | Ensemble tuning grids: OzaBag and SGBR × FIMT-DD (27 configurations) and BRIM (2,187) |
| `analysis/select_ensembles.py` | Selects the base learner of each ensemble, writes `configs/ensemble_methods.tsv` |
| `scripts/run_ensemble.sh` | Ensemble experiments (BRIM as a base learner) on the 16 streams |
| `SGBT.md` | SGBT classification experiment (BRIM as the base learner of SGBT; not in the paper): its runner, scripts, configs, results and run notes |
| `scripts/run_trace.sh` | Motivating experiment (initial attempt vs. QO vs. BRIM vs. FIMT-DD on FriedmanGra) |
| `scripts/run_leaves.sh` | Small budgets: size of a single leaf of BRIM and BRIM-fast, and most leaves of the tree with 100 KB, on the 16 streams, seeds 1–3, `PARALLEL` at a time (`results/raw/leaves.csv`, for `robustness.py`) |
| `scripts/run_windowed.sh` | Windowed runs of `configs/windowed_methods.tsv` (the tuned baselines, BRIM and its drift- and plasticity-related ablation variants) on the 16 streams, seeds 1–3, `PARALLEL` at a time (bash ≥ 4.3), one file per run in `results/raw/windowed/`; resumable |
| `configs/windowed_methods.tsv`, `configs/drift_positions.tsv` | Methods of the windowed runs; documented drift positions of FriedmanGra/Gsg/Lea (generator settings in the ARFF headers) and SUP2I/3A/3G (generation protocol of Sun et al., confirmed by the jumps of the attribute means) and hyperA (125K, 250K and 375K, from Gunasekara et al. 2025, confirmed by the error of every method) |
| `analysis/drift_recovery.py` | Accuracy after drifts (R² over the 2,000 and 10,000 instances after each drift, 18 drifts on 7 streams), worst windows (16 streams) and BRIM's detection delays, with ranks and Wilcoxon–Holm tests (`results/summary/drift_recovery_*.csv`, `paper/figures/drift_recovery.pdf`: one drift per mechanism, sized for one column) |
| `configs/main_methods.tsv`, `configs/ablation_variants.tsv` | Methods: `name<TAB>MOA learner CLI` |
| `configs/main_datasets.txt`, `configs/tuning_datasets.txt`, `configs/ablation_datasets.txt` | Datasets (ARFF names without extension) |
| `analysis/analyze.py` | Ranks, Friedman and Shaffer tests, 2-D CD diagrams (critdd; one row per measure), LaTeX tables |
| `analysis/plot_trace.py` | Figure of the motivating experiment (`paper/figures/trace.pdf`) |
| `analysis/robustness.py` | Robustness of the main comparison, from the raw results only: held-out streams, leave-one-stream-out selection, equal tuning budget, untuned BRIM, Wilcoxon–Holm tests of BRIM against each baseline (log ratios for memory and time) and of the ablation variants against BRIM, ranks by RMSE and MAE, and each BRIM ensemble against the FIMT-DD ensemble of its kind, also with held-out streams, LOSO selection, an equal tuning budget and untuned BRIM from the tuning runs inside the ensembles (`paper/tables/robustness_{summary,heldout,pairwise,ablation,ensembles,ensemble_tuning}.tex`, `results/summary/robustness_*.csv`) |
| `analysis/plot_ablation.py` | Figure of the ablation and the sensitivity side by side (`paper/figures/ablation_sensitivity.pdf`), grouped by component with the hyperparameters of each, on the same 11 streams: the change in adjusted R² and the ratios of memory and wall time to the selected BRIM, per stream (the outliers that the paper discusses by name) and on average, with the averages shaded blue where BRIM is better and red where it is worse, with p-values and stars for significant differences (Wilcoxon–Holm) and the wins/losses over streams and drifts; run after `robustness.py` and `drift_recovery.py` |
| `analysis/plot_hyperparams.py` | Figures of the hyperparameter grid of BRIM (`paper/figures/hyper_{tradeoff,sensitivity}.pdf`): ranks of all configurations on the tuning streams with the Pareto front, and one hyperparameter changed at a time from the selected configuration, on the tuning streams and hyperA |
| `analysis/check_paper_tables.py` | Checks that `paper/brim_kdd.tex` contains every generated table it uses, as generated |
| `results/raw/*.csv` | One line per run (see below) |
| `results/raw/main_default_brim.csv` | BRIM's default configuration (`-g 200 -c 1e-7 -R 200 -k 5 -q 0.25 -D 20 -B 5 -V`) on the 16 streams, seeds 1–3, for the untuned comparison of `robustness.py`; run on the Apple M5 Pro (OpenJDK 26.0.1) without memory measurement (`MEMORY_SAMPLES=0`), so only its accuracy is used; its adjusted R² on the tuning streams equals that of the tuning runs of the same configuration |
| `results/raw/sensitivity_hyperA.csv` | The 45 runs of `scripts/run_sensitivity.sh`, made on the Apple M5 Pro (OpenJDK 26.0.1); the adjusted R² of the selected configuration equals that of the ablation, and wall times are only compared within this file |
| `results/summary/*.csv` | Means and standard deviations over seeds, ranks, average ranks, Shaffer adjusted p-values, tuning rankings |
| `paper/` | The paper's Overleaf project (a git submodule): `brim_kdd.tex` with the ACM class `acmart.cls` and
`ACM-Reference-Format.bst`, generated figures (`figures/`) and tables (`tables/`) |

## Requirements

- JDK 17 or newer (the results were produced with OpenJDK 21, those from the Apple M5 Pro with 26.0.1) and Maven (the MOA
  dependencies must be in the local Maven repository, as the build runs offline: `mvn -o`).
- The SizeOf agent `sizeofag-1.1.0.jar` (also in `~/.m2/repository/com/github/fracpete/sizeofag/1.1.0/`).
  On recent JDKs the agent needs the `--add-opens` options of `scripts/env.sh`; without them it silently undercounts.
- Python 3 with numpy, scipy, pandas, matplotlib and critdd (`pip install critdd`; 2-D CD diagrams), and `pdftoppm`
  (poppler) for their PNG versions.
- pdflatex and bibtex for the paper, and the LaTeX packages pgfplots and standalone for the CD diagrams
  (`sudo tlmgr install pgfplots standalone` on a basic TeX Live). The ACM class of the paper also needs, on a basic
  TeX Live, `sudo tlmgr install libertine inconsolata totpages environ trimspaces hyperxmp ncctools comment
  draftwatermark preprint`.
- The datasets: the 16 ARFF files of the `RDatasets` folder (see `configs/main_datasets.txt`), described in
  Gunasekara et al., *Gradient boosted bagging for evolving data stream regression*, Data Mining and Knowledge Discovery
  39:65 (2025), https://doi.org/10.1007/s10618-025-01147-x.

## Reproducing

```bash
cd experiments/brim
export DATA_DIR=/path/to/RDatasets               # default: experiments/brim/RDatasets
export SIZEOF_AGENT=/path/to/sizeofag-1.1.0.jar   # default: ~/Desktop/CODE/sizeofag-1.1.0.jar
scripts/build.sh
scripts/run_tuning.sh      # tuning of BRIM and the baselines on the 10 tuning streams -> results/raw/tuning/
python3 analysis/select_baselines.py   # writes configs/main_methods.tsv with the selected baseline configurations
scripts/run_main.sh        # 16 datasets x 10 methods x 3 seeds -> results/raw/main.csv
scripts/run_ablation.sh    # 11 datasets x 12 variants x 3 seeds -> results/raw/ablation.csv
scripts/run_sensitivity.sh # one hyperparameter of BRIM changed at a time, on hyperA -> results/raw/sensitivity_hyperA.csv (about 2 minutes)
scripts/run_trace.sh       # motivating experiment -> results/raw/trace.csv (about 3 minutes)
scripts/run_leaves.sh      # small budgets: leaf size, leaves of the tree -> results/raw/leaves.csv (about 30 seconds)
PARALLEL=8 scripts/run_windowed.sh   # windowed runs for the analysis after drifts -> results/raw/windowed/ (on a server)
scripts/run_ensemble_tuning.sh         # base learners inside OzaBag and SGBR -> results/raw/ensemble_tuning/ (see below)
python3 analysis/select_ensembles.py   # writes configs/ensemble_methods.tsv
scripts/run_ensemble.sh    # 16 datasets x 10 ensembles (5 OzaBag, 5 SGBR) x 3 seeds -> results/raw/ensemble.csv (see below)
```

Then run the analysis and build the paper as described next.

### Analysis and paper

All raw results that the analysis needs are in git (`results/raw/`), so the analysis and the paper can be redone
without rerunning any experiment. Requirements: Python 3 with pandas, scipy and matplotlib (tested with 3.0.3, 1.17.1
and 3.11.0), and a TeX distribution with `pdflatex` and `bibtex`. All commands run in `experiments/brim`; every step
takes seconds.

```bash
cd experiments/brim

# 1. Selection from the tuning runs (deterministic: rewrites the selected configurations and the tuning tables)
python3 analysis/select_baselines.py   # results/raw/tuning/          -> configs/{main_methods,ablation_variants}.tsv, tuning table
python3 analysis/tuning_tables.py      # per tuning stream: most accurate, fastest and selected configurations
python3 analysis/select_ensembles.py   # results/raw/ensemble_tuning/ -> configs/ensemble_methods.tsv, tuning table

# 2. Results: per-dataset tables, average ranks, Friedman and Shaffer tests, CD diagrams, figures
python3 analysis/analyze.py            # main, ablation, OzaBag and SGBR ensembles (results/raw/{main,ablation,ensemble}.csv)
python3 analysis/robustness.py         # held-out, LOSO, equal tuning budget, untuned BRIM, Wilcoxon-Holm tests (about a minute)
python3 analysis/drift_recovery.py     # accuracy after drifts and worst windows (results/raw/windowed/)
python3 analysis/plot_trace.py         # motivating experiment (results/raw/trace.csv)
python3 analysis/plot_ablation.py      # ablation and sensitivity side by side, with the tests of robustness.py and drift_recovery.py
python3 analysis/plot_hyperparams.py   # BRIM grid: trade-off and sensitivity figures (results/raw/{tuning/,sensitivity_hyperA.csv})

# 3. Check: nothing changed unless the raw results did; the paper uses the current tables
git status --short . && git -C paper status --short
python3 analysis/check_paper_tables.py

# 4. Build the PDF outside the paper repository (build/ is ignored) -> build/paper/brim_kdd.pdf
rm -rf build/paper && mkdir -p build/paper
cp -R paper/brim_kdd.tex paper/refs.bib paper/acmart.cls paper/ACM-Reference-Format.bst paper/figures build/paper/
cd build/paper
pdflatex brim_kdd && bibtex brim_kdd && pdflatex brim_kdd && pdflatex brim_kdd
```

The scripts write `results/summary/*.csv`, `paper/tables/*.tex` and `paper/figures/*.pdf|png`; their console output
gives the numbers quoted in the text (e.g., Wilcoxon tests and geometric-mean ratios). The selection and analysis are
deterministic and the figure PDFs carry no creation date, so on unchanged raw results step 3 shows no change.
`paper/brim_kdd.tex` is a single file with the tables inlined (no `\input`), as Overleaf uses it: when a table
changes, `check_paper_tables.py` names it (exit code 1), and the new `paper/tables/<name>.tex` has to be copied over
the old one in `brim_kdd.tex` by hand, together with any number quoted in the text. The main text must end within
8 pages (KDD's limit; references and appendix are not counted). In the LaTeX log, the expected warnings are acmart's
notes that the figures have no `\Description` (alt text, needed only for the camera-ready), the missing italic of the
typewriter font in the pseudo-code comments and one overfull `\vbox` of 1.6pt on an appendix float page; bibtex warns
about entries without publisher or address.

`run.sh` skips the runs that are already in the output file, so an interrupted experiment can be resumed with the same
command. Delete the CSV file to start from scratch. A single run can be reproduced with, e.g.,

```bash
source scripts/env.sh
java "${JVM_OPTS[@]}" -cp "$(classpath)" PrequentialBenchmark "$DATA_DIR/hyperA.arff" hyperA BRIM \
     "trees.BRIMRegressor -m 1000000" 1 20
```

## Measures (one CSV line per run)

| Column | Meaning |
|---|---|
| `dataset, config, seed, instances` | Run identification; the seed is set with `setRandomSeed` (it initializes the perceptrons) |
| `mae, rmse, r2, adj_r2` | Final prequential measures of MOA's `BasicRegressionPerformanceEvaluator` |
| `learner_wall_s` | Wall time spent in `getVotesForInstance` and `trainOnInstance` only (no reading or evaluation) |
| `mem_peak_bytes, mem_mean_bytes, mem_final_bytes` | Size of the learner (SizeOf agent): largest and mean over the `MEMORY_SAMPLES` measurements, and at the end (all three equal with the default of one measurement, at the end) |
| `est_peak_bytes, est_final_bytes` | BRIM's own structural size estimate (−1 for other learners) |

The analysis uses the mean over the seeds of `adj_r2` (higher is better), the memory (`mem_final_bytes` for the main
experiments and `mem_peak_bytes` for the ablation) and `learner_wall_s` (lower is
better), ranks the methods on each dataset, and applies the Friedman test (Iman-Davenport) and Shaffer's static post-hoc
procedure for all pairwise comparisons (α = 0.05). CD diagrams link the methods that are not significantly different;
the main and ensemble experiments have one 2-D diagram each (critdd's `Diagrams`, one row per measure), drawn with the
Shaffer groups instead of critdd's own Wilcoxon-Holm tests.

Wall times depend on the machine and its load; each run uses its own JVM and the runs of an experiment are sequential.
The results in `results/raw/` were produced on Linux servers with a 10-core Intel Xeon W-2255 (20 threads, 125 GB RAM)
and OpenJDK 21, except for the motivating experiment (`trace*.csv`), the runs with default configurations
(`main_default_*.csv`) and the sensitivity runs on hyperA (`sensitivity_hyperA.csv`). Those were made on an Apple M5 Pro (15 cores, 24 GB RAM, macOS) with OpenJDK 26.0.1, so their
wall times are not comparable with the others. The single-tree experiments ran from 29 Oct to 1 Nov 2026: the tuning
with 16 parallel jobs, then the main experiments and the ablation one run at a time, at different times.

## Methods

Main experiments (`configs/main_methods.tsv`): FIMT-DD, ORTO, AMRules, SGT (StochasticGradientTree) and BRIM with the
configurations selected by tuning; BRIM-fast, the BRIM configuration with the best average rank in learner wall time
in the tuning (ties: higher median adjusted R²; `-g 500 -c 1e-7 -R 2000 -k 2 -q 0.5 -D 20 -B 5 -V`); and both BRIMs with
budgets of 1 MB and 100 KB (`-m`; tuned with the default 32 MB budget).

Tuning: each configuration of a grid (`configs/tuning/`) is run on the 10 tuning streams (`configs/tuning_datasets.txt`: the ablation streams without hyperA, the longest, which stays in the main experiments) with seeds 1–3; the
configurations are ranked on each stream by their mean adjusted R² and the best average rank is selected. A run is
stopped after 10 minutes (`TUNING_TIME_LIMIT`; runs take seconds on these streams) and, like a diverged run, ranks last
on its stream. `scripts/run_tuning.sh` splits the BRIM grid into `BRIM_PARTS` (12) jobs per
stream. The selection also writes `configs/ablation_variants.tsv` from the selected BRIM.

| Method | Grid | Selected |
|---|---|---|
| BRIM | `-g` {50, 200, 500} × `-c` {1e-2, 1e-4, 1e-7} × re-evaluation period `-R` {200, 2000, 20000} × attributes per inner node `-k` {2, 3, 5} × quantization radius `-q` {0.125, 0.25, 0.5} × maximum depth `-D` {5, 10, 20} × maximum branch length `-B` {2, 3, 5} (2,187 configurations, all with re-evaluation after a drift, `-V`; adaptive leaves, drift detection and the 32 MB budget at their defaults) | `trees.BRIMRegressor -g 500 -c 0.01 -R 200 -k 5 -q 0.125 -D 20 -B 3 -V` |
| FIMT-DD | `-g` {50, 200, 500} × `-c` {1e-2, 1e-4, 1e-7} × leaves {perceptron `-l 0.02`, perceptron `-l 0.002`, mean `-e`} | `trees.FIMTDD -g 200 -c 0.01 -e` |
| ORTO | `-g` {50, 200, 500} × the same leaves × `-o` {average, bestTree} | `trees.ORTO -g 500 -e -o average` |
| AMRules | `-g` {50, 200, 500} × `-L` {Adaptive, Mean, Perceptron}MultiTargetRegressor × ordered/unordered (`-U`) | `rules.AMRulesRegressor -g 200 -L moa.classifiers.rules.multilabel.functions.AdaptiveMultiTargetRegressor` (MOA's default) |
| SGT | `-G` {50, 200, 500} × `-C` {1e-2, 1e-4, 1e-6} × warm start `-W` {100, 1000} | `trees.StochasticGradientTree -G 50 -C 0.01 -W 100` |

The results of the baselines with MOA's default parameters are kept in `results/raw/main_default_baselines.csv`.

Ensembles (`configs/ensemble_methods.tsv`), BRIM as a base learner instead of FIMT-DD: OzaBag with 10 members and SGBR
(`meta.StreamingGradientBoostedRegression`: 10 boosting steps, each an OzaBag with 10 members, learning rate 1), the
structure of SGBR's defaults. Only the base learner is tuned, inside each ensemble, on the ablation streams except hyperA
(`configs/ensemble_tuning_datasets.txt`; hyperA is the most expensive with SGBR) with seeds
1–3, over its grid of the single-tree tuning (FIMT-DD: 27 configurations, BRIM: 2,187). The `-1MB` and `-100KB` variants
limit each BRIM member to 1 MB and 100 KB (`-m`), and the `-noV` variants do not re-evaluate the splits after a drift.

The ensemble experiments are much more expensive than the others (SGBR trains 100 trees) and run on a server
(`scripts/build.sh`, then `scripts/deploy.sh <user@host> <dir> RDatasets`), with the settings of all experiments
(see [Run settings](#run-settings)):

- Tuning (132,840 runs): `PARALLEL=8 scripts/run_ensemble_tuning.sh`; a run is stopped after `TUNING_TIME_LIMIT` (20 minutes)
  and ranks last on its dataset. `GRIDS` and `SEEDS` select a subset, e.g., to split the tuning across machines
  (`GRIDS="sgbr_brim" SEEDS="1"`).
- Final runs (480 runs): `scripts/run_ensemble.sh` runs them sequentially, as the main experiments, so that wall times
  are comparable; `PARALLEL=n` runs n jobs (one per dataset and seed, largest datasets first) and merges their files
  (`results/raw/ensemble_parts/`) into `results/raw/ensemble.csv`. A run is stopped after `FINAL_TIME_LIMIT` (3 hours).

`scripts/run_all_ensembles.sh` runs tuning, selection and the ensembles unattended (e.g., in tmux), with
`TUNING_PARALLEL` and `MAIN_PARALLEL` jobs and `PYTHON` for the selection. Then `python3 analysis/analyze.py --only
ensemble` writes `paper/tables/ensemble_*.tex` and `paper/figures/cd_ensemble_{oza,sgbr}.pdf`. OzaBag and SGBR
are each analyzed on all 16 datasets; a run stopped at the time limit would rank last on its dataset in every measure and
be shown as t/o in the per-dataset tables.

SGBR-FIMTDD on SUP3A and SUP3G (all seeds) reached the 3-hour limit in the final runs, not while learning but in the
end-of-stream memory measurement: its models need 16 to 17 GB, and the SizeOf agent first walks the whole model for
hours before its set of visited objects fills and the runner measures the model in parts (as for SGBT-default, see
[SGBT.md](SGBT.md)). These 6 runs were repeated on 6 Dec without a time limit, 3 at a time (`FINAL_TIME_LIMIT=0 PARALLEL=3
METHODS=<SGBR-FIMTDD only> DATASETS=<SUP3A or SUP3G> OUT=results/raw/sgbr_fimtdd_rerun.csv scripts/run_ensemble.sh`):
SUP3A on lyon (`/data/home/nuwgun/brim_sgbr_fimtdd_rerun`), SUP3G on marseille
(`/data2/home/nuwgun/brim_sgbr_fimtdd_rerun`). Each learned in 1,087–1,110 s, and the whole run took about 9 hours. Their
6 rows replace the empty ones in `results/raw/ensemble.csv`; the separate `sgbr_fimtdd_rerun.csv` and the per-run parts
are kept on the servers only.

Ablation (`configs/ablation_variants.tsv`), the selected BRIM with one component removed (an option of the variant
replaces the tuned one, e.g., `-k 0`):

| Variant | Option | Component removed |
|---|---|---|
| no-QO | `-O` | Quantization observer (E-BST of FIMT-DD instead) |
| no-adaptive-leaf | `-N` | Adaptive leaves (always the perceptron) |
| mean-leaf | `-e` | Perceptrons (always the mean target) |
| no-clipping | `-C` | Clipping of the perceptron inputs and errors |
| no-drift-detection | `-u` | Drift detection and background trees |
| no-guarded-replacement | `-I` | Guarded replacement (replace at once on a drift, as ARF) |
| no-drift-reevaluation | without `-V` | Re-evaluation of the splits after a drift |
| no-attribute-subset | `-k 0` | Attribute subsetting at inner nodes (monitor all attributes) |
| no-restructuring | `-B 1` | Restructuring (EFDT-style: replace the subtree) |
| no-reevaluation | `-R 2000000000`, without `-V` | Re-evaluation of inner nodes (Hoeffding-tree style) |
| multiway-nominal | `-M` | Binary splits on nominal attributes (multiway instead) |

## BRIM options

`trees.BRIMRegressor` options (defaults in brackets): `-g` grace period [200], `-R` re-evaluation period [200],
`-c` split confidence [1e-7], `-t`/`-T` tie thresholds [0.05], `-G` relative minimum merit difference [0.5], `-D` maximum
depth [20], `-B` maximum branch length for restructuring [5], `-q` QO radius relative to the attribute's standard deviation
[0.25], `-k` attributes monitored by inner nodes [5], `-m` memory budget in bytes [33554432, 0 = none], `-E` memory check
period [100], `-u` disable drift detection, `-V` re-evaluate the inner nodes' splits after a drift, `-w`/`-x` warning/drift detectors [ADWIN 1e-2/1e-3], `-F` fraction of the budget
for the background tree [0.5], `-f` fading factor [0.995], `-N` no adaptive leaves, `-e` mean leaves, `-M` multiway
nominal splits, `-l`/`-d`/`-p` perceptron learning rate, decay and constant rate, `-Z` random seed, and the ablation
switches `-O`, `-C`, `-I`.

## Run settings

All experiments use the same JVM settings (`scripts/env.sh`):

- Maximum heap `HEAP=30g`: enough for the largest ensembles and for measuring them with the SizeOf agent, which needs
  about as much heap again as the model, and below 32 GB, so that the JVM keeps compressed object pointers and model
  sizes stay comparable. A server must have room for the jobs that actually grow large: four 30 GB JVMs plus their
  overhead exceeded the 125 GB of marseille, and the Linux OOM killer stopped runs.
- Memory is measured once, at the end of the stream (`MEMORY_SAMPLES=1`; `mem_final_bytes` is the final model size).
  Only the ablation (`scripts/run_ablation.sh`) keeps the peak over 20 evenly spaced points, as reported in the paper.
- `TIME_LIMIT` stops a run with GNU `timeout` (0 = none, the default); the tuning scripts of the ensembles use 20 minutes
  and their final runs 3 hours (`TUNING_TIME_LIMIT`, `FINAL_TIME_LIMIT`). A stopped run is recorded with its dataset,
  method and seed and empty measures (`instances` empty, unlike a diverged run), so it is not retried on resume and a
  selection script ranks it last; its log is `results/logs/<dataset>.<method>.<seed>.timeout`. A failed run (no result
  line) is not recorded; its log `.err` ends with the JVM's exit code (above 128 for a death by signal, e.g., 137 =
  SIGKILL from the OOM killer).
- When the SizeOf agent cannot measure a large model at once (out of memory, or `IllegalStateException: Capacity
  exhausted` when its identity map of visited objects reaches about 2^29 objects), the runner measures it in parts (as
  does the classification runner of [SGBT.md](SGBT.md)): the full sizes of the sub-learners plus the shallow sizes of
  the objects outside them (within 0.01% of the full measurement on a smaller SGBR-FIMTDD; objects shared by the trees,
  e.g., the header, are counted once per tree, a few KB each). The runner notes it on stderr, kept as
  `results/logs/<dataset>.<method>.<seed>.notes`.

## Results at a glance

`results/raw/main.csv` (480 runs: 10 methods × 16 datasets × seeds 1–3), `results/raw/ablation.csv` (396 runs: 12
variants × 11 datasets × 3 seeds) and `results/raw/tuning/` (68,040 runs, none stopped at the time limit: 65,610 of
BRIM's grid, 810 of FIMT-DD's and 540 each of ORTO's, AMRules' and SGT's), all with the [run settings](#run-settings)
above; summaries in `results/summary/` (`python3 analysis/analyze.py`). The memory is the final model size in the main
experiments and the peak over 20 measurements in the ablation. In total, the learners trained for 58 hours in the
tuning, 44 minutes in the main experiments and 9 minutes in the ablation.

| Measure (average rank, 16 datasets) | FIMTDD | ORTO | AMRules | SGT | BRIM | BRIM-1MB | BRIM-100KB | BRIM-fast | BRIM-fast-1MB | BRIM-fast-100KB |
|---|---|---|---|---|---|---|---|---|---|---|
| Adjusted R² (higher is better) | 7.50 | 9.25 | 6.56 | 7.88 | **2.53** | 2.84 | 5.41 | 4.31 | 4.25 | 4.47 |
| Final memory | 8.56 | 7.38 | 7.25 | 9.25 | 6.28 | 4.91 | 1.84 | 4.53 | 3.59 | **1.41** |
| Learner wall time | 3.31 | 3.69 | 9.06 | 9.38 | 7.25 | 6.62 | 3.19 | 5.06 | 4.69 | **2.75** |

The Friedman test rejects equal ranks for all three measures (p < 10⁻¹⁰). Shaffer's post-hoc test (α = 0.05):

- Adjusted R²: BRIM and BRIM-1MB are significantly more accurate than all four baselines; BRIM-fast, BRIM-fast-1MB
  and BRIM-fast-100KB than ORTO and SGT; BRIM-100KB than ORTO. No two BRIM variants differ significantly (BRIM vs.
  BRIM-100KB: p = 0.17).
- Final memory: BRIM-100KB and BRIM-fast-100KB are significantly smaller than all baselines and than BRIM.
- Wall time: FIMT-DD is significantly faster than BRIM and BRIM-1MB, and ORTO than BRIM; BRIM-100KB and BRIM-fast-100KB
  are significantly faster than BRIM, AMRules and SGT.

Geometric means over the datasets of the final memory: BRIM 569 KB (9.6% of FIMT-DD's), BRIM-1MB 293 KB (4.9%),
BRIM-100KB 43 KB (0.7%), BRIM-fast 320 KB (5.4%), BRIM-fast-1MB 167 KB (2.8%), BRIM-fast-100KB 43 KB (0.7%), FIMT-DD
5.9 MB, ORTO 3.3 MB, AMRules 1.4 MB, SGT 27.4 MB; of the learner wall time: BRIM 1.61 s (2.5 times FIMT-DD's), BRIM-1MB
1.49 s, BRIM-100KB 0.85 s (1.3 times), BRIM-fast 1.17 s (1.8 times), BRIM-fast-100KB 0.82 s (1.3 times), FIMT-DD 0.64 s,
ORTO 0.68 s, AMRules 3.09 s, SGT 4.81 s (tuned FIMT-DD uses mean leaves). At the end of every main run, both BRIM's
structural size estimate and the measured model size are within the budget (the main runs measure both only at the
end).

Ablation (average ranks over 11 datasets; Friedman p < 10⁻⁶ for all three measures): the selected BRIM has the best
average rank in adjusted R² (3.95; multiway-nominal 4.05, no-attribute-subset 4.91, no-reevaluation 5.18, no-QO 5.73,
no-drift-reevaluation 5.95), and only mean-leaf is significantly less accurate (11.45). In peak memory, no-QO is
significantly larger (11.91) and no-restructuring significantly smaller (1.27) than BRIM (6.59); in wall time,
no-restructuring (2.36), mean-leaf (3.09) and no-reevaluation (3.27) are significantly faster than BRIM (8.55).
