# EET on SQLite 3.54.1

SQLite baseline for the PST comparative evaluation. This adaptation of
[Zu-Ming Jiang and Zhendong Su’s EET](https://github.com/JZuming/EET)
uses SQLsmith, timed execution, first-attempt counters and coverage tracking.
See COPYING for the license.

## Inspect the reported results

* paper/comparison.csv contains the EET row of the manuscript table
  (tab:tests-and-func-coverage). Read fraction columns as text.
  Throughput includes reissued statements. First-attempt success includes
  rejected first attempts in the denominator.
* paper/first_hour.csv contains the 13 plotted coordinates from PST_ISSTA.tex.
* paper/eet_function_coverage_20261207_123546.csv is the supplied coverage
  export for a continuous 86,400.46-second run. The closest snapshot to each
  five-minute mark matches the plotted value to two decimals. The final
  counts sum to 65 of 132 category entries (49.24%).

The coverage export does not contain query counters. The reported 0.31 million
queries/hour and 40.47% first-attempt success are transcribed from the paper.
The original execution log and the other repetitions are unavailable here.
The figure caption describes a maximum over 24 segments. The supplied EET
series alone cannot establish that aggregation.

## Run a new experiment

Use Docker with Linux containers. Run these commands from this directory
in Bash or PowerShell. The build downloads and verifies SQLite 3.54.1.

~~~sh
docker build -t pst-eet:3.54.1 .
mkdir results
docker run --rm -v "${PWD}/results:/results" pst-eet:3.54.1 bash run_eet_24h.sh
~~~

For a short check, insert "-e DURATION=60 -e SNAPSHOT=10" before the image
name in the run command. Defaults are 86400 seconds, 300-second snapshots,
DB_TEST_NUM=5 and DB_TABLE_NUM=2. Use a fresh output directory per run.
Generated queries are randomized.

Parse the log from a directory containing exactly one run with

~~~sh
docker run --rm -v "${PWD}/results:/results" pst-eet:3.54.1 bash -c 'python3 parse_eet.py /results/*.log'
~~~

In results/eet_summary.csv use the EET row, throughput_per_hour divided by
1,000,000, first_origin_success_rate_pct and coverage_pct. The success_rate_pct
field describes test-phase executions. Check seconds and missing_final_segments
before reporting results. For time series, sum the six category counts under
each Coverage at header. The final field of SNAPSHOT is a placeholder.

## Where these files appear in the paper

| File | Paper |
|---|---|
| `paper/comparison.csv` | the EET row of Table 6 |
| `paper/first_hour.csv` | the EET series of Fig. 2(a) |
| `paper/eet_function_coverage_20261207_123546.csv` | the 300 s coverage export behind both |

`tools/check_paper_tables.py` recomputes EET's six coverage cells, its 65 of 132 and
its 13 plotted samples from the export, and cross-checks `comparison.csv` against the
printed row. The export carries no query counters, so throughput and first-attempt
success are not recomputed; it is one continuous run, so the highest-rate-per-sample
aggregation of Fig. 2(a) is not reconstructable for EET, whose plotted series is this
run's first hour.
