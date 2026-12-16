package sqlancer.cockroachdb.oracle.FRT.PSTLatest;

import java.util.*;

/**
 * CockroachDB PST (Semantic-Aware Mutation) FPSM Registry.
 * 函数接入候选模型；实际可用性与重载需在目标 CockroachDB 实例探测。
 */
public class CockroachDB_PST_FPSMRegistry {

    public enum ActivityStatus {
        ACTIVE,                 // 可进行保值参数重构，不表示 SQL 一定会求值此参数
        INACTIVE,               // 保守保持不变；生成约束与求值短路是不同概念
        CONDITIONALLY_INACTIVE  // 条件短路死区：短路分支参数（Stage2 死区注入的核心目标）
    }

    public enum ParameterRole {
        VALUE, NUMERIC, TEXT, PATTERN, ESCAPE, SEPARATOR, START, LENGTH, OFFSET, POSITION,
        CONDITION, FORMAT, TIME_VALUE, MODIFIER, JSON_DOCUMENT, JSON_PATH, JSON_KEY, JSON_VALUE,
        ARRAY, CRYPTO_KEY, TYPE_SELECTOR, SPATIAL_TEXT, SRID
    }

    public enum ParameterConstraint { LITERAL_ONLY, GROUP_CONSTANT }

    public static class ParameterMeta {
        public final int index;
        public final String role;
        public final ParameterRole semanticRole;
        public final Set<ParameterConstraint> constraints;
        public final ActivityStatus defaultActivity;

        public ParameterMeta(int index, String role, ActivityStatus defaultActivity) {
            this.index = index;
            this.role = role != null ? role : "arg_" + index;
            this.semanticRole = inferRole(this.role);
            this.constraints = Collections.unmodifiableSet(inferConstraints(this.role, semanticRole));
            this.defaultActivity = defaultActivity != null ? defaultActivity : ActivityStatus.ACTIVE;
        }

        private static ParameterRole inferRole(String raw) {
            String r=raw.toLowerCase(Locale.ROOT);
            if(r.contains("path")||r.contains("component"))return ParameterRole.JSON_PATH;
            if(r.contains("json")&&(r.contains("key")||r.equals("key")))return ParameterRole.JSON_KEY;
            if(r.contains("json")&&(r.contains("value")||r.contains("element")||r.contains("new_")))return ParameterRole.JSON_VALUE;
            if(r.contains("json"))return ParameterRole.JSON_DOCUMENT;
            if(r.contains("pattern"))return ParameterRole.PATTERN;
            if(r.contains("escape"))return ParameterRole.ESCAPE;
            if(r.contains("delimiter")||r.contains("separator")||r.contains("null_string"))return ParameterRole.SEPARATOR;
            if(r.contains("start"))return ParameterRole.START;
            if(r.contains("length")||r.equals("len"))return ParameterRole.LENGTH;
            if(r.contains("offset"))return ParameterRole.OFFSET;
            if(r.contains("position")||r.contains("digits")||r.contains("decimal"))return ParameterRole.POSITION;
            if(r.contains("condition")||r.contains("predicate"))return ParameterRole.CONDITION;
            if(r.contains("format")||r.equals("field"))return ParameterRole.FORMAT;
            if(r.contains("time")||r.contains("date")||r.contains("timestamp")||r.equals("hlc"))return ParameterRole.TIME_VALUE;
            if(r.contains("modifier")||r.contains("timezone"))return ParameterRole.MODIFIER;
            if(r.contains("array"))return ParameterRole.ARRAY;
            if(r.equals("key")||r.contains("crypto_key"))return ParameterRole.CRYPTO_KEY;
            if(r.equals("type")||r.contains("selector"))return ParameterRole.TYPE_SELECTOR;
            if(r.equals("wkt"))return ParameterRole.SPATIAL_TEXT;
            if(r.equals("srid"))return ParameterRole.SRID;
            if(r.contains("str")||r.contains("text")||r.contains("char")||r.contains("input"))return ParameterRole.TEXT;
            if(r.contains("num")||r.equals("x")||r.equals("y")||r.equals("n")||r.equals("m"))return ParameterRole.NUMERIC;
            return ParameterRole.VALUE;
        }

        private static Set<ParameterConstraint> inferConstraints(String raw,ParameterRole role) {
            Set<ParameterConstraint> result=new LinkedHashSet<>();
            String r=raw.toLowerCase(Locale.ROOT);
            if(role==ParameterRole.FORMAT||role==ParameterRole.TYPE_SELECTOR||role==ParameterRole.SRID
                    ||r.contains("extract_format"))result.add(ParameterConstraint.LITERAL_ONLY);
            if(r.contains("percentile")||r.contains("bucket"))result.add(ParameterConstraint.GROUP_CONSTANT);
            return result;
        }
    }

    public static class FunctionSemanticModel {
        public final String funcName;
        public final int arity; // -1 表示变长参数 (Varargs)
        public final List<ParameterMeta> parameters;
        public final List<Set<Integer>> symmetricSubsets;
        public final boolean isShortCircuitVarargs; // 标记变长参数是否全为短路死区

        public FunctionSemanticModel(String funcName, int arity, List<ParameterMeta> parameters, List<Set<Integer>> symmetricSubsets) {
            this(funcName, arity, parameters, symmetricSubsets, false);
        }

        public FunctionSemanticModel(String funcName, int arity, List<ParameterMeta> parameters, List<Set<Integer>> symmetricSubsets, boolean isShortCircuitVarargs) {
            if (funcName == null || funcName.trim().isEmpty()) {
                throw new IllegalArgumentException("funcName cannot be null or empty");
            }
            this.funcName = funcName.toUpperCase(Locale.ROOT).trim();
            this.arity = arity;
            this.parameters = parameters != null ? Collections.unmodifiableList(new ArrayList<>(parameters)) : Collections.emptyList();

            List<Set<Integer>> unmodifiableSubsets = new ArrayList<>();
            if (symmetricSubsets != null) {
                for (Set<Integer> set : symmetricSubsets) {
                    unmodifiableSubsets.add(Collections.unmodifiableSet(new HashSet<>(set)));
                }
            }
            this.symmetricSubsets = Collections.unmodifiableList(unmodifiableSubsets);
            this.isShortCircuitVarargs = isShortCircuitVarargs;
        }

        public int getMinArgs() {
            switch (funcName) {
                case "ROUND": case "TRUNC": case "TRUNCATE": case "LOG": case "AGE":
                case "BTRIM": case "LTRIM": case "RTRIM": case "TRIM": case "GEN_SALT":
                case "ST_GEOMFROMTEXT": case "LEAD": case "LAG": return 1;
                case "SUBSTR": case "SUBSTRING": case "DATE_TRUNC": case "ARRAY_POSITION":
                case "ARRAY_TO_STRING": case "STRING_TO_ARRAY": return 2;
                case "JSONB_SET": case "JSONB_INSERT": return 3;
                case "JSON_BUILD_ARRAY": case "JSONB_BUILD_ARRAY":
                case "JSON_BUILD_OBJECT": case "JSONB_BUILD_OBJECT": return 0;
                // Minimums below are conservative candidate-generation bounds.
                case "CONCAT": case "COALESCE": case "GREATEST": case "LEAST":
                case "NUM_NONNULLS": case "NUM_NULLS": return 1;
                case "CONCAT_WS": return 2;
                case "JSONB_EXTRACT_PATH": return 1;
                default: return arity >= 0 ? arity : parameters.size();
            }
        }

        public int getMaxArgs() {
            switch (funcName) {
                case "ROUND": case "TRUNC": case "TRUNCATE": case "LOG": case "AGE":
                case "BTRIM": case "LTRIM": case "RTRIM": case "TRIM": case "GEN_SALT":
                case "ST_GEOMFROMTEXT": return 2;
                case "SUBSTR": case "SUBSTRING": case "DATE_TRUNC": case "ARRAY_POSITION":
                case "ARRAY_TO_STRING": case "STRING_TO_ARRAY": case "LEAD": case "LAG": return 3;
                case "JSONB_SET": case "JSONB_INSERT": return 4;
                default: return arity >= 0 ? arity : Integer.MAX_VALUE;
            }
        }

        public boolean acceptsArgumentCount(int count) {
            if (count < getMinArgs() || count > getMaxArgs()) return false;
            return !(funcName.equals("JSON_BUILD_OBJECT") || funcName.equals("JSONB_BUILD_OBJECT"))
                    || count % 2 == 0;
        }

        public FunctionKind getKind() { return classifyKind(funcName); }
        public FunctionFamily getFamily() { return classifyFamily(funcName); }
        public Volatility getVolatility(int argumentCount) { return classifyVolatility(funcName, argumentCount); }
        public TestDisposition getTestDisposition(int argumentCount) {
            if (getKind() == FunctionKind.INTERNAL) return TestDisposition.INTERNAL_MODEL;
            if (!acceptsArgumentCount(argumentCount)) return TestDisposition.INVALID_ARITY;
            if (getVolatility(argumentCount) == Volatility.VOLATILE
                    || (funcName.equals("AGE") && argumentCount == 1)) return TestDisposition.SPECIAL_ORACLE;
            if (argumentCount == 0) return TestDisposition.NO_PARAMETERS;
            return TestDisposition.PARAMETER_CANDIDATE;
        }
        public boolean requiresWindowOrder() {
            return getKind() == FunctionKind.WINDOW;
        }
        public boolean requiresAggregateInputOrder() {
            return Arrays.asList("ARRAY_AGG", "STRING_AGG", "JSON_AGG", "JSONB_AGG",
                    "JSON_OBJECT_AGG", "JSONB_OBJECT_AGG").contains(funcName);
        }
        public boolean isSignatureProbeRequired() {
            // Registry metadata is not proof of availability on the running server,
            // including deprecated aliases, overloads and licensed functions.
            return getKind() != FunctionKind.INTERNAL;
        }

        public int getArity() {
            return this.arity;
        }

        public ActivityStatus getParameterActivity(int index) {
            if (index < 0 || index >= getMaxArgs()) {
                return ActivityStatus.INACTIVE;
            }
            if (index < parameters.size()) {
                return parameters.get(index).defaultActivity;
            }
            if (isShortCircuitVarargs) {
                return ActivityStatus.CONDITIONALLY_INACTIVE;
            }
            return ActivityStatus.ACTIVE;
        }

        public ParameterMeta parameterAt(int index) {
            if(index>=0&&index<parameters.size())return parameters.get(index);
            return new ParameterMeta(index,"arg_"+index,getParameterActivity(index));
        }
    }

    private static final Map<String, FunctionSemanticModel> MODEL_MAP = new HashMap<>();

    private static void registerModel(FunctionSemanticModel model) {
        MODEL_MAP.put(model.funcName, model);
    }

    private static void registerAlias(String alias, String sourceFuncName) {
        FunctionSemanticModel source = MODEL_MAP.get(sourceFuncName.toUpperCase(Locale.ROOT));
        if (source != null) {
            String name = alias.toUpperCase(Locale.ROOT);
            MODEL_MAP.put(name, new FunctionSemanticModel(name, source.arity, source.parameters,
                    source.symmetricSubsets, source.isShortCircuitVarargs));
        }
    }

    static {
        // =========================================================================
        // 1. 数值与基础标量函数
        // =========================================================================
        registerModel(new FunctionSemanticModel(
                "ABS", 1,
                Collections.singletonList(new ParameterMeta(0, "numeric_value", ActivityStatus.ACTIVE)),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "SIGN", 1,
                Collections.singletonList(new ParameterMeta(0, "numeric_value", ActivityStatus.ACTIVE)),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "ROUND", -1,
                Arrays.asList(
                        new ParameterMeta(0, "value", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "digits", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "TRUNC", -1,
                Arrays.asList(
                        new ParameterMeta(0, "value", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "decimals", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));
        registerAlias("TRUNCATE", "TRUNC");

        // =========================================================================
        // 2. 控制流与短路函数
        // =========================================================================
        registerModel(new FunctionSemanticModel(
                "COALESCE", -1,
                Arrays.asList(
                        new ParameterMeta(0, "primary_expr", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "fallback_expr_1", ActivityStatus.CONDITIONALLY_INACTIVE)
                ),
                Collections.emptyList(),
                true
        ));

        registerModel(new FunctionSemanticModel(
                "NULLIF", 2,
                Arrays.asList(
                        new ParameterMeta(0, "expr1", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "expr2", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "IF", 3,
                Arrays.asList(
                        new ParameterMeta(0, "condition", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "true_expr", ActivityStatus.CONDITIONALLY_INACTIVE),
                        new ParameterMeta(2, "false_expr", ActivityStatus.CONDITIONALLY_INACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "IFNULL", 2,
                Arrays.asList(
                        new ParameterMeta(0, "expr1", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "expr2", ActivityStatus.CONDITIONALLY_INACTIVE)
                ),
                Collections.emptyList()
        ));

        // =========================================================================
        // 3. 多参数标量比较与极值函数（含 Excel 补充的 NUM_NONNULLS / NUM_NULLS）
        // =========================================================================
        registerModel(new FunctionSemanticModel(
                "GREATEST", -1,
                Arrays.asList(
                        new ParameterMeta(0, "arg0", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "arg1", ActivityStatus.ACTIVE)
                ),
                Collections.singletonList(new HashSet<>(Arrays.asList(0, 1)))
        ));

        registerModel(new FunctionSemanticModel(
                "LEAST", -1,
                Arrays.asList(
                        new ParameterMeta(0, "arg0", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "arg1", ActivityStatus.ACTIVE)
                ),
                Collections.singletonList(new HashSet<>(Arrays.asList(0, 1)))
        ));

        registerModel(new FunctionSemanticModel(
                "NUM_NONNULLS", -1,
                Collections.singletonList(new ParameterMeta(0, "expr", ActivityStatus.ACTIVE)),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "NUM_NULLS", -1,
                Collections.singletonList(new ParameterMeta(0, "expr", ActivityStatus.ACTIVE)),
                Collections.emptyList()
        ));

        // =========================================================================
        // 4. 字符串处理函数
        // =========================================================================
        registerModel(new FunctionSemanticModel(
                "CHR", 1,
                Collections.singletonList(new ParameterMeta(0, "code_point", ActivityStatus.ACTIVE)),
                Collections.emptyList()
        ));
        registerAlias("CHAR", "CHR");

        registerModel(new FunctionSemanticModel(
                "CONCAT", -1,
                Arrays.asList(
                        new ParameterMeta(0, "str1", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "str2", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "CONCAT_WS", -1,
                Arrays.asList(
                        new ParameterMeta(0, "separator", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "str1", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "STRPOS", 2,
                Arrays.asList(
                        new ParameterMeta(0, "string", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "substring", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));
        registerAlias("INSTR", "STRPOS");

        registerModel(new FunctionSemanticModel(
                "LENGTH", 1,
                Collections.singletonList(new ParameterMeta(0, "str", ActivityStatus.ACTIVE)),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "CHAR_LENGTH", 1,
                Collections.singletonList(new ParameterMeta(0, "str", ActivityStatus.ACTIVE)),
                Collections.emptyList()
        ));
        registerAlias("CHARACTER_LENGTH", "CHAR_LENGTH");

        registerModel(new FunctionSemanticModel(
                "LOWER", 1,
                Collections.singletonList(new ParameterMeta(0, "str", ActivityStatus.ACTIVE)),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "UPPER", 1,
                Collections.singletonList(new ParameterMeta(0, "str", ActivityStatus.ACTIVE)),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "BTRIM", -1,
                Arrays.asList(
                        new ParameterMeta(0, "string", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "characters", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));
        // All three are independent functions; reuse only their parameter metadata.
        registerAlias("TRIM", "BTRIM");
        registerAlias("LTRIM", "BTRIM");
        registerAlias("RTRIM", "BTRIM");

        registerModel(new FunctionSemanticModel(
                "REPLACE", 3,
                Arrays.asList(
                        new ParameterMeta(0, "str", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "from_str", ActivityStatus.ACTIVE),
                        new ParameterMeta(2, "to_str", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        FunctionSemanticModel substrModel = new FunctionSemanticModel(
                "SUBSTR", -1,
                Arrays.asList(
                        new ParameterMeta(0, "str", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "pos", ActivityStatus.ACTIVE),
                        new ParameterMeta(2, "len", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        );
        registerModel(substrModel);
        registerAlias("SUBSTRING", "SUBSTR");

        registerModel(new FunctionSemanticModel(
                "LEFT", 2,
                Arrays.asList(
                        new ParameterMeta(0, "str", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "len", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "RIGHT", 2,
                Arrays.asList(
                        new ParameterMeta(0, "str", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "len", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "LPAD", 3,
                Arrays.asList(
                        new ParameterMeta(0, "str", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "len", ActivityStatus.ACTIVE),
                        new ParameterMeta(2, "padstr", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "RPAD", 3,
                Arrays.asList(
                        new ParameterMeta(0, "str", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "len", ActivityStatus.ACTIVE),
                        new ParameterMeta(2, "padstr", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "REPEAT", 2,
                Arrays.asList(
                        new ParameterMeta(0, "str", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "count", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "REVERSE", 1,
                Collections.singletonList(new ParameterMeta(0, "str", ActivityStatus.ACTIVE)),
                Collections.emptyList()
        ));

        // =========================================================================
        // 5. 格式化、网络与模式匹配函数（基于 Excel 扩充 *_ESCAPE 与 INET_*）
        // =========================================================================
        registerModel(new FunctionSemanticModel(
                "TO_CHAR", 2,
                Arrays.asList(
                        new ParameterMeta(0, "value", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "format", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "LIKE", -1,
                Arrays.asList(
                        new ParameterMeta(0, "expr", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "pattern", ActivityStatus.ACTIVE),
                        new ParameterMeta(2, "escape", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        List<String> escapePatternFuncs = Arrays.asList(
                "LIKE_ESCAPE", "ILIKE_ESCAPE", "NOT_LIKE_ESCAPE", "NOT_ILIKE_ESCAPE", "NOT_SIMILAR_TO_ESCAPE"
        );
        for (String epf : escapePatternFuncs) {
            registerModel(new FunctionSemanticModel(
                    epf, 3,
                    Arrays.asList(
                            new ParameterMeta(0, "unescaped", ActivityStatus.ACTIVE),
                            new ParameterMeta(1, "pattern", ActivityStatus.ACTIVE),
                            new ParameterMeta(2, "escape", ActivityStatus.ACTIVE)
                    ),
                    Collections.emptyList()
            ));
        }

        registerModel(new FunctionSemanticModel(
                "INET_CONTAINED_BY_OR_EQUALS", 2,
                Arrays.asList(
                        new ParameterMeta(0, "val", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "container", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "INET_CONTAINS_OR_EQUALS", 2,
                Arrays.asList(
                        new ParameterMeta(0, "container", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "val", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "INET_SAME_FAMILY", 2,
                Arrays.asList(
                        new ParameterMeta(0, "val1", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "val2", ActivityStatus.ACTIVE)
                ),
                Collections.singletonList(new HashSet<>(Arrays.asList(0, 1)))
        ));

        // =========================================================================
        // 6. 系统、信息、加解密与哈希安全函数（根据 Excel 补全）
        // =========================================================================
        FunctionSemanticModel noArgSysModel = new FunctionSemanticModel(
                "NO_ARG_SYS", 0,
                Collections.emptyList(),
                Collections.emptyList()
        );
        registerModel(noArgSysModel);
        registerAlias("CURRENT_DATABASE", "NO_ARG_SYS");
        registerAlias("CURRENT_SCHEMA", "NO_ARG_SYS");
        registerAlias("CURRENT_USER", "NO_ARG_SYS");
        registerAlias("SESSION_USER", "NO_ARG_SYS");
        registerAlias("VERSION", "NO_ARG_SYS");
        registerAlias("GEN_RANDOM_UUID", "NO_ARG_SYS");
        registerAlias("CURRENT_CATALOG", "NO_ARG_SYS");
        registerAlias("CURRENT_ROLE", "NO_ARG_SYS");
        registerAlias("USER", "NO_ARG_SYS");

        List<String> hashFuncs = Arrays.asList("MD5", "SHA256", "SHA512");
        for (String hf : hashFuncs) {
            registerModel(new FunctionSemanticModel(
                    hf, 1,
                    Collections.singletonList(new ParameterMeta(0, "data", ActivityStatus.ACTIVE)),
                    Collections.emptyList()
            ));
        }

        // Excel 增加的加密安全函数
        registerModel(new FunctionSemanticModel(
                "CRYPT", 2,
                Arrays.asList(
                        new ParameterMeta(0, "password", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "salt", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "GEN_SALT", -1,
                Arrays.asList(
                        new ParameterMeta(0, "type", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "iter_count", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "GEN_RANDOM_BYTES", 1,
                Collections.singletonList(new ParameterMeta(0, "count", ActivityStatus.ACTIVE)),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "DIGEST", 2,
                Arrays.asList(
                        new ParameterMeta(0, "data", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "type", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "ENCRYPT", 3,
                Arrays.asList(
                        new ParameterMeta(0, "data", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "key", ActivityStatus.ACTIVE),
                        new ParameterMeta(2, "type", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "DECRYPT", 3,
                Arrays.asList(
                        new ParameterMeta(0, "data", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "key", ActivityStatus.ACTIVE),
                        new ParameterMeta(2, "type", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "ENCRYPT_IV", 4,
                Arrays.asList(
                        new ParameterMeta(0, "data", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "key", ActivityStatus.ACTIVE),
                        new ParameterMeta(2, "iv", ActivityStatus.ACTIVE),
                        new ParameterMeta(3, "type", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "DECRYPT_IV", 4,
                Arrays.asList(
                        new ParameterMeta(0, "data", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "key", ActivityStatus.ACTIVE),
                        new ParameterMeta(2, "iv", ActivityStatus.ACTIVE),
                        new ParameterMeta(3, "type", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "HMAC", 3,
                Arrays.asList(
                        new ParameterMeta(0, "data", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "key", ActivityStatus.ACTIVE),
                        new ParameterMeta(2, "type", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        // =========================================================================
        // 7. 日期和时间函数（基于 Excel 补充 AGE/CLOCK_TIMESTAMP/DATE_PART 等）
        // =========================================================================
        registerAlias("NOW", "NO_ARG_SYS");
        registerAlias("CURRENT_TIMESTAMP", "NO_ARG_SYS");
        registerAlias("CURRENT_DATE", "NO_ARG_SYS");
        registerAlias("CURRENT_TIME", "NO_ARG_SYS");
        registerAlias("CLOCK_TIMESTAMP", "NO_ARG_SYS");
        registerAlias("EXPERIMENTAL_FOLLOWER_READ_TIMESTAMP", "NO_ARG_SYS");

        registerModel(new FunctionSemanticModel(
                "AGE", -1,
                Arrays.asList(
                        new ParameterMeta(0, "end_time", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "begin_time", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "DATE_PART", 2,
                Arrays.asList(
                        new ParameterMeta(0, "element", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "input", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "DATE_TRUNC", -1,
                Arrays.asList(
                        new ParameterMeta(0, "field", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "source", ActivityStatus.ACTIVE),
                        new ParameterMeta(2, "timezone", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "EXPERIMENTAL_STRFTIME", 2,
                Arrays.asList(
                        new ParameterMeta(0, "input", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "extract_format", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "HLC_TO_TIMESTAMP", 1,
                Collections.singletonList(new ParameterMeta(0, "hlc", ActivityStatus.ACTIVE)),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "TO_DATE", 2,
                Arrays.asList(
                        new ParameterMeta(0, "str", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "format", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "TO_TIMESTAMP", 2,
                Arrays.asList(
                        new ParameterMeta(0, "str", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "format", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        // =========================================================================
        // 8. 数学与位运算函数
        // =========================================================================
        List<String> unaryMathFuncs = Arrays.asList(
                "ACOS", "ACOSH", "ASIN", "ASINH", "ATAN", "ATANH",
                "CEIL", "CEILING", "COS", "COSH", "DEGREES", "EXP",
                "FLOOR", "LN", "RADIANS", "SIN", "SINH", "SQRT", "TAN", "TANH"
        );
        for (String mFunc : unaryMathFuncs) {
            registerModel(new FunctionSemanticModel(
                    mFunc, 1,
                    Collections.singletonList(new ParameterMeta(0, "numeric_expr", ActivityStatus.ACTIVE)),
                    Collections.emptyList()
            ));
        }

        registerModel(new FunctionSemanticModel("LOG", -1, Arrays.asList(
                new ParameterMeta(0, "value_or_base", ActivityStatus.ACTIVE),
                new ParameterMeta(1, "value_when_base_given", ActivityStatus.ACTIVE)), Collections.emptyList()));

        registerModel(new FunctionSemanticModel(
                "ATAN2", 2,
                Arrays.asList(new ParameterMeta(0, "y", ActivityStatus.ACTIVE), new ParameterMeta(1, "x", ActivityStatus.ACTIVE)),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "MOD", 2,
                Arrays.asList(new ParameterMeta(0, "N", ActivityStatus.ACTIVE), new ParameterMeta(1, "M", ActivityStatus.ACTIVE)),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "POW", 2,
                Arrays.asList(new ParameterMeta(0, "x", ActivityStatus.ACTIVE), new ParameterMeta(1, "y", ActivityStatus.ACTIVE)),
                Collections.emptyList()
        ));
        registerAlias("POWER", "POW");

        // =========================================================================
        // 9. 数组函数 (Array Functions - 依据 Excel 全面扩充)
        // =========================================================================
        registerModel(new FunctionSemanticModel(
                "ARRAY_APPEND", 2,
                Arrays.asList(
                        new ParameterMeta(0, "array", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "elem", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "ARRAY_PREPEND", 2,
                Arrays.asList(
                        new ParameterMeta(0, "elem", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "array", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "ARRAY_CAT", 2,
                Arrays.asList(
                        new ParameterMeta(0, "left_array", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "right_array", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "ARRAY_LENGTH", 2,
                Arrays.asList(
                        new ParameterMeta(0, "array", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "dimension", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));
        registerAlias("ARRAY_LOWER", "ARRAY_LENGTH");
        registerAlias("ARRAY_UPPER", "ARRAY_LENGTH");

        registerModel(new FunctionSemanticModel(
                "CARDINALITY", 1,
                Collections.singletonList(new ParameterMeta(0, "array", ActivityStatus.ACTIVE)),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "ARRAY_POSITION", -1,
                Arrays.asList(
                        new ParameterMeta(0, "array", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "elem", ActivityStatus.ACTIVE),
                        new ParameterMeta(2, "start", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "ARRAY_POSITIONS", 2,
                Arrays.asList(
                        new ParameterMeta(0, "array", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "elem", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "ARRAY_REMOVE", 2,
                Arrays.asList(
                        new ParameterMeta(0, "array", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "elem", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "ARRAY_REPLACE", 3,
                Arrays.asList(
                        new ParameterMeta(0, "array", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "toreplace", ActivityStatus.ACTIVE),
                        new ParameterMeta(2, "replacewith", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "ARRAY_TO_STRING", -1,
                Arrays.asList(
                        new ParameterMeta(0, "input", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "delimiter", ActivityStatus.ACTIVE),
                        new ParameterMeta(2, "null_string", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "STRING_TO_ARRAY", -1,
                Arrays.asList(
                        new ParameterMeta(0, "str", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "delimiter", ActivityStatus.ACTIVE),
                        new ParameterMeta(2, "null_string", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "JSONB_ARRAY_TO_STRING_ARRAY", 1,
                Collections.singletonList(new ParameterMeta(0, "input", ActivityStatus.ACTIVE)),
                Collections.emptyList()
        ));

        // =========================================================================
        // 10. JSON / JSONB 函数
        // =========================================================================
        List<String> jsonUnaryFuncs = Arrays.asList(
                "JSON_TYPEOF", "JSONB_TYPEOF", "JSONB_ARRAY_LENGTH", "JSON_ARRAY_LENGTH"
        );
        for (String jFunc : jsonUnaryFuncs) {
            registerModel(new FunctionSemanticModel(
                    jFunc, 1,
                    Collections.singletonList(new ParameterMeta(0, "json_val", ActivityStatus.ACTIVE)),
                    Collections.emptyList()
            ));
        }

        for (String name : Arrays.asList("JSON_BUILD_ARRAY", "JSONB_BUILD_ARRAY",
                "JSON_BUILD_OBJECT", "JSONB_BUILD_OBJECT")) {
            registerModel(new FunctionSemanticModel(name, -1, Collections.singletonList(
                    new ParameterMeta(0, "element_or_key_value", ActivityStatus.ACTIVE)), Collections.emptyList()));
        }
        for (String name : Arrays.asList("JSONB_SET", "JSONB_INSERT")) {
            registerModel(new FunctionSemanticModel(name, -1, Arrays.asList(
                    new ParameterMeta(0, "target_json", ActivityStatus.ACTIVE),
                    new ParameterMeta(1, "path_string_array", ActivityStatus.ACTIVE),
                    new ParameterMeta(2, "new_json_value", ActivityStatus.ACTIVE),
                    new ParameterMeta(3, "create_missing_or_insert_after", ActivityStatus.ACTIVE)), Collections.emptyList()));
        }
        registerModel(new FunctionSemanticModel("JSONB_EXTRACT_PATH", -1, Arrays.asList(
                new ParameterMeta(0, "target_json", ActivityStatus.ACTIVE),
                new ParameterMeta(1, "path_component", ActivityStatus.ACTIVE)), Collections.emptyList()));

        // =========================================================================
        // 11. 聚合、JSON 聚合与窗口函数
        // =========================================================================
        FunctionSemanticModel singleExprAggModel = new FunctionSemanticModel(
                "SINGLE_EXPR_AGG", 1,
                Collections.singletonList(new ParameterMeta(0, "expr", ActivityStatus.ACTIVE)),
                Collections.emptyList()
        );
        registerModel(singleExprAggModel);
        registerAlias("AVG", "SINGLE_EXPR_AGG");
        registerAlias("SUM", "SINGLE_EXPR_AGG");
        registerAlias("MAX", "SINGLE_EXPR_AGG");
        registerAlias("MIN", "SINGLE_EXPR_AGG");
        registerAlias("STDDEV", "SINGLE_EXPR_AGG");
        registerAlias("VARIANCE", "SINGLE_EXPR_AGG");
        registerAlias("ARRAY_AGG", "SINGLE_EXPR_AGG");
        registerAlias("JSON_AGG", "SINGLE_EXPR_AGG");
        registerAlias("JSONB_AGG", "SINGLE_EXPR_AGG");

        registerModel(new FunctionSemanticModel(
                "COUNT", -1,
                Collections.singletonList(new ParameterMeta(0, "expr", ActivityStatus.ACTIVE)),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "STRING_AGG", 2,
                Arrays.asList(
                        new ParameterMeta(0, "expression", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "delimiter", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        registerModel(new FunctionSemanticModel(
                "JSON_OBJECT_AGG", 2,
                Arrays.asList(
                        new ParameterMeta(0, "key", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "value", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));
        registerAlias("JSONB_OBJECT_AGG", "JSON_OBJECT_AGG");

        List<String> windowNoArgFuncs = Arrays.asList("ROW_NUMBER", "RANK", "DENSE_RANK", "PERCENT_RANK", "CUME_DIST");
        for (String wf : windowNoArgFuncs) {
            registerModel(new FunctionSemanticModel(wf, 0, Collections.emptyList(), Collections.emptyList()));
        }

        registerModel(new FunctionSemanticModel(
                "NTILE", 1,
                Collections.singletonList(new ParameterMeta(0, "N", ActivityStatus.ACTIVE)),
                Collections.emptyList()
        ));

        List<String> windowValueFuncs = Arrays.asList("FIRST_VALUE", "LAST_VALUE");
        for (String wf : windowValueFuncs) {
            registerModel(new FunctionSemanticModel(wf, 1, Collections.singletonList(new ParameterMeta(0, "expr", ActivityStatus.ACTIVE)), Collections.emptyList()));
        }

        registerModel(new FunctionSemanticModel(
                "NTH_VALUE", 2,
                Arrays.asList(
                        new ParameterMeta(0, "expr", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "N", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));

        for (String name : Arrays.asList("LEAD", "LAG")) {
            registerModel(new FunctionSemanticModel(name, -1, Arrays.asList(
                    new ParameterMeta(0, "value", ActivityStatus.ACTIVE),
                    new ParameterMeta(1, "offset", ActivityStatus.ACTIVE),
                    new ParameterMeta(2, "default_value", ActivityStatus.ACTIVE)), Collections.emptyList()));
        }

        // =========================================================================
        // 12. 空间 GIS 函数 (Spatial Functions)
        // =========================================================================
        List<String> spatialUnaryFuncs = Arrays.asList(
                "ST_ASTEXT", "ST_ASWKT", "ST_ASBINARY", "ST_ASWKB", "ST_ASGEOJSON",
                "ST_CENTROID", "ST_AREA", "ST_LENGTH", "ST_SRID"
        );
        for (String sf : spatialUnaryFuncs) {
            registerModel(new FunctionSemanticModel(
                    sf, 1,
                    Collections.singletonList(new ParameterMeta(0, "g", ActivityStatus.ACTIVE)),
                    Collections.emptyList()
            ));
        }

        // Only commutative spatial relations may be permuted.
        // ST_CONTAINS(a,b) and ST_WITHIN(a,b) are directional and MUST NOT be swapped.
        List<String> spatialBinarySymmetricFuncs = Arrays.asList(
                "ST_DISTANCE", "ST_CROSSES", "ST_DISJOINT",
                "ST_EQUALS", "ST_INTERSECTS", "ST_TOUCHES", "ST_OVERLAPS"
        );
        for (String sf : spatialBinarySymmetricFuncs) {
            registerModel(new FunctionSemanticModel(
                    sf, 2,
                    Arrays.asList(
                            new ParameterMeta(0, "g1", ActivityStatus.ACTIVE),
                            new ParameterMeta(1, "g2", ActivityStatus.ACTIVE)
                    ),
                    Collections.singletonList(new HashSet<>(Arrays.asList(0, 1)))
            ));
        }

        for (String sf : Arrays.asList("ST_CONTAINS", "ST_WITHIN")) {
            registerModel(new FunctionSemanticModel(
                    sf, 2,
                    Arrays.asList(
                            new ParameterMeta(0, "g1", ActivityStatus.ACTIVE),
                            new ParameterMeta(1, "g2", ActivityStatus.ACTIVE)
                    ),
                    Collections.emptyList()
            ));
        }

        registerModel(new FunctionSemanticModel(
                "ST_GEOMFROMTEXT", -1,
                Arrays.asList(
                        new ParameterMeta(0, "wkt", ActivityStatus.ACTIVE),
                        new ParameterMeta(1, "srid", ActivityStatus.ACTIVE)
                ),
                Collections.emptyList()
        ));
    }

    public enum FunctionKind { SCALAR, AGGREGATE, WINDOW, SYSTEM, INTERNAL }
    public enum FunctionFamily { NUMERIC, TEXT, CONTROL, COMPARISON, CRYPTO, TEMPORAL,
        ARRAY, JSON, NETWORK, SPATIAL, AGGREGATE, WINDOW, SYSTEM, INTERNAL }
    public enum Volatility { IMMUTABLE, STABLE, VOLATILE }
    public enum TestDisposition { PARAMETER_CANDIDATE, NO_PARAMETERS, SPECIAL_ORACLE,
        INTERNAL_MODEL, INVALID_ARITY }

    private static FunctionKind classifyKind(String name) {
        if (Arrays.asList("NO_ARG_SYS", "SINGLE_EXPR_AGG").contains(name)) return FunctionKind.INTERNAL;
        if (Arrays.asList("AVG", "SUM", "MAX", "MIN", "STDDEV", "VARIANCE", "COUNT", "ARRAY_AGG",
                "STRING_AGG", "JSON_AGG", "JSONB_AGG", "JSON_OBJECT_AGG", "JSONB_OBJECT_AGG").contains(name)) return FunctionKind.AGGREGATE;
        if (Arrays.asList("ROW_NUMBER", "RANK", "DENSE_RANK", "PERCENT_RANK", "CUME_DIST", "NTILE",
                "FIRST_VALUE", "LAST_VALUE", "NTH_VALUE", "LEAD", "LAG").contains(name)) return FunctionKind.WINDOW;
        FunctionSemanticModel model = MODEL_MAP.get(name);
        if (model != null && model.arity == 0) return FunctionKind.SYSTEM;
        return FunctionKind.SCALAR;
    }

    private static FunctionFamily classifyFamily(String name) {
        FunctionKind kind = classifyKind(name);
        if (kind == FunctionKind.INTERNAL) return FunctionFamily.INTERNAL;
        if (kind == FunctionKind.AGGREGATE) return FunctionFamily.AGGREGATE;
        if (kind == FunctionKind.WINDOW) return FunctionFamily.WINDOW;
        if (kind == FunctionKind.SYSTEM) return FunctionFamily.SYSTEM;
        if (name.startsWith("ST_")) return FunctionFamily.SPATIAL;
        if (name.startsWith("INET_")) return FunctionFamily.NETWORK;
        if (name.startsWith("JSON")) return FunctionFamily.JSON;
        if (name.startsWith("ARRAY_") || Arrays.asList("CARDINALITY", "STRING_TO_ARRAY").contains(name)) return FunctionFamily.ARRAY;
        if (Arrays.asList("AGE", "DATE_PART", "DATE_TRUNC", "EXPERIMENTAL_STRFTIME", "HLC_TO_TIMESTAMP",
                "TO_DATE", "TO_TIMESTAMP", "TO_CHAR").contains(name)) return FunctionFamily.TEMPORAL;
        if (Arrays.asList("CRYPT", "GEN_SALT", "GEN_RANDOM_BYTES", "DIGEST", "ENCRYPT", "DECRYPT",
                "ENCRYPT_IV", "DECRYPT_IV", "HMAC", "MD5", "SHA256", "SHA512").contains(name)) return FunctionFamily.CRYPTO;
        if (Arrays.asList("COALESCE", "NULLIF", "IF", "IFNULL").contains(name)) return FunctionFamily.CONTROL;
        if (Arrays.asList("GREATEST", "LEAST", "NUM_NONNULLS", "NUM_NULLS").contains(name)) return FunctionFamily.COMPARISON;
        if (Arrays.asList("CHR", "CHAR", "CONCAT", "CONCAT_WS", "STRPOS", "INSTR", "LENGTH", "CHAR_LENGTH",
                "CHARACTER_LENGTH", "LOWER", "UPPER", "BTRIM", "TRIM", "LTRIM", "RTRIM", "REPLACE", "SUBSTR",
                "SUBSTRING", "LEFT", "RIGHT", "LPAD", "RPAD", "REPEAT", "REVERSE", "LIKE", "LIKE_ESCAPE",
                "ILIKE_ESCAPE", "NOT_LIKE_ESCAPE", "NOT_ILIKE_ESCAPE", "NOT_SIMILAR_TO_ESCAPE").contains(name)) return FunctionFamily.TEXT;
        return FunctionFamily.NUMERIC;
    }

    private static Volatility classifyVolatility(String name, int argumentCount) {
        if (Arrays.asList("GEN_RANDOM_UUID", "GEN_RANDOM_BYTES", "GEN_SALT", "CLOCK_TIMESTAMP", "NOW",
                "EXPERIMENTAL_FOLLOWER_READ_TIMESTAMP").contains(name)) return Volatility.VOLATILE;
        if ((name.equals("AGE") && argumentCount == 1) || Arrays.asList("CURRENT_TIMESTAMP", "CURRENT_DATE",
                "CURRENT_TIME", "CURRENT_USER", "SESSION_USER", "CURRENT_DATABASE", "CURRENT_SCHEMA",
                "CURRENT_CATALOG", "CURRENT_ROLE", "USER", "VERSION", "DATE_PART", "DATE_TRUNC",
                "TO_CHAR", "TO_DATE", "TO_TIMESTAMP").contains(name)) return Volatility.STABLE;
        return Volatility.IMMUTABLE;
    }

    /** Structural checks before generation. Availability/type-overload probing is
     * still required against the actual CockroachDB instance. */
    public static void validateRegistry() {
        for (Map.Entry<String, FunctionSemanticModel> entry : MODEL_MAP.entrySet()) {
            FunctionSemanticModel m = entry.getValue();
            if (!entry.getKey().equals(m.funcName)) throw new IllegalStateException("Alias name mismatch: " + entry.getKey());
            if (m.getMinArgs() < 0 || m.getMaxArgs() < m.getMinArgs()) throw new IllegalStateException("Invalid arity: " + m.funcName);
            for (Set<Integer> subset : m.symmetricSubsets) {
                for (Integer index : subset) {
                    if (index == null || index < 0 || index >= m.getMaxArgs()) throw new IllegalStateException("Invalid permutation index: " + m.funcName);
                }
            }
        }
    }

    public static FunctionSemanticModel getModel(String funcName) {
        if (funcName == null) return null;
        return MODEL_MAP.get(funcName.toUpperCase(Locale.ROOT).trim());
    }

    public static boolean hasModel(String funcName) {
        if (funcName == null) return false;
        return MODEL_MAP.containsKey(funcName.toUpperCase(Locale.ROOT).trim());
    }

    public static Set<String> getAllRegisteredFunctions() {
        return Collections.unmodifiableSet(MODEL_MAP.keySet());
    }
}
