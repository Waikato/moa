#!/usr/bin/env python3
"""Accuracy right after drifts and in the worst windows, from the windowed runs of scripts/run_windowed.sh.

Reads results/raw/windowed/<dataset>.<method>.<seed>.csv.gz (consecutive windows of 100 instances: the number of
evaluated instances, the sums of absolute and squared errors, of squared deviations of the target from its running
mean, of the target and of its square, and BRIM's drift counters; see src/WindowedBenchmark.java), checks that the
windows add up to the final measures of the main and ablation runs, and computes:

1. Recovery after drifts, on the streams of configs/drift_positions.tsv (18 drifts on 7 streams). For each drift, method and K in {2,000, 10,000}, the R^2 over the K instances
   that follow the end of the drift, relative to the variance of the target over these instances (the same for all
   methods, so that R^2 ranks the methods as the MSE does), averaged over the seeds. The methods are ranked on each
   drift, and BRIM is compared with each method with the Wilcoxon signed-rank test over the drifts, Holm-corrected.
   Drifts of the same stream are not independent, so the per-stream means are reported too.
2. Worst windows, on all 16 streams: per run, the standardized RMSE (RMSE divided by the standard deviation of the
   stream's target) of the worst block of max(500, n/100) instances after the first 10% of the stream, averaged over
   the seeds; methods are ranked and tested as above, over the 16 streams.
3. BRIM's drift detection: the delay from the start of each drift to the first detected drift, and to the first
   replacement of the tree by the background tree, before the next drift of the stream starts.

Writes results/summary/drift_recovery_{events,streams,worst,tests}.csv, paper/tables/drift_recovery.tex and
paper/figures/drift_recovery.pdf (one drift per mechanism, sized for one column of the paper).
Usage: python3 analysis/drift_recovery.py
"""
import glob
import os

import numpy as np
import pandas as pd
from scipy import stats

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt

EXP_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RAW = os.path.join(EXP_DIR, "results", "raw")
SUMMARY = os.path.join(EXP_DIR, "results", "summary")
KS = [2000, 10000]
LABELS = {"FIMTDD": "FIMT-DD", "BRIM": r"\brim"}
# Figure: three categorical hues of the validated default palette (dataviz skill, references/palette.md; the first
# three slots pass the all-pairs checks needed by small multiples) plus a grey context line, and dash patterns as a
# second encoding
FIG_SERIES = [("BRIM", "BRIM", "#257de0", "-"), ("no-reevaluation", "BRIM without re-evaluation", "#f47230", "--"),
              ("no-restructuring", "BRIM with subtree replacement", "#00b894", "-."),
              ("FIMTDD", "FIMT-DD", "#8c8c8c", ":")]
# One drift per mechanism: global abrupt drift, detected and followed by a replacement (FriedmanGra, 35K); local drift
# detected late, without replacement (FriedmanLea, 50K); the last drift of SUP3A, which ADWIN detects late (49K
# instances after its start, median over the seeds), and the last drift of SUP3G, which it does not detect
FIG_DRIFTS = [("FriedmanGra", 0, "FriedmanGra: abrupt, detected"),
              ("FriedmanLea", 1, "FriedmanLea: local, detected late"),
              ("SUP3A", 2, "SUP3A: abrupt, detected late"),
              ("SUP3G", 2, "SUP3G: gradual, undetected")]


def holm(pvals):
    p = np.asarray(pvals, dtype=float)
    adj, running = np.empty_like(p), 0.0
    for i, idx in enumerate(np.argsort(p)):
        running = max(running, min(1.0, (len(p) - i) * p[idx]))
        adj[idx] = running
    return adj


def finite(x, bad):
    return np.nan_to_num(np.asarray(x, dtype=float), nan=bad, posinf=bad, neginf=bad)


def wilcoxon(a, b):
    if np.allclose(a, b):
        return 1.0
    return stats.wilcoxon(a, b, zero_method="wilcox").pvalue


def ranks(table, higher_better):
    bad = -np.inf if higher_better else np.inf
    sign = -1 if higher_better else 1
    return table.apply(lambda r: pd.Series(stats.rankdata(sign * finite(r.values, bad), method="average"),
                                           index=r.index), axis=1)


def methods():
    return [l.split("\t")[0] for l in open(os.path.join(EXP_DIR, "configs", "windowed_methods.tsv"))
            if l.strip() and not l.startswith("#")]


def drift_positions():
    rows = []
    for line in open(os.path.join(EXP_DIR, "configs", "drift_positions.tsv")):
        if not line.strip() or line.startswith("#"):
            continue
        dataset, kind, spans = line.rstrip("\n").split("\t")
        for i, span in enumerate(spans.split(",")):
            start, end = (int(x) for x in span.split("-"))
            rows.append(dict(dataset=dataset, kind=kind, drift=i, start=start, end=end))
    return pd.DataFrame(rows)


def load_runs():
    runs = {}
    for path in sorted(glob.glob(os.path.join(os.environ.get("WINDOWED_DIR", os.path.join(RAW, "windowed")),
                                              "*.csv.gz"))):
        w = pd.read_csv(path)
        key = (w.loc[0, "dataset"], w.loc[0, "config"], int(w.loc[0, "seed"]))
        runs[key] = w
    return runs


def check_totals(runs):
    """The windows of a run add up to the final MAE and RMSE of the same run in main.csv or ablation.csv."""
    ref = pd.concat([pd.read_csv(os.path.join(RAW, f)) for f in ["main.csv", "ablation.csv"]])
    ref = ref.drop_duplicates(["dataset", "config", "seed"]).set_index(["dataset", "config", "seed"])
    worst, checked = 0.0, 0
    for key, w in runs.items():
        if key not in ref.index:
            continue
        n = w.n.sum()
        for col, value in [("mae", w.sum_abs_err.sum() / n), ("rmse", np.sqrt(w.sum_sq_err.sum() / n))]:
            r = ref.loc[key, col]
            if np.isfinite(r) and np.isfinite(value) and r != 0:
                worst = max(worst, abs(value - r) / abs(r))
        checked += 1
    print(f"checked {checked} of {len(runs)} runs against main.csv/ablation.csv: largest relative difference "
          f"of MAE or RMSE {worst:.1e}")


def period_sums(w, lo, hi):
    """Sums over the windows ending in (lo, hi]."""
    sel = w[(w.end > lo) & (w.end <= hi)]
    return sel.n.sum(), sel.sum_sq_err.sum(), sel.sum_y.sum(), sel.sum_y2.sum()


def recovery(runs, meths, drifts):
    rows = []
    for _, d in drifts.iterrows():
        for k in KS:
            for m in meths:
                seeds = [s for (ds, mm, s) in runs if ds == d.dataset and mm == m]
                values = []
                for s in seeds:
                    n, sse, sy, syy = period_sums(runs[(d.dataset, m, s)], d.end, d.end + k)
                    sst = syy - sy * sy / n
                    values.append(1 - sse / sst if np.isfinite(sse) else -np.inf)
                if values:
                    rows.append(dict(dataset=d.dataset, kind=d.kind, drift=d.drift, start=d.start, end=d.end, K=k,
                                     method=m, r2=float(np.mean(values))))
    return pd.DataFrame(rows)


def worst_windows(runs, meths):
    rows = []
    datasets = sorted({ds for (ds, _, _) in runs})
    for ds in datasets:
        for m in meths:
            values = []
            for (dd, mm, s), w in runs.items():
                if dd != ds or mm != m:
                    continue
                n_total = w.n.sum()
                std = np.sqrt(w.sum_y2.sum() / n_total - (w.sum_y.sum() / n_total) ** 2)
                block = max(5, int(round(n_total / 100 / 100)))  # windows of 100 instances per block
                b = np.arange(len(w)) // block
                g = w.groupby(b).agg(end=("end", "max"), n=("n", "sum"), sse=("sum_sq_err", "sum"))
                g = g[(g.end > 0.1 * n_total) & (g.n >= 0.5 * block * 100)]
                rmse = np.sqrt(g.sse / g.n) / std
                values.append(float(np.max(finite(rmse.values, np.inf))))
            if values:
                rows.append(dict(dataset=ds, method=m, worst_std_rmse=float(np.mean(values))))
    return pd.DataFrame(rows)


def detection(runs, drifts):
    """BRIM's first detected drift and first replacement after the start of each drift, counted only until the next
    drift of the stream starts (or the stream ends)."""
    rows = []
    for _, d in drifts.iterrows():
        later = drifts[(drifts.dataset == d.dataset) & (drifts.start > d.start)].start
        horizon = later.min() if len(later) else np.inf
        for (ds, m, s), w in runs.items():
            if ds != d.dataset or m != "BRIM":
                continue
            before = w[w.end <= d.start]
            base_d = before.drifts.iloc[-1] if len(before) else 0
            base_r = before.replacements.iloc[-1] if len(before) else 0
            after = w[(w.end > d.start) & (w.end <= horizon)]
            det = after[after.drifts > base_d]
            rep = after[after.replacements > base_r]
            rows.append(dict(dataset=ds, drift=d.drift, seed=s,
                             detect_delay=int(det.end.iloc[0] - d.start) if len(det) else np.nan,
                             replace_delay=int(rep.end.iloc[0] - d.start) if len(rep) else np.nan))
    return pd.DataFrame(rows)


def compare(table, higher_better, meths, label):
    """table: rows = units (drifts or streams), columns = methods. Average ranks and BRIM vs. each method."""
    r = ranks(table[meths], higher_better)
    others = [m for m in meths if m != "BRIM"]
    bad = -1e30 if higher_better else 1e30
    ps, rows = [], []
    for m in others:
        a, b = finite(table["BRIM"], bad), finite(table[m], bad)
        better = int((a > b).sum()) if higher_better else int((a < b).sum())
        worse = int((a < b).sum()) if higher_better else int((a > b).sum())
        ps.append(wilcoxon(a, b))
        rows.append(dict(analysis=label, method=m, brim_better=better, brim_worse=worse))
    for row, p, hp in zip(rows, ps, holm(ps)):
        row["p"], row["p_holm"] = p, hp
        row["avg_rank"] = r.mean()[row["method"]]
    rows.append(dict(analysis=label, method="BRIM", avg_rank=r.mean()["BRIM"]))
    out = pd.DataFrame(rows)
    print(f"\n{label}: average ranks ({len(table)} units)")
    print(r.mean().sort_values().round(2).to_string())
    print(out[out.method != "BRIM"][["method", "brim_better", "brim_worse", "p", "p_holm"]].round(4).to_string(index=False))
    return out


def latex_table(tests, meths, path):
    """Rows: methods; per analysis: average rank, BRIM's wins/losses against the method and the Holm p-value."""
    analyses = list(dict.fromkeys(tests.analysis))
    heads = {a: ("$K = 2{,}000$" if "K=2000" in a else "$K = 10{,}000$" if "K=10000" in a else "worst window")
             for a in analyses}
    t = tests.set_index(["analysis", "method"])
    lines = [r"\begin{tabular}{l" + "rrr" * len(analyses) + "}", r"\toprule",
             " & " + " & ".join(rf"\multicolumn{{3}}{{c}}{{{heads[a]}}}" for a in analyses) + r" \\",
             " ".join(rf"\cmidrule(lr){{{2 + 3 * i}-{4 + 3 * i}}}" for i in range(len(analyses))),
             "Method & " + " & ".join(["rank & W/L & $p$"] * len(analyses)) + r" \\", r"\midrule"]
    order = ["BRIM"] + [m for m in meths if m != "BRIM"]
    for m in order:
        cells = []
        for a in analyses:
            row = t.loc[(a, m)]
            if m == "BRIM":
                cells += [rf"\textbf{{{row.avg_rank:.2f}}}", "--", "--"]
            else:
                p = row.p_holm
                cells += [f"{row.avg_rank:.2f}", f"{int(row.brim_better)}/{int(row.brim_worse)}",
                          r"$<$0.001" if p < 0.001 else f"{p:.3f}"]
        lines.append(f"{LABELS.get(m, m)} & " + " & ".join(cells) + r" \\")
    lines += [r"\bottomrule", r"\end{tabular}"]
    with open(path, "w") as f:
        f.write("\n".join(lines) + "\n")
    print(f"wrote {path}")


def events_table(events, det, path, k=10000):
    """Per drift: post-drift R^2 (K = 10,000) of BRIM, its variants without re-evaluation and with subtree replacement,
    AMRules and FIMT-DD, and BRIM's median delays to the first detection and replacement."""
    cols = ["BRIM", "no-reevaluation", "no-restructuring", "AMRules", "FIMTDD"]
    heads = [r"\brim", "no re-eval.", "subtree repl.", "AMRules", "FIMT-DD"]
    t = events[events.K == k].pivot_table(index=["dataset", "drift", "start", "end"], columns="method", values="r2")
    dd = det.groupby(["dataset", "drift"])[["detect_delay", "replace_delay"]].median()
    lines = [r"\begin{tabular}{ll" + "r" * (len(cols) + 2) + "}", r"\toprule",
             r"Stream & Drift & " + " & ".join(heads) + r" & Detected & Replaced \\", r"\midrule"]
    for (ds, i, start, end), row in t.iterrows():
        span = f"{start // 1000}K" if start == end else f"{start // 1000}--{end // 1000}K"
        vals = [row[c] for c in cols]
        best = max(vals)
        cells = [(rf"\textbf{{{v:.3f}}}" if v == best else f"{v:.3f}") for v in vals]
        delays = []
        for c in ["detect_delay", "replace_delay"]:
            v = dd.loc[(ds, i), c] if (ds, i) in dd.index else float("nan")
            delays.append("--" if not np.isfinite(v) else f"{v / 1000:.1f}K")
        lines.append(f"{ds} & {span} & " + " & ".join(cells + delays) + r" \\")
    lines += [r"\bottomrule", r"\end{tabular}"]
    with open(path, "w") as f:
        f.write("\n".join(lines) + "\n")
    print(f"wrote {path}")


def figure(runs, drifts, path):
    """The standardized RMSE around one drift per mechanism (FIG_DRIFTS), 2 x 2 panels sized for one column."""
    plt.rcParams.update({"font.size": 6})
    fig, axes = plt.subplots(2, 2, figsize=(3.35, 2.6), layout="constrained")
    for ax, (ds, i, title) in zip(axes.ravel(), FIG_DRIFTS):
        d = drifts[(drifts.dataset == ds) & (drifts.drift == i)].iloc[0]
        lo, hi = d.start - 5000, d.end + 15000
        for m, label, color, style in FIG_SERIES:
            keys = [k for k in runs if k[0] == ds and k[1] == m]
            if not keys:
                continue
            # Mean squared error over the seeds in sliding blocks of 1,000 instances, standardized by the target std
            w0 = runs[keys[0]]
            n_total = w0.n.sum()
            std = np.sqrt(w0.sum_y2.sum() / n_total - (w0.sum_y.sum() / n_total) ** 2)
            sse = np.mean([runs[k].sum_sq_err.values for k in keys], axis=0)
            n = w0.n.values
            roll_sse = pd.Series(sse).rolling(10).sum().values
            roll_n = pd.Series(n).rolling(10).sum().values
            x = w0.end.values
            sel = (x > lo) & (x <= hi)
            ax.plot((x[sel] - d.start) / 1000, np.sqrt(roll_sse[sel] / roll_n[sel]) / std, color=color, ls=style,
                    lw=0.9, label=label)
        if d.end > d.start:
            ax.axvspan(0, (d.end - d.start) / 1000, color="#e8e8e8", lw=0, zorder=0)
        ax.axvline(0, color="#9a9a9a", lw=0.6, zorder=0)
        ax.set_title(title, fontsize=6, pad=2)
        ax.tick_params(labelsize=5.5, length=2, pad=1.5)
        ax.grid(axis="y", color="#e6e6e6", lw=0.5)
        ax.set_axisbelow(True)
        for side in ("top", "right"):
            ax.spines[side].set_visible(False)
    fig.supylabel("Standardized RMSE (1,000-instance windows)", fontsize=6)
    fig.supxlabel("Instances after the start of the drift (thousands)", fontsize=6)
    handles, labels = axes[0, 0].get_legend_handles_labels()
    fig.legend(handles, labels, loc="outside upper center", ncol=2, frameon=False, fontsize=6, columnspacing=1.2,
               handlelength=2.4, handletextpad=0.5)
    fig.get_layout_engine().set(w_pad=0.02, h_pad=0.02, wspace=0.04, hspace=0.04)
    # no date: reruns give identical files
    fig.savefig(path, bbox_inches="tight", pad_inches=0.02, metadata={"CreationDate": None})
    print(f"wrote {path}")


def main():
    os.makedirs(SUMMARY, exist_ok=True)
    runs = load_runs()
    meths = [m for m in methods() if any(k[1] == m for k in runs)]
    print(f"{len(runs)} runs, methods: {', '.join(meths)}")
    check_totals(runs)
    drifts = drift_positions()
    drifts = drifts[drifts.dataset.isin({k[0] for k in runs})]

    events = recovery(runs, meths, drifts)
    events.to_csv(os.path.join(SUMMARY, "drift_recovery_events.csv"), index=False)
    tests = []
    for k in KS:
        e = events[events.K == k]
        table = e.pivot_table(index=["dataset", "drift"], columns="method", values="r2")
        tests.append(compare(table, True, meths, f"post-drift R2, K={k}, per drift"))
        per_stream = table.groupby(level="dataset").mean()
        per_stream.to_csv(os.path.join(SUMMARY, f"drift_recovery_streams_K{k}.csv"))
        print(f"\npost-drift R2 (K={k}), mean over the drifts of each stream:")
        print(per_stream[meths].round(3).to_string())

    worst = worst_windows(runs, meths)
    worst.to_csv(os.path.join(SUMMARY, "drift_recovery_worst.csv"), index=False)
    wt = worst.pivot_table(index="dataset", columns="method", values="worst_std_rmse")
    tests.append(compare(wt, False, meths, "worst-window standardized RMSE, per stream"))
    print("\nworst-window standardized RMSE (mean over seeds):")
    print(wt[meths].round(3).to_string())
    tests = pd.concat(tests)
    tests.to_csv(os.path.join(SUMMARY, "drift_recovery_tests.csv"), index=False)
    latex_table(tests, meths, os.path.join(EXP_DIR, "paper", "tables", "drift_recovery.tex"))

    det = detection(runs, drifts)
    events_table(events, det, os.path.join(EXP_DIR, "paper", "tables", "drift_recovery_events.tex"))
    if len(det):
        print("\nBRIM: delay from the drift start to the first detection and replacement (instances; median, max; "
              "NaN = none):")
        print(det.groupby("dataset")[["detect_delay", "replace_delay"]].agg(["median", "max"]).to_string())
        print(f"drifts detected: {det.detect_delay.notna().mean():.0%}; followed by a replacement: "
              f"{det.replace_delay.notna().mean():.0%}")
        det.to_csv(os.path.join(SUMMARY, "drift_recovery_detection.csv"), index=False)

    if all(any(k[0] == ds for k in runs) for ds, _, _ in FIG_DRIFTS):
        figure(runs, drifts, os.path.join(EXP_DIR, "paper", "figures", "drift_recovery.pdf"))


if __name__ == "__main__":
    main()
