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
│   └── sqlancer/sqlite3/oracle/FRT/PST_BRANCH/     # PST itself
│   └── sqlancer/sqlite3/oracle/FRT/PST_F/EXAM/     # PST_RQ4 and the three baseline drivers
├── pom.xml                  # build file for the tree above
├── harness/
│   ├── lib/                 # prebuilt sqlancer jar + sqlite-jdbc driver
│   ├── runner.py            # runs one method for a fixed time, resumable
│   ├── aggregate.py         # logs -> per-method table + summary.csv
│   ├── run_24h.sh           # entry point, macOS / Linux
│   └── run_24h.bat          # entry point, Windows
├── rules/                   # runtime repository tables, per DBMS (.tsv)
├── cases/                   # archived cases for the 51 reported bugs
├── bugs/
│   ├── bugs.csv             # the 51 bugs, one row each
│   └── repro.sql            # reduced reproductions for the JSON, ACOS, MIN families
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
| 51 unique bugs: 41 logic, 8 performance, 2 crash; 13 fixed, 38 verified | `bugs/bugs.csv` | count the rows, group by `type` and by `status` |
| Per-engine split, e.g. 21 SQLite reports | `bugs/bugs.csv` | group by `dbms` |
| Rule repository size: 161 laws, 20 ranges, 218 rules for SQLite | `rules/pst-function-parameter-laws.tsv`, `rules/pst-parameter-ranges.tsv`, `rules/pst-function-equivalence-rules.tsv` | one row per law, range, or rule |
| Rules by preservation level and provenance tier | `rules/pst-function-equivalence-rules.tsv` | group by the `level` and `tier` columns |
| Function coverage, throughput, and first-attempt success rate per method | `harness/`, produced by `runner.py` and `aggregate.py` | `python3 runner.py --duration 86400`, then `aggregate.py` |
| Coverage over time | `runs/*.log`, snapshot lines every 300 s | `--report 300` is the default |

`runner.py` accepts `--methods NoREC_RQ4 TLP_RQ4 CoDDTest_RQ4 PST_RQ4` and
`--duration` in seconds; use the same `--seed` for every method, which is the
default.

## Results at a glance

The campaign reported 51 unique bugs across four engines. Counts are the ones in
Table 3 of the paper; `bugs/bugs.csv` is the row-by-row record and `cases/` holds the
statements.

| Engine | Logic | Performance | Crash | Total | Fixed | Under verification |
|---|---|---|---|---|---|---|
| SQLite | 13 | 7 | 1 | 21 | 10 | 11 |
| MySQL | 10 | 0 | 0 | 10 | 2 | 8 |
| CockroachDB | 8 | 1 | 1 | 10 | 1 | 9 |
| TiDB | 10 | 0 | 0 | 10 | 0 | 10 |
| **Total** | **41** | **8** | **2** | **51** | **13** | **38** |

By component: 32 from structural amplification, 18 from argument rewriting, 1 from
the JDBC driver. Of the 51 reports, 49 were new and 2 were recognised as duplicates
of reports already open.

## What this artifact does not reproduce

- The four-month campaign. The paper reports a long-running campaign over four
  engines; the harness reproduces the pipeline and the metrics, not the wall-clock
  duration. A 24-hour run per method is the intended reviewer budget.
- Three of the four engines. The harness targets SQLite out of the box. MySQL,
  CockroachDB, and TiDB campaigns need those servers reachable and the matching
  rule tables from `rules/`, which are included, but no server is bundled.
- The EET baseline. EET is an external tool with its own launcher; the harness
  covers NoREC, TLP, CoDDTest, and PST.
- Every reported bug at its original scale. `cases/` holds the archived statements
  for the reports; `bugs/repro.sql` holds reduced reproductions for the families
  that fit in a single statement.

## License

The tree is SQLancer, distributed under the license in `LICENSE.md`. The PST
package, the rule tables, the harness, and the cases are released under the same
terms.