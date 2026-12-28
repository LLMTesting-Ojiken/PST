# PST: Detecting DBMS Logic Bugs through Parameter-Level Semantic Testing (artifact)

PST tests a relational DBMS by holding one function call fixed and changing only
what the function receives. For each function under test, a rule repository
records the documented argument domains, the parameter laws, and the argument
rewrites that preserve the value the function sees. A rewrite replaces one
argument slot, or the whole argument list, with an equivalent form; a second
component wraps the installed expression in a value-preserving context; a
differential oracle compares both sides on the same database state and archives a
case only when the disagreement survives re-execution.

This artifact contains the prototype, the rule repository, the campaign harness,
and the archived cases behind the numbers in the paper.

## Layout

```
.
├── src/                     # SQLancer tree with the PST oracle package
│   └── sqlancer/sqlite3/oracle/FRT/PST_F/          # PST itself, the implementation the paper describes
│   └── sqlancer/sqlite3/oracle/FRT/PST_F/EXAM/     # PST_RQ4 and the three baseline drivers
│   └── sqlancer/sqlite3/oracle/FRT/PST_BRANCH/     # earlier prototype, kept for provenance only
├── pom.xml                  # build file for the tree above
├── harness/
│   ├── lib/                 # prebuilt sqlancer jar + sqlite-jdbc driver
│   ├── runner.py            # runs one method for a fixed time, resumable
│   ├── aggregate.py         # logs -> per-method table + summary.csv
│   ├── run_24h.sh           # entry point, macOS / Linux
│   └── run_24h.bat          # entry point, Windows
├── rules/                   # runtime repository tables, per DBMS (.tsv)
├── tools/
│   ├── count_functions.py   # recompute the repository vs coverage-inventory function counts
│   └── check_paper_tables.py # recompute the numbers in the paper's tables from the files here
├── cases/                   # archived cases: the statement behind each report where a
│                            # reduced form exists (all four engines)
├── bugs/
│   ├── bugs.csv             # the 52 bugs, one row each
│   ├── sqlite-logic-profile.tsv # per-bug category and arity behind Tables 5(a) and 5(b)
│   └── repro.sql            # reduced reproductions for six SQLite rewrite families
├── eet-24h/                 # the EET adaptation used as the external baseline, with
│                            # its 24-hour run on 3.54.1 and the coverage export behind
│                            # the EET row of Table 6 and the EET series of Fig. 2(a)
├── evaluation/              # the data behind Tables 6 and 7 and Fig. 2
│   ├── table6-coverage.tsv          # per-approach coverage, success, throughput
│   ├── fig2a-coverage-over-time.tsv # the plotted match-rate series
│   ├── fig2b-overlap-sqlite-3.30.1.tsv # the two root-cause lists and the 7/1/12 split
│   ├── extra-roots-3301-3560.tsv    # the clause-level roots, measured per version
│   ├── table7-bug-age.tsv           # introduction-year split of the 41 logic bugs
│   └── rq4-logs/                    # one-hour run log per harness method
└── LICENSE.md
```

## Quick start (about 5 minutes)

Requirements: JDK 11 or newer and Python 3. Nothing else has to be installed.

```bash
cd harness
python3 runner.py --duration 300 --methods PST_RQ4
python3 aggregate.py
```

`runner.py` finds `lib/*.jar`, starts one campaign of PST against SQLite for five
minutes, and writes `runs/PST_RQ4.log`. `aggregate.py` prints one table row for
that method and writes `summary.csv`.

To reproduce one bug without the fuzzer, use any SQLite build:

```bash
sqlite3 < bugs/repro.sql
```

Each block prints the expected and the observed result.

## Reproducing the numbers in the paper

| Claim in the paper | Where it comes from | How to check |
|---|---|---|
| Every table number that is derived from a shipped file (Tables 2, 3, 4, 5, 6, and the repository sizes in Section 5.1) | `rules/`, `bugs/`, the coverage tracker source | `python3 tools/check_paper_tables.py` recomputes all of them and prints PASS/FAIL next to the printed value |
| 52 unique bugs: 41 logic, 9 enhancement, 2 crash; 23 fixed, 29 verified | `bugs/bugs.csv` | count the rows, group by `type` and by `status` |
| Per-engine split, e.g. 21 SQLite reports | `bugs/bugs.csv` | group by `dbms` |
| The 23 bugs with a landed fix (Table 4) | `bugs/bugs.csv` | the rows whose `status` is `Fixed` |
| Component attribution 16 C5 / 25 C6 over the logic bugs (Table 5(c)) | `bugs/bugs.csv` | group the logic rows by `component` |
| Function category and call arity of the 12 SQLite logic bugs (Tables 5(a) and 5(b)) | `bugs/sqlite-logic-profile.tsv` | sum each category column; count the `arity` column |
| Rule repository size: 161 laws, 20 ranges, 218 rules for SQLite | `rules/pst-function-parameter-laws.tsv`, `rules/pst-parameter-ranges.tsv`, `rules/pst-function-equivalence-rules.tsv` | one row per law, range, or rule |
| Rules by preservation level and provenance tier (Table 2) | `rules/pst-function-equivalence-rules.tsv` | group by the `level` and `tier` columns |
| First-attempt success and every coverage cell of Table 6; the Fig. 2(a) series; the 122 of 132 sentence and the two percentage-point deltas | `evaluation/table6-coverage.tsv`, `evaluation/fig2a-coverage-over-time.tsv`, `evaluation/rq4-logs/` | `python3 tools/check_paper_tables.py` recomputes them from the shipped one-hour logs |
| The throughput column of Table 6 (`16.7, 31.1, 24.0, 6.0, 0.31` million statements per hour) | 24-hour campaign, whose segment logs are not shipped | not recomputable here; the checker prints the one-hour figure next to it, and the PST figure is consistent with the text (`71.02%` of `6.0` is the `4.3` million successful statements) |
| The EET row of Table 6 and the EET series of Fig. 2(a) | `eet-24h/paper/` (the EET adaptation, its 24-hour run on 3.54.1, and the coverage export of that run) | the checker recomputes EET's six coverage cells, its `65 of 132` and its 13 plotted samples from the export, and cross-checks `comparison.csv` against the printed row; `eet-24h/README.md` also gives the Docker command that reruns it |
| The overlap counts of Fig. 2(b): 8 baseline and 13 PST root causes, one analogous pair, 7 and 12 outside it | `evaluation/fig2b-overlap-sqlite-3.30.1.tsv`, and Listings 5 and 6 in `cases/sqlite3/` | `python3 tools/check_paper_tables.py` re-derives the split from the two lists and checks the two archived listings |
| The introduction-year split of Table 7 (18 before 2020, 23 after) | `evaluation/table7-bug-age.tsv` | the checker verifies the row sums, the totals, and the earliest year; the per-bug year itself comes from the tracker page linked in `bugs.csv` |
| Function coverage, throughput, and first-attempt success rate per method | `harness/`, produced by `runner.py` and `aggregate.py` | `python3 runner.py --duration 86400`, then `aggregate.py` |
| 136 distinct functions in the rule repository vs the 132-entry coverage inventory (112 shared, 24 repository-only, 18 inventory-only, 2 duplicated entries, 120 injectable) | `rules/pst-function-equivalence-rules.tsv`, `src/sqlancer/sqlite3/oracle/FRT/PST_F/EXAM/FunctionCoverageTracker.java` | `python3 tools/count_functions.py`; it also writes `tools/function-inventory-diff.tsv` |
| Coverage over time | `runs/*.log`, snapshot lines every 300 s | `--report 300` is the default |

`runner.py` accepts `--methods NoREC_RQ4 TLP_RQ4 CoDDTest_RQ4 PST_RQ4` and
`--duration` in seconds; use the same `--seed` for every method, which is the
default.

## Results at a glance

The campaign reported 52 unique bugs across four engines. Counts are the ones in
Table 3 of the paper; `bugs/bugs.csv` is the row-by-row record and `cases/` holds the
statements.

| Engine | Logic | Enhancement | Crash | Total | Fixed | Under verification |
|---|---|---|---|---|---|---|
| SQLite | 12 | 8 | 1 | 21 | 12 | 9 |
| MySQL | 10 | 0 | 0 | 10 | 2 | 8 |
| CockroachDB | 9 | 1 | 1 | 11 | 4 | 7 |
| TiDB | 10 | 0 | 0 | 10 | 5 | 5 |
| **Total** | **41** | **9** | **2** | **52** | **23** | **29** |

`bugs.csv` carries one row per report with the tracker URL in the `url` column
and the component that exposed it in the `component` column, written as `C5`
for Argument Rewriting (function-argument equivalence rules) and `C6` for
Structural Amplification (function-argument subquery amplification).

By component: 35 from C6 and 17 from C5; over the logic bugs alone, 25 from C6
and 16 from C5. Of the 52 reports, 46 were new and 6 were recognised as
duplicates of reports already open.

## What this artifact does not reproduce

- The four-month campaign. The paper reports a long-running campaign over four
  engines; the harness reproduces the pipeline and the metrics, not the wall-clock
  duration. A 24-hour run per method is the intended reviewer budget.
- Three of the four engines. The harness targets SQLite out of the box. MySQL,
  CockroachDB, and TiDB campaigns need those servers reachable and the matching
  rule tables from `rules/`, which are included, but no server is bundled.
- The EET baseline's own launcher. `eet-24h/` ships the EET adaptation used in the
  experiment, its 24-hour run and the coverage export of that run; the common harness
  drives NoREC, TLP, CoDDTest, and PST only. EET's query throughput and first-attempt
  success come from that run, not from a counter this repository recomputes.
- Every reported bug at its original scale. `cases/` holds the archived statement
  for the reports whose reduced form could be archived (all MySQL, CockroachDB,
  and TiDB cases, plus the SQLite bugs whose trigger is a single function call);
  `bugs/repro.sql` holds reduced reproductions for the five SQLite rewrite
  families that fit in one script. Every row in `bugs/bugs.csv` links to the
  tracker entry, which is the authoritative record for the statements that are
  not in `cases/`.
- The introduction year of each bug (Table 7 of the paper). These were read off
  the engines' release notes and changelogs and are not stored per bug here.
- The baseline campaigns behind the bug-overlap experiment on SQLite 3.30.1.
  The two root-cause lists, the merge, and the 7/1/12 split are shipped in
  `evaluation/fig2b-overlap-sqlite-3.30.1.tsv`, and both listings are archived in
  `cases/sqlite3/`, but the four baseline launchers are external and the campaigns
  are not part of this harness.

`src/.../PST_BRANCH/` is the prototype PST grew out of. It is shipped because the
prebuilt jar in `harness/lib/` was built from this tree, but the implementation
the paper describes, and the one the harness drives, is `PST_F`.

## License

The tree is SQLancer, distributed under the license in `LICENSE.md`. The PST
package, the rule tables, the harness, and the cases are released under the same
terms.