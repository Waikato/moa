#!/usr/bin/env python3
"""Plots the average ranks of the ablation study: one horizontal bar chart per measure (adjusted R^2, peak memory, wall
time) side by side, sized for one column of the paper, the variants in the same order in all three (by their average
rank in adjusted R^2, best at the top), BRIM highlighted, and a star on the variants that
differ significantly from BRIM: by default with the Wilcoxon signed-rank test of each variant against BRIM (log ratios
for memory and time), Holm-corrected over the variants, as in the paper; with --test shaffer, with Shaffer's post-hoc
test on the average ranks (alpha = 0.05).

Reads results/summary/ablation_avg_ranks.csv (written by analysis/analyze.py) and
results/summary/robustness_ablation_tests.csv (analysis/robustness.py) or ablation_{adjr2,memory,time}_shaffer.csv
(analysis/analyze.py), and writes paper/figures/ablation_ranks.pdf and .png.

Usage: python3 analysis/plot_ablation.py [--alpha 0.05] [--test wilcoxon|shaffer]
"""
import argparse
import os

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import pandas as pd

EXP_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SUMMARY = os.path.join(EXP_DIR, "results", "summary")
MEASURES = [("Adjusted $R^2$", "adjr2", r"Adjusted $R^2$"), ("Peak memory", "memory", "Peak memory"),
            ("Wall time", "time", "Wall time")]  # row of ablation_avg_ranks.csv, short name, panel title
GREY, TEAL = "#5B6B7F", "#0F8B8D"


def significant_vs_brim(short, alpha, test="wilcoxon"):
    """Variants whose difference to BRIM is significant (Holm-adjusted Wilcoxon or Shaffer-adjusted p <= alpha)."""
    if test == "wilcoxon":
        tests = pd.read_csv(os.path.join(SUMMARY, "robustness_ablation_tests.csv"))
        return set(tests[(tests["measure"] == short) & (tests["p_holm"] <= alpha)]["variant"])
    posthoc = pd.read_csv(os.path.join(SUMMARY, f"ablation_{short}_shaffer.csv"))
    pairs = posthoc[(posthoc["method_a"] == "BRIM") | (posthoc["method_b"] == "BRIM")]
    pairs = pairs[pairs["p_shaffer"] <= alpha]
    return (set(pairs["method_a"]) | set(pairs["method_b"])) - {"BRIM"}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--alpha", type=float, default=0.05)
    parser.add_argument("--test", choices=["wilcoxon", "shaffer"], default="wilcoxon")
    args = parser.parse_args()
    avg = pd.read_csv(os.path.join(SUMMARY, "ablation_avg_ranks.csv")).set_index("measure")
    variants = [c for c in avg.columns if c != "friedman_p"]
    k = len(variants)

    # one order for the three panels: by the average rank in adjusted R^2 (barh draws bottom-up: best on top)
    order = avg.loc[MEASURES[0][0], variants].astype(float).sort_values(ascending=False).index

    plt.rcParams.update({"font.size": 6})
    fig, axes = plt.subplots(1, 3, figsize=(3.3, 2.5), sharey=True)
    for ax, (row, short, title) in zip(axes, MEASURES):
        ranks = avg.loc[row, order].astype(float)
        significant = significant_vs_brim(short, args.alpha, args.test)
        colors = [TEAL if v == "BRIM" else GREY for v in order]
        bars = ax.barh(range(k), ranks.values, color=colors, height=0.72)
        for bar, (variant, r) in zip(bars, ranks.items()):
            ax.text(bar.get_width() + 0.3, bar.get_y() + bar.get_height() / 2,
                    f"{r:.2f}" + ("$^\\bigstar$" if variant in significant else ""), va="center", fontsize=5.5)
        ax.set_title(title, fontsize=6.5)
        ax.set_xlim(0, k + 8.5)
        ax.set_xticks(range(0, k + 1, 4))
        ax.spines["bottom"].set_bounds(0, k)  # the axis ends at the largest rank; the space after it holds the values
        ax.tick_params(axis="y", length=0)
        ax.grid(axis="x", color="#dddddd", lw=0.5)
        ax.set_axisbelow(True)
        for side in ("top", "right", "left"):
            ax.spines[side].set_visible(False)
    axes[0].set_yticks(range(k), order)
    for label in axes[0].get_yticklabels():
        if label.get_text() == "BRIM":
            label.set_color(TEAL)
            label.set_fontweight("bold")
    axes[1].set_xlabel("Average rank")
    fig.tight_layout(w_pad=0.6)
    out = os.path.join(EXP_DIR, "paper", "figures", "ablation_ranks")
    fig.savefig(out + ".pdf", bbox_inches="tight", metadata={"CreationDate": None})  # no date: reruns give identical files
    fig.savefig(out + ".png", bbox_inches="tight", dpi=200)
    print(f"wrote {out}.pdf|png")


if __name__ == "__main__":
    main()
