#!/bin/bash
# Windowed prequential runs for the analysis of the accuracy after drifts and of the worst windows
# (analysis/drift_recovery.py): every (dataset, method, seed) of configs/main_datasets.txt x
# configs/windowed_methods.tsv x SEEDS, each in its own JVM, PARALLEL at a time, largest datasets first.
# Output: results/raw/windowed/<dataset>.<method>.<seed>.csv.gz, one file per run (see src/WindowedBenchmark.java).
# A run whose file exists is skipped, so the script can be resumed; a failed run leaves its log in
# results/logs/windowed/ (*.err; *.notes hold the stderr of runs that succeeded). Only accuracy is recorded (no time, no memory), so parallel runs do not bias anything.
# When all runs are done, results/raw/windowed/DONE lists the files and the number of failed runs.
#
# Usage: [PARALLEL=8] [SEEDS="1 2 3"] [WINDOW=100] [DATA_DIR=...] [WINDOWED_HEAP=4g] scripts/run_windowed.sh
set -uo pipefail
source "$(dirname "$0")/env.sh"
PARALLEL="${PARALLEL:-8}"
SEEDS="${SEEDS:-1 2 3}"
WINDOW="${WINDOW:-100}"
HEAP="${WINDOWED_HEAP:-4g}"
METHODS="${METHODS:-$EXP_DIR/configs/windowed_methods.tsv}"
DATASETS="${DATASETS:-$EXP_DIR/configs/main_datasets.txt}"
OUT_DIR="$EXP_DIR/results/raw/windowed"
LOG_DIR="$EXP_DIR/results/logs/windowed"
mkdir -p "$OUT_DIR" "$LOG_DIR"
rm -f "$OUT_DIR/DONE"
CP="$(classpath)"

job() {  # <dataset> <method> <seed> <learner CLI>
  local out="$OUT_DIR/$1.$2.$3.csv.gz" log="$LOG_DIR/$1.$2.$3.err"
  [ -s "$out" ] && return 0
  # Learners may print progress to stdout (e.g., AMRules' drift messages); only stderr is kept
  if "$JAVA" -Xmx"$HEAP" -cp "$CP" WindowedBenchmark "$DATA_DIR/$1.arff" "$1" "$2" "$4" "$3" "$WINDOW" "$out" \
      >/dev/null 2>"$log"; then
    if [ -s "$log" ]; then mv "$log" "${log%.err}.notes"; else rm -f "$log"; fi
    echo "$(date '+%H:%M:%S') done $1 $2 seed=$3"
  else
    echo "$(date '+%Y-%m-%d %H:%M:%S') exit code $?" >> "$log"
    echo "$(date '+%H:%M:%S') FAILED $1 $2 seed=$3 (see $log)"
  fi
}

echo "$(date '+%Y-%m-%d %H:%M:%S') windowed runs: PARALLEL=$PARALLEL SEEDS=\"$SEEDS\" WINDOW=$WINDOW DATA_DIR=$DATA_DIR"
running=0
# Datasets by decreasing file size, so that the long runs start first
while read -r dataset; do
  while IFS=$'\t' read -r name cli; do
    [ -z "$name" ] && continue
    for seed in $SEEDS; do
      if [ "$PARALLEL" -le 1 ]; then
        job "$dataset" "$name" "$seed" "$cli"
      else
        job "$dataset" "$name" "$seed" "$cli" &
        running=$((running + 1))
        if [ "$running" -ge "$PARALLEL" ]; then wait -n; running=$((running - 1)); fi
      fi
    done
  done < <(grep -v '^#' "$METHODS")
done < <(grep -v '^#' "$DATASETS" | while read -r d; do [ -n "$d" ] && echo "$(wc -c < "$DATA_DIR/$d.arff") $d"; done | sort -rn | awk '{print $2}')
wait
failed=$(find "$LOG_DIR" -name '*.err' | wc -l | tr -d ' ')
{ date '+%Y-%m-%d %H:%M:%S'; echo "failed runs: $failed"; ls "$OUT_DIR"; } > "$OUT_DIR/DONE"
echo "$(date '+%Y-%m-%d %H:%M:%S') windowed runs done ($failed failed)"
