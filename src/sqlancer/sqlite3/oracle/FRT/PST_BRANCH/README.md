# PST_BRANCH template-complexification adjustment

Replace the corresponding files under:

`src/sqlancer/sqlite3/oracle/FRT/PST_BRANCH/`

## Files

- `SQLite3_PST_TemplateComplexifier.java`: second-phase REAL_LOOKUP and parameter-role complexifier.
- `SQLite3_PST_RulePlanner.java`: routes REAL_LOOKUP and FPSM parameter metadata through the complexifier.
- `SQLite3_PST_Oracle.java`: reports complexified-template coverage.

## New REAL_LOOKUP families

- `R_REAL_LOOKUP_PLAIN`
- `R_REAL_LOOKUP_PREDICATE`
- `R_REAL_LOOKUP_EXISTS`
- `R_REAL_LOOKUP_JOIN`
- `R_REAL_LOOKUP_CTE`
- `R_REAL_LOOKUP_DISTINCT_EXISTS`

All variants retain the original correlated rowid identity predicate. Added predicates depend on
real row values but are total for SQLite NULL/integer/real/text/blob storage classes.

## Parameter-role-aware families

FPSM `ParameterRole` and `ParameterConstraint` metadata now drives three additional bounded forms:
derived table, CTE, and correlated EXISTS. Pattern, condition, start/length, separator, offset and
JSON-path parameters receive role-specific total guards. Literal-only, group-constant, format/time,
and JSON subtype-sensitive parameters are conservatively left to their dedicated FPSM templates.

## Configuration

`-Dpst.sqlite.templateComplexityVariants=6`

`-Dpst.sqlite.maxMutationsPerBaseline=3` (3 is now the default)

The allowed range is 1-8. The current implementation provides six ordered levels; lower values
retain the simpler prefix of the family list.

## Validation

- Compiled against the existing SQLancer classes and sqlite-jdbc 3.53.4.0.
- Smoke-tested all six variants against NULL, integer, real, text, and BLOB values.
- Sequence-only result changes are now classified as `order-only-difference` and are not reported
  as semantic bugs. Typed row multiplicity is still checked, so value/count changes remain bugs.
- Smoke-tested the order-only comparator with duplicate NULL rows and a genuine typed-value change.
- Smoke-tested role-aware variants for LIKE, SUBSTR, JSON_EXTRACT and IIF, including NULL/type
  preservation; verified that LIKELIHOOD probability, PRINTF format and JSON values are skipped.
- Candidate guidance now ranks instead of destructively filtering candidates, then selects across
  distinct SIMPLE, PARAM_ROLE, REAL_LOOKUP, MULTI_ROW, CASE_CONTEXT, JOINT and LEGACY families.
  One successful baseline is reused for up to three independent comparisons.
- Persistent result-quality feedback now records attempts, completions, path diversity, SQL errors,
  timeouts, order-only differences, rejected rechecks and stable semantic differences per
  function/argument/rule/source. Smoothed quality scores guide selection without suppressing
  exploration or changing the bug oracle.
- No network access or dependency download was used.
