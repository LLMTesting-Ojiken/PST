package sqlancer.cockroachdb.oracle.FRT.PSTLatest;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import sqlancer.cockroachdb.oracle.FRT.PSTLatest.CockroachDB_PST_FPSMRegistry.ParameterConstraint;
import sqlancer.cockroachdb.oracle.FRT.PSTLatest.CockroachDB_PST_FPSMRegistry.ParameterMeta;
import sqlancer.cockroachdb.oracle.FRT.PSTLatest.CockroachDB_PST_FPSMRegistry.ParameterRole;

/** CockroachDB forms of the bounded template families used by SQLite PST_BRANCH. */
public final class CockroachDB_PST_TemplateComplexifier {
    private CockroachDB_PST_TemplateComplexifier() { }

    public static final class Variant {
        public final String ruleSuffix, sourceKind, scalarExpression, proof;
        public final int complexityLevel;
        Variant(String rule, String source, int level, String expression, String evidence) {
            ruleSuffix = rule; sourceKind = source; complexityLevel = level;
            scalarExpression = expression; proof = evidence;
        }
    }

    public static List<Variant> parameterAware(String expression, ParameterMeta parameter, String alias) {
        if (expression == null || parameter == null || alias == null
                || parameter.constraints.contains(ParameterConstraint.LITERAL_ONLY)
                || parameter.constraints.contains(ParameterConstraint.GROUP_CONSTANT)) {
            return Collections.emptyList();
        }
        ParameterRole role = parameter.semanticRole;
        if (role == ParameterRole.FORMAT || role == ParameterRole.TIME_VALUE
                || role == ParameterRole.MODIFIER || role == ParameterRole.JSON_DOCUMENT
                || role == ParameterRole.JSON_KEY || role == ParameterRole.JSON_VALUE
                || role == ParameterRole.TYPE_SELECTOR || role == ParameterRole.SPATIAL_TEXT
                || role == ParameterRole.SRID) {
            return Collections.emptyList();
        }
        String roleName = role.name();
        String guard = totalGuard(alias + ".v", role);
        List<Variant> result = new ArrayList<>();
        result.add(new Variant("ROLE_" + roleName + "_DERIVED", "PARAM_ROLE_" + roleName, 2,
                "(SELECT v FROM (VALUES (" + expression + ")) AS " + alias + "(v) WHERE " + guard + ")",
                "registered role " + roleName + "; one-row typed source and total guard"));
        result.add(new Variant("ROLE_" + roleName + "_CTE", "PARAM_ROLE_" + roleName + "_CTE", 3,
                "(WITH " + alias + "(v) AS (SELECT " + expression + ") SELECT v FROM " + alias
                        + " WHERE " + guard + ")",
                "registered role " + roleName + "; one-row CTE and total guard"));
        result.add(new Variant("ROLE_" + roleName + "_EXISTS", "PARAM_ROLE_" + roleName + "_EXISTS", 3,
                "(SELECT v FROM (VALUES (" + expression + ")) AS " + alias
                        + "(v) WHERE EXISTS (SELECT 1 WHERE " + guard + "))",
                "registered role " + roleName + "; correlated guaranteed EXISTS"));
        return result;
    }

    private static String totalGuard(String value, ParameterRole role) {
        // IS NULL/IS NOT NULL is total for every CockroachDB scalar type.  Keep the role in the
        // rule identity while avoiding casts that would erase JSON/array/decimal type semantics.
        switch (role) {
        case PATTERN: case ESCAPE: case SEPARATOR: case START: case LENGTH: case OFFSET:
        case POSITION: case CONDITION: case JSON_PATH: case ARRAY: case CRYPTO_KEY:
        case VALUE: case NUMERIC: case TEXT:
        default:
            return "(" + value + " IS NULL OR " + value + " IS NOT NULL)";
        }
    }

    public static List<Variant> realLookup(String originalExpression, String rewrittenExpression,
            String table, String alias, String outerQualifier, List<String> anchorColumns) {
        return realLookup(originalExpression, rewrittenExpression, table, alias, outerQualifier,
                anchorColumns, false);
    }

    /**
     * Build REAL_LOOKUP variants. A direct lookup is valid only when the outer table binding cannot
     * be null-extended by an outer join. In that common case, avoiding the defensive CASE keeps the
     * correlated scalar subquery visible to the optimizer and increases bug-finding pressure. The
     * guarded variants remain available for every query and are still required for outer joins.
     */
    public static List<Variant> realLookup(String originalExpression, String rewrittenExpression,
            String table, String alias, String outerQualifier, List<String> anchorColumns,
            boolean allowDirectLookup) {
        if (anchorColumns == null || anchorColumns.isEmpty()) return Collections.emptyList();
        List<Variant> result = new ArrayList<>();
        List<String> predicates = new ArrayList<>();
        for (String column : anchorColumns) predicates.add(alias + "." + column
                + " IS NOT DISTINCT FROM " + outerQualifier + "." + column);
        String identity = "(" + String.join(" AND ", predicates) + ")";
        String anchor = alias + "." + anchorColumns.get(0);
        List<String> nullExtended = new ArrayList<>();
        for (String column : anchorColumns)
            nullExtended.add(outerQualifier + "." + column + " IS NULL");
        String outerRowMissing = "(" + String.join(" OR ", nullExtended) + ")";
        if (allowDirectLookup) {
            result.add(new Variant("DIRECT", "REAL_LOOKUP_DIRECT", 1,
                    "(SELECT " + rewrittenExpression + " FROM " + table + " AS " + alias
                            + " WHERE " + identity + ")",
                    "unique non-null anchor identifies the same row; outer binding cannot be null-extended"));
        }
        result.add(new Variant("PLAIN", "REAL_LOOKUP", 1,
                lookupExpression(originalExpression, outerRowMissing,
                        "SELECT " + rewrittenExpression + " FROM " + table + " AS " + alias
                                + " WHERE " + identity, allowDirectLookup),
                "unique anchor identifies the same physical row; null-extended rows use the original expression"));
        result.add(new Variant("PREDICATE", "REAL_LOOKUP", 2,
                lookupExpression(originalExpression, outerRowMissing,
                        "SELECT " + rewrittenExpression + " FROM " + table + " AS " + alias
                                + " WHERE " + identity + " AND (" + anchor + " IS NULL OR "
                                + anchor + " IS NOT NULL)", allowDirectLookup),
                "correlated identity plus total predicate selects the same row"));
        result.add(new Variant("EXISTS", "REAL_LOOKUP", 3,
                lookupExpression(originalExpression, outerRowMissing,
                        "SELECT " + rewrittenExpression + " FROM " + table + " AS " + alias
                                + " WHERE " + identity + " AND EXISTS (SELECT 1 WHERE " + anchor
                                + " IS NULL OR " + anchor + " IS NOT NULL)", allowDirectLookup),
                "row identity plus a correlated guaranteed EXISTS"));
        result.add(new Variant("JOIN", "REAL_LOOKUP", 3,
                lookupExpression(originalExpression, outerRowMissing,
                        "SELECT " + rewrittenExpression + " FROM " + table + " AS " + alias
                                + " JOIN (VALUES (1)) AS " + alias + "_one(k) ON TRUE WHERE " + identity,
                        allowDirectLookup),
                "row identity plus an exactly-one-row join"));
        result.add(new Variant("CTE", "REAL_LOOKUP", 3,
                lookupExpression(originalExpression, outerRowMissing,
                        "WITH " + alias + "_c AS (SELECT * FROM " + table + ") SELECT "
                                + rewrittenExpression.replace(alias + ".", alias + "_c.") + " FROM " + alias
                                + "_c WHERE " + identity.replace(alias + ".", alias + "_c."), allowDirectLookup),
                "CTE lookup preserves the correlated row identity"));
        result.add(new Variant("COMPOSED", "REAL_LOOKUP", 4,
                lookupExpression(originalExpression, outerRowMissing,
                        "SELECT " + rewrittenExpression + " FROM " + table + " AS " + alias
                                + " WHERE " + identity + " AND EXISTS (SELECT 1 FROM (VALUES (1), (2)) AS "
                                + alias + "_u(k) WHERE k = 1)", allowDirectLookup),
                "row identity plus a bounded multi-row EXISTS"));
        return result;
    }

    private static String nullSafeLookup(String originalExpression, String outerRowMissing,
            String lookupQuery) {
        return "(CASE WHEN " + outerRowMissing + " THEN " + originalExpression
                + " ELSE (" + lookupQuery + ") END)";
    }

    private static String lookupExpression(String originalExpression, String outerRowMissing,
            String lookupQuery, boolean outerBindingCannotBeNullExtended) {
        if (outerBindingCannotBeNullExtended) {
            return "(" + lookupQuery + ")";
        }
        return nullSafeLookup(originalExpression, outerRowMissing, lookupQuery);
    }
}
