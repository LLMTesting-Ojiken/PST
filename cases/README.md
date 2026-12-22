# Archived cases

One file per reported bug for the three engines that take a standalone script:
MySQL, CockroachDB, and TiDB, ten each. The SQLite cases are the reduced
reproductions in `../bugs/repro.sql`, because the original statements there depend
on a library build rather than on the server.

```
cases/
├── mysql/   c1-<tag>.sql ... c10-<tag>.sql   plus mysql-cases.tsv
├── crdb/    c1.sql ... c10.sql      plus crdb-cases.tsv
│            paper-ifnull-dup.sql    the statement shown in the paper
└── tidb/    c1.sql ... c10.sql      plus tidb-cases.tsv
```

Two files are the statements that appear in the paper rather than archive
entries: `crdb/paper-ifnull-dup.sql` and the block marked `⑤` in
`../bugs/repro.sql` (index order versus table order in `TOTAL()`). Both are
self-contained and print the observed result next to the expected one. The
CockroachDB one was fixed upstream, so on the version named in the paper it now
returns the expected two rows; the SQLite one still reproduces, giving `0.0`
from the index scan and `1.0` from the table scan.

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