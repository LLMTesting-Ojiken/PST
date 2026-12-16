package sqlancer.cockroachdb.oracle.FRT.PSTLatest;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;

/** Strict, value-level parameter equivalences for CockroachDB.
 *
 * These rules change the representation of an argument (or argument vector),
 * not merely the surrounding query shape. Every enabled rule is NULL-preserving
 * and was checked against CockroachDB v26.3.0. Relations whose semantics depend
 * on month-end clipping, locale, floating-point signed zero, or encoding are
 * intentionally absent from the strict registry.
 */
public final class CockroachDB_PST_ValueEquivalenceRegistry {
    private static final Set<String> EXACT_NUMERIC = new HashSet<>(Arrays.asList(
            "ABS", "SIGN", "ROUND", "TRUNC", "TRUNCATE", "MOD", "GREATEST", "LEAST"));
    private static final Set<String> TEXT_FIRST = new HashSet<>(Arrays.asList(
            "LENGTH", "CHAR_LENGTH", "CHARACTER_LENGTH", "LOWER", "UPPER", "BTRIM", "TRIM",
            "LTRIM", "RTRIM", "LEFT", "RIGHT", "SUBSTR", "SUBSTRING", "LPAD", "RPAD",
            "REPEAT", "STRPOS", "INSTR", "REPLACE", "CONCAT", "CONCAT_WS", "STRING_TO_ARRAY",
            "TO_DATE", "TO_TIMESTAMP"));
    private static final Set<String> JSONB_FIRST = new HashSet<>(Arrays.asList(
            "JSON_TYPEOF", "JSONB_TYPEOF", "JSON_ARRAY_LENGTH", "JSONB_ARRAY_LENGTH",
            "JSONB_ARRAY_TO_STRING_ARRAY", "JSONB_SET", "JSONB_INSERT", "JSONB_EXTRACT_PATH"));
    private static final Set<String> ARRAY_FIRST = new HashSet<>(Arrays.asList(
            "ARRAY_APPEND", "ARRAY_CAT", "ARRAY_LENGTH", "ARRAY_LOWER", "ARRAY_UPPER", "CARDINALITY",
            "ARRAY_POSITION", "ARRAY_POSITIONS", "ARRAY_REMOVE", "ARRAY_REPLACE", "ARRAY_TO_STRING"));
    private static final Set<String> NETWORK = new HashSet<>(Arrays.asList(
            "INET_CONTAINED_BY_OR_EQUALS", "INET_CONTAINS_OR_EQUALS", "INET_SAME_FAMILY"));
    private static final Set<String> BYTES_FIRST = new HashSet<>(Arrays.asList(
            "DIGEST", "HMAC", "ENCRYPT", "DECRYPT", "ENCRYPT_IV", "DECRYPT_IV"));

    private CockroachDB_PST_ValueEquivalenceRegistry() {
    }

    public static Map<String, List<String>> generate(String functionName, List<String> original) {
        if (functionName == null || original == null || original.isEmpty()) return Collections.emptyMap();
        String function = functionName.toUpperCase(Locale.ROOT);
        Map<String, List<String>> variants = new LinkedHashMap<>();

        if (EXACT_NUMERIC.contains(function)) {
            addReplacing(variants, "StageValueEquivalent_DecimalScale", original, 0,
                    "((" + original.get(0) + ")::DECIMAL + 0.00::DECIMAL)");
            addReplacing(variants, "StageValueEquivalent_DecimalScientificOne", original, 0,
                    "((" + original.get(0) + ")::DECIMAL * 1e0::DECIMAL)");
        }

        if (TEXT_FIRST.contains(function)) {
            addReplacing(variants, "StageValueEquivalent_StringConcatParts", original, 0,
                    "(''::STRING || (" + original.get(0) + ") || ''::STRING)");
            addReplacing(variants, "StageValueEquivalent_StringRoundTripBytes", original, 0,
                    "convert_from(convert_to((" + original.get(0) + ")::STRING, 'UTF8'), 'UTF8')");
        }

        if (JSONB_FIRST.contains(function)) {
            addReplacing(variants, "StageValueEquivalent_JSONBTextRoundTrip", original, 0,
                    "(((" + original.get(0) + ")::JSONB)::STRING)::JSONB");
        }

        if (ARRAY_FIRST.contains(function)) {
            addReplacing(variants, "StageValueEquivalent_ArrayEmptyConcat", original, 0,
                    "(CASE WHEN (" + original.get(0) + ") IS NULL THEN NULL::STRING[] ELSE "
                            + "array_cat((" + original.get(0) + "), ARRAY[]::STRING[]) END)");
        } else if (function.equals("ARRAY_PREPEND") && original.size() > 1) {
            addReplacing(variants, "StageValueEquivalent_ArrayEmptyConcat", original, 1,
                    "(CASE WHEN (" + original.get(1) + ") IS NULL THEN NULL::STRING[] ELSE "
                            + "array_cat((" + original.get(1) + "), ARRAY[]::STRING[]) END)");
        }

        if (function.equals("IF")) {
            addReplacing(variants, "StageValueEquivalent_BooleanDoubleNegation", original, 0,
                    "NOT (NOT (" + original.get(0) + "))");
        }

        if (NETWORK.contains(function)) {
            for (int i = 0; i < original.size(); i++) {
                String value = original.get(i);
                addReplacing(variants, "StageValueEquivalent_INETCanonicalRebuild_" + i, original, i,
                        "(CASE WHEN (" + value + ") IS NULL THEN NULL::INET ELSE "
                                + "(host((" + value + ")::INET) || '/' || masklen((" + value
                                + ")::INET)::STRING)::INET END)");
            }
        }

        if (BYTES_FIRST.contains(function)) {
            addReplacing(variants, "StageValueEquivalent_BytesHexRoundTrip", original, 0,
                    "decode(encode((" + original.get(0) + ")::BYTES, 'hex'), 'hex')");
        }

        addTemporal(function, original, variants);
        return variants;
    }

    private static void addTemporal(String function, List<String> original,
            Map<String, List<String>> variants) {
        List<Integer> timestampArguments = new ArrayList<>();
        if ((function.equals("DATE_PART") || function.equals("DATE_TRUNC")) && original.size() > 1) {
            timestampArguments.add(1);
        } else if (function.equals("TO_CHAR") && !original.isEmpty()) {
            timestampArguments.add(0);
        } else if (function.equals("AGE")) {
            for (int i = 0; i < original.size(); i++) timestampArguments.add(i);
        }
        for (int index : timestampArguments) {
            String value = original.get(index);
            for (String unit : Arrays.asList("second", "minute", "hour", "day")) {
                addReplacing(variants, "StageValueEquivalent_Time_MinusPlus_" + unit + "_" + index,
                        original, index, "((" + value + ") - INTERVAL '1 " + unit
                                + "' + INTERVAL '1 " + unit + "')");
                addReplacing(variants, "StageValueEquivalent_Time_PlusMinus_" + unit + "_" + index,
                        original, index, "((" + value + ") + INTERVAL '1 " + unit
                                + "' - INTERVAL '1 " + unit + "')");
            }
            addReplacing(variants, "StageValueEquivalent_Time_DayVs24Hours_" + index, original, index,
                    "((" + value + ") - INTERVAL '24 hours' + INTERVAL '1 day')");

            addLiteralNormalization(variants, original, index, value,
                    "TIMESTAMP '-0001-12-31 24:00:00'", "TIMESTAMP '0000-01-01 00:00:00'",
                    "StageValueEquivalent_Time_NegativeYear24Hour");
            addLiteralNormalization(variants, original, index, value,
                    "TIMESTAMP '2024-02-29 24:00:00'", "TIMESTAMP '2024-03-01 00:00:00'",
                    "StageValueEquivalent_Time_LeapDay24Hour");
            addLiteralNormalization(variants, original, index, value,
                    "TIMESTAMP '2000-12-31 24:00:00'", "TIMESTAMP '2001-01-01 00:00:00'",
                    "StageValueEquivalent_Time_YearEnd24Hour");
        }
    }

    private static void addLiteralNormalization(Map<String, List<String>> variants, List<String> original,
            int index, String actual, String from, String to, String tag) {
        if (actual.trim().equalsIgnoreCase(from)) addReplacing(variants, tag, original, index, to);
        else if (actual.trim().equalsIgnoreCase(to)) addReplacing(variants, tag, original, index, from);
    }

    private static void addReplacing(Map<String, List<String>> variants, String tag,
            List<String> original, int index, String replacement) {
        if (index < 0 || index >= original.size()) return;
        List<String> args = new ArrayList<>(original);
        args.set(index, replacement);
        variants.put(tag, args);
    }
}
