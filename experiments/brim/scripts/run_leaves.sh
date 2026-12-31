#!/bin/bash
# Small budgets: does a leaf of BRIM fit, and does the tree grow? (analysis/robustness.py, section 7)
# On every stream and seed, replays BRIM-100KB and BRIM-fast-100KB and counts the leaves of the tree. BRIM and BRIM-fast
# run only up to just before their first split attempt (grace period 500) and without drift detection (-u), hence without
# a background tree: their size is that of a single leaf.
# Writes results/raw/leaves.csv (src/LeafBenchmark.java). Neither time nor memory is measured, so runs can be parallel.
#
# Usage: [PARALLEL=8] [SEEDS="1 2 3"] [DATA_DIR=...] scripts/run_leaves.sh
set -uo pipefail
source "$(dirname "$0")/env.sh"
CP="$(classpath)"; OUT="$EXP_DIR/results/raw/leaves.csv"
"$JAVA" -cp "$CP" LeafBenchmark --header > "$OUT" || exit 1
while read -r dataset; do
  while IFS=$'\t' read -r name cli; do
    case "$name" in
      BRIM|BRIM-fast) instances=499; cli="$cli -u" ;;
      BRIM-100KB|BRIM-fast-100KB) instances=0 ;;
      *) continue ;;
    esac
    for seed in ${SEEDS:-1 2 3}; do
      printf '%s\0' "$DATA_DIR/$dataset.arff" "$dataset" "$name" "$cli" "$seed" "$instances"
    done
  done < <(grep -v '^#' "$EXP_DIR/configs/main_methods.tsv")
done < <(grep -v '^#' "$EXP_DIR/configs/main_datasets.txt") |
  xargs -0 -n 6 -P "${PARALLEL:-8}" "$JAVA" -Xmx2g -cp "$CP" LeafBenchmark | sort >> "$OUT"
echo "$(($(wc -l < "$OUT") - 1)) runs written to $OUT"
