# BRIM for KDD 2027 (Research Track): critical review and revision notes

Reviewed on 14 Dec 2026: `paper/brim_kdd.tex` at commit `df46031` of the paper repository. The target is **Cycle 2**:
abstract on **18 Jan 2027**, paper on **25 Jan 2027** (AoE, strict). The limit is 8 content pages. References and
appendix are not counted, but reviewers need not read the appendix.

This file has four parts:
1. A review written as a KDD reviewer would write it.
2. The new evidence I computed from your raw results, without changing any existing experiment.
3. What I changed in the manuscript.
4. A prioritized to-do list before the deadline.

A second pass on 15 Dec 2026 (readability, and which appendix material to bring into the main text) is in section 6.

---

## 1. Review (as a KDD 2027 reviewer)

### Summary

The paper adapts plastic incremental trees (PLASTIC, which revises splits by restructuring subtrees) to stream
regression. It first shows that a direct port is unusable. E-BST observers kept at every inner node give memory linear
in the stream (637 MB on 100K instances) and time quadratic in it (80 s). It then proposes BRIM, which has five parts:

- quantization observers;
- attribute subsetting at inner nodes;
- adaptive, clipped perceptron/mean leaves;
- an ADWIN-triggered background tree that replaces the tree only when it is more accurate, plus re-evaluation of the
  splits after a drift;
- a memory budget enforced with a structural size estimate.

The evaluation has three parts:
- 16 streams against four tuned baselines (FIMT-DD, ORTO, AMRules, SGT);
- an 11-variant ablation;
- BRIM as the base learner of OzaBag and SGBR.

### Strengths

- **S1. A clear, well-diagnosed problem.** The motivating trace (Fig. 1) is compelling. The cost argument (observers
  retained at inner nodes) is simple and correct.
- **S2. Unusually careful experimental craft.** Baselines are tuned (often neglected in this area). The paper uses 16
  streams with real and synthetic drift, three resources, an extensive ablation and an ensemble study. Losses are
  reported openly (time, AMRules on the SUP streams, DemandF).
- **S3. Strong, practically relevant memory results.**
  - Against the baselines, BRIM uses 10% of FIMT-DD's memory, 17% of ORTO's, 39% of AMRules' and 2% of SGT's.
  - A 1 MB budget costs no measurable accuracy.
  - Ensembles become 8 to 21 times smaller.
- **S4. Reproducibility.** The MOA implementation, scripts, raw results and a deterministic analysis pipeline are
  provided. I re-ran three main-experiment runs with the current build and got identical MAE, RMSE, R² and drift counts.

### Weaknesses (as found in the submitted version)

**W1 (major). The evaluation reuses the tuning streams, and the tuning budgets are highly unequal.**
- 10 of the 16 test streams were used for tuning.
- BRIM's grid has 2,187 configurations; the baselines' grids have 18 to 27.
- The ablation runs on the tuning streams.

The paper acknowledged these issues but did not quantify them. Every critical reviewer will raise this first.

**W2 (major). The statistical analysis depends on the compared set.** Friedman/Shaffer on mean ranks with ten methods,
six of them BRIM variants, makes each BRIM-vs-baseline test depend on the other variants (Benavoli et al., JMLR 2016).
Concretely, the paper had to concede that "BRIM alone is not significantly smaller than any baseline". Pairwise
Wilcoxon tests on log ratios show it is significantly smaller than **all four** (Holm p ≤ 0.010).

**W3 (major). The framing ("plastic model trees") is not what drives the accuracy.**

Ablation tests (Wilcoxon, Holm over the 11 variants):

| Variant | Effect on accuracy | Holm p |
|---|---|---|
| No re-evaluation (Hoeffding-style BRIM) | better on 6 streams, worse on 5 | 1.0 |
| No restructuring | | 0.88 |
| Mean-only leaves | worse on all 11 | 0.011 |
| Perceptron-only leaves | worse on all 11 | 0.011 |
| No guard on replacement | | 0.035 |

Two further comparisons point the same way:
- BRIM with mean leaves beats tuned FIMT-DD (also with mean leaves) on only 4 of 11 streams.
- BRIM without re-evaluation still beats AMRules on 9 of 11 streams.

The accuracy advantage therefore comes from the leaves and the drift handling. Over whole streams, plasticity helps
only on some streams: +0.08 on DemandF and bike, −0.03 on House8L. A sharp reviewer will ask: *"What does plasticity
buy, and why not ship BRIM with re-evaluation switched off?"*

*Answered by the new post-drift analysis (section 2): plasticity speeds up the recovery from drifts, most from drifts
that ADWIN detects late or not at all.*

**W4 (major). Novelty can look like integration.** Every component has precedent:

| Component | Precedent |
|---|---|
| Quantization observer | Mastelini 2021 |
| Restructuring | Utgoff's ITI, PLASTIC |
| Adaptive perceptron/mean leaves | AMRules, River's adaptive HTR leaves |
| Background learners with warning/drift | ARF |
| Alternate trees | FIMT-DD, HAT |
| Leaf deactivation under a memory limit | VFDT, Kirkby |

The genuinely new parts are four:
- the cost analysis of plasticity for regression;
- attribute subsetting at inner nodes;
- a budget covering inner nodes and the background tree, with a calibrated structural estimate;
- clipping combined with the guarded replacement.

These need to be stated as the contribution, with formal support.

**W5 (moderate). Baseline coverage.**
- A reviewer may ask for a Hoeffding tree regressor. There is no good standalone one to add:
  - MOA's `HoeffdingTree` and `HoeffdingAdaptiveTree` classify only. Its regression trees are FIMT-DD (and its ARF
    variant), ORTO, SGT, SOKNL's base tree and BRIM.
  - FIMT-DD, already a baseline, *is* MOA's Hoeffding-bound regression tree, and like HAT it grows alternate subtrees
    after a change.
  - River's `HoeffdingTreeRegressor` and HATR run in Python, so their time and memory are not comparable with MOA.
  - The paper now says this in one sentence (Section 5).
- The fair non-plastic comparison is a *control*, not a competitor: BRIM itself with re-evaluation switched off (the
  ablation's `no-reevaluation`), with the same observers, leaves, drift handling and budget. It covers 11 of the 16
  streams.
- ARF-Reg and SOKNL are missing as reference ensembles.

**W6 (moderate). Claims that the data do not support, or that were stale.**

| Claim in the submitted version | What the data show |
|---|---|
| Estimate "within 2% of the heap measured with a Java agent" | Median ratio 0.957 over all BRIM runs; only 24% of runs are within 2%. Unbudgeted BRIM: median 0.999, IQR 0.99–1.01. Models above 1 MB: 62% within 2%. |
| QO size "independent of the stream length" | It depends on the observed range: constant for bounded attributes, O(√log n) for Gaussian ones, possibly faster for heavy tails. |
| Abstract: ensembles at "0.10 and 0.17 times" FIMT-DD's memory, "0.05 and 0.11" with 1 MB | Stale since the SGBR-FIMTDD reruns; `ensemble.csv` gives 0.097/0.126 and 0.048/0.069. The body already had the right values. |
| "Up to 7.7 times (FriedmanGra 8.4 s vs. 1.2 s)" | The 7.7× is FriedmanGsg (8.8 s vs. 1.15 s); FriedmanGra is 7.0×. |
| Clipping only prevents divergence | It also matters without divergence: dropping it loses 0.09 (abalone) and 0.10 (bike). |

**W7 (moderate). Presentation.**
- The main paper showed results only as CD diagrams; the per-dataset evidence was in the appendix, which reviewers
  need not read.
- The Results and Ensembles sections read as dumps of numbers.
- The contributions list had six items of uneven weight.

**W8 (moderate). Related work was one paragraph.** It lacked:
- ITI (the origin of restructuring);
- HAT and EFHAT;
- VFDTc (the origin of the E-BST);
- iSOUP-Tree and Potts & Sammut's incremental linear model trees;
- Mondrian forests and AMF;
- ARF for classification (the origin of the background-learner mechanism);
- energy-aware Hoeffding trees;
- the evaluation methodology references (Gama et al. 2013; Benavoli et al. 2016; Holm 1979).

### Minor issues

- **Notation clashes.**
  - E was both the memory-check period and the faded errors E_T, E^p. *Fixed: renamed to P.*
  - k is both the attributes per inner node and the number of compared methods (Appendix F). *Still open.*
  - R is both the re-evaluation period and the average rank R_j (Appendix F). *Still open.*
- **ADWIN's bound assumes inputs in [0, 1].** BRIM feeds it the unbounded standardized absolute error.
  - It raises about 2,700 drift alarms on NZEnergy, one per 1,150 instances.
  - Consider clipping or rescaling its input, and report a false-alarm analysis.
- **Main experiments report final memory; the ablation reports peak memory.** Budgets concern peak size. Measure peak
  memory in the main runs (`MEMORY_SAMPLES=20`) and report the largest overshoot of the estimate over the budget at
  any check.
- **No figure has a `\Description`.** Alt text is required for the camera-ready.
- **Camera-ready format: 9 content pages plus at most 3 pages of references and appendix.** The appendix is now about
  16 pages, so plan an extended arXiv version.
- **Several streams are small** (abalone has 4,977 instances). Justify them as the standard benchmarks of SOKNL and
  SGBR.
- **README inconsistencies (repository, not paper).**
  - The README says the results were produced on the Apple M5 Pro; the paper says Xeon W-2255. My spot check with
    the current build ran 2.3–2.6× faster here than the times in `main.csv`, which matches the paper.
  - The README's method table lists AMRules `-g 50`; `configs/main_methods.tsv` has `-g 200 -L Adaptive...`.
  - The README says the ensemble BRIM grid has 18 configurations; the paper and configs have 2,187.

### Questions a reviewer would ask (with the answers the revision now gives)

1. **Is BRIM's advantage an artefact of tuning on the test streams?** No.
   - Held-out streams: rank 1.50.
   - Fully held-out protocol (LOSO + held-out): rank 1.50; Holm p ≤ 0.016 against every baseline.
   - Untuned BRIM: rank 1.62; Holm p ≤ 0.034.
2. **Is it an artefact of the grid size?** No. Tuned on 18 or 27 random configurations, BRIM ranks first in 100% of
   2,000 draws.
3. **What does plasticity contribute?** A faster recovery from drifts.
   - Over the 10,000 instances after each of 18 documented drifts, BRIM beats its no-re-evaluation version after 17
     drifts (Holm p < 0.001; on all 7 streams) and its subtree-replacement version after 15 (p = 0.04; on 5 of 7).
   - When drift detection fails, the tree without re-evaluation collapses: after SUP3A's last drift its R² is −0.40,
     against 0.23 for BRIM.
   - Over whole streams the effect is small and dataset-dependent.
4. **Why is there no Hoeffding tree regressor?** MOA has none besides FIMT-DD, which is a baseline; Section 5 now says
   so. BRIM without re-evaluation is the Hoeffding-style control. The windowed runs now cover it on all 16 streams,
   and the post-drift analysis (Appendix C) shows what plasticity buys.

### Scores I would expect

| Version | Expected outcome |
|---|---|
| Submitted version | Borderline to weak accept: execution is strong; W1–W3 are easy targets. |
| Revised version | Accept range: the post-drift analysis now answers "what does plasticity buy?", and the evaluation is a strength. |

---

## 2. New evidence from the existing raw results

All numbers come from `analysis/robustness.py`, which takes about a minute. It reads `results/raw/` and writes
`paper/tables/robustness_*.tex` and `results/summary/robustness_*.csv`.

One new run set was added: BRIM's **default** configuration on all 16 streams × 3 seeds
(`results/raw/main_default_brim.csv`).
- It was run with the current build on this machine; only accuracy is used.
- Its R² equals the tuning runs of the same configuration on all 10 tuning streams.

**Average rank of adjusted R² among BRIM and the four baselines:**

| Protocol | FIMT-DD | ORTO | AMRules | SGT | BRIM |
|---|---|---|---|---|---|
| All 16 streams (as reported) | 3.00 | 4.38 | 2.62 | 3.62 | **1.38** |
| 6 held-out streams | 3.00 | 4.17 | 2.50 | 3.83 | **1.50** |
| LOSO (10 tuning streams) + held-out (6) | 2.94 | 4.44 | 2.62 | 3.50 | **1.50** |
| BRIM untuned (default) vs. tuned baselines | 2.88 | 4.38 | 2.50 | 3.62 | **1.62** |

**BRIM against each baseline: wins/losses over 16 streams, Wilcoxon signed-rank p, Holm over the four baselines.**
Memory and time are tested on log ratios.

| Measure | FIMT-DD | ORTO | AMRules | SGT |
|---|---|---|---|---|
| Adjusted R² | 15/1, p<0.001 | 16/0, p<0.001 | 12/4, p=0.013 | 15/1, p<0.001 |
| Final memory (ratio BRIM/baseline) | 0.10, p<0.001 | 0.17, p=0.010 | 0.39, p=0.010 | 0.02, p<0.001 |
| Wall time (ratio BRIM/baseline) | 2.53, p=0.004 (slower) | 2.36, p=0.004 (slower) | 0.52, p<0.001 | 0.33, p<0.001 |

**Accuracy after drifts** (`analysis/drift_recovery.py`; windowed runs on lyon, 480 runs, see section 3):

| BRIM against | Post-drift R², K = 2,000 (18 drifts) | Post-drift R², K = 10,000 (18 drifts) | Worst window (16 streams) |
|---|---|---|---|
| without re-evaluation | 18/0, p<0.001 | 17/1, p<0.001 | 9/5, p=0.39 |
| with subtree replacement | 13/5, p=0.50 | 15/3, p=0.04 | 8/7, p=1 |
| without re-evaluation after drift | 12/5, p=0.048 | 13/5, p=0.06 | 7/6, p=1 |
| without drift detection | 11/6, p=0.07 | 12/6, p=0.07 | 9/4, p=0.39 |
| with immediate replacement | 16/2, p<0.001 | 16/2, p<0.001 | 12/1, p=0.08 |
| AMRules | 13/5, p=0.048 | 13/5, p=0.04 | 12/4, p=0.055 |
| FIMT-DD / ORTO / SGT | ≥16 wins, p<0.001 | ≥17 wins, p<0.001 | 16/0, p<0.001 |

Each cell is wins/losses with the Holm-corrected Wilcoxon p.
- **Detection.** BRIM detects 76% of the drifts before the next one starts, but replaces the tree after only 43% (the
  drifts of FriedmanGra, FriedmanGsg and hyperA, and the first drift of SUP3G). The local, incremental and later SUP drifts are
  detected late or not at all, and periodic re-evaluation is what adapts the tree there.
- **Restructuring versus subtree replacement.** Subtree replacement recovers faster from global abrupt drifts: right
  after FriedmanGra's, and slightly after two of hyperA's. Restructuring recovers better from FriedmanLea's local drifts (0.77 vs. 0.69) and catches up within
  10,000 instances.
- **Whole streams (16).** BRIM beats both plasticity variants on 11 streams each (p ≈ 0.04 before correction, not
  significant after Holm). This is the outcome predicted when this item was deprioritized.

**Other checks:**
- **LOSO cost.** LOSO lowers BRIM's R² on the tuning streams by 0.02 on average (bike: 0.736 → 0.617). It changes
  BRIM's selected configuration on 4 of the 10 tuning streams; ORTO and AMRules lose more.
- **Equal tuning budget.** With 18 or 27 random configurations and LOSO selection, BRIM's median rank is 1.40
  (5–95%: 1.20–1.50). It is first in **every** one of 2,000 draws.
- **Accuracy measure.**
  - Ranks by RMSE are identical to ranks by adjusted R² on all 16 streams.
  - Ranked by MAE, BRIM is still first (1.44, then AMRules 2.31).
- **Budgets.**
  - BRIM-1MB vs. BRIM: p = 0.46; the largest loss is below 0.004; SUP3G gains 0.027. Against the baselines it ranks
    the same as BRIM (1.38).
  - BRIM-100KB vs. AMRules: p = 0.074 (on par) at 3% of AMRules' memory.
- **Ablation** (Wilcoxon, Holm over 11 variants):
  - Accuracy: mean-leaf and no-adaptive-leaf (p = 0.011), no-guarded-replacement (p = 0.035).
  - Memory: no-QO, no-attribute-subset, no-restructuring.
  - Time: mean-leaf, no-QO, no-guarded-replacement, no-reevaluation, no-restructuring.
- **Structural estimate vs. SizeOf agent.**
  - Unbudgeted BRIM: median ratio 0.999, IQR 0.991–1.010.
  - All BRIM runs: median 0.957, but as low as 0.08 for 100 KB models, where fixed state dominates.

---

## 3. Changes made

### Manuscript `paper/brim_kdd.tex`

The main text still ends on page 8. Changes, section by section:

- **Abstract.** Rewritten: it leads with the problem and states the robustness results and the honest ablation
  finding. It also fixes the stale ensemble ratios.
- **Introduction.**
  - Adds an applied motivation paragraph and the failure mode of non-revising trees.
  - Three sharper contributions, including the robustness of the evaluation.
  - A red `\codeurl` placeholder for the anonymized repository.
- **Related Work.** Three paragraphs: regression trees and rules, revising splits, bounded resources and drift.
  Adds 14 references.
- **Section 3**, renamed "Why Plastic Regression Trees Are Expensive".
  - New **Proposition 3.1** with proof: E-BST observers need Θ(dn) memory and Θ(dn²/R) re-evaluation time. A QO has
    at most min{n, ⌈range/r⌉+1} slots.
  - The QO-size discussion is corrected: uniform, Gaussian O(√log n), heavy-tailed.
- **Section 4.**
  - The QO radius is described correctly: fixed when the observer is created, with values buffered until σ is known.
  - The leaf paragraph credits AMRules for the adaptive leaf, and notes that error clipping amounts to the gradient
    of a Huber loss.
  - The "within 2%" claim is replaced by the measured agreement.
  - The check period E is renamed P.
  - The complexity statement is qualified.
  - Two illustrative figures (node components, drift timeline) move to the new Appendix A to make space.
- **Experimental Setup.**
  - The tuning paragraph is tightened.
  - A new "Robustness of the protocol" paragraph covers the held-out streams, LOSO, the equal budget and untuned BRIM.
  - Pairwise Wilcoxon–Holm tests are the primary tests; Friedman/Shaffer is kept for groups.
  - A note says that R² ranks equal RMSE ranks.
  - One sentence explains why there is no separate Hoeffding tree regressor (FIMT-DD is MOA's; the ablation has a
    Hoeffding-tree version of BRIM).
- **Results.**
  - New **Table 2**, in the main text: ranks on all streams, held-out and LOSO; W/L and Holm p; memory and time with
    significance marks; budget and default rows.
  - New "Robustness of the comparison" paragraph.
  - The memory claim is strengthened to significant against all four baselines.
  - A budgets paragraph and a throughput figure (85,000 instances/s on NZEnergy).
- **New: accuracy after drifts.**
  - A windowed runner (`src/WindowedBenchmark.java`) and a run script (`scripts/run_windowed.sh`, run on lyon with 8
    parallel jobs, 480 runs, no failures). Its windows reproduce `main.csv`/`ablation.csv` to 4e-10.
  - Drift positions in `configs/drift_positions.tsv`: Friedman positions from the generator settings and River's code;
    SUP positions from Sun et al.'s protocol, confirmed from the data; hyperA positions (125K, 250K, 375K) from the SGBR
    paper (Gunasekara et al. 2025), confirmed by an error jump of every method in the first 100 instances after each
    position.
  - New Appendix C with Table 5 (ranks and tests), Table 6 (per drift, with BRIM's detection and replacement delays)
    and Figure 8 (four drifts, one per mechanism).
  - Main text: the abstract, contributions, ablation ("what plasticity contributes"), a Results sentence and the
    conclusion now state that plasticity speeds up the recovery from drifts.
  - To fit the 8 pages, the per-baseline accuracy details, the ensemble tuning, budget and time sentences, and the
    first sentence of the conclusion were tightened.
- **Ablation.** The stream description is corrected: the ablation uses the ten tuning streams plus hyperA, not "the
  eleven smallest" (MetroTraffic is smaller than five of them). Reorganized into "what makes BRIM accurate", "what plasticity contributes" and "what makes plasticity
  affordable", with Wilcoxon–Holm tests. The clipping and FriedmanGsg facts are corrected.
- **Ensembles.** Condensed by about 40% with no loss of key results. The caveats are kept: consistent small 1 MB
  losses, the "possibly" hedge on boosting.
- **Conclusion.** Rewritten around the roles of the components. Limitations now include frequent drift alarms and an
  ablation run on the tuning streams.
- **Appendix.**
  - New **A** (moved figures).
  - New **B, Robustness of the Main Comparison**: Table 3 (held-out values with the untuned BRIM), Table 4 (pairwise
    tests of all variants), equal budget, MAE, drift counts.
  - A pairwise-tests paragraph added to the statistics appendix.
  - A per-dataset label; "OzaBag" corrected to "OzaBag and SGBR".
- **Small fixes.** The running header read "BRIM :" because of `\xspace`; the title now uses literal text.

### Bibliography `paper/refs.bib`

14 entries added at the end:
- `utgoff1997decision`, `gama2003accurate`, `potts2005incremental`, `osojnik2018tree`;
- `bifet2009adaptive`, `manapragada2022extremely`, `gomes2017adaptive`, `garciamartin2021energy`;
- `lakshminarayanan2016mondrian`, `mourtada2021amf`, `benavoli2016should`, `holm1979simple`;
- `gama2014survey`, `gama2013evaluating`.

All 14 were checked against Crossref, the publishers' pages, PMLR, JMLR and zbMATH; DBLP and the ACM Digital Library
blocked automated access. All titles match. Corrections applied:
- EFHAT: pages 319–328 and its DOI added.
- García-Martín et al.: issue no. 2 added.
- ARF 2017: the "Pfharinger" misprint is corrected to Pfahringer, following the publisher's correction.
- DOIs added wherever Crossref has one.
- The existing PLASTIC entry: volume 14945 added.

Two fields remain only partly verified:
- Holm (1979): the issue number could not be checked, so it is left out.
- Gama et al. (2014): article number 44 comes from a repository record.

The PLASTIC abstract confirms "up to 50%" and the state-of-the-art claim (it says "current state of the art").
Potts & Sammut's split rule (a Chow F-test of one linear model against two) is confirmed from their 2004 technical
report; the journal full text was paywalled.

### Figures and tables in `paper/`

- `figures/ablation_ranks.pdf` was regenerated: the stars now mark the Wilcoxon–Holm results.
- New `tables/robustness_{summary,heldout,pairwise}.tex`, inlined in the paper.
- `check_paper_tables.py` passes.

### Analysis

- New `analysis/robustness.py`.
- `analysis/plot_ablation.py` takes `--test wilcoxon|shaffer`; the default is now `wilcoxon`.
- New `results/raw/main_default_brim.csv`.
- README updated: the layout table, the analysis steps and the new data file.

Everything above is committed: the paper on the `kdd27-revision` branch of the paper repository, and the code,
configs, results and these notes on the `BRIM` branch of the main repository. Nothing is pushed.

---

## 4. To-do before the 25 Jan 2027 deadline

### P0: must do

1. **Create the anonymized repository** (e.g., anonymous.4open.science) and replace `\codeurl` in the preamble.
   - It renders as red text.
   - The CFP says links cannot be added later.
2. **Spot-check the two partly verified bibliography fields** (Holm's issue number, Gama et al.'s article number);
   the other new entries were checked against Crossref and the publishers' pages.
3. **Read the reframing in the abstract, the ablation and the conclusion**, and decide whether you accept it. I
   believe it is the defensible position; reviewers will compute the same numbers from your appendix.
4. **Fix the README's hardware statement.** lyon's CPU is the Xeon W-2255 that the paper names, so the paper is right
   and the README's "Apple M5 Pro" claim is outdated. Also fix the AMRules and ensemble grid entries.
5. **Recompile after your own edits.**
   - The main text ends on page 8 with about four lines to spare. Any addition must be offset by a cut; the
     conclusion must not reach page 9.
   - The compiled PDF is `build/paper/brim_kdd.pdf`; the `build/` folder is git-ignored.
6. **Before 18 Jan:** register the abstract with the final title and abstract; large changes after that can be
   desk-rejected. Fix the author list. Complete the OpenReview profiles. Nominate a qualified reviewer. Respect the
   per-author cap.

### P1: strongly recommended

1. ~~Post-drift accuracy~~ **Done** (section 2; Appendix C), on 18 drifts of 7 streams, hyperA included.
2. **Measure peak memory in the main runs** (`MEMORY_SAMPLES=20`). Log the largest estimate/budget ratio at any check,
   to back "the budget is enforced at checks".

### P2: nice to have

1. **Run the remaining ablation variants on the 5 main streams outside the ablation** (minutes). The drift and
   plasticity variants now cover all 16 streams; the QO, leaf, clipping, subsetting and multiway variants do not.
   - The streams are MetroTraffic, NZEnergy, SUP2I, SUP3A and SUP3G, all held out from tuning.
   - **What it adds:**
     - coverage of the largest and highest-dimensional streams, held out from tuning;
     - the time cost of plasticity on NZEnergy, where BRIM is slowest.
   - **What it cannot add: a different conclusion on final R².** The plasticity contrast now stands at 6 wins out of
     11, p = 0.41.
     - If plasticity won on all five new streams by its median margin (0.016), p would fall to 0.038 before correction.
       After Holm over the 11 variants it would stay non-significant.
     - With smaller or mixed wins, p would be 0.07 to 0.25.
2. Add ARF-Reg and SOKNL (both in MOA) as accuracy references in the ensemble section. A River Hoeffding tree
   regressor is not worth adding: its time and memory are not comparable with MOA's.
3. Sensitivity of the replacement window (10G) and the clipping threshold (3σ).
4. ADWIN on NZEnergy: count false alarms, or test clipped or scaled inputs.
5. Resolve the notation clashes of k and R in Appendix F.
6. Add `\Description{...}` to every figure (camera-ready requirement).
7. Plan the camera-ready appendix of 3 pages including references: keep Table 3 and Algorithm 2; move the rest to the
   arXiv version.

---

## 5. KDD 2027 compliance checklist (Cycle 2)

| Item | Status |
|---|---|
| `\documentclass[sigconf,anonymous,review]{acmart}` | ok |
| ≤ 8 content pages; references and appendix unlimited | ok (ends on p. 8) |
| First 8 pages self-contained | ok: the key evidence is in Table 2 and the text; the appendix is supporting material |
| Double-blind: no names; own work in third person; no acknowledgements | ok; self-citations to SGBR/SOKNL/datasets are in third person |
| Anonymized code link (highly recommended; no later chance) | **to do** (P0-1) |
| Abstract 18 Jan / paper 25 Jan AoE; no large title/abstract changes after the abstract deadline | **to do** |
| OpenReview profiles complete; qualified reviewer nominated; per-author cap (5; 1 for authors new to top venues) | **to do** |
| Camera-ready: 9 content pages + 3 for references and appendix; ACM `\Description` for figures | plan (P2-6, P2-7) |
| Accepted papers: reviews become public on OpenReview; in-person presentation required | note |

---

## 6. Second pass (15 Dec 2026): readability and main-text figures

Reviewed `paper/brim_kdd.tex` at commit `558d111` (main text ended a quarter down page 8, so about 1.75 columns were
free). The compiled result is `build/paper/brim_kdd.pdf`; the version before this pass is
`build/paper/brim_kdd_before.pdf`. The main text still ends on page 8, now with about four lines to spare.

### The three questions

| Question | Answer | What changed |
|---|---|---|
| Single-column Figure 8 (drift recovery) for the ablation? | **Yes, the most valuable addition.** It is the only direct evidence for the paper's hardest question, "what does plasticity buy?", and reviewers need not read the appendix. | Redrawn 2×2 for one column (now Figure 6, in Section 7). Removed from Appendix C, which still refers to it. Panel titles name the mechanism ("abrupt, detected", "undetected"). |
| Table 15, Figure 12 or Figure 13 for "BRIM as a Base Learner"? | **Yes, the section needs one anchor, but none of the three as it is.** All three show only ranks among five ensembles; the section's claims are magnitudes (8–10× smaller, 2–3× slower) that ranks hide. | New Table 3, in the style of Table 2: rank, W/L and Wilcoxon p against the FIMT-DD ensemble, and geometric-mean memory and time with their ratios. Table 15 and Figures 12–13 stay in the appendix. |
| Concise "Sensitivity and Trade-offs" with a figure? | **Yes, concisely.** It answers "too many hyperparameters" and "100× larger grid" up front, and gives a usable rule: tune G; the others trade accuracy for resources. The 3×7 figure cannot shrink to one column legibly. | New Figure 7: a dot plot of the 14 one-at-a-time changes × 3 measures (same layout as Figure 5), and one paragraph. Section 7 is renamed "Ablation and Sensitivity". Appendix F keeps both full figures. |

### Readability changes (main text)

- Paragraph headings in Sections 6–8 now state the finding ("BRIM is the most accurate method.", "Plasticity speeds up
  the recovery from drifts.", "Only the grace period matters much for accuracy."), so the paper can be skimmed.
- The contributions are a three-item list; Section 4 opens by mapping each component to the problem it solves.
- The abstract has shorter sentences and fewer numbers (memory as "2% to 39%").
- Secondary numbers that Tables 2 and 3 already show were cut from the prose.
- λ (fading factor) and D (maximum depth) are now defined; they were used without definition.
- Two ensemble details (one-hot encoding in SGBR; the SGBR-FIMT-DD reruns without memory measurement) moved to
  Appendices E and H.
- All 14 figures have ACM `\Description` alt text (camera-ready requirement; the acmart warnings are gone).

### Corrections

- "Without re-evaluation after a drift, OzaBag-BRIM is less accurate on 13 streams": the data give **12** (3 better,
  1 tie).
- SGBR: the list of streams where FIMT-DD is more accurate omitted **bike** (0.925 vs. 0.909).
- **Ensemble tests.** The section quoted Shaffer p-values on ranks among five ensembles. These depend on the other
  ensembles, which is the reason the paper gives for using Wilcoxon tests elsewhere. It now uses Wilcoxon tests against
  the FIMT-DD ensemble: OzaBag p = 0.016 (was "Shaffer 0.009"), SGBR p = 0.40 (was 0.50). Budget and noV variants are
  tested against the unbudgeted BRIM ensemble with Holm over the three variants. Consequence: SGBR-BRIM-1MB's loss
  (at most 0.005, on 13 of 16 streams) **is** significant after Holm (p = 0.037). It was described as "not significant
  after Shaffer's correction"; the text now says so. OzaBag-1MB and OzaBag-noV are at p = 0.052.

### Remaining risks, as a KDD reviewer would see them

1. **Novelty perception (largest).** Every component has a precedent, and the average accuracy comes from the leaves and
   the drift handling, not from plasticity. The evidence for plasticity is now in the main text, but the introduction
   could say earlier, in one sentence, that plasticity is insurance against late or missed drift detection, made
   affordable by the QOs and the budget.
2. ~~**Unequal tuning inside the ensembles.**~~ **Done** (same day, from the existing tuning runs; Appendix B,
   Table 6, and one sentence in Section 8). The tuning runs of the selected configurations reproduce the main ensemble
   runs exactly (largest difference in adjusted R² 0 over 120 runs). BRIM ensemble against FIMT-DD ensemble:

   | Ensemble | All 16 | Held-out 6 | LOSO + held-out 16 | Equal budget (27 random configs, 2,000 draws) | Untuned BRIM vs. LOSO FIMT-DD (10 tuning streams) |
   |---|---|---|---|---|---|
   | OzaBag | 12/4, p = 0.016 | 5/1, p = 0.16 | **11/5, p = 0.044** | ahead in 82%, tied 18%, **never behind** | 6/4, p = 0.38 |
   | SGBR | 10/6, p = 0.40 | 2/4, p = 0.84 | 9/7, p = 0.82 | ahead 57%, tied 28%, behind 15% | 3/7, p = 0.13 |

   Conclusion: neither ensemble result stems from the larger grid. One nuance is now in Appendix B: untuned BRIM is
   as accurate as tuned BRIM inside OzaBag (mean difference −0.001), but inside SGBR it loses 0.026 on average, because
   boosting needs the eager configuration (G = 50) that tuning selects. Memory cannot be checked this way: the tuning
   runs did not measure it.
3. Still open from section 4: the anonymized repository (P0, red placeholder), peak memory in the main runs, ADWIN on
   the unbounded standardized error (about 2,700 alarms on NZEnergy), and the notation clashes of k and R in Appendix G.

### Regenerated outputs (reproducible)

- `analysis/drift_recovery.py`: the figure is drawn 2×2 for one column; its tables and CSVs are unchanged.
- `analysis/plot_hyperparams.py`: adds `paper/figures/hyper_sensitivity_column.pdf`; the other two figures are unchanged.
- `analysis/robustness.py`: new `ensembles()` writes `paper/tables/robustness_ensembles.tex` (inlined as Table 3;
  `check_paper_tables.py` passes) and `results/summary/robustness_ensembles.csv`; new `ensemble_tuning()` writes
  `paper/tables/robustness_ensemble_tuning.tex` (inlined as Table 6) and `results/summary/robustness_ensemble_tuning.csv`.
  Its random draws use their own seed, so they do not depend on the single-tree draws.
- Nothing is committed.


---

## 7. Third pass (16 Dec 2026): the Introduction and its contributions

Reviewed the Introduction at commit `9e2ea54` of the paper repository. The compiled result is `build/paper/brim_kdd.pdf`.
The main text still ends on page 8, now with **no spare lines**: any addition must be offset by a cut.

### What was wrong

| Problem | Why a reviewer cares |
|---|---|
| Contribution 2 was one 50-word sentence listing five components, without saying which are new. | Reads as integration (W4). QO (Mastelini), adaptive leaves (AMRules) and background learners (ARF) are all prior work. |
| The answer to "what does plasticity buy?" was not in the Introduction. | It is the first question a reviewer asks (W3). The answer was only in Section 7. |
| The gap was "plastic trees exist only for classification". | Invites "so port it". The real gaps (drift detectors miss drifts; porting is too expensive) came later or not at all. |
| The problems the design solves were never named. | The five components looked like a list, not answers to problems. |
| Contribution 3 was a 70-word run-on with no numbers and no wall-time cost. | Nothing a reviewer could quote; leaving out the time cost looks selective. |

### What changed

- **P1** now motivates plasticity by the failure of detection: after 10 of 18 documented drifts the tree is not
  replaced (Table 7, "Replaced" column).
- **P2:** plastic trees remove this dependence on detection; they exist only for classification *because of cost*
  (637 MB / 80 s).
- **P3:** three named problems (per-node growth, a whole-model budget, robustness), each mapped to BRIM's mechanism.
- **Four contributions with bold titles**, each a claim with evidence and a section:
  1. the cost of plasticity for regression (Proposition 3.1);
  2. BRIM: "to our knowledge the first regression tree that revises its splits by restructuring, and the first plastic
     tree with a memory budget", with its new parts and its borrowed parts named separately;
  3. accuracy at a fraction of the memory, with p-values, the wall-time cost (0.3–2.5×) and the robustness checks;
  4. what plasticity buys: insurance against failed detection (17 of 18 drifts; SUP3A −0.40 vs. 0.23).
- **Conclusion:** the first paragraph was tightened by two lines and now says "insurance", as the Introduction does.

### To check

- **The "first" claims.** SGT re-splits inner nodes but replaces subtrees rather than restructuring them. No budgeted
  plastic tree is known. Check once more for 2025–2026 work, e.g., River and the PLASTIC authors' follow-ups.
- **"Detection is unreliable"** rests on BRIM's own ADWIN on 18 drifts. A reviewer may say a better detector would do.
  The rebuttal answer: the late and missed drifts are local, incremental or gradual (FriedmanLea, SUP2I, SUP3G), which
  are hard for any error-based detector.
