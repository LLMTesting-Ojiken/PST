
package sqlancer.sqlite3.oracle.FRT.PST_BRANCH;

import java.util.*;
import java.util.regex.*;

public final class SQLite3_PST_ParameterFolder {

    private SQLite3_PST_ParameterFolder() {
    }

    public static final class ParameterFoldResult {
        public String foldedSQL, funcName, originalSQL, anchorId;
        public int callStart, callEnd;
        public int targetIndex = -1;
        public SQLite3_PST_FPSMRegistry.InjectionKind kind;
        public SQLite3_PST_SelectGenerator.GeneratedSeed seed;
        public String replaceCall(String call) {
            return originalSQL.substring(0,callStart) + call + originalSQL.substring(callEnd);
        }
        public final LinkedHashMap<String, String> paramMap =
                new LinkedHashMap<>();
        public final List<String> paramPlaceholders =
                new ArrayList<>();
    }

    /** Unlike targetProjection(), this requires the call itself to be the result value. */
    public static boolean isDirectTargetOutput(String sql) {
        List<ParameterFoldResult> fs=foldParameters(sql);
        if(fs.size()!=1)return false;
        ParameterFoldResult f=fs.get(0);
        int select=topLevelKeyword(sql,"SELECT"),from=topLevelKeyword(sql,"FROM");
        if(select<0)return false;
        int end=from<0?sql.length():from;
        if(f.callStart<select || f.callEnd>end)return false;
        String list=sql.substring(select+6,end).replaceFirst("(?is)^\\s*(?:DISTINCT|ALL)\\b", "");
        String call=sql.substring(f.callStart,f.callEnd);
        for(String item:splitArguments(list)) {
            String v=item.trim();
            if(!v.startsWith(call))continue;
            String rest=v.substring(call.length()).trim();
            // Window output is directly observable too; consume only complete FILTER/OVER clauses.
            for(String clause:new String[]{"FILTER","OVER"}) {
                Matcher suffix=Pattern.compile("(?is)^"+clause+"\\s*\\(").matcher(rest);
                if(suffix.find()) {
                    int close=findMatchingParen(rest,suffix.end()-1);
                    if(close<0)return false;
                    rest=rest.substring(close+1).trim();
                }
            }
            if(rest.isEmpty() || rest.matches("(?is)(?:AS\\s+)?[a-z_][a-z_0-9]*\\s*;?"))return true;
        }
        return false;
    }

    /** Select only scalar target output, keeping the FROM/WHERE environment. This is a
     * separate observation query, not an assertion that the original projection is equivalent.
     * No grouping, windows, compound SELECT, CTE, limit, or nested-target lifting. */
    public static String directScalarObservation(String sql) {
        List<ParameterFoldResult> folds = foldParameters(sql);
        if (folds.size() != 1 || folds.get(0).kind != SQLite3_PST_FPSMRegistry.InjectionKind.SCALAR) return null;
        ParameterFoldResult fold = folds.get(0);
        String masked = maskSQL(sql);
        if (!masked.trim().toUpperCase(Locale.ROOT).startsWith("SELECT")) return null;
        if (Pattern.compile("(?i)\\b(?:GROUP|HAVING|OVER|LIMIT|OFFSET|UNION|INTERSECT|EXCEPT)\\b"
                + "|\\b(?:COUNT|SUM|TOTAL|AVG|MIN|MAX|GROUP_CONCAT|STRING_AGG|JSON_GROUP_ARRAY|"
                + "JSON_GROUP_OBJECT|JSONB_GROUP_ARRAY|JSONB_GROUP_OBJECT|MEDIAN|PERCENTILE|PERCENTILE_CONT|PERCENTILE_DISC)\\s*\\(")
                .matcher(masked).find()) return null;
        int from = topLevelKeyword(sql, "FROM");
        if (from < 0 || fold.callStart > from) return null;
        // Reject a target inside a scalar subquery even when it occurs in the projection.
        int depth = 0;
        for (int i = 0; i < fold.callStart; i++) {
            char c = masked.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') depth--;
            if (i > 0 && depth > 0 && masked.regionMatches(true,i,"SELECT",0,6)) return null;
        }
        int order = topLevelKeyword(sql,"ORDER");
        String tail = sql.substring(from, order < 0 ? sql.length() : order).trim();
        if (tail.endsWith(";")) tail = tail.substring(0,tail.length()-1);
        return "SELECT " + sql.substring(fold.callStart,fold.callEnd)
                + " AS __pst_observed " + tail + "; /*PST_OBSERVATION:direct*/"
                + (fold.targetIndex < 0 ? "" : " /*PST_TARGET:arg="+fold.targetIndex+",kind=SCALAR*/");
    }

    /** Value consumers which do not inherit argument affinity/collation/subtype.
     * Conditional, comparison, JSON and aggregate functions are deliberately absent. */
    public static boolean permitsScalarBoundary(String function, String expression) {
        Set<String> consumers = new HashSet<>(Arrays.asList("LOWER", "UPPER", "LENGTH", "OCTET_LENGTH",
                "HEX", "QUOTE", "TYPEOF", "UNICODE", "SUBSTR", "SUBSTRING", "REPLACE", "TRIM", "LTRIM", "RTRIM", "INSTR", "LIKE", "GLOB",
                "ABS", "SIGN", "ROUND", "DEGREES", "RADIANS", "CEIL", "CEILING", "FLOOR", "TRUNC", "SIN", "COS", "TAN", "SINH", "COSH",
                "TANH", "ASIN", "ACOS", "ATAN", "ATAN2", "ASINH", "ACOSH", "ATANH", "EXP", "LN", "LOG", "LOG2",
                "LOG10", "POW", "POWER", "SQRT", "MOD"));
        if (!consumers.contains(function.toUpperCase(Locale.ROOT))) return false;
        String code = maskSQL(expression);
        return !Pattern.compile("(?i)\\b(?:SELECT|WITH|OVER|COLLATE|JSON[A-Z_0-9]*|COUNT|SUM|TOTAL|AVG|MIN|MAX|GROUP_CONCAT|STRING_AGG)\\b")
                .matcher(code).find();
    }

    /** Ignore comments and redundant parentheses when deciding whether a mutation did work.
     * Literals are kept verbatim; case inside a literal must never be normalized. */
    public static boolean meaningfulChange(String left, String right) {
        return !changeSignature(left).equals(changeSignature(right));
    }
    private static List<String> changeSignature(String sql) {
        List<String> result = new ArrayList<>();
        for (SQLToken t : tokens(sql)) {
            if (t.text.equals("(") || t.text.equals(")") || t.text.equals(";")) continue;
            result.add(sql.substring(t.start,t.end));
        }
        return result;
    }

    /** A rejection reason, never an instruction to normalize unequal results. */
    public static String comparisonRejection(String sql) {
        String code = maskSQL(sql);
        Matcher m = Pattern.compile("(?i)\\b(?:GROUP_CONCAT|STRING_AGG|JSON_GROUP_ARRAY|JSONB_GROUP_ARRAY|JSON_GROUP_OBJECT|JSONB_GROUP_OBJECT)\\s*\\(")
                .matcher(code);
        while (m.find()) {
            int open = code.indexOf('(', m.start()), close = findMatchingParen(sql, open);
            if (close < 0) return "malformed-aggregate";
            if (topLevelKeyword(sql.substring(open + 1, close), "ORDER") >= 0) continue;
            String tail = code.substring(close + 1);
            Matcher over = Pattern.compile("(?is)^\\s*OVER\\s*\\(").matcher(tail);
            if (over.find()) {
                int wo = close + 1 + over.end() - 1, wc = findMatchingParen(sql, wo);
                if (wc >= 0 && topLevelKeyword(sql.substring(wo + 1, wc), "ORDER") >= 0) continue;
            }
            return "unordered-sensitive-aggregate";
        }
        if (SQLite3_PST_SelectGenerator.hasAmbiguousAggregation(sql)) return "ambiguous-aggregate-projection";
        return null;
    }

    private static final Pattern ANCHOR = Pattern.compile(
            "(?i)\\b([A-Za-z_][A-Za-z_0-9]*)"
                    + "/\\*PST_ANCHOR:([A-Za-z_][A-Za-z_0-9]*)\\*/\\s*\\("
    );

    public static List<ParameterFoldResult> foldParameters(String sql) {
        List<ParameterFoldResult> out = new ArrayList<>();

        if (sql == null) {
            return out;
        }

        Matcher m = ANCHOR.matcher(sql);
        int seq = 0;

        while (m.find()) {
            String name = m.group(1).toUpperCase(Locale.ROOT);

            if (!name.equalsIgnoreCase(m.group(2))) {
                continue;
            }

            int open = m.end() - 1;
            int close = findMatchingParen(sql, open);

            if (close < 0) {
                continue;
            }

            String argumentBody = sql.substring(open + 1, close);
            int order = topLevelKeyword(argumentBody, "ORDER");
            String suffix = order < 0 ? "" : argumentBody.substring(order);
            List<String> args = splitArguments(order < 0 ? argumentBody : argumentBody.substring(0, order));

            SQLite3_PST_FPSMRegistry.FunctionSemanticModel model =
                    SQLite3_PST_FPSMRegistry.getModel(name);

            if (model == null
                    || !model.acceptsArity(args.size())
                    || args.stream().anyMatch(a ->
                    a.isEmpty()
                            || a.equals("*")
                            || a.toUpperCase(Locale.ROOT)
                            .startsWith("DISTINCT "))) {
                continue;
            }

            ParameterFoldResult f = new ParameterFoldResult();
            f.funcName = name;
            f.originalSQL = sql; f.anchorId = "call" + seq;
            f.callStart = m.start(); f.callEnd = close + 1;
            Matcher target = Pattern.compile("/\\*PST_TARGET:[^*]*arg=([0-9]+)[^*]*\\*/").matcher(sql);
            if (target.find()) {
                int selected = Integer.parseInt(target.group(1));
                if (selected < args.size()) f.targetIndex = selected;
            }
            Matcher kindMeta = Pattern.compile("/\\*PST_TARGET:[^*]*kind=(SCALAR|AGGREGATE|WINDOW)[^*]*\\*/").matcher(sql);
            if (kindMeta.find()) f.kind = SQLite3_PST_FPSMRegistry.InjectionKind.valueOf(kindMeta.group(1));
            else if (sql.substring(close+1).trim().matches("(?is)^OVER\\b.*")) f.kind=SQLite3_PST_FPSMRegistry.InjectionKind.WINDOW;
            else if (Arrays.asList("COUNT","SUM","TOTAL","AVG","MEDIAN","GROUP_CONCAT","STRING_AGG",
                    "JSON_GROUP_ARRAY","JSONB_GROUP_ARRAY","JSON_GROUP_OBJECT","JSONB_GROUP_OBJECT",
                    "PERCENTILE","PERCENTILE_CONT","PERCENTILE_DISC").contains(name)
                    || (name.equals("MIN") || name.equals("MAX")) && args.size()==1)
                f.kind=SQLite3_PST_FPSMRegistry.InjectionKind.AGGREGATE;
            else f.kind=SQLite3_PST_FPSMRegistry.InjectionKind.SCALAR;

            List<String> tokens = new ArrayList<>();

            for (int i = 0; i < args.size(); i++) {
                String key = "PST_" + name
                        + "_p" + i + "_PST_" + seq;

                tokens.add(key);
                f.paramMap.put(key, args.get(i));
                f.paramPlaceholders.add(key);
            }

            f.foldedSQL =
                    sql.substring(0, m.start())
                            + name
                            + "(" + String.join(", ", tokens) + (suffix.isEmpty() ? "" : " " + suffix) + ")"
                            + sql.substring(close + 1);

            out.add(f);
            seq++;
        }

        return out;
    }

    public static List<ParameterFoldResult> foldParameters(SQLite3_PST_SelectGenerator.GeneratedSeed seed) {
        List<ParameterFoldResult> folds = foldParameters(seed.sql);
        for (ParameterFoldResult fold : folds) fold.seed=seed;
        return folds;
    }


    /**
     * The same SQL text is tokenized several times per candidate (signature check, target
     * resolution, folding), and the strings are often identical instances.  Keep a small
     * access-ordered cache; very long texts are scanned directly to bound memory.
     */
    private static final int TOKEN_CACHE_ENTRIES = Math.max(0,
            Integer.getInteger("pst.sqlite.tokenCacheEntries", 16));
    private static final int TOKEN_CACHE_MAX_LENGTH = Math.max(1,
            Integer.getInteger("pst.sqlite.tokenCacheMaxSQLChars", 16384));
    private static final Map<String, List<SQLToken>> TOKEN_CACHE =
            Collections.synchronizedMap(new LinkedHashMap<String, List<SQLToken>>(16, 0.75f, true) {
                private static final long serialVersionUID = 1L;
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, List<SQLToken>> eldest) {
                    return size() > TOKEN_CACHE_ENTRIES;
                }
            });

    /** Lightweight lexical scopes: identifiers remain visible, string literals/comments do not. */
    public static final class SQLToken {        public final String text;
        public final int start,end,depth;
        SQLToken(String t,int a,int b,int d) { text=t;start=a;end=b;depth=d; }
        boolean is(String t) { return text.equalsIgnoreCase(t); }
    }
    public static List<SQLToken> tokens(String sql) {
        if (sql == null || TOKEN_CACHE_ENTRIES <= 0 || sql.length() > TOKEN_CACHE_MAX_LENGTH) {
            return tokenize(sql);
        }
        List<SQLToken> cached = TOKEN_CACHE.get(sql);
        if (cached != null) {
            return cached;
        }
        List<SQLToken> fresh = tokenize(sql);
        TOKEN_CACHE.put(sql, fresh);
        return fresh;
    }

    /** The scanner itself; callers go through the bounded cache above. */
    private static List<SQLToken> tokenize(String sql) {
        List<SQLToken> out=new ArrayList<>(); int depth=0;
        for(int i=0;i<sql.length();) {
            char c=sql.charAt(i);int start=i;
            if(Character.isWhitespace(c)) { i++;continue; }
            if(c=='-' && i+1<sql.length() && sql.charAt(i+1)=='-') {
                i=sql.indexOf('\n',i+2); if(i<0) break; continue;
            }
            if(c=='/' && i+1<sql.length() && sql.charAt(i+1)=='*') {
                int end=sql.indexOf("*/",i+2);i=end<0?sql.length():end+2;continue;
            }
            if(c=='\'' || c=='"' || c=='`' || c=='[') {
                char close=c=='['?']':c;i++;
                while(i<sql.length()) {
                    if(sql.charAt(i++)==close) {
                        if(i<sql.length() && sql.charAt(i)==close && close!=']') { i++;continue; }
                        break;
                    }
                }
                // Mark string tokens so a literal 'FROM' cannot be a SQL keyword.
                out.add(new SQLToken(c=='\''?"#literal":sql.substring(start,i),start,i,depth));continue;
            }
            if(c==')') depth--;
            if(Character.isLetterOrDigit(c)||c=='_'||c=='$') {
                i++;while(i<sql.length() && (Character.isLetterOrDigit(sql.charAt(i))
                        ||sql.charAt(i)=='_'||sql.charAt(i)=='$')) i++;
            } else i++;
            out.add(new SQLToken(sql.substring(start,i),start,i,depth));
            if(c=='(') depth++;
        }
        return out;
    }
    private static String bare(String id) {
        if(id.length()>1 && (id.charAt(0)=='"'||id.charAt(0)=='`'||id.charAt(0)=='['))
            return id.substring(1,id.length()-1).replace("\"\"","\"").replace("``","`");
        return id;
    }
    static int enclosingSelect(List<SQLToken> ts,int position) {
        int selected=-1;
        for(int i=0;i<ts.size() && ts.get(i).start<position;i++) {
            SQLToken t=ts.get(i);if(!t.is("SELECT"))continue;
            boolean closed=false;
            for(int j=i+1;j<ts.size() && ts.get(j).start<position;j++)
                if(ts.get(j).depth<t.depth) { closed=true;break; }
            if(!closed)selected=i;
        }
        return selected;
    }
    /** Qualified references from parameters whose bindings exist in the target SELECT scope. */
    public static List<String> visibleParameterColumns(ParameterFoldResult fold) {
        List<String> columns=new ArrayList<>();
        if(fold.originalSQL==null)return columns;
        List<SQLToken> ts=tokens(fold.originalSQL);int select=enclosingSelect(ts,fold.callStart);
        if(select<0)return columns; int depth=ts.get(select).depth;
        Set<String> aliases=new HashSet<>(); boolean from=false;
        Set<String> boundaries=new HashSet<>(Arrays.asList("WHERE","GROUP","HAVING","ORDER","LIMIT",
                "OFFSET","WINDOW","UNION","EXCEPT","INTERSECT"));
        for(int i=select+1;i<ts.size();i++) {
            SQLToken t=ts.get(i);if(t.depth<depth)break;if(t.depth!=depth)continue;
            if(boundaries.contains(t.text.toUpperCase(Locale.ROOT)))break;
            if(t.is("FROM")){from=true;} else if(!from || !(t.is("JOIN")||t.is(","))) continue;
            int j=i+1;if(j>=ts.size())continue;
            SQLToken relation=ts.get(j);
            String table=null;
            if(relation.is("(")) {
                j++;while(j<ts.size() && !(ts.get(j).is(")")&&ts.get(j).depth==depth))j++;
                j++;
            } else {
                table=relation.text;j++;
                if(j+1<ts.size() && ts.get(j).is(".")) {table=ts.get(j+1).text;j+=2;}
            }
            if(j<ts.size()&&ts.get(j).is("AS"))j++;
            if(j<ts.size() && ts.get(j).depth==depth && ts.get(j).text.matches("[\\w\\\"`\\[].*")) {
                String name=ts.get(j).text.toUpperCase(Locale.ROOT);
                if(!boundaries.contains(name)&&!Arrays.asList("JOIN","LEFT","RIGHT","INNER","OUTER","CROSS","ON","USING","FULL","INDEXED","NOT").contains(name))table=ts.get(j).text;
            }
            if(table!=null)aliases.add(bare(table).toLowerCase(Locale.ROOT));
        }
        for(String expr:fold.paramMap.values()) {
            List<SQLToken> es=tokens(expr);
            Set<String> shadowed=new HashSet<>();
            for(int i=0;i+1<es.size();i++) if(es.get(i).is("AS")||es.get(i).is("FROM")||es.get(i).is("JOIN"))
                shadowed.add(bare(es.get(i+1).text).toLowerCase(Locale.ROOT));
            for(int i=0;i+2<es.size();i++) {
                SQLToken a=es.get(i),dot=es.get(i+1),b=es.get(i+2);
                String name=bare(a.text).toLowerCase(Locale.ROOT);
                if(dot.is(".") && aliases.contains(name)&&!shadowed.contains(name)
                        && !name.startsWith("__pst_") && !b.is("*")) {
                    String column=expr.substring(a.start,b.end);
                    if(!columns.contains(column))columns.add(column);
                }
            }
        }
        return columns;
    }
    /** Direct projection containing the anchor. -1 means no directly observable target projection. */
    public static int targetProjection(String sql) {
        int marker=sql.indexOf("/*PST_ANCHOR:");if(marker<0)return -1;
        List<SQLToken> ts=tokens(sql);int select=enclosingSelect(ts,marker);
        if(select<0)return -1;
        // Observation is in the outer result, not necessarily the innermost SELECT's column 0.
        for(int i=0;i<select;i++)if(ts.get(i).is("SELECT") && ts.get(i).depth<ts.get(select).depth) {
            boolean closed=false;
            for(int j=i+1;j<ts.size()&&ts.get(j).start<marker;j++)
                if(ts.get(j).depth<ts.get(i).depth){closed=true;break;}
            if(!closed){select=i;break;}
        }
        int depth=ts.get(select).depth,index=0;
        for(int i=select+1;i<ts.size();i++) {
            SQLToken t=ts.get(i);if(t.depth<depth)return -1;
            if(t.start>=marker)return index;
            if(t.depth==depth) {
                if(t.is("FROM")||t.is("WHERE")||t.is("GROUP")||t.is("HAVING"))return -1;
                if(t.is(","))index++;
            }
        }
        return -1;
    }

    public static List<String> splitArguments(String s) {
        List<String> a = new ArrayList<>();

        if (s.trim().isEmpty()) {
            return a;
        }

        int start = 0;
        int depth = 0;
        char quote = 0;
        boolean line = false;
        boolean block = false;

        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            char n = i + 1 < s.length() ? s.charAt(i + 1) : 0;

            if (line) {
                if (c == '\n') {
                    line = false;
                }
                continue;
            }

            if (block) {
                if (c == '*' && n == '/') {
                    block = false;
                    i++;
                }
                continue;
            }

            if (quote != 0) {
                if (c == quote) {
                    if (n == quote) {
                        i++;
                    } else {
                        quote = 0;
                    }
                }
                continue;
            }

            if (c == '-' && n == '-') {
                line = true;
                i++;
                continue;
            }

            if (c == '/' && n == '*') {
                block = true;
                i++;
                continue;
            }

            if (c == '\'' || c == '"' || c == '`') {
                quote = c;
                continue;
            }

            if (c == '[') {
                quote = ']';
                continue;
            }

            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (c == ',' && depth == 0) {
                a.add(s.substring(start, i).trim());
                start = i + 1;
            }
        }

        a.add(s.substring(start).trim());
        return a;
    }

    public static int findMatchingParen(CharSequence s, int open) {
        if (open < 0
                || open >= s.length()
                || s.charAt(open) != '(') {
            return -1;
        }

        int depth = 0;
        char quote = 0;
        boolean line = false;
        boolean block = false;

        for (int i = open; i < s.length(); i++) {
            char c = s.charAt(i);
            char n = i + 1 < s.length() ? s.charAt(i + 1) : 0;

            if (line) {
                if (c == '\n') {
                    line = false;
                }
                continue;
            }

            if (block) {
                if (c == '*' && n == '/') {
                    block = false;
                    i++;
                }
                continue;
            }

            if (quote != 0) {
                if (c == quote) {
                    if (n == quote) {
                        i++;
                    } else {
                        quote = 0;
                    }
                }
                continue;
            }

            if (c == '-' && n == '-') {
                line = true;
                i++;
                continue;
            }

            if (c == '/' && n == '*') {
                block = true;
                i++;
                continue;
            }

            if (c == '\'' || c == '"' || c == '`') {
                quote = c;
                continue;
            }

            if (c == '[') {
                quote = ']';
                continue;
            }

            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            }

            if (c == ')' && depth == 0) {
                return i;
            }
        }

        return -1;
    }

    public static String unfold(
            String sql,
            Map<String, String> map) {

        String out = sql;

        for (Map.Entry<String, String> e : map.entrySet()) {
            out = out.replaceAll(
                    "(?<![A-Za-z0-9_])"
                            + Pattern.quote(e.getKey())
                            + "(?![A-Za-z0-9_])",
                    Matcher.quoteReplacement(e.getValue())
            );
        }

        return out;
    }
    public static String maskSQL(String sql) {
        StringBuilder out = new StringBuilder(sql);
        char quote = 0;
        boolean line = false, block = false;
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i), n = i + 1 < sql.length() ? sql.charAt(i + 1) : 0;
            if (line) { out.setCharAt(i, ' '); if (c == '\n') { line = false; } continue; }
            if (block) {
                out.setCharAt(i, ' ');
                if (c == '*' && n == '/') { out.setCharAt(++i, ' '); block = false; }
                continue;
            }
            if (quote != 0) {
                out.setCharAt(i, ' ');
                if (c == quote) {
                    if (n == quote && quote != ']') { out.setCharAt(++i, ' '); }
                    else { quote = 0; }
                }
                continue;
            }
            if (c == '-' && n == '-') { out.setCharAt(i, ' '); out.setCharAt(++i, ' '); line = true; }
            else if (c == '/' && n == '*') { out.setCharAt(i, ' '); out.setCharAt(++i, ' '); block = true; }
            else if (c == '\'' || c == '"' || c == '`' || c == '[') {
                quote = c == '[' ? ']' : c; out.setCharAt(i, ' ');
            }
        }
        return out.toString();
    }

    public static int topLevelKeyword(String sql, String word) {
        String masked = maskSQL(sql);
        int depth = 0;
        for (int i = 0; i <= masked.length() - word.length(); i++) {
            char c = masked.charAt(i);
            if (c == '(') { depth++; } else if (c == ')') { depth--; }
            if (depth == 0 && masked.regionMatches(true, i, word, 0, word.length())
                    && (i == 0 || !identifier(masked.charAt(i - 1)))
                    && (i + word.length() == masked.length() || !identifier(masked.charAt(i + word.length())))) {
                return i;
            }
        }
        return -1;
    }
    private static boolean identifier(char c) { return Character.isLetterOrDigit(c) || c == '_'; }

    /** Each LIMIT/OFFSET needs an ORDER BY in its own SELECT block. Generated keys break ties. */
    public static boolean hasOrderedLimits(String sql) {
        String masked = maskSQL(sql);
        Deque<Boolean> orders = new ArrayDeque<>();
        boolean ordered = false;
        Matcher tokens = Pattern.compile("(?i)\\bSELECT\\b|\\bORDER\\s+BY\\b|\\b(?:LIMIT|OFFSET)\\b|[()]").matcher(masked);
        while (tokens.find()) {
            String token = tokens.group().toUpperCase(Locale.ROOT);
            if ("(".equals(token)) { orders.push(ordered); ordered = false; }
            else if (")".equals(token)) { ordered = orders.isEmpty() ? false : orders.pop(); }
            else if ("SELECT".equals(token)) { ordered = false; }
            else if (token.startsWith("ORDER")) { ordered = true; }
            else if (!ordered) { return false; }
        }
        return true;
    }
}
