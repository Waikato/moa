#!/usr/bin/env python3
"""Plots the hyperparameter grid of BRIM (results/raw/tuning/brim_*.csv, written by scripts/run_tuning.sh: 2,187
configurations on the 10 tuning streams, seeds 1-3) and its sensitivity to each hyperparameter, for which the 15
configurations concerned were also run on hyperA (results/raw/sensitivity_hyperA.csv, scripts/run_sensitivity.sh), so
that it covers the 11 streams of the ablation. Writes two figures to paper/figures (.pdf and .png):

  hyper_tradeoff     average rank of every configuration in adjusted R^2 against its average rank in memory and in wall
                     time (ranks among all configurations on each stream, as in the selection), coloured by the grace
                     period, with the Pareto front and the selected, fast and default configurations marked
  hyper_sensitivity  one parameter changed at a time from the selected configuration: change in adjusted R^2, and memory
                     and wall time relative to the selected configuration, per stream (grey) and on average (black)
                     (the streams that spread apart from the average are coloured and labelled; see SPREAD); summarized
                     next to the ablation by analysis/plot_ablation.py

The measures of a configuration on a stream are means over the seeds. Tuning ran 16 runs at a time, so its wall times are
noisier than those of the final runs; the runs on hyperA were made one at a time on another machine, and all wall times
are only compared within a stream. The memory of these runs is their final memory.
"""
import glob
import os
import re

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np
import pandas as pd

EXP_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
FIG_DIR = os.path.join(EXP_DIR, "paper", "figures")
# (parameter, label); the names of the grid configurations are BRIM_g.._c.._R.._k.._q.._D.._B..
PARAMS = [("g", "Grace\nperiod $G$"), ("c", "Split\nconfidence $\\delta$"), ("R", "Re-evaluation\nperiod $R$"),
          ("k", "Attributes per\ninner node $k$"), ("q", "Quantization\nradius $q$"), ("D", "Maximum\ndepth $D$"),
          ("B", "Maximum branch\nlength $B$")]
RATIO_TICKS = [0.25, 0.5, 1, 2, 4]
# A stream of the sensitivity figure is named (coloured and labelled) in a panel when it spreads apart from the average
# line: at some value of the parameter, it differs from the average by more than 0.05 in adjusted R^2, or by more than a
# factor of 2^0.5 (about 1.4) in memory or wall time. At most MAX_LABELS streams are named per panel (the farthest).
SPREAD = {"linear": 0.05, "log": 0.5}
MAX_LABELS = 2
STREAM_SHORT = {"FriedmanGra": "FrGra", "FriedmanGsg": "FrGsg", "FriedmanLea": "FrLea", "elevators": "elev.",
                "ailerons": "ail.", "abalone": "abal.", "DemandF": "DemF", "House8L": "H8L"}
STREAM_COLOURS = ["#d95f02", "#7570b3", "#e7298a", "#1f78b4", "#a6761d", "#e6ab02", "#17becf", "#66a61e", "#b15928",
                  "#6a3d9a"]
PATTERN = r"g(?P<g>[^_]+)_c(?P<c>[^_]+)_R(?P<R>[^_]+)_k(?P<k>[^_]+)_q(?P<q>[^_]+)_D(?P<D>[^_]+)_B(?P<B>[^_]+)$"
# Marked configurations (Table tab:tuning and the default column of Table tab:grids-single)
MARKED = [("Selected", "BRIM_g500_c0.01_R200_k5_q0.125_D20_B3", "*", 150),
          ("BRIM-fast", "BRIM_g500_c1e-7_R2000_k2_q0.5_D20_B5", "D", 50),
          ("Default", "BRIM_g200_c1e-7_R200_k5_q0.25_D20_B5", "s", 50)]
COLOURS = {"50": "#d95f02", "200": "#7570b3", "500": "#1b9e77"}  # grace period (colour-blind safe)


def save(fig, name, pad=0.1):
    path = os.path.join(FIG_DIR, name)
    fig.savefig(path + ".pdf", bbox_inches="tight", pad_inches=pad, metadata={"CreationDate": None})  # no date: reruns give identical files
    fig.savefig(path + ".png", bbox_inches="tight", pad_inches=pad, dpi=200)
    plt.close(fig)
    print(f"wrote {os.path.relpath(path, EXP_DIR)}.pdf and .png")


def config_name(values):
    return "BRIM_" + "_".join(f"{p}{values[p]}" for p, _ in PARAMS)


def load_means():
    """The means over the seeds of adjusted R^2, final memory and wall time per stream and configuration: of the whole
    grid on the 10 tuning streams, and of the selected configuration and its one-hyperparameter changes on these streams
    and hyperA."""
    def read(pattern):
        raw = pd.concat([pd.read_csv(f) for f in glob.glob(os.path.join(EXP_DIR, "results", "raw", pattern))])
        return (raw.groupby(["dataset", "config"])
                .agg(adj_r2=("adj_r2", "mean"), memory=("mem_final_bytes", "mean"), time=("learner_wall_s", "mean"))
                .reset_index())
    grid, extra = read(os.path.join("tuning", "brim_*.csv")), read("sensitivity_hyperA.csv")
    changes = pd.concat([grid[grid["config"].isin(extra["config"])], extra], ignore_index=True)
    assert (changes.groupby("config")["dataset"].nunique() == grid["dataset"].nunique() + 1).all(), "missing runs"
    return grid, changes


def one_at_a_time(changes):
    """Yields, for every hyperparameter, its name, its selected value and its other values in the grid, the nearer one
    first, each with the name of the configuration that changes only this hyperparameter."""
    values = pd.Series(changes["config"].unique()).str.extract(PATTERN, expand=True)
    base = re.match("BRIM_" + PATTERN, MARKED[0][1]).groupdict()
    for param, _ in PARAMS:
        ordered = sorted(values[param].unique(), key=float)
        at = ordered.index(base[param])
        others = sorted((v for v in ordered if v != base[param]), key=lambda v: abs(ordered.index(v) - at))
        yield param, base[param], [(v, config_name({**base, param: v})) for v in others]


def pareto(x, y):
    """Indices of the configurations not dominated in (x, y), both minimized, sorted by x."""
    order = np.lexsort((y, x))
    front, best = [], np.inf
    for i in order:
        if y[i] < best:
            front.append(i)
            best = y[i]
    return front


def tradeoff(means):
    ranks = pd.DataFrame({
        "adj_r2": means.groupby("dataset")["adj_r2"].rank(ascending=False),
        "memory": means.groupby("dataset")["memory"].rank(),
        "time": means.groupby("dataset")["time"].rank()}).assign(config=means["config"])
    avg = ranks.groupby("config").mean()
    grace = avg.index.str.extract(PATTERN, expand=True)["g"].values
    fig, axes = plt.subplots(1, 2, figsize=(7.2, 3.2), sharey=True)
    for ax, measure, label in [(axes[0], "memory", "Average rank in memory"), (axes[1], "time", "Average rank in wall time")]:
        for g, colour in COLOURS.items():
            sel = grace == g
            ax.scatter(avg[measure][sel], avg["adj_r2"][sel], s=3, alpha=0.45, color=colour, lw=0,
                       label=f"$G = {g}$", rasterized=True)
        front = pareto(avg[measure].values, avg["adj_r2"].values)
        ax.step(avg[measure].values[front], avg["adj_r2"].values[front], where="post", color="black", lw=0.9,
                label="Pareto front")
        for name, config, marker, size in MARKED:
            ax.scatter(avg.loc[config, measure], avg.loc[config, "adj_r2"], marker=marker, s=size, facecolor="white",
                       edgecolor="black", lw=1.0, zorder=5, label=name)
        ax.set_xlabel(label)
        ax.set_xlim(0, len(avg) + 1)
    axes[0].set_ylabel(r"Average rank in adjusted $R^2$")
    axes[0].set_ylim(len(avg) + 1, 0)  # better (lower rank) at the top
    handles, labels = axes[0].get_legend_handles_labels()
    handles = [h if not hasattr(h, "set_sizes") or l not in COLOURS_LABELS else _big(h) for h, l in zip(handles, labels)]
    fig.legend(handles, labels, loc="upper center", ncol=7, fontsize=7.5, frameon=False, bbox_to_anchor=(0.5, 1.05),
               handletextpad=0.3, columnspacing=1.0)
    fig.tight_layout()
    save(fig, "hyper_tradeoff")
    return avg


COLOURS_LABELS = {f"$G = {g}$" for g in COLOURS}


def _big(handle):
    """A legend copy of a scatter handle with a visible marker size and no transparency."""
    import copy
    h = copy.copy(handle)
    h.set_sizes([20])
    h.set_alpha(1)
    return h


def sensitivity(means):
    r2 = means.pivot(index="dataset", columns="config", values="adj_r2")
    memory = means.pivot(index="dataset", columns="config", values="memory")
    time = means.pivot(index="dataset", columns="config", values="time")
    selected = MARKED[0][1]
    base = pd.Series(r2.columns.str.extract(PATTERN, expand=True).loc[list(r2.columns).index(selected)])
    grid = r2.columns.str.extract(PATTERN, expand=True)
    rows = [(r"$\Delta$ adjusted $R^2$", lambda c: r2[c] - r2[selected], "linear"),
            ("Memory (ratio)", lambda c: memory[c] / memory[selected], "log"),
            ("Wall time (ratio)", lambda c: time[c] / time[selected], "log")]
    # Per panel: the streams (one per row of per_stream), the average line, and the streams that spread apart from it
    panels = {}
    for j, (param, _) in enumerate(PARAMS):
        values = sorted(grid[param].unique(), key=float)
        configs = [config_name({**base.to_dict(), param: v}) for v in values]
        for i, (_, measure, scale) in enumerate(rows):
            per_stream = pd.concat([measure(c) for c in configs], axis=1)
            y = per_stream if scale == "linear" else np.log2(per_stream)
            deviation = y.sub(y.mean()).abs()
            spread = deviation.max(axis=1)
            outliers = spread[spread > SPREAD[scale]].sort_values(ascending=False).index[:MAX_LABELS]
            centre = per_stream.mean() if scale == "linear" else np.exp(np.log(per_stream).mean())
            panels[i, j] = (values, per_stream, centre, [(s, int(np.argmax(deviation.loc[s].values))) for s in outliers])
    labelled = sorted({s for *_, outliers in panels.values() for s, *_ in outliers})
    colours = dict(zip(labelled, STREAM_COLOURS))
    print("named streams: " + ", ".join(labelled))

    fig, axes = plt.subplots(3, len(PARAMS), figsize=(7.2, 4.8), sharey="row")
    for (i, j), (values, per_stream, centre, outliers) in panels.items():
        param, label = PARAMS[j]
        ylabel, _, scale = rows[i]
        ax = axes[i, j]
        x = np.arange(len(values))
        named = {s for s, *_ in outliers}
        for stream, line in per_stream.iterrows():
            if stream not in named:
                ax.plot(x, line.values, color="0.75", lw=0.6)
        used = set()  # values of the parameter at which a middle label is already on the right
        # Two labels at the same value of the parameter are moved apart if the lines end close to each other
        ends = [(np.log2(v) if scale == "log" else v) for v in (per_stream.loc[s].values[at] for s, at in outliers)]
        full = np.ptp(np.log2(per_stream.values) if scale == "log" else per_stream.values)
        close = len(outliers) == 2 and outliers[0][1] == outliers[1][1] and abs(ends[0] - ends[1]) < 0.15 * full
        for (stream, at), end in zip(outliers, ends):
            ax.plot(x, per_stream.loc[stream].values, color=colours[stream], lw=0.9)
            # Beside the point where the stream is farthest from the average line, inside the panel: to the right at the
            # first value, to the left at the last, and at a middle value to the right unless a label is already there
            right = at == 0 or (at < len(x) - 1 and at not in used)
            if 0 < at < len(x) - 1 and right:
                used.add(at)
            ax.annotate(STREAM_SHORT.get(stream, stream), (x[at], per_stream.loc[stream].values[at]),
                        xytext=(4 if right else -4, 0 if not close else 3 if end == max(ends) else -3),
                        textcoords="offset points", ha="left" if right else "right",
                        va="center", fontsize=5.5, color=colours[stream],
                        bbox=dict(boxstyle="square,pad=0.05", fc="white", ec="none", alpha=0.7))
        ax.plot(x, centre.values, color="black", lw=1.4, marker="o", ms=3)
        ax.axhline(0 if scale == "linear" else 1, color="black", lw=0.5, ls=":")
        ax.axvline(values.index(base[param]), color="#1b9e77", lw=4, alpha=0.2)  # value of the selected configuration
        ax.set_yscale(scale)
        ax.set_xticks(x)
        ax.set_xticklabels([_short(v) for v in values] if i == len(rows) - 1 else [], fontsize=7)
        ax.set_xlim(-0.35, len(x) - 0.65)
        ax.tick_params(axis="y", labelsize=7)
        if j == 0:
            ax.set_ylabel(ylabel, fontsize=8)
        if i == 0:
            ax.set_title(label, fontsize=7.5)
    for ax in axes[1:].ravel():
        ax.yaxis.set_major_locator(matplotlib.ticker.FixedLocator(RATIO_TICKS))
        ax.yaxis.set_major_formatter(matplotlib.ticker.FuncFormatter(lambda v, _: f"{v:g}"))
        ax.yaxis.set_minor_locator(matplotlib.ticker.NullLocator())
    fig.tight_layout(h_pad=0.4, w_pad=0.3)
    save(fig, "hyper_sensitivity")


def _short(value):
    v = float(value)
    if v < 0.001:
        return f"$10^{{{int(round(np.log10(v)))}}}$"
    return f"{v / 1000:g}k" if v >= 1000 else f"{v:g}"


def main():
    means, changes = load_means()
    print(f"{means['config'].nunique()} configurations on {means['dataset'].nunique()} streams; "
          f"{changes['config'].nunique()} on {changes['dataset'].nunique()} streams for the sensitivity")
    avg = tradeoff(means)
    for name, config, *_ in MARKED:
        print(f"  {name}: avg rank adjusted R^2 {avg.loc[config, 'adj_r2']:.1f}, memory {avg.loc[config, 'memory']:.1f}, "
              f"time {avg.loc[config, 'time']:.1f}")
    sensitivity(changes)


if __name__ == "__main__":
    main()
