#!/bin/bash
# Sensitivity of BRIM on hyperA, the one stream of the ablation that is not a tuning stream: the selected configuration
# and the 14 configurations of the tuning grid that differ from it in one hyperparameter, seeds 1-3, one run at a time.
# Together with the tuning runs of the same 15 configurations, they let the sensitivity figures cover the 11 streams of
# the ablation (analysis/plot_hyperparams.py).
# Writes results/raw/sensitivity_hyperA.csv (resumable), outside results/raw/tuning/, so that the configurations are
# still selected on the 10 tuning streams only. Takes about 2 minutes.
source "$(dirname "$0")/env.sh"
LISTS="$BUILD_DIR/tuning_lists"; mkdir -p "$LISTS"
echo hyperA > "$LISTS/sensitivity_datasets.txt"
# The configurations of the grid with at most one option value other than in the selected BRIM
selected=$(awk -F'\t' '$1 == "BRIM" { print $2 }' "$EXP_DIR/configs/ablation_variants.tsv")
grep -v '^#' "$EXP_DIR/configs/tuning/brim.tsv" | awk -F'\t' -v selected="$selected" '
  BEGIN { n = split(selected, s, " ") }
  { m = split($2, o, " "); changed = 0; for (i = 1; i <= n; i++) changed += (o[i] != s[i])
    if (m == n && changed <= 1) print }' > "$LISTS/sensitivity.tsv"
echo "$(wc -l < "$LISTS/sensitivity.tsv" | tr -d ' ') configurations"
"$EXP_DIR/scripts/run.sh" "$LISTS/sensitivity.tsv" "$LISTS/sensitivity_datasets.txt" "1 2 3" "$EXP_DIR/results/raw/sensitivity_hyperA.csv"
