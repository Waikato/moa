#!/usr/bin/env python3
"""Plots the ablation and the sensitivity of BRIM side by side, over the full text width of the paper
(paper/figures/ablation_sensitivity.pdf and .png). The rows are grouped by the components of BRIM:

  (a) ablation     the variants that remove or replace a component (results/raw/ablation.csv)
  (b) sensitivity  the tuned hyperparameters of a component, each changed from its selected value to the other values of
                   its grid (results/raw/tuning/brim_*.csv and, for hyperA, results/raw/sensitivity_hyperA.csv)

Every row is compared with the selected BRIM on the same 11 streams in three measures: the change in adjusted R^2 and
the ratios of memory (peak in the ablation, final in the sensitivity, as the tuning runs measured only that) and wall
time. A dot is a stream (mean over the seeds) and a diamond the mean of the streams (geometric mean for the ratios). Its
value is printed beside it on blue where BRIM is better and on red where BRIM is worse, the darker the larger the
difference. The outliers that the paper discusses are named below their dot, so that its text can cite this figure for
them. In (a), the wins/losses of BRIM count the streams on which BRIM is more/less accurate, with the test p of that
difference, and the drifts after which BRIM is more/less accurate (R^2 over the next 10,000 instances), for the
variants that analysis/drift_recovery.py compares. A star marks p < 0.05 (Wilcoxon signed-rank tests with Holm's
correction). Counts and tests are read from results/summary/robustness_ablation{,_tests}.csv and
drift_recovery_tests.csv, so run analysis/robustness.py and analysis/drift_recovery.py first. Prints all values.

Usage: python3 analysis/plot_ablation.py
"""
import os

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np
import pandas as pd
from matplotlib.colors import to_rgb
from matplotlib.ticker import FixedLocator, FuncFormatter, NullLocator

from plot_hyperparams import EXP_DIR, MARKED, load_means, one_at_a_time, save

SUMMARY = os.path.join(EXP_DIR, "results", "summary")
# Groups of rows as (component, its main hyperparameters, rows). In (a), a row is a variant and the hyperparameter setting
# it amounts to; in (b), a tuned hyperparameter (one row per other value), listed once, under the component that it mainly
# controls. G also sets how often the background tree is compared, min(G, R) when the splits are re-evaluated after a
# drift, and delta when a split is revised. The blocks start at the same height in (a) and (b), so that plasticity and the
# observers stand beside their hyperparameters.
BLOCKS = [
    ([("Leaves", "fixed: fading factor $\\lambda$",
       [("mean-leaf", ""), ("no-adaptive-leaf", ""), ("no-clipping", "")]),
      ("Drift handling", "tuned: $G$, $R$;  fixed: ADWIN confidences, $\\lambda$, memory share $\\phi$",
       [("no-guarded-replacement", ""), ("no-drift-detection", ""), ("no-drift-reevaluation", "")])],
     [("Tree growth", "grace period $G$, split confidence $\\delta$, depth $D$", ["g", "c", "D"])]),
    ([("Plasticity", "tuned: $R$, $B$, $\\delta$", [("no-reevaluation", "$R = \\infty$"), ("no-restructuring", "$B = 1$")])],
     [("Plasticity", "re-evaluation period $R$, max. branch length $B$", ["R", "B"])]),
    ([("Observers and splits", "tuned: $q$, $k$",
       [("no-QO", ""), ("no-attribute-subset", "$k = d$"), ("multiway-nominal", "")])],
     [("Observers and splits", "QO radius $q$, attributes per node $k$", ["q", "k"])])]
# Outlying streams that the paper discusses, by row and measure. The name stands in the row below, which has to be free there
NAMED = {("no-guarded-replacement", "adjr2"): "elevators", ("multiway-nominal", "memory"): "DemandF"}
SYMBOLS = {"g": "G", "c": r"\delta", "R": "R", "k": "k", "q": "q", "D": "D", "B": "B"}
INK, MUTED, DOT, HEADER = "black", "0.35", "0.6", "#e9e9e9"
BETTER, WORSE = "#257de0", "#d9403c"  # colours behind the means: BRIM is better/worse than the changed version
DARKEST = {"difference": 0.2, "ratio": 3}  # change in adjusted R^2 and ratio from which a mean gets the darkest shade
SIZE = 6.5  # font size in points
TITLES = {"ha": "center", "va": "bottom", "linespacing": 1.25}  # of the columns, in one or two lines

# Layout in inches. A panel is (left edge of the dots, width of the dots, right edge of the values)
WIDTH, ROW, TOP, BOTTOM = 7.0, 0.1154, 0.27, 0.165
LEFT_A, RIGHT_A, LEFT_B, RIGHT_B = 0.0, 4.15, 4.22, 7.0
PANELS_A = [(1.25, 0.40, 2.03), (2.97, 0.29, 3.51), (3.60, 0.24, 4.08)]
PANELS_B = [(5.03, 0.37, 5.77), (5.81, 0.30, 6.35), (6.40, 0.29, 6.94)]
STREAMS, P, DRIFTS = 2.28, 2.57, 2.85  # right edges of the wins/losses on the streams, p and those after the drifts


def minus(text):
    return text.replace("-", "\N{MINUS SIGN}")


def shade(colour, strength):
    """A light version of the colour: white at strength 0, at 1 the darkest shade on which black text is readable."""
    return tuple(1 - 0.55 * strength ** 0.6 * (1 - np.array(to_rgb(colour))))


def mean_shade(centre, ratio):
    """Blue where BRIM is better, i.e., a change lowers adjusted R^2 or needs more memory or time; otherwise red."""
    lead = np.log(centre) / np.log(DARKEST["ratio"]) if ratio else -centre / DARKEST["difference"]
    return shade(BETTER if lead > 0 else WORSE, min(1, abs(lead)))


def value_label(param, value):
    v = float(value)
    if param == "c":
        return f"10^{{{int(round(np.log10(v)))}}}"
    return f"{v:,.0f}".replace(",", "{,}") if v >= 1000 else f"{v:g}"


class Canvas:
    """A figure addressed in inches from its top left corner, below the titles for y."""

    def __init__(self, height):
        self.height = height
        self.fig = plt.figure(figsize=(WIDTH, height))

    def text(self, x, y, text, **kwargs):
        kwargs = {"ha": "left", "va": "center_baseline", "fontsize": SIZE, "zorder": 6, **kwargs}
        self.fig.text(x / WIDTH, 1 - (TOP + y) / self.height, text, **kwargs)

    def number(self, right, y, text, star=False):
        """A right-aligned number, with a star if it marks a significant difference."""
        self.text(right, y, text, ha="right")
        if star:
            self.text(right + 0.005, y, "*", fontsize=SIZE + 0.5)

    def box(self, left, right, y, height, colour, zorder=-1):
        """A filled rectangle from y to y + height, by default behind the dots."""
        self.fig.add_artist(plt.Rectangle((left / WIDTH, 1 - (TOP + y + height) / self.height), (right - left) / WIDTH,
                                          height / self.height, transform=self.fig.transFigure, color=colour, lw=0,
                                          zorder=zorder))

    def header(self, left, right, y, name, parameters):
        """The header row of a component: its name and its hyperparameters."""
        self.box(left, right, y, ROW, HEADER, zorder=5)
        self.text(left + 0.04, y + ROW / 2, name, fontweight="bold")
        self.text(right - 0.04, y + ROW / 2, parameters, ha="right", color=MUTED)

    def panel(self, place, rows, title, ratio, limits, ticks, named, stars=frozenset(), shift=0):
        """The dots, means and values of one measure; rows is a list of (y, name, values per stream). Streams beyond the
        left limit are counted beside a triangle at that edge. named gives the stream of a row whose name is written below
        its dot, with its value if it is a ratio. The title is centred, moved right by shift."""
        left, width, right = place
        ax = self.fig.add_axes([left / WIDTH, BOTTOM / self.height, width / WIDTH, 1 - (TOP + BOTTOM) / self.height])
        ax.patch.set_visible(False)
        ax.set_ylim(self.height - TOP - BOTTOM, 0)
        if ratio:
            ax.set_xscale("log")
        ax.set_xlim(*limits)
        ax.axvline(1 if ratio else 0, color=MUTED, lw=0.5, zorder=1)
        for y, name, values in rows:
            centre = np.exp(np.log(values).mean()) if ratio else values.mean()
            inside = values[values >= limits[0]]
            assert values.max() <= limits[1], f"{name}: {values.max()} is beyond the axis"
            ax.scatter(inside, np.full(len(inside), y), s=6, color=DOT, lw=0, alpha=0.8, zorder=2)
            if len(inside) < len(values):
                ax.scatter([limits[0]], [y], s=12, marker="<", color=DOT, lw=0, zorder=2, clip_on=False)
                ax.annotate(f"{len(values) - len(inside)} streams", (limits[0], y), xytext=(-3, 0), va="center",
                            ha="right", textcoords="offset points", fontsize=SIZE - 1, color=MUTED)
            if name in named:
                value = values[named[name]]
                ax.plot([value, value], [y + 0.022, y + 0.62 * ROW], color=MUTED, lw=0.4, zorder=1.5)
                # A ratio starts beside the line of BRIM, so that the line does not cross it
                ax.annotate(f"{named[name]}: {value:.0f}" if ratio else named[name], (1 if ratio else value, y + ROW),
                            xytext=(1.5 if ratio else 0, 0), textcoords="offset points", ha="left" if ratio else "center",
                            va="center_baseline", fontsize=SIZE - 1, color=MUTED, zorder=6)
            if centre >= limits[0]:
                ax.scatter([centre], [y], s=13, color=INK, marker="D", lw=0.4, edgecolor="white", zorder=3)
            self.box(right - (0.225 if ratio else 0.355), right + 0.015, y - 0.46 * ROW, 0.92 * ROW,
                     mean_shade(centre, ratio))
            self.number(right, y, f"{centre:.2f}" if ratio else minus(f"{centre:.3f}".replace("-0.000", "0.000")),
                        star=name in stars)
        ax.xaxis.set_major_locator(FixedLocator(ticks))
        ax.xaxis.set_major_formatter(FuncFormatter(lambda v, _: minus(f"{v:g}")))
        ax.xaxis.set_minor_locator(NullLocator())
        ax.tick_params(axis="x", labelsize=SIZE - 0.5, length=2, width=0.5, pad=1.5, color=MUTED)
        ax.set_yticks([])
        for side in ("top", "right", "left"):
            ax.spines[side].set_visible(False)
        ax.spines["bottom"].set(linewidth=0.5, color=MUTED)
        self.text((left + right) / 2 + shift, -0.04, title, **TITLES)


def main():
    raw = pd.read_csv(os.path.join(EXP_DIR, "results", "raw", "ablation.csv"))
    ablation = raw.groupby(["config", "dataset"])[["adj_r2", "mem_peak_bytes", "learner_wall_s"]].mean()
    _, changes = load_means()
    hyper = {param: (base, others) for param, base, others in one_at_a_time(changes)}
    changes = changes.set_index(["config", "dataset"]).sort_index()
    selected = MARKED[0][1]
    assert set(ablation.loc["BRIM"].index) == set(changes.loc[selected].index), "(a) and (b) differ in their streams"
    summary = pd.read_csv(os.path.join(SUMMARY, "robustness_ablation.csv")).set_index("variant")
    tests = pd.read_csv(os.path.join(SUMMARY, "robustness_ablation_tests.csv")).set_index(["measure", "variant"])
    drifts = pd.read_csv(os.path.join(SUMMARY, "drift_recovery_tests.csv"))
    drifts = drifts[drifts["analysis"] == "post-drift R2, K=10000, per drift"].set_index("method")
    shown = [v for groups, _ in BLOCKS for *_, variants in groups for v, _ in variants]
    assert sorted(shown) == sorted(summary.index), "BLOCKS misses a variant"

    plt.rcParams.update({"font.size": SIZE})
    lengths = [(sum(1 + len(rows) for *_, rows in a), sum(1 + 2 * len(rows) for *_, rows in b)) for a, b in BLOCKS]
    canvas = Canvas(TOP + BOTTOM + sum(max(pair) for pair in lengths) * ROW)
    rows_a, rows_b, start = [], [], 0
    for (groups_a, groups_b), pair in zip(BLOCKS, lengths):
        y = start
        for name, parameters, variants in groups_a:
            canvas.header(LEFT_A, RIGHT_A, y, name, parameters)
            for variant, setting in variants:
                y += ROW
                rows_a.append((y + ROW / 2, variant))
                canvas.text(LEFT_A + 0.10, y + ROW / 2, variant + (f" ({setting})" if setting else ""))
                streams, p = summary.loc[variant], tests.loc[("adjr2", variant), "p_holm"]
                canvas.number(STREAMS, y + ROW / 2, f"{streams['brim_better']:.0f}/{streams['brim_worse']:.0f}")
                canvas.number(P, y + ROW / 2, f"{p:.3f}", star=p < 0.05)
                if variant in drifts.index:
                    after = drifts.loc[variant]
                    canvas.number(DRIFTS, y + ROW / 2, f"{after['brim_better']:.0f}/{after['brim_worse']:.0f}",
                                  star=after["p_holm"] < 0.05)
            y += ROW
        y = start
        for name, parameters, params in groups_b:
            canvas.header(LEFT_B, RIGHT_B, y, name, parameters)
            for param in params:
                base, others = hyper[param]
                for n, (value, config) in enumerate(others):
                    y += ROW
                    rows_b.append((y + ROW / 2, config))
                    if n == 0:
                        canvas.text(LEFT_B + 0.49, y + ROW / 2, f"${SYMBOLS[param]} = {value_label(param, base)}$", ha="right")
                    canvas.text(LEFT_B + 0.51, y + ROW / 2, f"$\\rightarrow {value_label(param, value)}$")
            y += ROW
        start += max(pair) * ROW

    for a, table, base, rows, panels in [(True, ablation, "BRIM", rows_a, PANELS_A), (False, changes, selected, rows_b, PANELS_B)]:
        for place, column, measure in zip(panels, table.columns, ["adjr2", "memory", "time"]):
            ratio = measure != "adjr2"
            values = [(y, name, table.loc[name, column] / table.loc[base, column] if ratio
                       else table.loc[name, column] - table.loc[base, column]) for y, name in rows]
            title, limits, ticks = {
                "adjr2": ("$\\Delta$ adjusted $R^2$", (-0.65, 0.07), [-0.6, 0]),
                "memory": ("Peak memory\n(ratio)", (0.07, 60), [1, 30]) if a
                else ("Final memory\n(ratio)", (0.13, 6.5), [1, 5]),
                "time": ("Wall time\n(ratio)", (0.22, 9), [1, 5]) if a
                else ("Wall time\n(ratio)", (0.33, 2.2), [1, 2])}[measure]
            stars = {v for v, p in tests["p_holm"][measure].items() if p < 0.05} if a and ratio else set()
            shift = -0.09 if a and not ratio else 0  # keeps the title clear of the next one
            named = {variant: stream for (variant, m), stream in NAMED.items() if a and m == measure}
            canvas.panel(place, values, title, ratio, limits, ticks, named, stars, shift)
            print(f"\n{'(a)' if a else '(b)'} {title}".replace("\n(ratio)", " (ratio)"))
            for _, name, v in values:
                print(f"  {name:40s} mean {np.exp(np.log(v).mean()) if ratio else v.mean():+.4f}, from {v.min():.3f} "
                      f"({v.idxmin()}) to {v.max():.3f} ({v.idxmax()})")
    # One title over both counts says whose wins and losses they are; the line below it reaches over their columns
    left, right = STREAMS - 0.285, DRIFTS + 0.045
    canvas.text((left + right) / 2, -0.04, "BRIM wins/losses\n", **TITLES)
    canvas.box(left, right, -0.151, 0.005, MUTED)
    for x, title, style in [(STREAMS - 0.10, "Streams", "normal"), (P - 0.13, "p", "italic"),
                            (DRIFTS - 0.10, "Drifts", "normal")]:
        canvas.text(x, -0.04, title, style=style, **TITLES)
    # The legend stands in the free corner below the variants; each step reaches to its end, so that no gaps show
    for y, colour, label in [(start - ROW / 2, BETTER, "BRIM better"), (start + 0.075, WORSE, "BRIM worse")]:
        for n, strength in enumerate([0.04, 0.2, 0.5, 1]):
            canvas.box(LEFT_A + 0.10 + 0.07 * n, LEFT_A + 0.38, y - 0.04, 0.08, shade(colour, strength), zorder=n - 5)
        canvas.text(LEFT_A + 0.42, y, label)
    for x, title in [(LEFT_A, "(a) Ablation"), (LEFT_B, "(b) Sensitivity")]:
        canvas.text(x + 0.04, -0.04, title, va="bottom", fontsize=SIZE + 0.5, fontweight="bold")
    save(canvas.fig, "ablation_sensitivity", pad=0.01)


if __name__ == "__main__":
    main()
