# Evaluation data

`../tools/check_paper_tables.py` recomputes every number in Section 5 that a file here
backs, and prints PASS/FAIL next to the printed value.

## What each file backs

| File | Paper location | Backs |
|---|---|---|
| `table6-coverage.tsv` | Table 6 | Throughput, first-attempt success, per-category matched counts, match rate, one row per approach |
| `fig2a-coverage-over-time.tsv` | Fig. 2(a) | The plotted match-rate series, 13 samples from 0 to 60 min per approach |
| `fig2b-overlap-sqlite-3.30.1.tsv` | Fig. 2(b), Listings 5 and 6 | The 8 baseline and 13 PST root causes, the analogous pair, the 7/1/12 regions |
| `table7-bug-age.tsv` | Table 7 | Introduction-year split of the 41 logic bugs, per DBMS |
| `extra-roots-3301-3560.tsv` | Fig. 2(b) | P10-P13 measured on 3.30.1, 3.54.1, 3.55.0 and a trunk build |
| `rq4-logs/*.log` | Table 6, Fig. 2(a) | One run per harness method: final statistics and the 300 s coverage snapshots |
| `../eet-24h/data/` | Table 6 (EET), Fig. 2(a) (EET), the EET counters | The gzip log of the selected 24-hour EET run, its 532 coverage snapshots and the final record |
| `../eet-24h/results.py` | Table 6 (EET) | Prints the EET row and the counters of that run; the checker runs it |

## Recomputable from the shipped logs

From `rq4-logs/` (NoREC, TLP, CoDDTest, PST): first-attempt success, all per-category
matched counts, the match rate, the "122 of 132" sentence, and the plotted endpoints.

From `../eet-24h/`: `results.py` prints EET's 7,377,237 statements, 6,108,357
successful ones (82.80%), 291,339 first attempts (40.47%), 0.31M/h, the six
per-category cells, and 65 of 132; `data/coverage.csv` gives the 13 plotted samples.
`../eet-24h/paper/comparison.csv` holds the transcribed row used for the cross-check.

## Not recomputable

- **Throughput** (`16.7, 31.1, 24.0, 6.0, 0.31`). Per-hour averages of the 24-hour
  campaigns, which restarted after out-of-memory kills, so they sit below the
  uninterrupted hour in `rq4-logs/` (19.7, 35.5, 27.5, 10.2). The segment logs are not
  shipped. `6.0` matches the text: 71.02% of 6.0M is the 4.3M successful statements.
- **The per-sample maximum of Fig. 2(a).** The EET log is one continuous run and the
  other four come from the harness logs, so the "highest rate at each sample across the
  24 segments" is not reconstructable for any of the five; the EET run's first hour does
  reproduce the plotted EET series exactly.

## Overlap

`fig2b-overlap-sqlite-3.30.1.tsv` merges reports by "same component, same mechanism":
9 baseline reports into 8 roots, 11 PST reports into 9 logic roots (one JDBC
Enhancement excluded), plus P10-P13 from the clause-level laws. P10-P13 have no row in
`../bugs/bugs.csv`; `extra-roots-3301-3560.tsv` gives their per-version answers and
`../cases/sqlite3/clause-level-roots.sql` reproduces them.

The single analogous pair is F1 (R-tree constraint coerces a text argument) and P1
(`SIGN()` coerces a non-numeric argument), archived as
`../cases/sqlite3/listing-rtree-tlp.sql` and `../cases/sqlite3/listing-sign-pair.sql`.

## Table 7

The per-bug introduction year is not stored here; it comes from the tracker page in the
`url` column of `../bugs/bugs.csv`. The checker verifies the row sums and the totals
(41 = 18 + 23).
