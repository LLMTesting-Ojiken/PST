# CockroachDB PST_BRANCH aligned edition

This edition ports the previous CockroachDB function-level PSTLatest implementation to the current
SQLancer tree and aligns its execution policy with the SQLite PST_BRANCH design.

The main path now follows the SQLite PST_BRANCH architecture: the folded baseline is analysed into
explicit transformation plans, the rule planner derives parameter-aware, real-table lookup,
multi-row, predicate/CASE and joint-rule variants, and the scheduler selects across independent
families. The older CockroachDB mutation engine remains only as a bounded compatibility family.

Each plan records its rule, source kind, guard, expected relation and target arguments. Execution
uses typed row-bag comparison, stable rechecks, two-layer optimizer/physical-plan fingerprints,
bug artifacts, baseline reuse and persistent rule/argument feedback. This keeps the SQLite control
flow while retaining CockroachDB-specific typing, quoting, EXPLAIN and function availability probes.

REAL_LOOKUP is generated only when the schema exposes a safe unique anchor: the complete declared
primary key, or SQLancer's visible automatically-created `rowid` when no explicit key is reported.
It never invents `rowid` for a table that does not expose it. For comma, CROSS and INNER joins, every
REAL_LOOKUP template uses the correlated lookup directly; adding a redundant CASE fallback here
would hide optimizer-sensitive query shapes without improving semantic safety. For LEFT-only join
trees, the first FROM binding is recognized as the preserved side and may use the direct lookup;
nullable right-side bindings retain the guard. RIGHT, FULL and mixed outer-join trees remain
conservatively guarded. If a non-null unique anchor is NULL in an outer-join result, the original
parameter expression is evaluated directly; otherwise the correlated physical-row lookup is used.
This preserves unmatched-row semantics without hiding optimizer-sensitive shapes on a provably
preserved binding.

## Controls

- `pst.cockroachdb.expressionDepth=2`
- `pst.cockroachdb.conditionDepth=2`
- `pst.cockroachdb.stage2Depth=2`
- `pst.cockroachdb.stage23Variants=3`
- `pst.cockroachdb.stage3Variants=3`
- `pst.cockroachdb.maxMutations=12` (construction budget)
- `pst.cockroachdb.maxMutationsPerBaseline=4` (execution budget; direct REAL_LOOKUP is reserved)
- `pst.cockroachdb.branchState=logs/cockroachdb-pst-branch-state.tsv`
- `pst.cockroach.exceptions=false`
- `pst.cockroach.performance=false`

`--oracle PST` selects this implementation. The result oracle compares typed multisets, so a row
sequence change alone is not reported. Each stable semantic difference is re-executed before the
bug trace and database reproducer are archived.

Periodic batch output includes the planned/selected transformation families, per-rule execution and
non-empty rates, and optimizer/physical-plan diversity. These counters are intended to reveal when
the scheduler is producing many SQL strings but little structural or result-space diversity.
