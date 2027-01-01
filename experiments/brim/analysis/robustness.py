#!/usr/bin/env python3
"""Robustness of the main comparison of BRIM with the baselines, from the raw results only.

The main experiments use configurations tuned on 10 of the 16 streams, and BRIM's grid is far larger than those of
the baselines. This script measures how much these choices matter, and tests BRIM against each baseline with tests
that do not depend on the other compared methods:

1. Held-out streams: the 6 main streams not used for tuning.
2. Leave-one-stream-out (LOSO) selection: for each method and each tuning stream s, the configuration with the best
   average rank of adjusted R^2 on the other 9 tuning streams (ties: higher median adjusted R^2, as in
   select_baselines.py) is evaluated on s, using its tuning runs (the same runs and seeds as the main experiments, so
   the values of the configurations selected on all 10 streams equal those of the main experiments). With the 6
   held-out streams, no value of a method then comes from a configuration selected on that stream.
3. Equal tuning budget: BRIM tuned on 18, 27 or 81 configurations drawn at random from its grid, with LOSO selection,
   against the LOSO-selected baselines on the tuning streams (2,000 draws each).
4. Untuned BRIM: its default configuration (results/raw/main_default_brim.csv, -V as in the grid) against the tuned
   baselines on all 16 streams.
5. Pairwise tests: two-sided Wilcoxon signed-rank tests of BRIM (and its variants) against each baseline over the 16
   streams, on adjusted R^2 and on the log ratios of final memory and wall time, Holm-corrected over the four
   baselines (Benavoli et al., JMLR 17, 2016: unlike mean-rank post-hoc tests, they do not depend on the other
   compared methods). The ablation variants are tested against BRIM in the same way, with the peak memory (Holm over
   the 11 variants).
6. Accuracy measure: per-stream ranks by adjusted R^2, RMSE and MAE.
7. Structural size estimate vs. the size measured with the SizeOf agent, drift counts, and small budgets: the size of a
   single leaf and the most leaves of the tree with 100 KB (results/raw/leaves.csv, scripts/run_leaves.sh).
8. BRIM as a base learner: each BRIM ensemble (OzaBag, SGBR) against the ensemble with FIMT-DD, with the same tests,
   and whether that comparison stems from the tuning (held-out streams, LOSO selection, equal tuning budget and untuned
   BRIM, from the tuning runs inside the ensembles, results/raw/ensemble_tuning/).

Writes results/summary/robustness_*.csv and
paper/tables/robustness_{summary,heldout,pairwise,ablation,ensembles,ensemble_tuning}.tex, and prints the numbers quoted
in the paper. Usage: python3 analysis/robustness.py  (about a minute)
"""
import glob
import os

import numpy as np
import pandas as pd
from scipy import stats

EXP_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RAW = os.path.join(EXP_DIR, "results", "raw")
SUMMARY = os.path.join(EXP_DIR, "results", "summary")
TABLES = os.path.join(EXP_DIR, "paper", "tables")
BASELINES = ["FIMTDD", "ORTO", "AMRules", "SGT"]
LABELS = {"FIMTDD": "FIMT-DD", "ORTO": "ORTO", "AMRules": "AMRules", "SGT": "SGT", "BRIM": r"\brim",
          "BRIM-1MB": r"\brim-1MB", "BRIM-100KB": r"\brim-100KB", "BRIM-fast": r"\brim-fast",
          "BRIM-default": r"\brim{} (default)"}
TUNING_KEYS = {"BRIM": "brim", "FIMTDD": "fimtdd", "ORTO": "orto", "AMRules": "amrules", "SGT": "sgt"}
BRIM_DEFAULT = "BRIM_g200_c1e-7_R200_k5_q0.25_D20_B5"
# The ablation variants by component, in the order of the ablation figure (analysis/plot_ablation.py)
ABLATION_GROUPS = [("Leaves", ["mean-leaf", "no-adaptive-leaf", "no-clipping"]),
                   ("Drift handling", ["no-guarded-replacement", "no-drift-detection", "no-drift-reevaluation"]),
                   ("Plasticity", ["no-reevaluation", "no-restructuring"]),
                   ("Observers and splits", ["no-QO", "no-attribute-subset", "multiway-nominal"])]
DRAWS = 2000
rng = np.random.default_rng(20261214)


def read_list(name):
    return [l.strip() for l in open(os.path.join(EXP_DIR, "configs", name)) if l.strip() and not l.startswith("#")]


TUNING = read_list("tuning_datasets.txt")
MAIN = read_list("main_datasets.txt")
HELD_OUT = [d for d in MAIN if d not in TUNING]


def holm(pvals):
    p = np.asarray(pvals, dtype=float)
    adj, running = np.empty_like(p), 0.0
    for i, idx in enumerate(np.argsort(p)):
        running = max(running, min(1.0, (len(p) - i) * p[idx]))
        adj[idx] = running
    return adj


def finite(x):
    """Diverged runs (non-finite adjusted R^2) as a very low value: they rank last and lose every comparison."""
    return np.nan_to_num(np.asarray(x, dtype=float), nan=-1e30, neginf=-1e30, posinf=-1e30)


def wilcoxon(a, b):
    a, b = finite(a), finite(b)
    if np.all(a == b):
        return 1.0
    return stats.wilcoxon(a, b, zero_method="wilcox", alternative="two-sided").pvalue


def ranks(values, higher_better=True):
    v = values.apply(finite) if higher_better else values
    sign = -1 if higher_better else 1
    return v.apply(lambda r: pd.Series(stats.rankdata(sign * r.values, method="average"), index=r.index), axis=1)


def friedman_p(r):
    n, k = r.shape
    chi2 = 12 * n / (k * (k + 1)) * (np.sum(r.mean().values ** 2) - k * (k + 1) ** 2 / 4)
    ff = (n - 1) * chi2 / (n * (k - 1) - chi2)
    return stats.f.sf(ff, k - 1, (k - 1) * (n - 1))


def geo(x):
    return float(np.exp(np.mean(np.log(np.asarray(x, dtype=float)))))


def means(path, col):
    raw = pd.read_csv(path)
    return raw.groupby(["dataset", "config"])[col].mean().unstack("config")


def load_tuning(key):
    raw = pd.concat([pd.read_csv(f) for f in glob.glob(os.path.join(RAW, "tuning", f"{key}_*.csv"))], ignore_index=True)
    grid = [l.split("\t")[0] for l in open(os.path.join(EXP_DIR, "configs", "tuning", f"{key}.tsv"))
            if l.strip() and not l.startswith("#")]
    m = raw.groupby(["dataset", "config"])["adj_r2"].mean().unstack("config").reindex(columns=grid).loc[TUNING]
    return m.replace([np.inf, -np.inf], np.nan).fillna(-np.inf), grid


def select(m, streams, configs=None):
    sub = m.loc[streams] if configs is None else m.loc[streams, configs]
    r = sub.apply(lambda row: pd.Series(stats.rankdata(-row.values, method="average"), index=row.index), axis=1)
    return pd.DataFrame({"avg": r.mean(), "med": sub.median()}).sort_values(["avg", "med"], ascending=[True, False]).index[0]


def fmt_p(p):
    return r"$<$0.001" if p < 0.001 else f"{p:.3f}"


def heading(title):
    print("\n" + "=" * 100 + "\n" + title + "\n" + "=" * 100)


def main():
    os.makedirs(SUMMARY, exist_ok=True)
    main_csv = os.path.join(RAW, "main.csv")
    adj, mem = means(main_csv, "adj_r2"), means(main_csv, "mem_final_bytes")
    tim, rmse, mae = means(main_csv, "learner_wall_s"), means(main_csv, "rmse"), means(main_csv, "mae")
    five = BASELINES + ["BRIM"]

    heading("1. Held-out streams (not used for tuning): " + ", ".join(HELD_OUT))
    for v in ["BRIM", "BRIM-1MB", "BRIM-100KB", "BRIM-fast"]:
        cols = BASELINES + [v]
        print(f"{v:11s} average rank among it and the 4 baselines: all 16 streams "
              f"{ranks(adj[cols]).mean()[v]:.2f}, held-out {ranks(adj.loc[HELD_OUT, cols]).mean()[v]:.2f}")
    print("held-out average ranks:", ranks(adj.loc[HELD_OUT, five]).mean().round(2).to_dict())
    for b in BASELINES:
        a, c = adj.loc[HELD_OUT, "BRIM"], adj.loc[HELD_OUT, b]
        print(f"  BRIM vs {b}: more accurate on {int((finite(a) > finite(c)).sum())}/6 (Wilcoxon p={wilcoxon(a, c):.4f})")

    heading("2. Leave-one-stream-out (LOSO) selection on the tuning streams")
    loso = pd.DataFrame(index=TUNING, columns=five, dtype=float)
    insample = pd.DataFrame(index=TUNING, columns=five, dtype=float)
    tuned = {}
    for meth in five:
        m, grid = load_tuning(TUNING_KEYS[meth])
        tuned[meth] = (m, grid)
        full = select(m, TUNING)
        insample[meth] = m.loc[TUNING, full]
        changed = 0
        for s in TUNING:
            c = select(m, [x for x in TUNING if x != s])
            changed += c != full
            loso.loc[s, meth] = m.loc[s, c]
        check = float((finite(insample[meth]) - finite(adj.loc[TUNING, meth])).__abs__().max())
        print(f"{meth}: selected {full}; LOSO changes the configuration on {changed}/10 streams; "
              f"max |tuning - main| of the selected configuration = {check:g}")
    drop = (insample - loso).apply(lambda col: col[np.isfinite(col)].mean())
    print("mean drop in adjusted R2 from in-sample to LOSO selection:", drop.round(3).to_dict())
    print("largest BRIM drop:", (insample["BRIM"] - loso["BRIM"]).idxmax(),
          round(float((insample["BRIM"] - loso["BRIM"]).max()), 3))
    heldout_values = pd.concat([loso, adj.loc[HELD_OUT, five]])
    r = ranks(heldout_values)
    print("fully held-out (LOSO + held-out streams), average ranks:", r.mean().round(2).to_dict(),
          f"Friedman p={friedman_p(r):.1e}")
    ps = [wilcoxon(heldout_values["BRIM"], heldout_values[b]) for b in BASELINES]
    loso_tests = {}
    for b, p, hp in zip(BASELINES, ps, holm(ps)):
        w = int((finite(heldout_values["BRIM"]) > finite(heldout_values[b])).sum())
        loso_tests[b] = (w, 16 - w, hp)
        print(f"  BRIM vs {b}: more accurate on {w}/16, Wilcoxon p={p:.4f}, Holm {hp:.4f}")

    heading("3. Equal tuning budget: BRIM tuned on a random subset of its grid (LOSO), against LOSO baselines")
    m_b, grid_b = tuned["BRIM"]
    budget_rows, r_budget = [], {}
    for budget in [18, 27, 81]:
        draws, avg, first = [], [], []
        for _ in range(DRAWS):
            cfgs = list(rng.choice(grid_b, size=budget, replace=False))
            tab = loso.copy()
            tab["BRIM"] = [m_b.loc[s, select(m_b, [x for x in TUNING if x != s], cfgs)] for s in TUNING]
            rr = ranks(tab).mean()
            draws.append(rr)
            avg.append(rr["BRIM"])
            first.append(rr["BRIM"] < rr[BASELINES].min())
        avg = np.array(avg)
        budget_rows.append({"budget": budget, "median_rank": np.median(avg), "p5": np.percentile(avg, 5),
                            "p95": np.percentile(avg, 95), "share_first": np.mean(first)})
        print(f"budget {budget:3d}: BRIM average rank among the 5 methods on the 10 tuning streams: median "
              f"{np.median(avg):.2f}, 5-95% [{np.percentile(avg, 5):.2f}, {np.percentile(avg, 95):.2f}]; "
              f"best of the 5 methods in {100 * np.mean(first):.1f}% of {DRAWS} draws")
        r_budget[budget] = pd.DataFrame(draws).median()
        print("            median average rank of each method:", r_budget[budget].round(2).to_dict())
    pd.DataFrame(budget_rows).to_csv(os.path.join(SUMMARY, "robustness_budget.csv"), index=False)

    heading("4. Untuned BRIM (default configuration) against the tuned baselines")
    dflt = means(os.path.join(RAW, "main_default_brim.csv"), "adj_r2")["BRIM-default"]
    print("max |default run - tuning run of the default| on the tuning streams:",
          float((dflt.loc[TUNING] - m_b.loc[TUNING, BRIM_DEFAULT]).abs().max()))
    tab = adj[BASELINES].copy()
    tab["BRIM-default"] = dflt
    r = ranks(tab)
    print("average ranks, 16 streams:", r.mean().round(2).to_dict(), f"Friedman p={friedman_p(r):.1e}")
    print("held-out streams:", ranks(tab.loc[HELD_OUT]).mean().round(2).to_dict())
    print("tuning streams:", ranks(tab.loc[TUNING]).mean().round(2).to_dict())
    ps = [wilcoxon(tab["BRIM-default"], tab[b]) for b in BASELINES]
    for b, p, hp in zip(BASELINES, ps, holm(ps)):
        print(f"  default BRIM vs {b}: more accurate on {int((finite(tab['BRIM-default']) > finite(tab[b])).sum())}/16, "
              f"p={p:.4f}, Holm {hp:.4f}")
    print(f"default vs selected BRIM: more accurate on {int((dflt > adj['BRIM']).sum())}/16, "
          f"p={wilcoxon(dflt, adj['BRIM']):.3f}")

    heading("5. Pairwise tests against each baseline (16 streams; Holm over the 4 baselines)")
    pair_rows = []
    for variant in ["BRIM", "BRIM-1MB", "BRIM-100KB", "BRIM-fast"]:
        for measure, table, log in [("adj_r2", adj, False), ("memory", mem, True), ("time", tim, True)]:
            ps, rows = [], []
            for b in BASELINES:
                if log:
                    lr = np.log(table[variant].values) - np.log(table[b].values)
                    p = stats.wilcoxon(lr).pvalue
                    better, worse, ratio = int((lr < 0).sum()), int((lr > 0).sum()), float(np.exp(lr.mean()))
                else:
                    a, c = finite(table[variant]), finite(table[b])
                    p, better, worse, ratio = wilcoxon(a, c), int((a > c).sum()), int((a < c).sum()), np.nan
                ps.append(p)
                rows.append(dict(variant=variant, measure=measure, baseline=b, better=better, worse=worse,
                                 geo_ratio=ratio, p=p))
            for row, hp in zip(rows, holm(ps)):
                row["p_holm"] = hp
                pair_rows.append(row)
    pairs = pd.DataFrame(pair_rows)
    pairs.to_csv(os.path.join(SUMMARY, "robustness_pairwise.csv"), index=False)
    print(pairs.round(4).to_string(index=False))

    heading("6. Accuracy measure: per-stream ranks by adjusted R2 vs. RMSE and MAE")
    cols = list(adj.columns)
    r_adj, r_rmse, r_mae = ranks(adj[cols]), ranks(rmse[cols], False), ranks(mae[cols], False)
    print("streams on which the ranks by RMSE differ from those by adjusted R2:", int((r_adj != r_rmse).any(axis=1).sum()))
    print("streams on which the ranks by MAE differ:", int((r_adj != r_mae).any(axis=1).sum()))
    r5 = ranks(mae[five], False)
    print("average ranks by MAE (BRIM and the 4 baselines):", r5.mean().round(2).to_dict(),
          f"Friedman p={friedman_p(r5):.1e}")
    ps = [wilcoxon(-mae["BRIM"], -mae[b]) for b in BASELINES]
    for b, p, hp in zip(BASELINES, ps, holm(ps)):
        print(f"  MAE: BRIM lower on {int((mae['BRIM'] < mae[b]).sum())}/16, p={p:.4f}, Holm {hp:.4f}")

    heading("7. Structural size estimate vs. measured size (main experiments), and drifts")
    raw = pd.read_csv(main_csv)
    b = raw[raw["config"].str.startswith("BRIM")].copy()
    b["ratio"] = b["est_final_bytes"] / b["mem_final_bytes"]
    print(b.groupby("config")["ratio"].describe()[["min", "25%", "50%", "75%", "max"]].round(3).to_string())
    big = b[b["mem_final_bytes"] > 1e6]
    print(f"all BRIM runs: median ratio {b['ratio'].median():.3f}; within 2%: {np.mean(abs(b['ratio'] - 1) <= .02):.2f}; "
          f"models above 1 MB: median {big['ratio'].median():.3f}, within 2%: {np.mean(abs(big['ratio'] - 1) <= .02):.2f}")
    print(raw[raw["config"] == "BRIM"].groupby("dataset")[["warnings", "drifts"]].mean().round(1).T.to_string())
    leaves = pd.read_csv(os.path.join(RAW, "leaves.csv"))
    replays = leaves[leaves["config"].str.endswith("100KB")].merge(raw, on=["dataset", "config", "seed"], suffixes=("", "_main"))
    assert len(leaves) == 2 * len(replays) == 12 * len(MAIN), "leaves.csv is incomplete"
    assert (replays["adj_r2"] == replays["adj_r2_main"]).all(), "leaves.csv does not replay the main runs"
    small = pd.DataFrame({"attributes": leaves.groupby("dataset")["attributes"].first()})
    for c in ["BRIM", "BRIM-fast"]:
        small[f"{c}: leaf (KB)"] = leaves[leaves["config"] == c].groupby("dataset")["est_bytes"].max() / 1e3
    for c in ["BRIM-100KB", "BRIM-fast-100KB"]:
        most = leaves[leaves["config"] == c].groupby("dataset")["max_leaves"]
        small[f"{c}: leaves"] = most.min().astype(str) + "-" + most.max().astype(str)
    for c in ["BRIM", "BRIM-100KB", "BRIM-fast-100KB"]:
        small[f"{c}: adj R2"] = adj[c]
    print("size of a single leaf just before its first split attempt, most leaves (min-max over the seeds), adjusted R2:")
    print(small.sort_values("attributes").round(3).to_string())

    heading("8. Ablation: each variant against BRIM (adjusted R2, 11 streams; Holm over the 11 variants)")
    abl = os.path.join(RAW, "ablation.csv")
    aadj, amem, atim = means(abl, "adj_r2"), means(abl, "mem_peak_bytes"), means(abl, "learner_wall_s")
    variants = [c for c in aadj.columns if c != "BRIM"]
    ps = [wilcoxon(aadj["BRIM"], aadj[v]) for v in variants]
    abl_rows = []
    for v, p, hp in zip(variants, ps, holm(ps)):
        a, c = finite(aadj["BRIM"]), finite(aadj[v])
        abl_rows.append(dict(variant=v, brim_better=int((a > c).sum()), brim_worse=int((a < c).sum()),
                             mean_diff=float((a - c).mean()), median_diff=float(np.median(a - c)), p=p, p_holm=hp,
                             mem_ratio=geo(amem[v] / amem["BRIM"]), time_ratio=geo(atim[v] / atim["BRIM"])))
    abl_tab = pd.DataFrame(abl_rows).sort_values("p")
    abl_tab.to_csv(os.path.join(SUMMARY, "robustness_ablation.csv"), index=False)
    print(abl_tab.round(4).to_string(index=False))
    # Tests of every variant against BRIM in all three measures (log ratios for memory and time), Holm over the
    # variants within each measure; read by plot_ablation.py for the p-values and the stars
    test_rows = []
    for short, table, log in [("adjr2", aadj, False), ("memory", amem, True), ("time", atim, True)]:
        ps = []
        for v in variants:
            if log:
                lr = np.log(table[v].values) - np.log(table["BRIM"].values)
                ps.append(1.0 if np.all(lr == 0) else stats.wilcoxon(lr).pvalue)
            else:
                ps.append(wilcoxon(table["BRIM"], table[v]))
        for v, p, hp in zip(variants, ps, holm(ps)):
            test_rows.append(dict(measure=short, variant=v, p=p, p_holm=hp))
    tests = pd.DataFrame(test_rows)
    tests.to_csv(os.path.join(SUMMARY, "robustness_ablation_tests.csv"), index=False)
    print("variants that differ significantly from BRIM (Wilcoxon-Holm, 0.05):",
          {s: sorted(tests[(tests.measure == s) & (tests.p_holm <= 0.05)].variant) for s in ["adjr2", "memory", "time"]})
    ds = list(aadj.index)
    ml, fm = aadj.loc[ds, "mean-leaf"], adj.loc[ds, "FIMTDD"]
    print(f"BRIM with mean leaves vs. tuned FIMT-DD (mean leaves) on the 11 ablation streams: more accurate on "
          f"{int((ml > fm).sum())}/11, p={wilcoxon(ml, fm):.3f}")
    nr = aadj.loc[ds, "no-reevaluation"]
    print(f"no-reevaluation vs. tuned AMRules: more accurate on {int((finite(nr) > finite(adj.loc[ds, 'AMRules'])).sum())}/11; "
          f"vs. FIMT-DD on {int((nr > fm).sum())}/11")

    # ---- LaTeX tables ----
    # Every number of the ablation (Figure fig:ablation prints the means and W/L), by component
    by_variant = abl_tab.set_index("variant")
    p_of = tests.set_index(["measure", "variant"])["p_holm"]
    assert sorted(v for _, vs in ABLATION_GROUPS for v in vs) == sorted(variants), "ABLATION_GROUPS misses a variant"
    lines = [r"\begin{tabular}{lrrrrrrrr}", r"\toprule",
             r" & \multicolumn{4}{c}{Adjusted $R^2$} & \multicolumn{2}{c}{Peak memory} & \multicolumn{2}{c}{Wall time} \\",
             r"\cmidrule(lr){2-5} \cmidrule(lr){6-7} \cmidrule(lr){8-9}",
             r"Variant & W/L & mean $\Delta$ & median $\Delta$ & $p$ & ratio & $p$ & ratio & $p$ \\"]
    for group, names in ABLATION_GROUPS:
        lines += [r"\midrule", rf"\multicolumn{{9}}{{l}}{{\emph{{{group}}}}} \\"]
        for v in names:
            r = by_variant.loc[v]
            deltas = " & ".join("$" + f"{-r[c]:.3f}".replace("-0.000", "0.000") + "$" for c in ["mean_diff", "median_diff"])
            lines.append(f"{v} & {r['brim_better']:.0f}/{r['brim_worse']:.0f} & {deltas} & {fmt_p(p_of['adjr2', v])} & "
                         f"{r['mem_ratio']:.2f} & {fmt_p(p_of['memory', v])} & {r['time_ratio']:.2f} & "
                         f"{fmt_p(p_of['time', v])} \\\\")
    lines += [r"\bottomrule", r"\end{tabular}"]
    with open(os.path.join(TABLES, "robustness_ablation.tex"), "w") as f:
        f.write("\n".join(lines) + "\n")

    geo_mem = {c: geo(mem[c]) / 1e3 for c in mem.columns}
    geo_time = {c: geo(tim[c]) for c in tim.columns}
    pr = pairs.set_index(["variant", "measure", "baseline"])
    r_all, r_ho, r_loso = ranks(adj[five]).mean(), ranks(adj.loc[HELD_OUT, five]).mean(), ranks(heldout_values).mean()
    r_equal = r_budget[18]
    assert np.allclose(r_equal, r_budget[27]), "the table has one equal-budget column for 18 and 27 configurations"

    def mark(variant, measure, baseline):
        row = pr.loc[(variant, measure, baseline)]
        if row["p_holm"] >= 0.05:
            return ""
        return r"$^{\ast}$" if row["better"] > row["worse"] else r"$^{\dagger}$"

    lines = [r"\begin{tabular}{lrrrrrrrr}", r"\toprule",
             r" & \multicolumn{4}{c}{Avg.\ rank of $\bar R^2$} & \multicolumn{2}{c}{\brim{} vs.\ method} & & \\",
             r"\cmidrule(lr){2-5} \cmidrule(lr){6-7}",
             r" & & held- & & equal & & & Mem. & Time \\",
             r"Method & all & out & LOSO & budget & W/L & $p$ & (KB) & (s) \\", r"\midrule"]
    for m_ in BASELINES:
        row = pr.loc[("BRIM", "adj_r2", m_)]
        lines.append(f"{LABELS[m_]} & {r_all[m_]:.2f} & {r_ho[m_]:.2f} & {r_loso[m_]:.2f} & {r_equal[m_]:.2f} & "
                     f"{int(row['better'])}/{int(row['worse'])} & {fmt_p(row['p_holm'])} & "
                     f"{geo_mem[m_]:,.0f}".replace(",", "{,}") + f"{mark('BRIM', 'memory', m_)} & {geo_time[m_]:.2f}{mark('BRIM', 'time', m_)} \\\\")
    lines.append(f"\\brim & \\textbf{{{r_all['BRIM']:.2f}}} & \\textbf{{{r_ho['BRIM']:.2f}}} & "
                 f"\\textbf{{{r_loso['BRIM']:.2f}}} & \\textbf{{{r_equal['BRIM']:.2f}}} & -- & -- & "
                 f"{geo_mem['BRIM']:,.0f} & {geo_time['BRIM']:.2f} \\\\")
    lines.append(r"\midrule")
    for v in ["BRIM-1MB", "BRIM-100KB"]:
        cols_v = BASELINES + [v]
        lines.append(f"{LABELS[v]} & {ranks(adj[cols_v]).mean()[v]:.2f} & {ranks(adj.loc[HELD_OUT, cols_v]).mean()[v]:.2f} & "
                     f"-- & -- & -- & -- & {geo_mem[v]:,.0f} & {geo_time[v]:.2f} \\\\")
    lines.append(f"{LABELS['BRIM-default']} & {ranks(tab).mean()['BRIM-default']:.2f} & "
                 f"{ranks(tab.loc[HELD_OUT]).mean()['BRIM-default']:.2f} & -- & -- & -- & -- & -- & -- \\\\")
    lines += [r"\bottomrule", r"\end{tabular}"]
    with open(os.path.join(TABLES, "robustness_summary.tex"), "w") as f:
        f.write("\n".join(lines) + "\n")

    # Fully held-out values per stream, with the untuned BRIM
    hv = heldout_values.copy()
    hv["BRIM-default"] = dflt
    hv = hv.loc[MAIN]
    rk = ranks(hv[five])
    lines = [r"\begin{tabular}{lrrrrrr}", r"\toprule",
             "Dataset & " + " & ".join(LABELS[c] for c in five) + r" & \brim{} (default) \\", r"\midrule"]
    for d in MAIN:
        best = max(finite(hv.loc[d, five]))
        cells = []
        for c in five + ["BRIM-default"]:
            v = hv.loc[d, c]
            s = r"$<\!-10$" if (not np.isfinite(v)) or v < -10 else f"{v:.3f}"
            cells.append(f"\\textbf{{{s}}}" if c in five and finite([v])[0] == best else s)
        tag = "" if d in HELD_OUT else r"$^{\circ}$"
        lines.append(f"{d}{tag} & " + " & ".join(cells) + r" \\")
    lines.append(r"\midrule")
    lines.append("Avg.\\ rank & " + " & ".join(f"{rk.mean()[c]:.2f}" for c in five) +
                 f" & ({ranks(tab).mean()['BRIM-default']:.2f}) \\\\")
    lines += [r"\bottomrule", r"\end{tabular}"]
    with open(os.path.join(TABLES, "robustness_heldout.tex"), "w") as f:
        f.write("\n".join(lines) + "\n")
    hv.to_csv(os.path.join(SUMMARY, "robustness_heldout.csv"))

    # Pairwise tests of the BRIM variants against each baseline
    lines = [r"\begin{tabular}{ll" + "r" * 12 + "}", r"\toprule",
             r" & & \multicolumn{4}{c}{Adjusted $R^2$} & \multicolumn{4}{c}{Final memory} & \multicolumn{4}{c}{Wall time} \\",
             r"\cmidrule(lr){3-6} \cmidrule(lr){7-10} \cmidrule(lr){11-14}",
             r"Variant & & " + " & ".join(LABELS[b] for b in BASELINES) * 1 + " & " +
             " & ".join(LABELS[b] for b in BASELINES) + " & " + " & ".join(LABELS[b] for b in BASELINES) + r" \\",
             r"\midrule"]
    for v in ["BRIM", "BRIM-1MB", "BRIM-100KB", "BRIM-fast"]:
        wl = [f"{int(pr.loc[(v, me, b)]['better'])}/{int(pr.loc[(v, me, b)]['worse'])}"
              for me in ["adj_r2", "memory", "time"] for b in BASELINES]
        pv = [fmt_p(pr.loc[(v, me, b)]["p_holm"]) for me in ["adj_r2", "memory", "time"] for b in BASELINES]
        lines.append(f"{LABELS[v]} & W/L & " + " & ".join(wl) + r" \\")
        lines.append(r" & $p$ & " + " & ".join(pv) + r" \\")
    lines += [r"\bottomrule", r"\end{tabular}"]
    with open(os.path.join(TABLES, "robustness_pairwise.tex"), "w") as f:
        f.write("\n".join(lines) + "\n")
    print("\nwrote paper/tables/robustness_{summary,heldout,pairwise}.tex and results/summary/robustness_*.csv")
    ensembles()
    ensemble_tuning()


ENSEMBLES = [("OzaBag", "OzaBag, 10 trees"), ("SGBR", "SGBR, 100 trees")]


def fmt_size(x):
    """Memory in MB or time in s: two decimals below 10, one below 100, none above."""
    return f"{x:.2f}" if x < 10 else f"{x:.1f}" if x < 100 else f"{x:.0f}"


def fmt_ratio(x):
    """Two significant digits, keeping trailing zeros (0.10, 0.097, 0.0078); one decimal from 1 on."""
    return f"{x:.1f}" if x >= 1 else f"{x:.{max(0, 1 - int(np.floor(np.log10(x))))}f}"
ENSEMBLE_MEMBERS = [("FIMTDD", "FIMT-DD"), ("BRIM", r"\brim"), ("BRIM-1MB", r"\brim-1MB"),
                    ("BRIM-100KB", r"\brim-100KB"), ("BRIM-noV", r"\brim-noV")]


def ensembles():
    """BRIM as the base learner of OzaBag and SGBR (results/raw/ensemble.csv), for the summary table of the paper: per
    ensemble, the average rank of adjusted R^2 among the five ensembles of its kind, the two-sided Wilcoxon signed-rank
    test of each BRIM ensemble against the ensemble with FIMT-DD over the 16 streams (adjusted R^2, and the log ratios of
    final memory and wall time; one baseline, so no correction), and the geometric means of memory and time with their
    ratio to the FIMT-DD ensemble. Writes results/summary/robustness_ensembles.csv and
    paper/tables/robustness_ensembles.tex."""
    heading("BRIM as a base learner: each BRIM ensemble against the ensemble with FIMT-DD (Wilcoxon, 16 streams)")
    path = os.path.join(RAW, "ensemble.csv")
    adj, mem, tim = (means(path, c) for c in ["adj_r2", "mem_final_bytes", "learner_wall_s"])
    rows, lines = [], [r"\begin{tabular}{lrrrrrrr}", r"\toprule",
                       r" & Rank & \multicolumn{2}{c}{vs.\ FIMT-DD} & \multicolumn{2}{c}{Memory} & "
                       r"\multicolumn{2}{c}{Time} \\",
                       r"\cmidrule(lr){3-4} \cmidrule(lr){5-6} \cmidrule(lr){7-8}",
                       r"Base learner & $\bar R^2$ & W/L & $p$ & MB & ratio & s & ratio \\"]
    for ens, title in ENSEMBLES:
        cols = [f"{ens}-{m}" for m, _ in ENSEMBLE_MEMBERS]
        base = cols[0]
        avg = ranks(adj[cols]).mean()
        lines += [r"\midrule", rf"\multicolumn{{8}}{{l}}{{\emph{{{title}}}}} \\"]
        for (member, label), col in zip(ENSEMBLE_MEMBERS, cols):
            gm, gt = geo(mem[col]) / 1e6, geo(tim[col])
            rank = rf"\textbf{{{avg[col]:.2f}}}" if avg[col] == avg.min() else f"{avg[col]:.2f}"
            if col == base:
                lines.append(f"{label} & {rank} & -- & -- & {fmt_size(gm)} & -- & {fmt_size(gt)} & -- \\\\")
                continue
            row = dict(ensemble=ens, base_learner=member, avg_rank_adj_r2=avg[col])
            for key, a, b in [("adj_r2", finite(adj[col]), finite(adj[base])),
                              ("memory", np.log(mem[col].values), np.log(mem[base].values)),
                              ("time", np.log(tim[col].values), np.log(tim[base].values))]:
                better = a > b if key == "adj_r2" else a < b
                worse = a < b if key == "adj_r2" else a > b
                row |= {f"{key}_better": int(better.sum()), f"{key}_worse": int(worse.sum()),
                        f"{key}_p": wilcoxon(a, b)}
            row |= dict(adj_r2_mean_diff=float(np.mean(adj[col] - adj[base])), memory_geo_mb=gm, time_geo_s=gt,
                        memory_ratio=gm / (geo(mem[base]) / 1e6), time_ratio=gt / geo(tim[base]))
            rows.append(row)

            def mark(key):  # significantly smaller/faster (*) or larger/slower (dagger) than the FIMT-DD ensemble
                if row[f"{key}_p"] >= 0.05:
                    return ""
                return r"$^{\ast}$" if row[f"{key}_better"] > row[f"{key}_worse"] else r"$^{\dagger}$"
            lines.append(f"{label} & {rank} & {row['adj_r2_better']}/{row['adj_r2_worse']} & {fmt_p(row['adj_r2_p'])} & "
                         f"{fmt_size(gm)}{mark('memory')} & {fmt_ratio(row['memory_ratio'])} & "
                         f"{fmt_size(gt)}{mark('time')} & {fmt_ratio(row['time_ratio'])} \\\\")
            print(f"{col:20s} rank {avg[col]:.2f}  R2 {row['adj_r2_better']}/{row['adj_r2_worse']} "
                  f"(mean diff {row['adj_r2_mean_diff']:+.3f}) p={row['adj_r2_p']:.4f} | memory {gm:.3g} MB, "
                  f"x{row['memory_ratio']:.3f}, p={row['memory_p']:.2g} | time {gt:.3g} s, x{row['time_ratio']:.2f}, "
                  f"p={row['time_p']:.2g}")
    lines += [r"\bottomrule", r"\end{tabular}"]
    pd.DataFrame(rows).to_csv(os.path.join(SUMMARY, "robustness_ensembles.csv"), index=False)
    with open(os.path.join(TABLES, "robustness_ensembles.tex"), "w") as f:
        f.write("\n".join(lines) + "\n")
    print("wrote paper/tables/robustness_ensembles.tex and results/summary/robustness_ensembles.csv")


def load_ensemble_tuning(key, streams):
    """Adjusted R^2 (mean over the seeds) of every configuration of the base learner's grid inside an ensemble
    (results/raw/ensemble_tuning/<key>_*.csv) on the given streams (rows), as in select_ensembles.py: a run that
    diverged, failed or reached the time limit counts as -infinity, and so does the mean over the seeds that includes
    it."""
    grid = [l.split("\t")[0] for l in open(os.path.join(EXP_DIR, "configs", "ensemble_tuning", f"{key}.tsv"))
            if l.strip() and not l.startswith("#")]
    raw = pd.concat([pd.read_csv(f) for f in glob.glob(os.path.join(RAW, "ensemble_tuning", f"{key}_*.csv"))],
                    ignore_index=True)
    raw = raw[raw["dataset"].isin(streams)]
    raw["adj_r2"] = pd.to_numeric(raw["adj_r2"], errors="coerce").fillna(-np.inf)
    index = pd.MultiIndex.from_product([streams, grid, sorted(raw["seed"].unique())],
                                       names=["dataset", "config", "seed"])
    runs = raw.groupby(["dataset", "config", "seed"])["adj_r2"].mean().reindex(index).fillna(-np.inf)
    return runs.groupby(["dataset", "config"]).mean().unstack("config").loc[streams, grid]


def loso_values(values, subset):
    """values: streams x configurations. For each stream, the value of the configuration of subset (column indices) with
    the best average rank on the other streams, ties broken by the higher median: select() for a subset, vectorized."""
    sub = values[:, subset]
    r = stats.rankdata(-sub, axis=1, method="average")
    out = np.empty(len(values))
    for i in range(len(values)):
        keep = np.arange(len(values)) != i
        out[i] = sub[i, np.lexsort((-np.median(sub[keep], axis=0), r[keep].mean(axis=0)))[0]]
    return out


def ensemble_tuning():
    """Whether the comparison of the BRIM and FIMT-DD ensembles stems from the tuning, from the existing runs only (the
    tuning runs inside each ensemble record adjusted R^2 but not memory). As for the single trees: (1) the 6 held-out
    streams; (2) LOSO selection on the 10 tuning streams, with the held-out streams; (3) BRIM tuned on as many
    configurations as FIMT-DD (27, drawn at random from its grid, 2,000 draws), with LOSO selection, against the
    LOSO-selected FIMT-DD on the tuning streams; (4) BRIM's default configuration against the LOSO-selected FIMT-DD on
    the tuning streams (runs of the default configuration exist only there). Each BRIM ensemble is compared with the
    FIMT-DD ensemble of its kind with the Wilcoxon signed-rank test. Writes results/summary/robustness_ensemble_tuning.csv
    and paper/tables/robustness_ensemble_tuning.tex."""
    heading("Ensembles: held-out streams, LOSO selection, equal tuning budget and untuned BRIM (adjusted R^2)")
    streams = read_list("ensemble_tuning_datasets.txt")
    held_out = [d for d in MAIN if d not in streams]
    main_runs = means(os.path.join(RAW, "ensemble.csv"), "adj_r2")
    draws_rng = np.random.default_rng(20261215)
    rows = []
    for ens, key in [("OzaBag", "oza"), ("SGBR", "sgbr")]:
        mb, mf = load_ensemble_tuning(f"{key}_brim", streams), load_ensemble_tuning(f"{key}_fimtdd", streams)
        sb, sf = select(mb, streams), select(mf, streams)
        b, f = main_runs[f"{ens}-BRIM"], main_runs[f"{ens}-FIMTDD"]
        # The selection reproduces the main ensembles, whose runs on the tuning streams are the tuning runs
        assert np.array_equal(mb[sb].values, b.loc[streams].values), (ens, sb)
        assert np.array_equal(mf[sf].values, f.loc[streams].values), (ens, sf)
        loso = {}
        for name, m, selected in [("BRIM", mb, sb), ("FIMTDD", mf, sf)]:
            configs = {s: select(m, [t for t in streams if t != s]) for s in streams}
            loso[name] = pd.Series({s: m.loc[s, c] for s, c in configs.items()})
            changed = sum(c != selected for c in configs.values())
            print(f"{ens}-{name}: LOSO changes the configuration on {changed} of {len(streams)} tuning streams, mean "
                  f"change of adjusted R^2 {np.mean(finite(loso[name]) - finite(m[selected])):+.3f}")
        default = mb[f"{ens}-{BRIM_DEFAULT}"]
        row = dict(ensemble=ens, brim_selected=sb, fimtdd_selected=sf,
                   default_vs_selected_brim_mean_diff=float(np.mean(default - mb[sb])))
        for name, x, y in [("all", b.loc[MAIN], f.loc[MAIN]), ("held_out", b.loc[held_out], f.loc[held_out]),
                           ("loso_held_out", pd.concat([loso["BRIM"], b.loc[held_out]]),
                            pd.concat([loso["FIMTDD"], f.loc[held_out]])),
                           ("untuned", default, loso["FIMTDD"])]:
            fx, fy = finite(x), finite(y)
            both = np.isfinite(np.asarray(x, dtype=float)) & np.isfinite(np.asarray(y, dtype=float))
            row |= {f"{name}_n": len(fx), f"{name}_wins": int((fx > fy).sum()), f"{name}_losses": int((fx < fy).sum()),
                    f"{name}_mean_diff": float(np.mean((np.asarray(x) - np.asarray(y))[both])),
                    f"{name}_p": wilcoxon(x, y)}
            print(f"{ens} {name:14s} BRIM vs FIMT-DD: {row[f'{name}_wins']}/{row[f'{name}_losses']} of {len(fx)} "
                  f"streams, mean difference {row[f'{name}_mean_diff']:+.3f}, p={row[f'{name}_p']:.4f}")
        size = mf.shape[1]  # FIMT-DD's grid
        reference = finite(loso["FIMTDD"].loc[streams])
        wins, losses = [], []
        for _ in range(DRAWS):
            v = loso_values(mb.values, draws_rng.choice(mb.shape[1], size=size, replace=False))
            wins.append(int((v > reference).sum()))
            losses.append(int((v < reference).sum()))
        wins, losses = np.array(wins), np.array(losses)
        row |= dict(equal_budget_size=size, equal_budget_ahead=float(np.mean(wins > losses)),
                    equal_budget_tied=float(np.mean(wins == losses)), equal_budget_behind=float(np.mean(wins < losses)),
                    equal_budget_median_wins=float(np.median(wins)))
        print(f"{ens} equal budget ({size} configurations, {DRAWS} draws): BRIM ahead in "
              f"{row['equal_budget_ahead']:.1%}, tied in {row['equal_budget_tied']:.1%}, behind in "
              f"{row['equal_budget_behind']:.1%} of the draws (median {np.median(wins):.0f} wins of {len(streams)}); "
              f"default vs selected BRIM: mean difference {row['default_vs_selected_brim_mean_diff']:+.3f}")
        rows.append(row)
    pd.DataFrame(rows).to_csv(os.path.join(SUMMARY, "robustness_ensemble_tuning.csv"), index=False)

    lines = [r"\begin{tabular}{lrrrrrrrrrr}", r"\toprule",
             r" & \multicolumn{2}{c}{All} & \multicolumn{2}{c}{Held-out} & \multicolumn{2}{c}{LOSO} & "
             r"\multicolumn{2}{c}{Equal budget} & \multicolumn{2}{c}{Untuned \brim} \\",
             r"\cmidrule(lr){2-3} \cmidrule(lr){4-5} \cmidrule(lr){6-7} \cmidrule(lr){8-9} \cmidrule(lr){10-11}",
             r"Ensemble & W/L & $p$ & W/L & $p$ & W/L & $p$ & ahead & tied & W/L & $p$ \\", r"\midrule"]
    for row in rows:
        cells = []
        for name in ["all", "held_out", "loso_held_out"]:
            cells += [f"{row[f'{name}_wins']}/{row[f'{name}_losses']}", fmt_p(row[f"{name}_p"])]
        cells += [f"{100 * row['equal_budget_ahead']:.0f}\\%", f"{100 * row['equal_budget_tied']:.0f}\\%",
                  f"{row['untuned_wins']}/{row['untuned_losses']}", fmt_p(row["untuned_p"])]
        lines.append(f"{row['ensemble']} & " + " & ".join(cells) + r" \\")
    lines += [r"\bottomrule", r"\end{tabular}"]
    with open(os.path.join(TABLES, "robustness_ensemble_tuning.tex"), "w") as f:
        f.write("\n".join(lines) + "\n")
    print("wrote paper/tables/robustness_ensemble_tuning.tex and results/summary/robustness_ensemble_tuning.csv")


if __name__ == "__main__":
    main()
