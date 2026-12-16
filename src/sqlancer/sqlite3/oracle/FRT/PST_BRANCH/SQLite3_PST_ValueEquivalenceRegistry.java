package sqlancer.sqlite3.oracle.FRT.PST_BRANCH;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_FPSMRegistry.ParameterRole;
import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_FPSMRegistry.ParameterSpec;

/** SQLite-specific value-equivalence rules. Every generic rule preserves both the value and
 * SQLite's runtime storage class; truth-value rules are restricted to condition consumers. */
public final class SQLite3_PST_ValueEquivalenceRegistry {
    private SQLite3_PST_ValueEquivalenceRegistry() {
    }

    public static final class Variant {
        public final String ruleSuffix, expression, proof;

        Variant(String rule, String replacement, String justification) {
            ruleSuffix = rule;
            expression = replacement;
            proof = justification;
        }
    }

    public static List<Variant> variants(String expression, ParameterSpec parameter) {
        if (expression == null || parameter == null) {
            return Collections.emptyList();
        }
        return variants(expression, parameter.role);
    }

    static List<Variant> variants(String expression, ParameterRole role) {
        if (expression == null || role == null) {
            return Collections.emptyList();
        }
        List<Variant> result = new ArrayList<>();
        // SQLite COALESCE returns the selected argument without applying affinity or a cast.
        result.add(new Variant("COALESCE_NULL", "COALESCE(NULL, (" + expression + "))",
                "COALESCE selects the original expression and preserves its NULL/value/storage class"));
        // All arms are the same expression. typeof() only chooses an arm and cannot coerce it.
        result.add(new Variant("TYPE_PARTITION", "(CASE typeof((" + expression + "))"
                + " WHEN 'null' THEN (" + expression + ")"
                + " WHEN 'integer' THEN (" + expression + ")"
                + " WHEN 'real' THEN (" + expression + ")"
                + " WHEN 'text' THEN (" + expression + ")"
                + " WHEN 'blob' THEN (" + expression + ")"
                + " ELSE (" + expression + ") END)",
                "typeof partitions every SQLite storage class while each arm returns the original expression"));
        if (role == ParameterRole.CONDITION) {
            // In an IIF/IF condition, SQLite consumes only three-valued truth, so double negation
            // is consumer-equivalent even though its raw result is normalized to 0/1/NULL.
            result.add(new Variant("CONDITION_DOUBLE_NOT", "(NOT (NOT (" + expression + ")))",
                    "condition consumer observes the same SQLite three-valued truth result"));
        }
        return result;
    }
}
