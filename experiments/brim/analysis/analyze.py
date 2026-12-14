#!/usr/bin/env python3
"""Analysis of the BRIM experiments: per-dataset results, ranks, Friedman test, Shaffer post-hoc test and
critical difference (CD) diagrams.

Reads results/raw/main.csv, results/raw/ablation.csv and results/raw/ensemble.csv (written by scripts/run_*.sh; the
OzaBag and the SGBR ensembles are analyzed separately, as ensemble_oza and ensemble_sgbr, on all datasets: a run stopped
at the time limit ranks last on its dataset) and writes
  results/summary/*.csv          per-dataset means over seeds, ranks, average ranks, adjusted p-values
  paper/figures/cd_*.pdf|png     2-D CD diagrams (critdd; one row per measure) of the main and ensemble experiments,
                                 with the groups of the Shaffer post-hoc test (needs pdflatex with pgfplots, pdftoppm)
  paper/tables/*.tex             LaTeX tables used by the paper

Evaluation measures (means over the seeds of each dataset):
  adjusted R^2 (adj_r2, higher is better), memory measured with the SizeOf agent (lower is better; at the end of the
  stream, mem_final_bytes, for the main and ensemble experiments and the largest of 20 measurements, mem_peak_bytes, for
  the ablation)
  and the wall time spent in the learner (learner_wall_s, lower is better).

Usage: python3 analysis/analyze.py [--alpha 0.05] [--only main ablation ensemble]
"""
import argparse
import itertools
import math
import os
import shutil
import subprocess
import tempfile
from functools import lru_cache

import numpy as np
import pandas as pd
from critdd import Diagrams, tikz_2d
from scipy import stats

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt

EXP_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PEAK_MEMORY = ("mem_peak_bytes", "Peak memory", False, "memory")
FINAL_MEMORY = ("mem_final_bytes", "Final memory", False, "memory")


def metrics(memory):  # column, label, higher is better, short name
    return [("adj_r2", r"Adjusted $R^2$", True, "adjr2"), memory, ("learner_wall_s", "Wall time", False, "time")]


# --------------------------------------------------------------------------------------------- statistics
def rank_matrix(values, higher_is_better):
    """Ranks the methods (columns) on each dataset (rows); rank 1 is the best, ties get average ranks."""
    data = -values if higher_is_better else values
    return np.vstack([stats.rankdata(row, method="average") for row in data])


def friedman(ranks):
    """Friedman test with the Iman-Davenport correction (Demsar, 2006). Returns (chi2, F, p-value of F)."""
    n, k = ranks.shape
    avg = ranks.mean(axis=0)
    chi2 = 12.0 * n / (k * (k + 1)) * (np.sum(avg ** 2) - k * (k + 1) ** 2 / 4.0)
    denominator = n * (k - 1) - chi2
    if denominator <= 0:
        return chi2, float("inf"), 0.0
    f = (n - 1) * chi2 / denominator
    p = 1.0 - stats.f.cdf(f, k - 1, (k - 1) * (n - 1))
    return chi2, f, p


@lru_cache(maxsize=None)
def shaffer_set(k):
    """S(k): the possible numbers of true hypotheses among the k(k-1)/2 pairwise comparisons of k methods
    (Shaffer, 1986), computed with the recursion S(k) = U_{j=1..k} { C(j,2) + x : x in S(k-j) }."""
    if k <= 1:
        return frozenset([0])
    result = set()
    for j in range(1, k + 1):
        for x in shaffer_set(k - j):
            result.add(math.comb(j, 2) + x)
    return frozenset(result)


def shaffer_posthoc(avg_ranks, n, names):
    """All pairwise comparisons of the average ranks (z test, Demsar 2006) with p-values adjusted by Shaffer's
    static procedure (Garcia and Herrera, 2008). Returns a DataFrame sorted by p-value."""
    k = len(names)
    se = math.sqrt(k * (k + 1) / (6.0 * n))
    rows = []
    for i, j in itertools.combinations(range(k), 2):
        z = (avg_ranks[i] - avg_ranks[j]) / se
        p = 2.0 * (1.0 - stats.norm.cdf(abs(z)))
        rows.append((names[i], names[j], avg_ranks[i], avg_ranks[j], z, p))
    df = pd.DataFrame(rows, columns=["method_a", "method_b", "rank_a", "rank_b", "z", "p"]).sort_values("p")
    m = len(df)
    s = sorted(shaffer_set(k))
    adjusted, running = [], 0.0
    for i, p in enumerate(df["p"].values, start=1):
        t = max(x for x in s if x <= m - i + 1)  # maximum number of true hypotheses given i-1 rejections
        running = max(running, min(1.0, t * p))
        adjusted.append(running)
    df["p_shaffer"] = adjusted
    return df.reset_index(drop=True)


def nonsignificant_groups(names_sorted, posthoc, alpha):
    """Maximal groups of methods, consecutive in rank order, without significant differences between any two."""
    significant = set()
    for _, r in posthoc.iterrows():
        if r["p_shaffer"] <= alpha:
            significant.add(frozenset((r["method_a"], r["method_b"])))
    groups = []
    k = len(names_sorted)
    for start in range(k):
        end = start
        while end + 1 < k and all(frozenset((names_sorted[a], names_sorted[end + 1])) not in significant
                                  for a in range(start, end + 1)):
            end += 1
        if end > start and not any(s <= start and end <= e for s, e in groups):
            groups.append((start, end))
    return groups


# --------------------------------------------------------------------------------------------- CD diagram
def cd_diagram(avg_ranks, names, posthoc, alpha, title, path):
    """Critical difference diagram in the style of Demsar (2006). The bars link methods that are not
    significantly different according to the Shaffer post-hoc test."""
    order = np.argsort(avg_ranks)
    names_sorted = [names[i] for i in order]
    ranks_sorted = [avg_ranks[i] for i in order]
    k = len(names)
    groups = nonsignificant_groups(names_sorted, posthoc, alpha)

    width, height = 6.0, 1.2 + 0.28 * ((k + 1) // 2) + 0.12 * len(groups)
    fig, ax = plt.subplots(figsize=(width, height))
    ax.set_xlim(0, 1)
    ax.set_ylim(0, 1)
    ax.axis("off")
    left, right, axis_y = 0.18, 0.82, 0.82

    def x_of(rank):  # rank 1 on the left
        return left + (rank - 1) / (k - 1) * (right - left)

    ax.plot([left, right], [axis_y, axis_y], color="black", lw=1)
    for r in range(1, k + 1):
        ax.plot([x_of(r)] * 2, [axis_y, axis_y + 0.03], color="black", lw=1)
        ax.text(x_of(r), axis_y + 0.05, str(r), ha="center", va="bottom", fontsize=8)
    ax.set_title(title, fontsize=9, pad=14)

    step = (axis_y - 0.12) / max(1, (k + 1) // 2 + 1)
    half = (k + 1) // 2
    for idx, (name, rank) in enumerate(zip(names_sorted, ranks_sorted)):
        if idx < half:  # best methods: labels on the left
            y = axis_y - step * (idx + 1)
            ax.plot([x_of(rank), x_of(rank), left - 0.02], [axis_y, y, y], color="black", lw=0.8)
            ax.text(left - 0.03, y, f"{name} ({rank:.2f})", ha="right", va="center", fontsize=8)
        else:
            y = axis_y - step * (k - idx)
            ax.plot([x_of(rank), x_of(rank), right + 0.02], [axis_y, y, y], color="black", lw=0.8)
            ax.text(right + 0.03, y, f"({rank:.2f}) {name}", ha="left", va="center", fontsize=8)

    for g, (s, e) in enumerate(groups):
        y = axis_y - 0.04 - 0.035 * g
        ax.plot([x_of(ranks_sorted[s]) - 0.005, x_of(ranks_sorted[e]) + 0.005], [y, y], color="black", lw=2.5)
    ax.text(0.5, 0.01, f"Bars: no significant difference (Friedman + Shaffer post-hoc, $\\alpha$={alpha})",
            ha="center", va="bottom", fontsize=7)
    fig.savefig(path + ".pdf", bbox_inches="tight", metadata={"CreationDate": None})  # no date: reruns give identical files
    fig.savefig(path + ".png", bbox_inches="tight", dpi=200)
    plt.close(fig)


# --------------------------------------------------------------------------------------------- 2-D CD diagram
class ShafferDiagrams(Diagrams):
    """critdd's 2-D CD diagrams (one row per measure on a common rank axis), with the groups of the Shaffer post-hoc
    test of this script instead of critdd's own (pairwise Wilcoxon tests with the Holm adjustment)."""

    def __init__(self, Xs, groups, **kwargs):
        super().__init__(Xs, **kwargs)
        self.groups = groups

    def to_str(self, **kwargs):
        return tikz_2d.to_str(np.stack([d.average_ranks for d in self.diagrams]), self.groups, self.treatment_names,
                              self.diagram_names, **kwargs)


def method_family(name):
    """Family of a method (an ensemble's prefix aside): "baseline", "BRIM" or "BRIM-fast"."""
    base = name.split("-", 1)[1] if name.startswith(("OzaBag-", "SGBR-")) else name
    return "BRIM-fast" if base.startswith("BRIM-fast") else "BRIM" if base.startswith("BRIM") else "baseline"


def method_style(name):
    """pgfplots style of a method: the color gives the family (baselines in gray, each with its own mark), the mark
    gives the memory budget of a BRIM variant (none, 1 MB, 100 KB) or the variant without re-evaluation (noV)."""
    base = name.split("-", 1)[1] if name.startswith(("OzaBag-", "SGBR-")) else name
    if method_family(name) == "baseline":
        return {"FIMTDD": "black, mark=o", "ORTO": "black!55, mark=square",
                "AMRules": "black!55, mark=triangle", "SGT": "black!55, mark=diamond"}.get(base, "black, mark=o")
    color = "orange!85!black" if method_family(name) == "BRIM-fast" else "blue!75!black"
    mark = ("mark=square*" if base.endswith("-1MB") else "mark=triangle*" if base.endswith("-100KB")
            else "mark=diamond*" if base.endswith("-noV") else "mark=*")
    return f"{color}, {mark}, mark options={{fill={color}}}"


def cd_diagram_2d(tables, highers, groups, names, diagram_names, path, single_column=False):
    """One 2-D CD diagram (critdd) of all the measures; groups[i] are the index arrays of the methods that are not
    significantly different in measure i. Written as PDF (pdflatex, with fixed dates so that reruns give identical
    files) and PNG. With single_column, the diagram fits one column of the paper: the legend goes below the axis, with
    one legend column per family of methods (names must list each family contiguously)."""
    Xs = [-t.values if higher else t.values for t, higher in zip(tables, highers)]  # all as minimization
    diagrams = ShafferDiagrams(Xs, groups, diagram_names=diagram_names, treatment_names=names, maximize_outcome=False)
    for d, t, higher in zip(diagrams.diagrams, tables, highers):  # same ranks as rank_matrix
        assert np.allclose(d.average_ranks, rank_matrix(t.values, higher).mean(axis=0))
    cycle = ",".join("{" + method_style(n) + "}" for n in names)  # critdd puts each option value in braces
    axis_options = {"cycle list": cycle, "xtick": ",".join(map(str, range(1, len(names) + 1))),
                    "xlabel": "Average rank", "xlabel near ticks": "true", "xlabel style": "yshift=-2pt"}
    families = [method_family(n) for n in names]
    rows = max(families.count(f) for f in families)  # legend rows in a single column: the largest family
    if single_column:
        assert all(f not in families[:i] or families[i - 1] == f for i, f in enumerate(families)), names
        axis_options |= {"scale only axis": "true", "width": "6.1cm", "height": "3.2cm",
                         "tick label style": "font=\\footnotesize", "label style": "font=\\footnotesize",
                         "transpose legend": "true", "legend columns": str(rows),
                         "legend style": "draw=none,fill=none,at={(1,-.04)},anchor=north east,font=\\footnotesize,"
                         "row sep=0pt,/tikz/every odd column/.append style={column sep=.3em},"
                         "/tikz/every even column/.append style={column sep=1em}"}
    else:
        axis_options |= {"width": "11cm", "height": "4.6cm", "tick label style": "font=\\small",
                         "legend style": "draw=none,fill=none,at={(1.03,.5)},anchor=west,"
                         "font=\\small,row sep=.1em,/tikz/every odd column/.append style={column sep=.3em}"}
    tex = diagrams.to_str(as_document=True, axis_options=axis_options, preamble="\\pdftrailerid{}")
    if single_column:  # pad each family's legend column with empty entries, and trim the page margin
        for i, n in enumerate(names):
            if i + 1 == len(names) or families[i + 1] != families[i]:
                entry = "\\addlegendentry{" + n + "}"
                assert tex.count(entry) == 1, n
                tex = tex.replace(entry, entry + "\n\\addlegendimage{empty legend}\\addlegendentry{}"
                                  * (rows - families.count(families[i])))
        tex = tex.replace("margin=.1in", "margin=1pt")
    with tempfile.TemporaryDirectory() as tmp:
        with open(os.path.join(tmp, "cd.tex"), "w") as f:
            f.write(tex)
        env = dict(os.environ, SOURCE_DATE_EPOCH="0", FORCE_SOURCE_DATE="1")
        run = subprocess.run(["pdflatex", "-interaction=nonstopmode", "-halt-on-error", "cd.tex"], cwd=tmp, env=env,
                             capture_output=True, text=True)
        if run.returncode:
            raise RuntimeError(f"pdflatex failed for {path}:\n{run.stdout[-3000:]}")
        shutil.copyfile(os.path.join(tmp, "cd.pdf"), path + ".pdf")
        subprocess.run(["pdftoppm", "-png", "-r", "200", "-singlefile", os.path.join(tmp, "cd.pdf"), path], check=True)


# --------------------------------------------------------------------------------------------- tables
def fmt_value(column, v, unit=None):
    """Formats a mean or a standard deviation. For memory, unit is "K" or "M" (the unit of the mean)."""
    if column == "adj_r2":
        return f"{v:.3f}" if abs(v) < 10 else (r"$<\!-10$" if v < 0 else r"$>\!10$")
    if column.startswith("mem_"):
        unit = unit or ("K" if v < 1e6 else "M")
        return f"{v / 1e3:.0f}" if unit == "K" else f"{v / 1e6:.1f}M"
    return f"{v:.2f}" if v < 100 else f"{v:.0f}"


def fmt_cell(column, mean, sd):
    """Mean and standard deviation over the seeds. The deviation is omitted when the mean is not shown (diverging
    adjusted R^2), and shown in the unit of the mean for memory. A run stopped at the time limit (infinite: ranked last)
    is shown as t/o."""
    if np.isinf(mean):
        return "t/o"
    cell = fmt_value(column, mean)
    if column == "adj_r2" and abs(mean) >= 10:
        return cell
    unit = None if not column.startswith("mem_") else ("K" if mean < 1e6 else "M")
    sd_text = fmt_value(column, sd, unit) if not (column == "adj_r2" and abs(sd) >= 10) else r"$>\!10$"
    return cell + r"\,{\scriptsize$\pm$" + sd_text.replace("M", "") + "}"


def latex_table(means, sds, ranks, methods, column, label, caption, path, best_high):
    wide = len(methods) > 7  # rotated headers and scaled to the text width
    header = [rf"\rotatebox{{90}}{{{m}}}" if wide else m for m in methods]
    lines = [r"\begin{table*}[t]", r"\centering", r"\small", rf"\caption{{{caption}}}", rf"\label{{{label}}}",
             (r"\resizebox{\textwidth}{!}{" if wide else "") + r"\begin{tabular}{l" + "r" * len(methods) + "}",
             r"\toprule", "Dataset & " + " & ".join(header) + r" \\", r"\midrule"]
    for dataset, row in means.iterrows():
        values = row[methods].values.astype(float)
        deviations = sds.loc[dataset, methods].values.astype(float)
        best = np.nanmax(values) if best_high else np.nanmin(values)
        cells = []
        for v, sd in zip(values, deviations):
            cell = fmt_cell(column, v, 0.0 if np.isnan(sd) else sd)
            if v == best:  # bold mean, normal deviation
                parts = cell.split(r"\,", 1)
                cell = rf"\textbf{{{parts[0]}}}" + (r"\," + parts[1] if len(parts) > 1 else "")
            cells.append(cell)
        lines.append(dataset.replace("_", r"\_") + " & " + " & ".join(cells) + r" \\")
    lines += [r"\midrule", "Avg. rank & " + " & ".join(f"{r:.2f}" for r in ranks.mean(axis=0)) + r" \\",
              r"\bottomrule", r"\end{tabular}" + ("}" if wide else ""), r"\end{table*}"]
    with open(path, "w") as f:
        f.write("\n".join(lines) + "\n")


def analyze(name, csv, alpha, cd, method_order, memory=PEAK_MEMORY, caption_prefix="", timeouts_last=False,
            cd_single_column=False):
    """Analyzes one experiment. Without timeouts_last, only the datasets on which all methods have a result are compared;
    with it, all datasets are, and a method that has no result on a dataset (a run with the measure missing, i.e., stopped
    at the time limit, with any seed) ranks last there in every measure (shown as t/o in the tables). With
    cd_single_column, the CD diagram fits one column of the paper."""
    if not os.path.exists(csv):
        print(f"[{name}] {csv} not found, skipped")
        return None
    raw = pd.read_csv(csv)
    summary_dir = os.path.join(EXP_DIR, "results", "summary")
    os.makedirs(summary_dir, exist_ok=True)
    means = raw.groupby(["dataset", "config"]).mean(numeric_only=True).reset_index()
    means.to_csv(os.path.join(summary_dir, f"{name}_means.csv"), index=False)
    sds = raw.groupby(["dataset", "config"]).std(numeric_only=True, ddof=1).reset_index()
    sds.to_csv(os.path.join(summary_dir, f"{name}_stds.csv"), index=False)
    methods = [m for m in method_order if m in set(means["config"])]
    out = {}
    avg_rank_rows = []
    cd_rows = []  # (table, higher is better, groups, label) of each measure, for the 2-D CD diagram
    for column, label, higher, short in metrics(memory):
        table = means.pivot(index="dataset", columns="config", values=column)[methods]
        if timeouts_last:
            stopped = (raw.assign(stopped=raw[column].isna()).groupby(["dataset", "config"])["stopped"].any()
                       .unstack().reindex(index=table.index, columns=methods).fillna(True).astype(bool))
            table = table.mask(stopped, -np.inf if higher else np.inf)
        else:
            table = table.dropna()
        ranks = rank_matrix(table.values, higher)
        avg = ranks.mean(axis=0)
        chi2, f, p = friedman(ranks)
        posthoc = shaffer_posthoc(avg, len(table), methods)
        posthoc.to_csv(os.path.join(summary_dir, f"{name}_{short}_shaffer.csv"), index=False)
        pd.DataFrame(ranks, index=table.index, columns=methods).to_csv(
            os.path.join(summary_dir, f"{name}_{short}_ranks.csv"))
        avg_rank_rows.append([label] + list(avg) + [p])
        print(f"[{name}] {label}: N={len(table)} k={len(methods)} Friedman chi2={chi2:.2f} F={f:.2f} p={p:.3g}")
        for m, r in sorted(zip(methods, avg), key=lambda t: t[1]):
            print(f"    {m:24s} {r:.2f}")
        if cd:
            order = np.argsort(avg, kind="stable")
            groups = nonsignificant_groups([methods[i] for i in order], posthoc, alpha)
            cd_rows.append((table, higher, [order[s:e + 1] for s, e in groups], label))
        sd_table = sds.pivot(index="dataset", columns="config", values=column).reindex(index=table.index, columns=methods)
        latex_table(table, sd_table, ranks, methods, column, f"tab:{name}-{short}",
                    f"{caption_prefix}{label} per dataset: mean $\\pm$ standard deviation over three seeds "
                    f"({'higher' if higher else 'lower'} is better; best mean in bold"
                    f"{'; KB unless marked M for MB' if short == 'memory' else '; seconds' if short == 'time' else ''}"
                    f"{'; t/o: stopped at the time limit, ranked last' if np.isinf(table.values).any() else ''}).",
                    os.path.join(EXP_DIR, "paper", "tables", f"{name}_{short}.tex"), higher)
        out[short] = (table, ranks, avg, p, posthoc)
    if cd:
        tables, highers, groups, labels = zip(*cd_rows)
        cd_diagram_2d(tables, highers, groups, methods, labels, os.path.join(EXP_DIR, "paper", "figures", f"cd_{name}"),
                      cd_single_column)
    avg_df = pd.DataFrame(avg_rank_rows, columns=["measure"] + methods + ["friedman_p"])
    avg_df.to_csv(os.path.join(summary_dir, f"{name}_avg_ranks.csv"), index=False)
    # LaTeX table of the average ranks
    header = [rf"\rotatebox{{90}}{{{m}}}" if len(methods) > 7 else m for m in methods]
    lines = [r"\begin{tabular}{l" + "r" * len(methods) + "r}", r"\toprule",
             "Measure & " + " & ".join(header) + r" & Friedman $p$ \\", r"\midrule"]
    for _, r in avg_df.iterrows():
        vals = [r[m] for m in methods]
        best = min(vals)
        cells = [rf"\textbf{{{v:.2f}}}" if v == best else f"{v:.2f}" for v in vals]
        p_cell = r"$<10^{-16}$" if r["friedman_p"] < 1e-16 else f"{r['friedman_p']:.2g}"
        lines.append(r["measure"] + " & " + " & ".join(cells) + f" & {p_cell}" + r" \\")
    lines += [r"\bottomrule", r"\end{tabular}"]
    with open(os.path.join(EXP_DIR, "paper", "tables", f"{name}_avg_ranks.tex"), "w") as f:
        f.write("\n".join(lines) + "\n")
    return out


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--alpha", type=float, default=0.05)
    parser.add_argument("--only", nargs="+", choices=["main", "ablation", "ensemble"],
                        default=["main", "ablation", "ensemble"])
    args = parser.parse_args()
    os.makedirs(os.path.join(EXP_DIR, "paper", "figures"), exist_ok=True)
    os.makedirs(os.path.join(EXP_DIR, "paper", "tables"), exist_ok=True)
    main_methods = [l.split("\t")[0] for l in open(os.path.join(EXP_DIR, "configs", "main_methods.tsv"))
                    if l.strip() and not l.startswith("#")]
    ablation_methods = [l.split("\t")[0] for l in open(os.path.join(EXP_DIR, "configs", "ablation_variants.tsv"))
                        if l.strip() and not l.startswith("#")]
    if "main" in args.only:
        analyze("main", os.path.join(EXP_DIR, "results", "raw", "main.csv"), args.alpha, True, main_methods,
                FINAL_MEMORY, cd_single_column=True)
    if "ablation" in args.only:
        analyze("ablation", os.path.join(EXP_DIR, "results", "raw", "ablation.csv"), args.alpha, False, ablation_methods)
    ensemble_config = os.path.join(EXP_DIR, "configs", "ensemble_methods.tsv")
    if "ensemble" in args.only and os.path.exists(ensemble_config):
        ensemble_methods = [l.split("\t")[0] for l in open(ensemble_config) if l.strip() and not l.startswith("#")]
        # OzaBag and SGBR are compared separately, each on all datasets: a run stopped at the time limit would rank last on
        # its dataset in every measure (none is left: SGBR-FIMTDD on SUP3A and SUP3G was rerun without a limit)
        for key, label in [("oza", "OzaBag"), ("sgbr", "SGBR")]:
            analyze(f"ensemble_{key}", os.path.join(EXP_DIR, "results", "raw", "ensemble.csv"), args.alpha, True,
                    [m for m in ensemble_methods if m.startswith(label + "-")], FINAL_MEMORY, f"{label} ensembles: ",
                    timeouts_last=True)


if __name__ == "__main__":
    main()
