# Rule repository

These tables are the input the oracle reads at run time. They are plain TSV, one
row per record, and the oracle loads them by bare file name, so it looks for them
in the working directory it is started from.

## Files

| File | Rows | Content |
|---|---|---|
| `pst-function-parameter-laws.tsv` | 161 | one row per inspected function and arity (161 rows over 155 functions): `function, arity, eval, laws, documented-evidence` |
| `pst-parameter-ranges.tsv` | 20 | per (function, slot) argument class and legal pool |
| `pst-function-equivalence-rules.tsv` | 250 | the rewrite rules |
| `pst-function-spec.tsv` | 16 | documented promise versus implementation, used by the spec driver |
| `pst-function-regression-cases.tsv` | 32 | fixed behaviours kept as regressions |
| `pst-function-rule-coverage.tsv` | 139 | per function: rule count, levels, tiers, strength |
| `pst-function-rule-evidence-audit.tsv` | 199 | one audit row per rule with its documented evidence |
| `pst-function-rule-perrule-audit.tsv` | 233 | per-rule audit trail: what was executed, what was observed |
| `pst-function-fixed-issue-catalog.tsv` | 113 | issues already fixed upstream, used to avoid re-reporting |
| `pst-function-c5-skip.tsv` | - | argument slots the harness must not rewrite, with the reason |
| `pst-function-slot-gaps.tsv` | - | slots left uncovered, with the reason |
| `pst-mysql-*.tsv`, `pst-crdb-*.tsv`, `pst-tidb-*.tsv` | - | the same four tables for the other three engines |

## Columns of the rewrite table

`function, slot, arity, rule, level, rewrite, tier, evidence`

- `slot` is the argument slot the rule touches; `-1` means the rule replaces the
  whole argument list.
- `level` is a label recorded when the rule is drafted: `E1`, `E2`, or `E3`.
  The labels are descriptive rather than a partition (a rule may satisfy more
  than one), and no stage reads them; the paper (Section 3.3) states what each
  label stands for.
- `tier` is where the rule came from: documentation, a language or SQL standard
  clause, an engine's own tests, a bug tracker entry, the source code, an
  observation, or a regression kept from an earlier report.
- `rewrite` is the replacement text, with the slot placeholder.

The three labels over the ten inspected families form the cross tab in the paper.
Tiers `T1` to `T6` are the ones the paper counts, 218 rows. A later block of 32
rules recorded under tier `T7` is kept in the file so that nothing is lost, and is
not part of any reported number:

```bash
awk -F'\t' 'NR>1 && $7!="T7"' pst-function-equivalence-rules.tsv | wc -l   # 218
```

## Audit trail

`pst-function-rule-perrule-audit.tsv` records what each rule was exercised on.
Its `slot` column is written `slot1` where the rules table writes `1`, and it
also holds rows for the `T7` assertions, so join it to the counted rules before
summing:

```bash
python3 - <<'PY'
import csv
R = lambda p: list(csv.DictReader(open(p), delimiter='\t'))
rules = [r for r in R('pst-function-equivalence-rules.tsv') if r['tier'] != 'T7']
keep = {(r['function'], r['rule'], r['slot']) for r in rules}
audit = [a for a in R('pst-function-rule-perrule-audit.tsv')
         if (a['function'], a['rule'], a['slot'].replace('slot', '')) in keep]
print(len(audit), sum(int(a['args_exercised']) for a in audit),
      sum(1 for a in audit if int(a['both_side_error_passes']) > 0))
PY
```

prints `217 6706 43`: 217 of the 218 counted rules have an audit row, together
they were exercised on 6,706 argument values, and 43 of them were also exercised
on inputs where both sides failed identically. Adding `and int(a['value_passes'])
== 0` to the last line narrows those 43 to the 3 rules for which identical
failure is the only observation.

## Size per engine

```bash
for f in pst-function-parameter-laws.tsv pst-parameter-ranges.tsv pst-function-equivalence-rules.tsv; do
  echo "$f $(($(wc -l < $f) - 1))"
done
```

gives 161 laws, 20 ranges, and 250 rows (218 counted rules) for SQLite; the
`pst-{mysql,crdb,tidb}-rules.tsv` files give 73, 56, and 66 rules for the other
three engines.