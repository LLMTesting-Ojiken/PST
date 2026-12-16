# Status

## What works

- `harness/runner.py` runs any of `NoREC_RQ4`, `TLP_RQ4`, `CoDDTest_RQ4`, `PST_RQ4`
  against SQLite for a chosen duration, is resumable, and records per-method logs.
- `harness/aggregate.py` turns the logs into the per-method table and `summary.csv`
  (throughput, first-attempt success rate, per-category coverage).
- `harness/lib/` holds a prebuilt `sqlancer-2.0.0.jar` and the SQLite JDBC driver,
  so the campaign starts without a build step.
- `bugs/repro.sql` replays the reduced reproductions against any SQLite build.
- `cases/` holds the archived statements for the reported bugs, four engines.
- `rules/` holds the runtime repository tables for all four engines.

## Badges

- **Artifacts Available**: yes. Everything in this repository is archived and
  reachable through the anonymized link in the paper.
- **Artifacts Evaluated, Functional**: yes, for the SQLite campaign and for the
  bug replays.
- **Artifacts Evaluated, Reusable**: requested after acceptance, when the
  repository moves to a DOI-backed archive.

## Known limits

- Only the SQLite campaign is self-contained. MySQL, CockroachDB, and TiDB need
  running servers, their rule tables are included but no server is bundled.
- The reported campaign ran for four months on four engines. The harness
  reproduces the pipeline and the metrics; a reviewer run is expected to last
  hours, not months, so absolute counts will differ from the paper.
- EET is an external tool with its own launcher and is not part of this harness.
- `rules/pst-function-equivalence-rules.tsv` contains 250 rows. The paper's 218
  counts tiers T1 to T6; a later block of 32 rules recorded under tier T7 is kept
  in the file for completeness and is not part of any reported figure. To get the
  paper's count:
  `awk -F'\t' 'NR>1 && $7!="T7"' rules/pst-function-equivalence-rules.tsv | wc -l`
- The anonymized link expires; the expiry is set past the end of the review cycle,
  including the rebuttal window.