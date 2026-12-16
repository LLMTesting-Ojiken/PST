# Campaign harness

One script runs a method for a fixed wall-clock time; a second turns the logs into
the table that appears in the paper. Both are Python 3, standard library only.

```bash
python3 runner.py --duration 300 --methods PST_RQ4   # five-minute smoke test
python3 aggregate.py                                  # one table row + summary.csv
```

Full run, one day per method (the reviewer default):

```bash
./run_24h.sh                 # macOS / Linux, foreground
nohup ./run_24h.sh > run.out 2>&1 &
run_24h.bat                  # Windows
```

## Parameters

| Flag | Default | Meaning |
|---|---|---|
| `--duration` | 86400 | seconds per method; the paper used one day per method per round |
| `--seed` | 1 | random seed; keep it identical across methods |
| `--heap` | 6g | JVM heap; raise it if the log shows an out-of-memory dump |
| `--report` | 300 | snapshot interval in seconds, used for the coverage-over-time curve |
| `--methods` | all four | subset of `NoREC_RQ4 TLP_RQ4 CoDDTest_RQ4 PST_RQ4` |

The same values can be given as environment variables:
`DUR=86400 SEED=1 HEAP=8g REPORT=300 python3 runner.py`.

## Progress and output

```bash
python3 runner.py --status   # per-method elapsed time, statements generated, finished or not
tail -f runs/run.status      # start, finish, and crash records
```

`aggregate.py` prints the per-method table and writes `summary.csv` with the
columns `method, queries, success, success_pct, queries_per_hour, elapsed_s`,
the six function-category hit counts, and `coverage_pct`.

## How the numbers are defined

- A round generates one observable statement; a round succeeds when that statement
  executes without raising. The success rate is successful rounds over all rounds.
- Throughput is generated statements divided by effective seconds, times 3600.
- Coverage counts the function names that appear in generated SQL, in six
  categories (JSON, date and time, math, core, aggregate, window); the coverage
  rate is the number of distinct functions hit over the inspected total.

## What the JVM command looks like

`runner.py` starts, for each method:

```
java -Xmx6g -XX:+HeapDumpOnOutOfMemoryError \
     -Dmode=time -DdurationSeconds=86400 -DreportEverySeconds=300 \
     -cp lib/sqlancer-2.0.0.jar:lib/sqlite-jdbc-3.54.1.0.jar \
     sqlancer.Main --num-threads 1 --timeout-seconds 86520 --random-seed 1 \
     --log-each-select false --log-execution-time false \
     sqlite3 --oracle PST_RQ4
```

The two timing properties (`mode=time`, `durationSeconds`) make a run stop on the
clock rather than on a round count, which is what makes methods comparable.

## Note on the rule tables

The oracle reads `pst-*.tsv` from the working directory, so run the harness from
`harness/` after copying the tables next to it, or from `rules/`:

```bash
cp ../rules/*.tsv .
```

`--status` and the logs are written under `runs/`, which is not tracked.