#!/usr/bin/env python3
"""Plots the motivating experiment (results/raw/trace.csv, written by scripts/run_trace.sh): memory and cumulative wall
time along the stream, side by side, sized for one column of the paper. Writes paper/figures/trace.pdf and .png."""
import os

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import pandas as pd

EXP_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
trace = pd.read_csv(os.path.join(EXP_DIR, "results", "raw", "trace.csv"))
styles = {  # config prefix -> (label, line style)
    "Initial attempt (": ("Initial attempt: PLASTIC + variance reduction + E-BST", "-"),
    "Initial attempt +": ("Initial attempt + quantization observers", "--"),
    "BRIM": ("BRIM", "-."),
    "FIMTDD": ("FIMT-DD", ":"),
}

plt.rcParams.update({"font.size": 6.5})
fig, axes = plt.subplots(1, 2, figsize=(3.35, 2.0), layout="constrained")
for config, group in trace.groupby("config", sort=False):
    label, style = next(v for k, v in styles.items() if config.startswith(k))
    x = group["instances"] / 1000
    axes[0].plot(x, group["mem_bytes"] / 1e6, style, label=label, lw=1.1)
    axes[1].plot(x, group["learner_wall_s"], style, label=label, lw=1.1)
axes[0].set_yscale("log")
axes[0].set_ylabel("Model size (MB, log scale)")
axes[1].set_ylabel("Cumulative wall time (s)")
for ax in axes:
    ax.set_xlabel("Instances (thousands)")
    ax.set_xticks(range(0, 101, 25))
    ax.grid(alpha=0.3, lw=0.5)
handles, labels = axes[0].get_legend_handles_labels()
handle = dict(zip(labels, handles))
names = [label for label, _ in styles.values()]  # in this order, the two initial attempts fill the first legend column
fig.legend([handle[n] for n in names], names, loc="outside upper center", ncol=2, fontsize=6, frameon=False,
           columnspacing=1.0, handlelength=2.0, handletextpad=0.5)
out = os.path.join(EXP_DIR, "paper", "figures", "trace")
# no date: reruns give identical files
fig.savefig(out + ".pdf", bbox_inches="tight", pad_inches=0.02, metadata={"CreationDate": None})
fig.savefig(out + ".png", bbox_inches="tight", pad_inches=0.02, dpi=200)
print("wrote", out + ".pdf")
