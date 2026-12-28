# Evaluation data

Every number in Section 5 that is derived from a shipped file has a file here or in
`../bugs/`, `../rules/`. `../tools/check_paper_tables.py` recomputes them and prints
PASS/FAIL next to the printed value.

## What each file backs

| File | Paper location | Backs |
|---|---|---|
| `table6-coverage.tsv` | Table 6 | Throughput, first-attempt success, per-category matched counts, match rate, one row per approach |
| `fig2a-coverage-over-time.tsv` | Fig. 2(a) | The plotted match-rate series, 13 samples from 0 to 60 min per approach |
| `fig2b-overlap-sqlite-3.30.1.tsv` | Fig. 2(b), Listing 5, Listing 6 | 8 baseline root causes and 13 PST root causes, the one analogous pair, and the 7/1/12 regions |
| `table7-bug-age.tsv` | Table 7 | Introduction-year split of the 41 logic bugs, per DBMS |
| `extra-roots-3301-3560.tsv` | Fig. 2(b) | The N1-N4 root causes measured on 3.30.1, 3.54.1, 3.55.0 and a trunk build |
| `rq4-logs/*.log` | Table 6, Fig. 2(a) | The harness run per method: final statistics block plus the 300 s coverage snapshots |
| `../eet-24h/paper/*.csv` | Table 6 (EET row), Fig. 2(a) (EET series) | The EET 24-hour run on 3.54.1: the transcribed row, the plotted series, and the 300 s coverage export the checker recomputes from |

## Which columns are recomputable from the shipped logs

`rq4-logs/` holds the one-hour log per harness method. From those logs the checker
recomputes, for NoREC, TLP, CoDDTest, and PST:

- first-attempt success rate (identical to all four printed rows),
- every per-category matched count (identical to all 24 printed cells),
- the match rate and the "122 of 132" sentence,
- the plotted endpoints of Fig. 2(a) (91.67% at 5 min and 92.42% from 15 min for PST).

Two things are **not** recomputable here, and the checker reports them as such:

1. **The throughput column** (`16.7, 31.1, 24.0, 6.0, 0.31`). For the four harness
   methods these are per-hour averages of the 24-hour campaign, which restarted after
   out-of-memory kills; the average is therefore lower than the single uninterrupted
   hour in `rq4-logs/` (19.7, 35.5, 27.5, 10.2). The 24-hour segment logs are not
   shipped. `6.0` for PST is consistent with the text: 71.02% of 6.0M is the 4.3M
   successful statements the paper quotes.
2. **EET's first-attempt success** (`40.47%`). The EET row comes from `../eet-24h/`,
   the EET adaptation and its 24-hour run on 3.54.1; `../eet-24h/paper/comparison.csv`
   holds that row and `../eet-24h/paper/eet_function_coverage_20261207_123546.csv`
   holds the coverage export of the same run. The export carries no query counters,
   so the checker recomputes EET's six per-category cells, its `65 of 132` and its
   13 plotted samples from the export, and cross-checks the transcribed throughput
   and success rate against `comparison.csv`. The export is one continuous run, so
   for EET the "highest rate at each sample across the 24 segments" aggregation of
   Fig. 2(a) is not independently reconstructable; that run's first hour reproduces
   the plotted EET series exactly.

## Overlap experiment

`fig2b-overlap-sqlite-3.30.1.tsv` lists the two sides as root causes, each merged from
its reports by "same component, same mechanism". The merge is what turns 9 baseline
reports into 8 roots and 11 PST reports into 9 logic roots (plus one JDBC Enhancement,
excluded). P10 to P13 are violations of the clause-level laws on the same build: the
`DATE_ADD_ZERO_DAYS` and `ROUND_*` laws of
`../rules/pst-function-equivalence-rules.tsv`, and the frame equivalence (a default frame
equals the same frame written with `EXCLUDE NO OTHERS`) implemented in
`src/sqlancer/sqlite3/oracle/FRT/PST_F/SQLite3_PST_F_Complex.java`. Each carries one root
description under `../cases/sqlite3/clause-level/`. They are root causes of the experiment
but not reports of ours, since three were fixed upstream before this work (DATE in 3.43,
GROUP_CONCAT in 3.46.1, ROUND in 3.49) and the fourth, the windowed `SUM()` accumulator,
was reported upstream on 2026-12-09 and fixed on the trunk in `faaebaaa03` after the
3.55.0 release. `extra-roots-3301-3560.tsv` records what each version answers, and
`../cases/sqlite3/clause-level-roots.sql` reproduces all four in one script.

The two-listings pair is the single analogous entry: baseline F1 (a text
argument coerced by the R-tree constraint, fixed in `rtree.c`) and PST P1 (a blob or
non-numeric argument answered by `SIGN()`), which share the shape "a non-numeric
argument is silently read as a number" but not a root cause.

Both listings are archived and self-contained:

- `../cases/sqlite3/listing-rtree-tlp.sql` (Listing 5)
- `../cases/sqlite3/listing-sign-pair.sql` (Listing 6)

## Table 7

Per-bug introduction years come from the tracker page for each report (the `url` column
of `../bugs/bugs.csv`); the year is not stored in a file here, so `table7-bug-age.tsv`
carries the printed aggregate and the checker verifies the row sums and the column
totals (41 = 18 + 23).
