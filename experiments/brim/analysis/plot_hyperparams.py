#!/usr/bin/env python3
"""Plots the hyperparameter grid of BRIM (results/raw/tuning/brim_*.csv, written by scripts/run_tuning.sh: 2,187
configurations on the 10 tuning streams, seeds 1-3). Writes two figures to paper/figures (.pdf and .png):

  hyper_tradeoff     average rank of every configuration in adjusted R^2 against its average rank in memory and in wall
                     time (ranks among all configurations on each stream, as in the selection), coloured by the grace
                     period, with the Pareto front and the selected, fast and default configurations marked
  hyper_sensitivity  one parameter changed at a time from the selected configuration: change in adjusted R^2, and memory
                     and wall time relative to the selected configuration, per tuning stream (grey) and on average (black)
                     (the streams that spread apart from the average are coloured and labelled; see SPREAD)
  hyper_sensitivity_column  the same changes summarized for one column of the paper: one row per changed value, one panel
                     per measure, a grey dot per tuning stream and the mean of the streams in black

The measures of a configuration on a stream are means over the seeds. Tuning ran 16 runs at a time, so its wall times are
noisier than those of the final runs. The memory of a tuning run is its final memory.
"""
import glob
import os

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


def save(fig, name):
    path = os.path.join(FIG_DIR, name)
    fig.savefig(path + ".pdf", bbox_inches="tight", metadata={"CreationDate": None})  # no date: reruns give identical files
    fig.savefig(path + ".png", bbox_inches="tight", dpi=200)
    plt.close(fig)
    print(f"wrote {os.path.relpath(path, EXP_DIR)}.pdf and .png")


def config_name(values):
    return "BRIM_" + "_".join(f"{p}{values[p]}" for p, _ in PARAMS)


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
        for stream, at in outliers:
            ax.plot(x, per_stream.loc[stream].values, color=colours[stream], lw=0.9)
            # Beside the point where the stream is farthest from the average line, inside the panel: to the right at the
            # first value, to the left at the last, and at a middle value to the right unless a label is already there
            right = at == 0 or (at < len(x) - 1 and at not in used)
            if 0 < at < len(x) - 1 and right:
                used.add(at)
            ax.annotate(STREAM_SHORT.get(stream, stream), (x[at], per_stream.loc[stream].values[at]),
                        xytext=(4 if right else -4, 0), textcoords="offset points", ha="left" if right else "right",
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


# Rows of the one-column sensitivity figure: (parameter, symbol), each changed from the selected configuration to its
# other values in the grid, the nearer value first
COLUMN_SYMBOLS = {"g": "G", "c": r"\delta", "R": "R", "k": "k", "q": "q", "D": "D", "B": "B"}
DR2_LIMITS = (-0.25, 0.07)  # x range of the accuracy panel; a stream beyond it is drawn at the edge with its value


def _value_label(param, value):
    v = float(value)
    if param == "c":
        text = f"10^{{{int(round(np.log10(v)))}}}"
    elif v >= 1000:
        text = f"{v:,.0f}".replace(",", "{,}")
    else:
        text = f"{v:g}"
    return f"${COLUMN_SYMBOLS[param]} = {text}$"


def sensitivity_column(means):
    """One-column summary of the sensitivity figure: one row per change of one hyperparameter of the selected
    configuration, and one panel per measure (change in adjusted R^2, memory and wall time relative to the selected
    configuration), with one grey dot per tuning stream and the mean of the streams in black (geometric mean for the
    ratios)."""
    r2 = means.pivot(index="dataset", columns="config", values="adj_r2")
    memory = means.pivot(index="dataset", columns="config", values="memory")
    time = means.pivot(index="dataset", columns="config", values="time")
    selected = MARKED[0][1]
    grid = r2.columns.str.extract(PATTERN, expand=True)
    base = grid.loc[list(r2.columns).index(selected)].to_dict()
    rows = []  # (label, config, parameter index): the nearer value of a parameter first
    for j, (param, _) in enumerate(PARAMS):
        values = sorted(grid[param].unique(), key=float)
        at = values.index(base[param])
        for v in sorted((v for v in values if v != base[param]), key=lambda v: abs(values.index(v) - at)):
            rows.append((_value_label(param, v), config_name({**base, param: v}), j))
    panels = [(r"$\Delta$ adjusted $R^2$", lambda c: r2[c] - r2[selected], "linear"),
              ("Memory (ratio)", lambda c: memory[c] / memory[selected], "log"),
              ("Wall time (ratio)", lambda c: time[c] / time[selected], "log")]

    plt.rcParams.update({"font.size": 6})
    fig, axes = plt.subplots(1, 3, figsize=(3.35, 2.3), sharey=True, layout="constrained")
    y = np.arange(len(rows))
    for ax, (title, measure, scale) in zip(axes, panels):
        for i, (_, config, j) in enumerate(rows):
            if j % 2 == 0:  # shade every other hyperparameter
                ax.axhspan(i - 0.5, i + 0.5, color="#f0f0f0", lw=0, zorder=0)
            values = measure(config)
            if scale == "linear":
                outside = values < DR2_LIMITS[0]  # drawn as a triangle at the left edge (named in the caption)
                for stream, v in values[outside].items():
                    print(f"  sensitivity_column: {stream} at {v:.3f} for {config} drawn at the edge")
                ax.scatter(values[~outside], np.full((~outside).sum(), i), s=5, color="0.6", lw=0, zorder=2)
                ax.scatter(np.full(outside.sum(), DR2_LIMITS[0] + 0.012), np.full(outside.sum(), i), s=12,
                           marker="<", color="0.35", lw=0, zorder=2, clip_on=False)
                centre = values.mean()
            else:
                ax.scatter(values, np.full(len(values), i), s=5, color="0.6", lw=0, zorder=2)
                centre = np.exp(np.log(values).mean())
            ax.scatter([centre], [i], s=13, color="black", marker="D", lw=0, zorder=3)
        ax.axvline(0 if scale == "linear" else 1, color="black", lw=0.5, ls=":", zorder=1)
        ax.set_xscale(scale)
        if scale == "linear":
            ax.set_xlim(*DR2_LIMITS)
            ax.set_xticks([-0.2, -0.1, 0])
            ax.xaxis.set_major_formatter(matplotlib.ticker.FuncFormatter(lambda v, _: f"{v:g}"))
        else:
            ax.xaxis.set_major_locator(matplotlib.ticker.FixedLocator(RATIO_TICKS))
            ax.xaxis.set_major_formatter(matplotlib.ticker.FuncFormatter(lambda v, _: f"{v:g}"))
            ax.xaxis.set_minor_locator(matplotlib.ticker.NullLocator())
        ax.set_title(title, fontsize=6, pad=2)
        ax.tick_params(labelsize=5.5, length=2, pad=1.5)
        ax.tick_params(axis="y", length=0)
        for side in ("top", "right", "left"):
            ax.spines[side].set_visible(False)
    axes[1].set_xlim(0.12, 6)
    axes[2].set_xlim(0.33, 2.4)
    axes[0].set_yticks(y, [label for label, *_ in rows])
    axes[0].set_ylim(len(rows) - 0.5, -0.5)  # first row at the top
    fig.get_layout_engine().set(w_pad=0.02, h_pad=0.02, wspace=0.05)
    save(fig, "hyper_sensitivity_column")


def main():
    raw = pd.concat([pd.read_csv(f) for f in glob.glob(os.path.join(EXP_DIR, "results", "raw", "tuning", "brim_*.csv"))],
                    ignore_index=True)
    means = (raw.groupby(["dataset", "config"])
             .agg(adj_r2=("adj_r2", "mean"), memory=("mem_final_bytes", "mean"), time=("learner_wall_s", "mean"))
             .reset_index())
    print(f"{means['config'].nunique()} configurations on {means['dataset'].nunique()} streams")
    avg = tradeoff(means)
    for name, config, *_ in MARKED:
        print(f"  {name}: avg rank adjusted R^2 {avg.loc[config, 'adj_r2']:.1f}, memory {avg.loc[config, 'memory']:.1f}, "
              f"time {avg.loc[config, 'time']:.1f}")
    sensitivity(means)
    sensitivity_column(means)


if __name__ == "__main__":
    main()
