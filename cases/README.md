# Archived cases

One file per reported bug for the three engines that take a standalone script:
MySQL, CockroachDB, and TiDB, ten each. For SQLite, `sqlite3/` holds the seven
reports whose trigger is a single function call (file names are bug ids from
`../bugs/bugs.csv`); the other SQLite reports depend on a library build or on a
query shape rather than on one call, so `../bugs/repro.sql` carries the reduced
family reproductions instead.

```
cases/
├── mysql/   c1-<tag>.sql ... c10-<tag>.sql   plus mysql-cases.tsv
├── sqlite3/ id2-... .sql, id3, id4, id7, id8, id10, id20   named by bug id
├── crdb/    c1.sql ... c10.sql      plus crdb-cases.tsv
│            paper-ifnull-dup.sql    the statement shown in the paper
└── tidb/    c1.sql ... c10.sql      plus tidb-cases.tsv
```

The statements that appear in the paper are archived here as well:

- `sqlite3/listing-rtree-tlp.sql`: Listing 5, the R-tree constraint that coerces a
  text bound (1, 1, 1, 0 on 3.30.1; 1, 0, 1, 0 from 3.54.1).
- `sqlite3/listing-sign-pair.sql`: Listing 6, the original query `SIGN('abc')` and
  the variant `SIGN('8abc')`, which must both answer `NULL` (0.0 and 1.0 on 3.30.1
  with the extension; `NULL` and `NULL` from 3.36.0). The build must ship
  `ext/misc/extension-functions.c`; `PRAGMA function_list` reports the function
  with `builtin=0` there, and a build without that extension has no `SIGN()`.
- `sqlite3/clause-level-roots.sql`: the four clause-level root causes of the overlap
  experiment, one block each, with the reference inside the same statement.
- block 5 of `../bugs/repro.sql` (index order versus table order in `TOTAL()`), and
  block 6 of the same file (the Listing 6 pair in script form),
- `crdb/paper-ifnull-dup.sql`, and the second block of
  `mysql/c2-COUNT-DISTINCT-AES.sql`. Each is self-contained and prints the observed
result next to the expected one. The CockroachDB and MySQL reports were fixed
upstream, so on the versions named in the paper they now return the expected
results; the SQLite one reproduces on the builds we tried, giving `0.0` from the
index scan and `1.0` from the table scan.

## Manifests

Each engine directory has a manifest at the `cases/` level:

- `crdb-cases.tsv` and `tidb-cases.tsv`: `id, title, status, observed, sql`.
- `mysql-cases.tsv`: `case, component, expected, expect_mode`, where `expected` is
  the output the correct engine produced and `expect_mode` is `exact` or a looser
  comparison.

`status` records what we saw when re-running the case on the engine version named
in the paper. Cases marked `NOT_REPRODUCED` were valid when filed and no longer
reproduce on the version we re-checked; they are kept unchanged so that the file
set matches `../bugs/bugs.csv`.

## Running one

Take the engine's own client and feed the script, for example:

```bash
cockroach sql --insecure < crdb/c1.sql
mysql -u root < mysql/c4-IN-vs-EQ.sql
```

Every case is self-contained: it creates the table it needs, inserts the rows, and
ends with the statement whose output differs from the expected one.

## Sanitization

Issue numbers and tracker links were removed: file names use `c1` to `c10`, the
manifests carry a `case` column instead of a tracker identifier, and the SQL
comments name the case rather than the report. Nothing in this directory
identifies the reporters.