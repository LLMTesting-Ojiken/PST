package sqlancer.cockroachdb.oracle.FRT.PSTLatest;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import sqlancer.cockroachdb.oracle.FRT.PSTLatest.CockroachDB_PST_FPSMRegistry.FunctionKind;
import sqlancer.cockroachdb.oracle.FRT.PSTLatest.CockroachDB_PST_FPSMRegistry.FunctionSemanticModel;

/** Lexical folding of one explicitly anchored call at a time. Not a full SQL parser. */
public final class CockroachDB_PST_ParameterFolder {
    private static final Pattern ANCHOR = Pattern.compile(
            "(?i)\\b([A-Za-z_][A-Za-z_0-9]*)\\s*/\\*\\s*PST_ANCHOR\\s*:\\s*([A-Za-z_][A-Za-z_0-9]*)\\s*\\*/\\s*\\(");
    private static final Pattern DOLLAR = Pattern.compile("\\$(?:[A-Za-z_][A-Za-z_0-9]*)?\\$");
    private static final Pattern ORDER_BY = Pattern.compile("(?i)\\bORDER\\s+BY\\b");
    private static final Pattern QUALIFIED_COLUMN = Pattern.compile("\\b[A-Za-z_]\\w*\\.[A-Za-z_]\\w*\\b");
    private CockroachDB_PST_ParameterFolder() { }

    public static final class ParameterFoldResult {
        public String foldedSQL;
        public String originalSQL;
        public LinkedHashMap<String, String> paramMap = new LinkedHashMap<>();
        public String funcName;
        public List<String> paramPlaceholders = new ArrayList<>();
        public FunctionKind functionKind;
        public int argumentCount;
        public int callStart;
        public int callEnd;
        /** DISTINCT/ALL and aggregate-local ORDER BY remain outside parameter expressions. */
        public String argumentPrefix = "";
        public String argumentOrderBy = "";
        /** Candidates from parameter expressions without nested FROM/JOIN/WITH.
         * Mutator must use this instead of extracting columns from the whole SQL.
         * This is conservative input metadata, not general name-resolution proof. */
        public List<String> safeCorrelationColumns = new ArrayList<>();
    }
    public static final class FoldBatch {
        public final List<ParameterFoldResult> results = new ArrayList<>();
        public final List<String> skipped = new ArrayList<>();
        public int anchors;
        private void skip(String function, int position, String reason) {
            skipped.add(function + " @" + position + ": " + reason);
        }
    }
    private static final class Mask {
        final String code;
        final boolean valid;
        final boolean hasLiteral;
        Mask(String code, boolean valid, boolean hasLiteral) {
            this.code = code; this.valid = valid; this.hasLiteral = hasLiteral;
        }
    }

    public static List<ParameterFoldResult> foldParameters(String sql) {
        return foldDetailed(sql).results;
    }

    public static FoldBatch foldDetailed(String sql) {
        FoldBatch batch = new FoldBatch();
        if (sql == null || sql.isEmpty()) return batch;
        Mask mask = mask(sql);
        if (!mask.valid) { batch.skip("SQL", 0, "Unterminated quote/comment"); return batch; }
        Matcher matcher = ANCHOR.matcher(sql);
        int sequence = 0;
        while (matcher.find()) {
            if (Character.isWhitespace(mask.code.charAt(matcher.start()))) continue;
            batch.anchors++;
            String name = matcher.group(1).toUpperCase(Locale.ROOT);
            if (!name.equalsIgnoreCase(matcher.group(2))) {
                batch.skip(name, matcher.start(), "Anchor/function mismatch"); continue;
            }
            FunctionSemanticModel model = CockroachDB_PST_FPSMRegistry.getModel(name);
            if (model == null) { batch.skip(name, matcher.start(), "No semantic model"); continue; }
            if (model.getKind() == FunctionKind.INTERNAL) {
                batch.skip(name, matcher.start(), "Internal model is not a SQL function"); continue;
            }
            int open = matcher.end() - 1;
            int close = matching(mask.code, open);
            if (close < 0) { batch.skip(name, matcher.start(), "Unbalanced argument delimiters"); continue; }
            String raw = sql.substring(open + 1, close);
            String code = mask.code.substring(open + 1, close);
            String prefix = "", order = "";
            boolean aggregate = model.getKind() == FunctionKind.AGGREGATE;
            int first = firstCode(code);
            if (aggregate && first >= 0) {
                int tokenEnd = first;
                while (tokenEnd < code.length() && Character.isJavaIdentifierPart(code.charAt(tokenEnd))) tokenEnd++;
                String token = code.substring(first, tokenEnd);
                if (token.equalsIgnoreCase("DISTINCT") || token.equalsIgnoreCase("ALL")) {
                    prefix = raw.substring(0, tokenEnd) + " ";
                    raw = raw.substring(tokenEnd); code = code.substring(tokenEnd);
                }
            }
            if (aggregate) {
                int at = topLevelOrderBy(code);
                if (at >= 0) {
                    order = raw.substring(at).trim();
                    raw = raw.substring(0, at); code = code.substring(0, at);
                }
            }
            if (code.trim().equals("*")) {
                batch.skip(name, matcher.start(), "Wildcard has no scalar expression to mutate"); continue;
            }
            List<String> parts = splitArguments(raw);
            if (!model.acceptsArgumentCount(parts.size())) {
                batch.skip(name, matcher.start(), "Invalid argument count " + parts.size()
                        + "; expected " + model.getMinArgs() + ".." + model.getMaxArgs()); continue;
            }
            if (parts.isEmpty()) {
                batch.skip(name, matcher.start(), "No parameters; use dedicated execution/property coverage"); continue;
            }
            boolean invalid = false;
            for (String part : parts) {
                Mask partMask = mask(part);
                String partCode = partMask.code.trim();
                if ((partCode.isEmpty() && !partMask.hasLiteral) || startsWord(partCode, "VARIADIC")
                        || hasTopLevelNamedArgument(partCode)) { invalid = true; break; }
            }
            if (invalid) {
                batch.skip(name, matcher.start(), "Empty, VARIADIC or named argument requires specialized folding"); continue;
            }
            ParameterFoldResult result = new ParameterFoldResult();
            result.originalSQL = sql;
            result.funcName = name; result.functionKind = model.getKind();
            result.argumentCount = parts.size(); result.callStart = matcher.start(); result.callEnd = close + 1;
            result.argumentPrefix = prefix; result.argumentOrderBy = order;
            Set<String> correlations = new LinkedHashSet<>();
            for (int i = 0; i < parts.size(); i++) {
                String key = "PST_" + name + "_p" + i + "_PST_" + sequence;
                while (sql.contains(key)) key += "_";
                String expression = parts.get(i).trim();
                result.paramMap.put(key, expression); result.paramPlaceholders.add(key);
                String expressionCode = mask(expression).code;
                if (!Pattern.compile("(?i)\\b(?:FROM|JOIN|WITH)\\b").matcher(expressionCode).find()) {
                    Matcher columns = QUALIFIED_COLUMN.matcher(expressionCode);
                    while (columns.find()) correlations.add(columns.group());
                }
            }
            result.safeCorrelationColumns.addAll(correlations);
            sequence++;
            String replacement = name + "(" + prefix + String.join(", ", result.paramPlaceholders)
                    + (order.isEmpty() ? "" : " " + order) + ")";
            result.foldedSQL = sql.substring(0, matcher.start()) + replacement + sql.substring(close + 1);
            batch.results.add(result);
        }
        return batch;
    }

    public static List<String> splitArguments(String input) {
        if (input == null || input.trim().isEmpty()) return new ArrayList<>();
        Mask masked = mask(input);
        if (!masked.valid || (masked.code.trim().isEmpty() && !masked.hasLiteral)) return new ArrayList<>();
        List<String> result = new ArrayList<>();
        Deque<Character> stack = new ArrayDeque<>();
        int start = 0;
        for (int i = 0; i < masked.code.length(); i++) {
            char c = masked.code.charAt(i);
            if (c == '(' || c == '[') stack.push(c);
            else if (c == ')' || c == ']') {
                if (stack.isEmpty() || !pair(stack.pop(), c)) return new ArrayList<>();
            } else if (c == ',' && stack.isEmpty()) {
                result.add(input.substring(start, i)); start = i + 1;
            }
        }
        if (!stack.isEmpty()) return new ArrayList<>();
        result.add(input.substring(start));
        return result;
    }

    public static String unfold(String foldedSQL, Map<String, String> values) {
        String result = foldedSQL;
        if (result == null || values == null) return result;
        for (Map.Entry<String, String> entry : values.entrySet()) {
            result = result.replaceAll("\\b" + Pattern.quote(entry.getKey()) + "\\b",
                    Matcher.quoteReplacement(entry.getValue()));
        }
        return result;
    }

    public static String maskSQL(String sql) {
        Mask masked = mask(sql);
        return masked.valid ? masked.code : "";
    }
    public static int findMatchingParen(String input, int open) {
        if (input == null) return -1;
        Mask masked = mask(input);
        return masked.valid ? matching(masked.code, open) : -1;
    }
    private static int matching(String code, int open) {
        if (open < 0 || open >= code.length() || code.charAt(open) != '(') return -1;
        Deque<Character> stack = new ArrayDeque<>();
        for (int i = open; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '(' || c == '[') stack.push(c);
            else if (c == ')' || c == ']') {
                if (stack.isEmpty() || !pair(stack.pop(), c)) return -1;
                if (stack.isEmpty()) return i;
            }
        }
        return -1;
    }
    private static boolean pair(char open, char close) { return open == '(' ? close == ')' : close == ']'; }
    private static int firstCode(String code) {
        for (int i = 0; i < code.length(); i++) if (!Character.isWhitespace(code.charAt(i))) return i;
        return -1;
    }
    private static boolean startsWord(String code, String word) {
        return code.regionMatches(true, 0, word, 0, word.length())
                && (code.length() == word.length() || !Character.isJavaIdentifierPart(code.charAt(word.length())));
    }
    private static int topLevelOrderBy(String code) {
        Matcher matcher = ORDER_BY.matcher(code);
        int depth = 0, cursor = 0;
        while (matcher.find()) {
            for (; cursor < matcher.start(); cursor++) {
                char c = code.charAt(cursor);
                if (c == '(' || c == '[') depth++;
                else if (c == ')' || c == ']') depth--;
            }
            if (depth == 0) return matcher.start();
        }
        return -1;
    }
    private static boolean hasTopLevelNamedArgument(String code) {
        int depth = 0;
        for (int i = 0; i + 1 < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '(' || c == '[') depth++;
            else if (c == ')' || c == ']') depth--;
            else if (depth == 0 && ((c == '=' && code.charAt(i + 1) == '>')
                    || (c == ':' && code.charAt(i + 1) == '='))) return true;
        }
        return false;
    }

    /** Whitespace-mask quoted strings/identifiers and comments while preserving offsets.
     * Handles SQL doubled quotes, E-string escapes, dollar quotes and nested block comments. */
    private static Mask mask(String sql) {
        StringBuilder code = new StringBuilder(sql);
        int i = 0;
        boolean valid = true, hasLiteral = false;
        while (i < sql.length()) {
            char c = sql.charAt(i), next = i + 1 < sql.length() ? sql.charAt(i + 1) : 0;
            int end = -1;
            if (c == '\'' || c == '"') {
                hasLiteral = true;
                boolean escaped = c == '\'' && i > 0 && (sql.charAt(i - 1) == 'e' || sql.charAt(i - 1) == 'E')
                        && (i < 2 || !Character.isJavaIdentifierPart(sql.charAt(i - 2)));
                int j = i + 1; boolean closed = false;
                while (j < sql.length()) {
                    char q = sql.charAt(j);
                    if (escaped && q == '\\') { j += 2; continue; }
                    if (q == c) {
                        if (j + 1 < sql.length() && sql.charAt(j + 1) == c) { j += 2; continue; }
                        j++; closed = true; break;
                    }
                    j++;
                }
                if (!closed) valid = false;
                end = Math.min(j, sql.length());
            } else if (c == '-' && next == '-') {
                end = sql.indexOf('\n', i + 2); if (end < 0) end = sql.length();
            } else if (c == '/' && next == '*') {
                int j = i + 2, depth = 1;
                while (j < sql.length() && depth > 0) {
                    char x = sql.charAt(j), y = j + 1 < sql.length() ? sql.charAt(j + 1) : 0;
                    if (x == '/' && y == '*') { depth++; j += 2; }
                    else if (x == '*' && y == '/') { depth--; j += 2; }
                    else j++;
                }
                if (depth != 0) valid = false;
                end = j;
            } else if (c == '$' && (i == 0 || !Character.isJavaIdentifierPart(sql.charAt(i - 1)))) {
                Matcher tag = DOLLAR.matcher(sql); tag.region(i, sql.length());
                if (tag.lookingAt()) {
                    hasLiteral = true;
                    String delimiter = tag.group();
                    int close = sql.indexOf(delimiter, tag.end());
                    if (close < 0) { valid = false; end = sql.length(); }
                    else end = close + delimiter.length();
                }
            }
            if (end >= 0) {
                for (int j = i; j < end; j++) code.setCharAt(j, ' ');
                i = end;
            } else i++;
        }
        return new Mask(code.toString(), valid, hasLiteral);
    }
}
