# EET on SQLite — Table 6, Section 5.4

This artifact contains the selected 24-hour EET run on SQLite 3.54.1 and the SQLite-only source used for it. The implementation derives from [EET](https://github.com/JZuming/EET) and SQLsmith. See COPYING for the GPLv3 license. The experimental harness adds time budgets, shared counters, category matching, and macOS process supervision. Each statement runs in a fresh SQLite CLI process.

## Check the reported run

From this directory, run `python3 results.py`. Only the Python standard library is required. The script reads the original gzip-compressed log in data/ and prints the EET row in Table 6 column order.

- 7,377,237 counted SQL statements in 86,400.46 seconds, or 0.31 million SQL/h. This includes database setup and reissued statements. 6,108,357 executed successfully (82.80%).
- Table 6 uses the first origin attempt in each tester construction, including rejected attempts. The log reports 40.47% across 291,339 first attempts. Later construction retries are excluded from this metric.
- The match rate is 65/132 (49.24%). The denominator counts category entries. See src/exam_stats.cc for the inventory and SQL text matching rules.
- data/coverage.csv contains all 532 cumulative snapshots and the final record. elapsed_seconds and coverage_pct give the plot coordinates. source_log_line refers to the decompressed log. data/coverage_24h.png shows the full run with a first-hour inset. Coverage first reached 64 entries at the 300.2 s sample and 65 at the 1508.2 s sample.
- This log records one continuous run. The snapshots do not contain independent hourly resets or the 24 separate series needed to recompute the cross-segment maximum described in Figure 2(a). This artifact covers the SQLite 3.54.1 baseline only.

## Run from source

Use macOS on Apple silicon, Xcode Command Line Tools with C++17, Bash, and Homebrew SQLite. For the reported configuration use SQLite 3.54.1 for both the library and CLI. The build script looks in /opt/homebrew/opt/sqlite. Check the installed version before running. The CLI must support generate_series.

Run these commands from this directory in a fresh copy. The runner writes temporary database files in src/ and creates timestamped logs in src/logs/. Run one instance per copy.

```bash
export EET_SQLITE3=/opt/homebrew/opt/sqlite/bin/sqlite3
"$EET_SQLITE3" --version
bash src/build_eet.sh
DURATION=30 SNAPSHOT=5 bash src/run_eet_24h.sh
```

For the full experiment run the following command after building. Keep the machine awake and connected to power.

```bash
DURATION=86400 SNAPSHOT=300 DB_TEST_NUM=5 DB_TABLE_NUM=2 /usr/bin/caffeinate -is /bin/bash src/run_eet_24h.sh
```

Pass the resulting log path to `python3 results.py src/logs/<filename>.log`. Each round draws a fresh random seed and logs it. Reruns can differ in throughput and coverage timing. The statement timeout is 6 seconds and the round watchdog defaults to 300 seconds.
