package sqlancer.sqlite3.oracle.FRT.PST_BRANCH;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_FPSMRegistry.ParameterConstraint;
import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_FPSMRegistry.ParameterRole;
import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_FPSMRegistry.ParameterSpec;

/**
 * Second phase of PST mutation: a semantic template establishes equivalence, then this class
 * adds bounded, data-dependent structure inside regions explicitly owned by that template.
 *
 * The row-identity predicate remains the proof anchor for every REAL_LOOKUP variant. Additional
 * predicates are total under SQLite three-valued logic and never filter the identified row.
 */
public final class SQLite3_PST_TemplateComplexifier {
    private static final int MAX_VARIANTS = Math.max(1, Math.min(8,
            Integer.getInteger("pst.sqlite.templateComplexityVariants", 6)));

    private SQLite3_PST_TemplateComplexifier() {
    }

    public static final class Variant {
        public final String ruleSuffix;
        public final String sourceKind;
        public final String scalarExpression;
        public final String proof;
        public final int complexityLevel;

        Variant(String suffix, String source, String expression, String evidence, int level) {
            ruleSuffix = suffix;
            sourceKind = source;
            scalarExpression = expression;
            proof = evidence;
            complexityLevel = level;
        }
    }

    /**
     * Complexify a parameter according to the registered function-parameter role. Every result
     * projects the original expression unchanged; the role only controls the surrounding SQL and
     * its total, data-dependent guard. Literal-only and group-constant parameters deliberately
     * remain untouched because wrapping them would violate the consumer's syntactic contract.
     */
    public static List<Variant> parameterAware(String expression, ParameterSpec parameter, String alias) {
        if (expression == null || parameter == null || alias == null
                || parameter.constraints.contains(ParameterConstraint.LITERAL_ONLY)
                || parameter.constraints.contains(ParameterConstraint.GROUP_CONSTANT)) {
            return Collections.emptyList();
        }
        ParameterRole role = parameter.role;
        if (role == ParameterRole.FORMAT || role == ParameterRole.TIME_VALUE
                || role == ParameterRole.MODIFIER || role == ParameterRole.JSON_DOCUMENT
                || role == ParameterRole.JSON_KEY || role == ParameterRole.JSON_VALUE) {
            // These roles can carry format/JSON subtype semantics. Their dedicated FPSM rules own
            // complexity; a generic scalar boundary must not erase that metadata.
            return Collections.emptyList();
        }

        String value = alias + ".v";
        String total = totalGuard(value, role);
        String roleName = role.name();
        List<Variant> variants = new ArrayList<>();
        variants.add(new Variant("ROLE_" + roleName + "_DERIVED", "PARAM_ROLE_" + roleName,
                "(SELECT " + value + " FROM (SELECT " + expression + " AS v) AS " + alias
                        + " WHERE " + total + ")",
                "registered parameter role " + roleName + "; one-row derived source and total guard", 2));
        variants.add(new Variant("ROLE_" + roleName + "_CTE", "PARAM_ROLE_" + roleName + "_CTE",
                "(WITH " + alias + "(v) AS (SELECT " + expression + ") SELECT v FROM " + alias
                        + " WHERE " + total + ")",
                "registered parameter role " + roleName + "; one-row CTE and total guard", 3));
        variants.add(new Variant("ROLE_" + roleName + "_EXISTS", "PARAM_ROLE_" + roleName + "_EXISTS",
                "(SELECT " + value + " FROM (SELECT " + expression + " AS v) AS " + alias
                        + " WHERE EXISTS (SELECT 1 WHERE " + total + "))",
                "registered parameter role " + roleName + "; correlated guaranteed EXISTS", 3));
        return variants;
    }

    private static String totalGuard(String value, ParameterRole role) {
        String storage = "typeof(" + value + ") IN ('null','integer','real','text','blob')";
        switch (role) {
        case PATTERN:
        case ESCAPE:
        case SEPARATOR:
            return "(" + storage + " AND (" + value + " IS NULL OR length(CAST(" + value
                    + " AS BLOB))>=0))";
        case START:
        case LENGTH:
        case OFFSET:
        case POSITION:
        case BUCKET_COUNT:
        case FLAGS:
            return "(" + storage + " AND (CAST(" + value + " AS NUMERIC) IS NULL OR CAST(" + value
                    + " AS NUMERIC) IS NOT NULL))";
        case JSON_PATH:
            return "(" + storage + " AND (" + value + " IS NULL OR length(CAST(" + value
                    + " AS TEXT))>=0))";
        case CONDITION:
            return "(" + storage + " AND (" + value + " IS NULL OR " + value + " IS NOT NULL))";
        default:
            return storage;
        }
    }

    /**
     * Expand one REAL_LOOKUP template without changing its consumer or its row-identity anchor.
     * The returned expressions all have scalar cardinality zero-or-one and select the same value.
     */
    public static List<Variant> realLookup(String valueExpression, String table, String innerAlias,
            String outerQualifier, String firstColumn, String identityColumn,
            boolean outerJoinNullable, String fallbackExpression) {
        if (valueExpression == null || table == null || innerAlias == null || outerQualifier == null) {
            return Collections.emptyList();
        }
        String identity=SQLite3_PST_SelectGenerator.quoteIdentifier(identityColumn);
        String innerIdentity=innerAlias+"."+identity;
        String outerIdentity=outerQualifier+"."+identity;
        String anchor = innerIdentity + "=" + outerIdentity;
        String from = " FROM " + table + " AS " + innerAlias;
        String data = firstColumn == null ? innerIdentity
                : innerAlias + "." + SQLite3_PST_SelectGenerator.quoteIdentifier(firstColumn);

        // IS NULL / IS NOT NULL partitions every SQLite value, including BLOB and NaN-like inputs.
        String nullPartition = "(" + data + " IS NULL OR " + data + " IS NOT NULL)";
        String typePartition = "typeof(" + data + ") IN ('null','integer','real','text','blob')";
        String totalPredicate = "(" + nullPartition + " AND " + typePartition + ")";

        List<Variant> variants = new ArrayList<>();
        variants.add(new Variant("PLAIN", "REAL_LOOKUP",
                "(SELECT " + valueExpression + from + " WHERE " + anchor + ")",
                "rowid identifies the same physical row", 1));
        variants.add(new Variant("PREDICATE", "REAL_LOOKUP_TEMPLATE_PREDICATE",
                "(SELECT " + valueExpression + from + " WHERE " + anchor + " AND " + totalPredicate + ")",
                "rowid anchor plus a data-dependent total predicate", 2));
        variants.add(new Variant("EXISTS", "REAL_LOOKUP_TEMPLATE_EXISTS",
                "(SELECT " + valueExpression + from + " WHERE " + anchor
                        + " AND EXISTS (SELECT 1 WHERE " + totalPredicate + "))",
                "rowid anchor plus a correlated, guaranteed-nonempty EXISTS", 3));
        variants.add(new Variant("JOIN", "REAL_LOOKUP_TEMPLATE_JOIN",
                "(SELECT " + valueExpression + from + " JOIN (SELECT 1 AS k) AS " + innerAlias
                        + "_one ON " + totalPredicate + " WHERE " + anchor + ")",
                "rowid anchor plus an exactly-one-row join guarded by a total predicate", 3));
        variants.add(new Variant("CTE", "REAL_LOOKUP_TEMPLATE_CTE",
                "(WITH " + innerAlias + "_one(k) AS (SELECT 1) SELECT " + valueExpression + from + ", "
                        + innerAlias + "_one WHERE " + anchor + " AND " + totalPredicate + ")",
                "rowid anchor plus an exactly-one-row CTE and data-dependent predicate", 3));
        variants.add(new Variant("DISTINCT_EXISTS", "REAL_LOOKUP_TEMPLATE_COMPOSED",
                "(SELECT DISTINCT " + valueExpression + from + " WHERE " + anchor
                        + " AND " + totalPredicate + " AND EXISTS (SELECT 1 FROM (SELECT 1 AS k UNION ALL SELECT 2) AS "
                        + innerAlias + "_u WHERE " + innerAlias + "_u.k=1))",
                "rowid anchor plus total predicate, multi-row EXISTS and singleton DISTINCT output", 4));
        List<Variant> selected=variants.size() <= MAX_VARIANTS ? variants
                : new ArrayList<>(variants.subList(0, MAX_VARIANTS));
        if(!outerJoinNullable)return selected;
        List<Variant> guarded=new ArrayList<>();
        for(Variant variant:selected)guarded.add(new Variant(variant.ruleSuffix,
                variant.sourceKind+"_OUTER_GUARDED",
                "(CASE WHEN "+outerIdentity+" IS NULL THEN "+fallbackExpression
                        +" ELSE "+variant.scalarExpression+" END)",
                variant.proof+"; nullable outer-join row falls back to the original parameter",
                variant.complexityLevel));
        return guarded;
    }
}
