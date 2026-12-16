package sqlancer.sqlite3.oracle.FRT.PST_BRANCH;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_FPSMRegistry.ActivityStatus;
import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_FPSMRegistry.FunctionSemanticModel;
import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_ParameterFolder.ParameterFoldResult;

/** Multi-family parameter reconstruction plus scoped Boolean-tree transformations for SQLite PST. */
public final class SQLite3_PST_MutatorEngine {
    private static final Pattern UNSAFE = Pattern.compile(
            "(?i)\\b(?:RANDOM|RANDOMBLOB|CHANGES|TOTAL_CHANGES|LAST_INSERT_ROWID|LOAD_EXTENSION|RAISE|"
                    + "CURRENT_DATE|CURRENT_TIME|CURRENT_TIMESTAMP)\\b");
    private static final Pattern NUMERIC = Pattern.compile("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?");
    /** Diagnostic only: print the argument text of the in-place rules under investigation. */
    private static final boolean DEBUG_INPLACE_ARGS = Boolean.parseBoolean(
            System.getProperty("pst.sqlite.debugInPlaceArgs","false"));
    private void debugInPlaceArgs(String caseId,List<String> args) {
        if(!DEBUG_INPLACE_ARGS) return;
        Long seen=inPlaceDebugShown.merge(caseId,1L,Long::sum);
        if(seen>3) return;
        StringBuilder sb=new StringBuilder("[PST inplace] "+caseId+" arity="+args.size());
        for(int i=0;i<args.size();i++) {
            String value=args.get(i);
            sb.append(" | arg").append(i).append("=").append(value.length()>90?value.substring(0,90):value);
        }
        System.out.println(sb);
    }
    private final Map<String,Long> inPlaceDebugShown=new java.util.HashMap<>();

    private static final int RECONSTRUCTION_DEPTH = Math.max(1, Math.min(4,
            Integer.getInteger("pst.sqlite.stage2Depth", 1)));
    private static final int VARIANTS = Math.max(2, Math.min(6,
            Integer.getInteger("pst.sqlite.stage23Variants", 3)));
    private static final int MAX_MUTATIONS = Math.max(8, Math.min(64,
            Integer.getInteger("pst.sqlite.maxMutations", 12)));
    private static final int MAX_SQL_LENGTH = Math.max(4096,
            Integer.getInteger("pst.sqlite.maxMutationLength", 6000));

    // Structural deltas preserve the native FRT query: budget only additional work.
    private static final Pattern COST_WORDS = Pattern.compile(
            "(?i)\\bSELECT\\b|\\bFROM\\b|\\bJOIN\\b|\\bORDER\\s+BY\\b|\\bGROUP\\s+BY\\b|\\bOVER\\s*\\(");
    private static final String[] COST_NAMES = {"selects", "scans", "sorts", "windows", "nesting"};
    private static final int[] COST_LIMITS = {
        Math.max(0, Integer.getInteger("pst.sqlite.budgetAddedSelects", 12)),
        Math.max(0, Integer.getInteger("pst.sqlite.budgetAddedScans", 6)),
        Math.max(0, Integer.getInteger("pst.sqlite.budgetAddedSorts", 3)),
        Math.max(0, Integer.getInteger("pst.sqlite.budgetAddedWindows", 1)),
        Math.max(0, Integer.getInteger("pst.sqlite.budgetAddedNesting", 20))
    };
    private static final int DUPLICATION_LIMIT = Math.max(64,
            Integer.getInteger("pst.sqlite.maxDuplicatedExpressionLength", 384));

    private static int[] structureCost(String sql) {
        String masked = SQLite3_PST_ParameterFolder.maskSQL(sql);
        int[] cost = new int[5];
        Matcher words = COST_WORDS.matcher(masked);
        while (words.find()) {
            String token = words.group().toUpperCase(java.util.Locale.ROOT);
            if (token.startsWith("SELECT")) cost[0]++;
            else if (token.startsWith("FROM") || token.startsWith("JOIN")) cost[1]++;
            else if (token.startsWith("OVER")) cost[3]++;
            else cost[2]++;
        }
        int depth = 0;
        for (int i = 0; i < masked.length(); i++) {
            if (masked.charAt(i) == '(') cost[4] = Math.max(cost[4], ++depth);
            else if (masked.charAt(i) == ')') depth--;
        }
        return cost;
    }

    /** Conservative lexical work estimate, not an optimizer or a runtime guarantee. */
    public static String structuralBudgetRejection(String original, String candidate) {
        int[] before = structureCost(original), after = structureCost(candidate);
        for (int i = 0; i < before.length; i++) {
            if ((long) after[i] - before[i] > COST_LIMITS[i]) return COST_NAMES[i];
        }
        return null;
    }

    private boolean withinStructureBudget(String original, String candidate) {
        String reason = structuralBudgetRejection(original, candidate);
        if (reason == null) return true;
        lastStatus = MutationStatus.BUDGET_EXCEEDED;
        semanticRecord("budget/" + reason);
        return false;
    }

    // Per-engine rotation; skipped seeds do not advance the family cursor.
    private int stage2FamilyCursor = 0;
    public enum MutationStatus { APPLIED, NOT_APPLICABLE, BUDGET_EXCEEDED }
    private MutationStatus lastStatus = MutationStatus.NOT_APPLICABLE;
    public MutationStatus lastMutationStatus() { return lastStatus; }

    public Map<String, String> generateMutatedSQLs(ParameterFoldResult fold) {
        return generate(fold, -1);
    }

    /** Choose before construction. Never build the full mutation list on this path. */
    public Map<String, String> generateSampleMutation(ParameterFoldResult fold) {
        return generateSampleMutations(fold);
    }

    /** Bounded mixed budget: usually one stage; occasionally two distinct stages. */
    public Map<String, String> generateSampleMutations(ParameterFoldResult fold) {
        java.util.concurrent.ThreadLocalRandom random = java.util.concurrent.ThreadLocalRandom.current();
        int first = random.nextInt(1, 4);
        Map<String, String> result = generate(fold, first);
        for (int retry = 0; result.isEmpty() && retry < 2; retry++) {
            semanticRecord("legacy/not-applicable-retry");
            result = generate(fold, 1 + (first - 1 + retry + 1) % 3);
        }
        lastStatus = result.isEmpty() ? MutationStatus.NOT_APPLICABLE : MutationStatus.APPLIED;
        semanticRecord(result.isEmpty() ? "legacy/not-applicable" : "legacy/applied");
        int every = Math.max(0, Integer.getInteger("pst.sqlite.extraMutationEvery", 16));
        if (every > 0 && random.nextInt(every) == 0) {
            int second = 1 + (first - 1 + random.nextInt(1, 3)) % 3;
            for (Map.Entry<String, String> entry : generate(fold, second).entrySet()) {
                if (!result.containsValue(entry.getValue())) result.put(entry.getKey(), entry.getValue());
            }
        }
        if (!result.isEmpty()) lastStatus = MutationStatus.APPLIED;
        return result;
    }


    /** Concrete, replayable plan for one live parameter. Both sides establish the same
     * scalar boundary; provenance is deliberately not used as the comparison baseline. */
    public static final class ParameterPair {
        public final String originalSQL, baselineSQL, mutatedSQL, function, family, proof;
        public final int targetIndex;
        public final boolean realLookup;
        ParameterPair(ParameterFoldResult f,int target,String a,String b,String name,String evidence,boolean real) {
            originalSQL=f.originalSQL;function=f.funcName;targetIndex=target;
            baselineSQL=a;mutatedSQL=b;family=name;proof=evidence;realLookup=real;
        }
        @Override public String toString(){return "target="+targetIndex+"; family="+family+"; realLookup="+realLookup+"; "+proof;}
    }

    public ParameterPair planParameterPair(ParameterFoldResult fold) {
        return planParameterPair(fold,java.util.concurrent.ThreadLocalRandom.current().nextInt(6));
    }

    /** Testable family entry. Rules here preserve the selected value, not arbitrary
     * original-query metadata: identical consumer boundaries are explicit on both sides. */
    public ParameterPair planParameterPair(ParameterFoldResult f,int requestedFamily) {
        if(f==null || f.kind==null || UNSAFE.matcher(SQLite3_PST_ParameterFolder.maskSQL(f.originalSQL)).find())return null;
        int target=f.targetIndex;
        if(target<0){
            List<Integer> eligible=new ArrayList<>();
            for(int i=0;i<f.paramPlaceholders.size();i++)
                if(SQLite3_PST_FPSMRegistry.getModel(f.funcName).getParameterActivity(i)!=ActivityStatus.INACTIVE)eligible.add(i);
            if(eligible.isEmpty())return null;
            target=eligible.get(java.util.concurrent.ThreadLocalRandom.current().nextInt(eligible.size()));
        }
        if(target>=f.paramPlaceholders.size())return null;
        SQLite3_PST_FPSMRegistry.ParameterSpec signature=SQLite3_PST_FPSMRegistry.getModel(f.funcName)
                .parameterAt(f.kind,f.paramPlaceholders.size(),target);
        if(signature.constraints.contains(SQLite3_PST_FPSMRegistry.ParameterConstraint.LITERAL_ONLY)
                || signature.constraints.contains(SQLite3_PST_FPSMRegistry.ParameterConstraint.GROUP_CONSTANT))return null;
        String key=f.paramPlaceholders.get(target),expression=f.paramMap.get(key);
        String mask=SQLite3_PST_ParameterFolder.maskSQL(expression);
        // Aggregate ownership and explicit subtype/collation constructors need their dedicated rules.
        if(Pattern.compile("(?i)\\b(?:SELECT|WITH|OVER|COLLATE|JSON[A-Z_0-9]*|COUNT|SUM|AVG|TOTAL|MIN|MAX|MEDIAN|GROUP_CONCAT|STRING_AGG)\\b")
                .matcher(mask).find())return null;
        List<String> refs=outerColumns(expression),visible=SQLite3_PST_ParameterFolder.visibleParameterColumns(f);
        if(!visible.containsAll(refs))return null;
        String alias="__pst_live_"+java.util.concurrent.ThreadLocalRandom.current().nextInt(1000000);
        String source=null,predicate=null,inner=expression, identityKey=null;
        boolean real=false;
        if(f.seed!=null && !refs.isEmpty()) {
            String qualifier=refs.get(0).substring(0,refs.get(0).indexOf('.'));
            String rowkey=f.seed.lookupKeys.get(qualifier);
            boolean oneTable=rowkey!=null;
            for(String ref:refs)if(!ref.startsWith(qualifier+"."))oneTable=false;
            if(oneTable) {
                source=SQLite3_PST_SelectGenerator.quoteIdentifier(qualifier);
                StringBuilder mapped=new StringBuilder();int cursor=0;
                Matcher columns=QUALIFIED_COLUMN.matcher(expression);
                while(columns.find()) {
                    if(Character.isWhitespace(mask.charAt(columns.start())))continue;
                    mapped.append(expression,cursor,columns.start()).append(alias)
                        .append(columns.group().substring(columns.group().indexOf('.')));
                    cursor=columns.end();
                }
                inner=mapped.append(expression.substring(cursor)).toString();
                String quoted=SQLite3_PST_SelectGenerator.quoteIdentifier(rowkey);
                identityKey=quoted;
                predicate=alias+"."+quoted+" IS "+qualifier+"."+quoted;
                real=true;
            }
        }
        if(!real){source="(SELECT 1 AS k)";predicate=alias+".k=1";}
        int family=Math.floorMod(requestedFamily,6);
        String from=" FROM "+source+" AS "+alias;
        String a="(SELECT "+inner+from+" WHERE "+predicate+")",b;
        String name;
        switch(family) {
        case 0:
            b="(SELECT "+inner+from+" WHERE ("+predicate+") AND EXISTS (SELECT 1 WHERE "+predicate+"))";
            name="CorrelatedExists";break;
        case 1:
            b="(SELECT "+inner+from+" JOIN (SELECT 1 AS k) AS "+alias+"_j ON "+alias+"_j.k=1 WHERE "+predicate+")";
            name="SingletonJoin";break;
        case 2:
            b="(WITH "+alias+"_cte AS (SELECT *"+(real?", "+identityKey+" AS "+identityKey:"")+" FROM "+source+") SELECT "+inner+" FROM "+alias
                +"_cte AS "+alias+" WHERE "+predicate+")";
            name="CteDerived";break;
        case 3:
            b="(SELECT DISTINCT "+inner+from+" WHERE "+predicate+")";
            name="SingletonDistinct";break;
        case 4:
            // Selection is already at most one row, so this ordering has no tie ambiguity.
            b="(SELECT "+inner+from+" WHERE "+predicate+" ORDER BY 1 LIMIT 1 OFFSET 0)";
            name="SingletonLimit";break;
        default:
            // Both sides use a local aggregate. The inner alias in the predicate binds the
            // FILTER to this query block even when the value itself is outer-correlated.
            if(!real){
                a="(SELECT MAX(CASE WHEN "+alias+".k=1 THEN "+inner+" ELSE NULL END)"+from+")";
                b="(SELECT MAX(CASE WHEN "+alias+".k=1 THEN "+inner+" ELSE NULL END) FILTER (WHERE "+predicate+")"+from+")";
            } else {
                a="(SELECT MAX("+inner+")"+from+" WHERE "+predicate+")";
                b="(SELECT MAX("+inner+") FILTER (WHERE "+predicate+")"+from+" WHERE "+predicate+")";
            }
            name="AggregateFilter";break;
        }
        Map<String,String> ap=new LinkedHashMap<>(f.paramMap),bp=new LinkedHashMap<>(f.paramMap);
        ap.put(key,a);bp.put(key,b);
        String left=SQLite3_PST_ParameterFolder.unfold(f.foldedSQL,ap);
        String right=SQLite3_PST_ParameterFolder.unfold(f.foldedSQL,bp);
        // Preserve a unique anchor for observation/quality and trace indexing.
        int nameEnd=f.callStart+f.funcName.length();
        left=left.substring(0,nameEnd)+"/*PST_ANCHOR:"+f.funcName+"*/"+left.substring(nameEnd);
        if(left.length()>MAX_SQL_LENGTH||right.length()>MAX_SQL_LENGTH||!withinStructureBudget(f.originalSQL,left)
                ||!withinStructureBudget(f.originalSQL,right)
                ||!SQLite3_PST_ParameterFolder.hasOrderedLimits(left)||!SQLite3_PST_ParameterFolder.hasOrderedLimits(right))return null;
        semanticRecord("parameter-plan/"+name+"/constructed");
        return new ParameterPair(f,target,left,right,name,
                (real?"schema rowid identity lookup, at most one matching source row":"one-row local source")
                +"; identical scalar consumer boundary; other arguments and full context retained"
                +(family==5?"; matching empty/nonempty aggregate semantics":""),real);
    }


    /** Executable per-argument plan. Evidence describes registered construction, not a
     * runtime theorem prover. Unknown joint relations remain in their registered templates. */
    public static final class ArgumentPlan {
        public final int index;
        public final SQLite3_PST_FPSMRegistry.ParameterSpec parameter;
        public final SQLite3_PST_FPSMRegistry.MutationRole role;
        public final java.util.Set<SQLite3_PST_FPSMRegistry.StructureOperation> allowed;
        /** True when the role describes a per-row property, so a static rewrite would be unsound. */
        public boolean guardedRowWise=true;
        public final SQLite3_PST_FPSMRegistry.Preservation preservation;
        public final String baselineExpression, mutatedExpression;
        private ArgumentPlan(SQLite3_PST_FPSMRegistry.SemanticRule rule,int index,int arity,String a,String b,
                String signature,boolean joint) {
            this.index=index; parameter=SQLite3_PST_FPSMRegistry.getModel(signature).parameterAt(rule.kind,arity,index);
            role=joint?SQLite3_PST_FPSMRegistry.MutationRole.JOINT_RELATION:rule.contract.roleAt(rule.id,index,arity); allowed=rule.contract.operations(role);
            preservation=rule.contract.preservation(role); baselineExpression=a;mutatedExpression=b;
        }
        private ArgumentPlan(SQLite3_PST_ParameterContractRegistry.ParameterContract contract,String expression) {
            index=contract.argument;parameter=contract.parameter;
            // A documented unconditional law is not a per-row property: the argument provably
            // never reaches the result, so it may carry an arbitrary expression, AST layer included.
            guardedRowWise=contract.law!=SQLite3_PST_FunctionParameterLaw.Law.DEAD;
            switch(contract.activeContract) {
            case UNCONSUMED_FREE:role=SQLite3_PST_FPSMRegistry.MutationRole.NOT_EVALUATED;break;
            case TRUTH_PRESERVING:role=SQLite3_PST_FPSMRegistry.MutationRole.PRESERVE_SELECTION;break;
            case NULLNESS_PRESERVING:role=SQLite3_PST_FPSMRegistry.MutationRole.PRESERVE_NULLNESS;break;
            case TYPE_PRESERVING:role=SQLite3_PST_FPSMRegistry.MutationRole.PRESERVE_TYPE;break;
            default:role=SQLite3_PST_FPSMRegistry.MutationRole.PRESERVE_VALUE;break;
            }
            switch(role) {
            case NOT_EVALUATED:case VALUE_FREE_EVALUATED:case PRESERVE_TYPE:
                allowed=Collections.singleton(SQLite3_PST_FPSMRegistry.StructureOperation.BOUNDED_VALUE);break;
            case PRESERVE_SELECTION:
                allowed=Collections.singleton(SQLite3_PST_FPSMRegistry.StructureOperation.REGISTERED_JOINT_TEMPLATE);break;
            default:allowed=Collections.singleton(SQLite3_PST_FPSMRegistry.StructureOperation.SINGLETON_RELATION);break;
            }
            preservation=role==SQLite3_PST_FPSMRegistry.MutationRole.NOT_EVALUATED
                    ?SQLite3_PST_FPSMRegistry.Preservation.NONE
                    :role==SQLite3_PST_FPSMRegistry.MutationRole.PRESERVE_SELECTION
                    ?SQLite3_PST_FPSMRegistry.Preservation.SELECTION
                    :role==SQLite3_PST_FPSMRegistry.MutationRole.PRESERVE_NULLNESS
                    ?SQLite3_PST_FPSMRegistry.Preservation.NULL_STATE
                    :role==SQLite3_PST_FPSMRegistry.MutationRole.PRESERVE_TYPE
                    ?SQLite3_PST_FPSMRegistry.Preservation.STORAGE_CLASS
                    :SQLite3_PST_FPSMRegistry.Preservation.VALUE_AND_RELEVANT_METADATA;
            baselineExpression=expression;mutatedExpression=expression;
        }
        public boolean allows(SQLite3_PST_FPSMRegistry.StructureOperation operation) { return allowed.contains(operation); }
        @Override public String toString() { return "arg"+index+":"+role+"/"+parameter.role+"/"+allowed+"/"+preservation; }
    }
    public static final class ContractPlan {
        public final String caseId, evidence, structure, mutatedFunction;
        public final int baselineArity, mutatedArity;
        public final List<ArgumentPlan> arguments;
        public final java.util.Set<Integer> changedArguments;
        public final SQLite3_PST_FPSMRegistry.ObservationMode observation;
        private ContractPlan(SQLite3_PST_FPSMRegistry.SemanticRule rule,String a,String b,String source) {
            caseId=rule.caseId;
            int[] ac=structureCost(a),bc=structureCost(b);
            structure=bc[1]>ac[1]?"RELATION":bc[2]>ac[2]?"ORDER_OR_GROUP":bc[0]>ac[0]?"SCALAR_SELECT":"EXPRESSION";
            List<String> aa=callArguments(a,rule.function),bb=callArguments(b,rule.function);
            mutatedFunction=bb.isEmpty() && (rule.caseId.equals("P046") || rule.caseId.equals("P195"))?"LIKELIHOOD":rule.function;
            if(!mutatedFunction.equals(rule.function))bb=callArguments(b,mutatedFunction);
            baselineArity=aa.size();mutatedArity=bb.size();
            List<ArgumentPlan> out=new ArrayList<>();
            for(int i=0;i<Math.max(aa.size(),bb.size());i++)out.add(new ArgumentPlan(rule,i,bb.size(),
                    i<aa.size()?aa.get(i):"<absent>",i<bb.size()?bb.get(i):"<absent>",mutatedFunction,aa.size()!=bb.size()));
            arguments=Collections.unmodifiableList(out);
            java.util.Set<Integer> changed=new java.util.LinkedHashSet<>();
            for(ArgumentPlan argument:out)if(!argument.baselineExpression.equals(argument.mutatedExpression))changed.add(argument.index);
            changedArguments=Collections.unmodifiableSet(changed);
            observation=SQLite3_PST_ParameterFolder.isDirectTargetOutput(a)
                    ?SQLite3_PST_FPSMRegistry.ObservationMode.DIRECT_VALUE
                    :SQLite3_PST_FPSMRegistry.ObservationMode.ORIGINAL_CONTEXT;
            evidence=(source.startsWith("original query;")?"registered parameter constructor in retained context":"registered controlled constructor")
                    + "; " + rule.proof;
        }
        private ContractPlan(ParameterFoldResult fold) {
            caseId="META_CONSERVATIVE_"+fold.funcName;
            structure="EXPRESSION";mutatedFunction=fold.funcName;
            baselineArity=fold.paramPlaceholders.size();mutatedArity=baselineArity;
            List<ArgumentPlan> out=new ArrayList<>();
            for(SQLite3_PST_ParameterContractRegistry.ParameterContract contract:
                    SQLite3_PST_ParameterContractRegistry.resolve(fold)) {
                String key=fold.paramPlaceholders.get(contract.argument);
                out.add(new ArgumentPlan(contract,fold.paramMap.get(key)));
            }
            arguments=Collections.unmodifiableList(out);
            changedArguments=Collections.emptySet();
            observation=SQLite3_PST_ParameterFolder.isDirectTargetOutput(fold.originalSQL)
                    ?SQLite3_PST_FPSMRegistry.ObservationMode.DIRECT_VALUE
                    :SQLite3_PST_FPSMRegistry.ObservationMode.ORIGINAL_CONTEXT;
            evidence="function metadata and active parameter contracts; conservative synthesized plan";
        }
        public static ContractPlan conservative(ParameterFoldResult fold) {
            if(fold==null)return null;
            List<SQLite3_PST_ParameterContractRegistry.ParameterContract> contracts=
                    SQLite3_PST_ParameterContractRegistry.resolve(fold);
            if(contracts.isEmpty())return null;
            // A parameter whose semantics are not documented must not delegate a rewrite to the
            // generic planner: the result would be unjudgeable.
            for(SQLite3_PST_ParameterContractRegistry.ParameterContract contract:contracts)
                if(!contract.documented)return null;
            return new ContractPlan(fold);
        }
        /** Enforce the literal-only signature requirement; relational preconditions remain
         * guaranteed by registered constructors, not inferred from arbitrary native SQL. */
        public String validationFailure() {
            if(baselineArity==0 || mutatedArity==0)return "missing-target-arguments";
            for(ArgumentPlan argument:arguments) {
                if(argument.parameter.constraints.contains(SQLite3_PST_FPSMRegistry.ParameterConstraint.LITERAL_ONLY)
                        && !argument.mutatedExpression.equals("<absent>")) {
                    String e=stripParens(argument.mutatedExpression.trim());
                    if(!NUMERIC.matcher(e).matches())return "literal-only-arg"+argument.index;
                    double value=Double.parseDouble(e);
                    if(!Double.isFinite(value)||value<0||value>1)return "probability-domain";
                }
            }
            return null;
        }
        @Override public String toString(){return caseId+"; signature="+baselineArity+"->"+mutatedFunction+"/"+mutatedArity+"; structure="+structure+"; changedArgs="+changedArguments+"; observation="+observation+"; "+arguments+"; evidence="+evidence;}
    }

    /** A constructed baseline is compared only to its own mutation. */
    public static final class SemanticPair {
        public final SQLite3_PST_FPSMRegistry.SemanticRule rule;
        public final String originalSQL, baselineSQL, mutatedSQL, source;
        public final int targetColumn;
        public final ContractPlan contractPlan;
        public final boolean preservesOriginalStructure;
        private SemanticPair(SQLite3_PST_FPSMRegistry.SemanticRule r, String original,
                String a, String b, String provenance) {
            rule=r; originalSQL=original; baselineSQL=a; mutatedSQL=b; source=provenance;
            contractPlan=new ContractPlan(r,a,b,provenance);
            targetColumn=SQLite3_PST_ParameterFolder.targetProjection(a);
            preservesOriginalStructure=provenance.startsWith("original query;");
        }
    }
    private final Map<String, Long> semanticStats = new LinkedHashMap<>();
    public Map<String, Long> semanticStatistics() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(semanticStats));
    }
    public void semanticRecord(String key) { semanticStats.merge(key,1L,Long::sum); }

    /** Sorted slice of semantic counters, so a dump can attribute why a rule never fires. */
    public String filter(String prefix,String suffix,int limit) {
        List<String> rows=new ArrayList<>();
        for(Map.Entry<String,Long> entry:semanticStats.entrySet()) {
            String key=entry.getKey();
            if(key.startsWith(prefix)&&key.endsWith(suffix))rows.add(key+":"+entry.getValue());
        }
        rows.sort((a,b)->{
            long x=Long.parseLong(a.substring(a.lastIndexOf(':')+1));
            long y=Long.parseLong(b.substring(b.lastIndexOf(':')+1));
            return x!=y?Long.compare(y,x):a.compareTo(b);
        });
        return new ArrayList<>(rows.subList(0,Math.min(limit,rows.size()))).toString();
    }


    /*
     * Rules admitted to the default discovery path must transform the function call that is
     * already present in the SQLancer query.  They may not instantiate the registry's controlled
     * baseline template first.  The older constructors remain available behind the explicit
     * pst.sqlite.constructedSemanticMode switch for experiments, but are not PST's default path.
     */
    private static final Set<String> IN_PLACE_RULES=Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList("P001","P003","P005","P006","P007","P008","P009","P010","P011","P012","P013","P015","P016","P017","P018","P019","P020","P021","P022","P023","P024",
                    "P025","P026","P027","P028","P029","P030","P031","P032","P033","P035","P036","P045","P051","P052","P060","P061","P072","P152","P153","P154","P155","P156","P157","P158","P159","P160","P161","P162","P163",
                    "P201","P204","P205","P206","P207","P208","P209","P210",
                    "P067","P135","P136","P138","P139",
                    "P199","P202","P203",
                    "P211","P212","P213","P214","P215","P216","P217","P218","P219","P220","P221","P222","P223","P224","P225","P226","P227","P228","P229","P230","P231",
                    "P232","P233","P234","P235","P236","P237","P238","P239","P240","P241","P242","P243","P244","P245","P246","P247",
                    "P039","P040","P046","P047","P048","P050","P055","P062",
                    "P075","P078","P081","P082","P083","P084","P085","P086","P087",
                    "P123","P124","P126","P141","P142","P143","P144",
                    "P165","P167","P170","P172","P175","P176","P183","P195")));
    private static final boolean CONSTRUCTED_SEMANTIC_MODE=Boolean.parseBoolean(
            System.getProperty("pst.sqlite.constructedSemanticMode","false"));

    static boolean isInPlaceRule(SQLite3_PST_FPSMRegistry.SemanticRule rule) {
        return rule!=null&&IN_PLACE_RULES.contains(rule.caseId);
    }

    static boolean supportsInPlaceSignature(SQLite3_PST_FPSMRegistry.SemanticRule rule,int arity) {
        if(!isInPlaceRule(rule))return false;
        switch(rule.caseId) {
        case "P001":return arity==2;
        case "P003":return arity>=2;
        case "P005":case "P152":return arity==3;
        case "P006":case "P007":case "P008":
        case "P153":case "P154":case "P155":return arity>=4;
        case "P009":return arity>=1;
        case "P010":case "P011":return arity>=2;
        case "P012":case "P156":return arity>=2;
        case "P013":return arity==2;
        case "P015":case "P201":return arity==1;
        case "P018":case "P157":case "P158":return arity==2;
        case "P019":return arity==2;
        case "P020":return arity==3;
        case "P159":return arity==3;
        case "P160":return arity>=3;
        case "P161":return arity==1;
        case "P021":case "P022":return arity==3;
        case "P023":return arity>=3;
        case "P024":return arity>=3;
        case "P204":return arity>=1;
        case "P205":case "P206":case "P207":case "P208":case "P211":case "P212":
        case "P213":case "P214":case "P215":return arity==1;
        case "P209":case "P210":return arity==1;
        case "P216":case "P217":case "P218":return arity==2;
        case "P025":return arity==1;
        case "P026":case "P072":return arity==2;
        case "P036":case "P163":return arity>=2;
        case "P045":return arity==2;
        case "P035":return arity==1||arity==2;
        case "P051":case "P052":case "P060":return arity==1;
        case "P061":case "P222":case "P223":case "P224":return arity==1;
        case "P067":return arity==1;
        case "P135":case "P136":case "P138":case "P139":return arity==3;
        case "P199":case "P202":case "P203":case "P230":case "P231":return arity==1;
        case "P032":return arity==1||arity==2;
        case "P220":case "P221":return arity==2;
        case "P039":case "P165":return arity>=3&&arity%2==1;
        case "P040":case "P167":case "P175":return arity>=2;
        case "P047":case "P048":case "P170":case "P172":return arity>=3&&arity%2==1;
        case "P050":case "P176":return arity>=2;
        case "P055":case "P183":case "P219":case "P226":return arity==2;
        case "P062":case "P225":return arity>=1;
        case "P075":case "P078":case "P081":case "P082":case "P083":case "P084":
        case "P085":case "P086":case "P087":case "P046":case "P195":return arity==1;
        case "P123":case "P124":case "P126":case "P141":case "P142":case "P227":
        case "P228":case "P229":case "P236":case "P237":return arity>=1;
        case "P143":case "P238":case "P239":case "P243":case "P244":case "P245":return arity==2;
        case "P246":case "P247":return arity>=2;
        case "P144":return arity==1;
        case "P232":case "P233":return arity>=0;
        case "P234":case "P235":return arity>=2&&arity%2==0;
        case "P240":return arity==1||arity==2;
        case "P241":return arity==1;
        case "P242":return arity==2;
        default:return arity==1;
        }
    }

    private SemanticPair constructInPlacePair(ParameterFoldResult fold,
            SQLite3_PST_FPSMRegistry.SemanticRule rule) {
        if(!isInPlaceRule(rule)||fold.kind!=rule.kind) {
            semanticRecord("in-place/reject/"+rule.caseId+"/not-in-place-or-kind"); return null;
        }
        if(UNSAFE.matcher(SQLite3_PST_ParameterFolder.maskSQL(fold.originalSQL)).find()) {
            semanticRecord("in-place/reject/"+rule.caseId+"/unsafe-mask"); return null;
        }
        List<String> args=new ArrayList<>(fold.paramMap.values());
        if(args.isEmpty()) { semanticRecord("in-place/reject/"+rule.caseId+"/no-args"); return null; }
        // The in-place constructors below model only the signatures registered for their rule.
        // Without this gate a unary rule is applied to calls that carry extra literal arguments
        // (DATE(x,'unixepoch'), JSON_TYPE(doc,'$.a'), ...).  There the literal changes how the
        // first argument is parsed, so the rewrite is no longer semantics-preserving.
        if(!supportsInPlaceSignature(rule,args.size())) {
            semanticRecord("in-place/reject/"+rule.caseId+"/signature-arity-"+args.size()); return null;
        }
        String name=fold.funcName;
        String mutatedCall=null,mode="ARGUMENT_REWRITE";
        switch(rule.caseId) {
        case "P001": { // IFNULL evaluates arg1 only when arg0 is NULL.
            if(args.size()!=2)return null;
            String selected=args.get(0),fallback=args.get(1);
            String free=unconsumedAst("'pst_ifnull_free'",1,"IFNULL");
            args.set(1,"(CASE WHEN ("+selected+") IS NOT NULL THEN ("+free+") ELSE ("+fallback+") END)");
            break;
        }
        case "P003": { // COALESCE consumes argument i only when every preceding argument is NULL.
            if(args.size()<2)return null;
            for(int i=1;i<args.size();i++) {
                StringBuilder earlierSelected=new StringBuilder();
                for(int j=0;j<i;j++) {
                    if(j>0)earlierSelected.append(" OR ");
                    earlierSelected.append('(').append(args.get(j)).append(") IS NOT NULL");
                }
                String original=args.get(i);
                String free=unconsumedAst("'pst_coalesce_free_"+i+"'",i,"COALESCE");
                args.set(i,"(CASE WHEN "+earlierSelected+" THEN ("+free+") ELSE ("+original+") END)");
            }
            break;
        }
        case "P005":case "P152": { // Three-argument IIF/IF: each value arm retains itself when selected.
            if(args.size()!=3)return null;
            String condition=args.get(0),whenTrue=args.get(1),whenFalse=args.get(2);
            String freeTrue=unconsumedAst("'pst_true_free'",1,name+"_TRUE");
            String freeFalse=unconsumedAst("'pst_false_free'",2,name+"_FALSE");
            args.set(1,"(CASE WHEN ("+condition+") THEN ("+whenTrue+") ELSE ("+freeTrue+") END)");
            args.set(2,"(CASE WHEN ("+condition+") THEN ("+freeFalse+") ELSE ("+whenFalse+") END)");
            break;
        }
        case "P006":case "P007":case "P008":
        case "P153":case "P154":case "P155": {
            /*
             * Variadic IIF/IF consists of (condition,value) pairs and, for odd arity,
             * one final default value.  A value is consumed only when all earlier
             * conditions are not true and its own condition is true.  Keep that value
             * on the consumed path and place a freely generated AST only on the path
             * which the outer function cannot evaluate.  This is derived from the
             * actual argument list; the five-argument registry examples are not used.
             */
            if(args.size()<4)return null;
            int pairedEnd=(args.size()%2==0)?args.size():args.size()-1;
            List<String> originalArgs=new ArrayList<>(args);
            StringBuilder earlierNotTrue=new StringBuilder("1");
            for(int conditionIndex=0;conditionIndex<pairedEnd;conditionIndex+=2) {
                int valueIndex=conditionIndex+1;
                String condition=originalArgs.get(conditionIndex);
                String value=originalArgs.get(valueIndex);
                String selected="("+earlierNotTrue+") AND ("+condition+")";
                String free=unconsumedAst("'pst_variadic_free_"+valueIndex+"'",valueIndex,
                        name+"_PAIR_"+valueIndex);
                args.set(valueIndex,"(CASE WHEN "+selected+" THEN ("+value+") ELSE ("+free+") END)");
                earlierNotTrue.append(" AND NOT COALESCE((").append(condition).append("),0)");
            }
            if(args.size()%2==1) {
                int defaultIndex=args.size()-1;
                String value=originalArgs.get(defaultIndex);
                String free=unconsumedAst("'pst_variadic_default_free'",defaultIndex,name+"_DEFAULT");
                args.set(defaultIndex,"(CASE WHEN "+earlierNotTrue+" THEN ("+value+") ELSE ("+free+") END)");
            }
            break;
        }
        case "P009": { // CONCAT interprets every NULL argument as an empty string.
            for(int i=0;i<args.size();i++)args.set(i,"COALESCE(("+args.get(i)+"),'')");
            break;
        }
        case "P010": { // CONCAT_WS skips NULL content arguments but not empty strings.
            if(args.size()<2)return null;
            for(int i=1;i<args.size();i++) {
                String original=args.get(i);
                String nullAst=unconsumedAst("'pst_concat_ws_null_"+i+"'",i,"CONCAT_WS_NULL");
                args.set(i,"(CASE WHEN ("+original+") IS NULL THEN NULLIF(("+nullAst+"),("+nullAst
                        +")) ELSE ("+original+") END)");
            }
            break;
        }
        case "P011": { // A NULL separator forces NULL regardless of the evaluated content values.
            if(args.size()<2)return null;
            String separator=args.get(0);
            for(int i=1;i<args.size();i++) {
                String original=args.get(i);
                String free=unconsumedAst("'pst_null_separator_free_"+i+"'",i,"CONCAT_WS_SEPARATOR");
                args.set(i,"(CASE WHEN ("+separator+") IS NULL THEN ("+free+") ELSE ("+original+") END)");
            }
            break;
        }
        case "P012":case "P156": { // Multi-argument scalar MIN/MAX returns NULL if any argument is NULL.
            if(args.size()<2)return null;
            List<String> originalArgs=new ArrayList<>(args);
            for(int i=0;i<args.size();i++) {
                // A bare column can carry a schema-declared COLLATE.  Wrapping it in a CASE makes
                // the comparison use BINARY and silently changes which argument wins the tie.
                if(isBareColumnRef(originalArgs.get(i)))continue;
                StringBuilder otherNull=new StringBuilder();
                for(int j=0;j<originalArgs.size();j++)if(j!=i) {
                    if(otherNull.length()>0)otherNull.append(" OR ");
                    otherNull.append('(').append(originalArgs.get(j)).append(") IS NULL");
                }
                String free=unconsumedAst("0",i,name+"_NULL_DOMINATES");
                // Every original NULL remains NULL, including when several arguments
                // are rewritten together. Other arguments may change only behind it.
                args.set(i,"(CASE WHEN ("+originalArgs.get(i)+") IS NULL THEN NULL WHEN "
                        +otherNull+" THEN ("+free+") ELSE ("+originalArgs.get(i)+") END)");
            }
            break;
        }
        case "P013": { // NULLIF(NULL,Y) is NULL for every safely evaluated Y.
            if(args.size()!=2)return null;
            String first=args.get(0),second=args.get(1);
            String free=unconsumedAst("'pst_nullif_free'",1,"NULLIF_NULL_FIRST");
            args.set(1,"(CASE WHEN ("+first+") IS NULL THEN ("+free+") ELSE ("+second+") END)");
            break;
        }
        case "P015": { // UNICODE observes only the first character of a non-empty TEXT value.
            if(args.size()!=1)return null;
            String e=args.get(0);
            args.set(0,"(SELECT CASE WHEN typeof(__pst_unicode.v)='text' "
                    +"AND length(__pst_unicode.v)>0 THEN substr(__pst_unicode.v,1,1)||'pst_tail' "
                    +"ELSE __pst_unicode.v END FROM (SELECT ("+e+") AS v) AS __pst_unicode)");
            break;
        }
        case "P016": {
            String e=args.get(0);
            args.set(0,"(SELECT CASE WHEN __pst_once.v IS NULL THEN NULL "
                    +"ELSE ZEROBLOB(LENGTH(__pst_once.v)) END FROM (SELECT ("+e+") AS v) AS __pst_once)");
            break;
        }
        case "P017": {
            String e=args.get(0);
            args.set(0,"(SELECT CASE WHEN __pst_once.v IS NULL THEN NULL "
                    +"ELSE ZEROBLOB(OCTET_LENGTH(__pst_once.v)) END FROM (SELECT ("+e+") AS v) AS __pst_once)");
            break;
        }
        case "P018": { // Extend TRIM's character set only with a character absent at both surviving boundaries.
            if(args.size()!=2)return null;
            String source=args.get(0),characters=args.get(1),z="char(90)";
            String trimmed="TRIM(("+source+"),("+characters+"))";
            args.set(1,"(CASE WHEN typeof("+characters+")='text'"
                    +" AND instr(substr("+trimmed+",1,1),"+z+")=0"
                    +" AND instr(substr("+trimmed+",-1,1),"+z+")=0"
                    +" THEN ("+characters+")||"+z+" ELSE ("+characters+") END)");
            break;
        }
        case "P157":case "P158": { // Directional trim observes only its corresponding surviving boundary.
            if(args.size()!=2)return null;
            String source=args.get(0),characters=args.get(1),z="char(90)";
            String trimmed=name+"(("+source+"),("+characters+"))";
            String boundary=rule.caseId.equals("P157")
                    ?"instr(substr("+trimmed+",1,1),"+z+")=0"
                    :"instr(substr("+trimmed+",-1,1),"+z+")=0";
            args.set(1,"(CASE WHEN typeof("+characters+")='text' AND "+boundary
                    +" THEN ("+characters+")||"+z+" ELSE ("+characters+") END)");
            break;
        }
        case "P019": { // Once a first TEXT match exists, appending a suffix cannot move that match.
            if(args.size()!=2)return null;
            String source=args.get(0),needle=args.get(1);
            args.set(0,"(CASE WHEN typeof("+source+")='text' AND typeof("+needle+")='text'"
                    +" AND instr(("+source+"),("+needle+"))>0"
                    +" THEN ("+source+")||'pst_unconsumed_tail' ELSE ("+source+") END)");
            break;
        }
        case "P020":case "P159": { // Append only beyond a positive, finite TEXT slice that already ends in the source.
            if(args.size()!=3)return null;
            String source=args.get(0),start=args.get(1),length=args.get(2);
            String s="CAST(("+start+") AS INTEGER)",n="CAST(("+length+") AS INTEGER)";
            args.set(0,"(CASE WHEN typeof("+source+")='text' AND instr(("+source+"),char(0))=0"
                    +" AND ("+start+") IS NOT NULL AND ("+length+") IS NOT NULL"
                    +" AND "+s+">=1 AND "+n+">=0"
                    +" AND "+s+"<=length("+source+")+1"
                    +" AND "+n+"<=length("+source+")-"+s+"+1"
                    +" THEN ("+source+")||'pst_unconsumed_tail' ELSE ("+source+") END)");
            break;
        }
        case "P021": { // The replacement value is irrelevant on rows where the needle is absent.
            if(args.size()!=3)return null;
            String source=args.get(0),needle=args.get(1),replacement=args.get(2);
            args.set(2,"(CASE WHEN instr(("+source+"),("+needle+"))=0 AND ("+replacement+") IS NOT NULL"
                    +" THEN 'pst_unused_replacement' ELSE ("+replacement+") END)");
            break;
        }
        case "P022": // With an empty search string SQLite returns the input unchanged.
            if(args.size()!=3) { semanticRecord("in-place/reject/P022/arity-"+args.size()); return null; }
            if(!args.get(1).trim().matches("\\(*\\s*''\\s*\\)*")) {
                debugInPlaceArgs("P022",args); semanticRecord("in-place/reject/P022/needle-not-empty-literal"); return null;
            }
            args.set(2,"(CASE WHEN ("+args.get(2)+") IS NULL THEN NULL ELSE 'pst_unused_replacement' END)");break;
        case "P023": { // A literal %s format consumes exactly one value argument.
            if(args.size()<3||!stripParens(args.get(0)).trim().matches("'(?i:%s)'"))return null;
            // Extra arguments are still evaluated by SQLite. Only replace inert literals so that
            // error behaviour and evaluation effects cannot disappear.
            for(int i=2;i<args.size();i++) {
                String extra=stripParens(args.get(i)).trim();
                if(!extra.matches("(?is)(?:NULL|[-+]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:e[-+]?\\d+)?|X'[0-9a-f]*'|'(?:(?:'')|[^'])*')"))
                    return null;
                args.set(i,"'pst_unused_format_argument_"+i+"'");
            }
            break;
        }
        case "P160": { // FORMAT is SQLite's alias of PRINTF; retain its own function identity.
            if(args.size()<3||!stripParens(args.get(0)).trim().matches("'(?i:%s)'"))return null;
            for(int i=2;i<args.size();i++) {
                String extra=stripParens(args.get(i)).trim();
                if(!extra.matches("(?is)(?:NULL|[-+]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:e[-+]?\\d+)?|X'[0-9a-f]*'|'(?:(?:'')|[^'])*')"))
                    return null;
                args.set(i,"'pst_unused_format_argument_"+i+"'");
            }
            break;
        }
        case "P024": { // With one non-NULL content item, CONCAT_WS never observes its separator value.
            if(args.size()<3) { semanticRecord("in-place/reject/P024/arity-"+args.size()); return null; }
            // Every content item after the first one has to be a literal NULL: with two non-NULL
            // items the separator would become observable again.
            for(int i=2;i<args.size();i++) {
                if(!stripParens(args.get(i)).trim().equalsIgnoreCase("NULL")) {
                    debugInPlaceArgs("P024",args); semanticRecord("in-place/reject/P024/second-item-not-null"); return null;
                }
            }
            String separator=stripParens(args.get(0)).trim();
            if(!separator.matches("'(?:(?:'')|[^'])*'")) {
                semanticRecord("in-place/reject/P024/separator-not-literal"); return null;
            }
            args.set(0,"'pst_separator_unused'");
            break;
        }
        case "P025": // Hexadecimal digits are case-insensitive to UNHEX.
            // Only the one-argument form: the registered scenario lowercases the output of HEX,
            // i.e. an already valid hex string.  With a second argument the ignore-character
            // set is matched case-sensitively, so LOWER(arg0) can drop characters that the
            // ignore set used to absorb (I- with ignore set I- decodes, i- with I- does not).
            if(args.size()!=1)return null;
            args.set(0,"LOWER("+args.get(0)+")");break;
        case "P026": { // Change the ignore character only when neither character occurs in X.
            if(args.size()!=2)return null;
            String input=args.get(0),ignored=args.get(1),candidate="':'";
            args.set(1,"(CASE WHEN typeof("+ignored+")='text' AND length("+ignored+")=1"
                    +" AND instr(CAST(("+input+") AS TEXT),("+ignored+"))=0"
                    +" AND instr(CAST(("+input+") AS TEXT),"+candidate+")=0"
                    +" THEN "+candidate+" ELSE ("+ignored+") END)");
            break;
        }
        case "P072": { // With a NULL hexadecimal input, the ignore parameter cannot affect the result.
            if(args.size()!=2)return null;
            String input=args.get(0),ignored=args.get(1);
            args.set(1,"(CASE WHEN ("+input+") IS NULL THEN ':' ELSE ("+ignored+") END)");
            break;
        }
        case "P036":case "P163": { // Scalar MIN/MAX is commutative in value.  Only a positional
            // swap is licensed: the old CASE reconstruction re-evaluated both operands inside a
            // different comparison context, which dropped column collations and produced reports
            // like MIN(x,QUOTE(y)) returning a QUOTE(NULL) text.
            if(args.size()<2)return null;
            String a=args.get(0),b=args.get(1);
            if(isBareColumnRef(a)||isBareColumnRef(b))return null; // schema COLLATE is invisible in SQL text
            if(SQLite3_PST_ParameterFolder.maskSQL(a+" "+b).toUpperCase(java.util.Locale.ROOT)
                    .contains(" COLLATE "))return null;
            args.set(0,b);
            args.set(1,a);
            break;
        }
        case "P045": { // LIKELIHOOD's second argument is an optimizer hint, not a result value.
            if(args.size()!=2)return null;
            String probability=stripParens(args.get(1)).trim();
            if(!probability.matches("(?:0(?:\\.\\d+)?|1(?:\\.0+)?)"))return null;
            double p;
            try { p=Double.parseDouble(probability); } catch(NumberFormatException ignored) { return null; }
            if(p<0.0||p>1.0)return null;
            args.set(1,p<0.5?"0.875":"0.125");
            break;
        }
        case "P035": { // JSON_VALID observes validity, not insignificant trailing whitespace.
            String doc=args.get(0);
            String valid="JSON_VALID("+String.join(", ",args)+")";
            args.set(0,"(CASE WHEN typeof("+doc+")='text' AND "+valid+"=1"
                    +" THEN ("+doc+")||' ' ELSE ("+doc+") END)");
            break;
        }
        case "P051": { // Root JSON_TYPE observes only the JSON value category.
            if(args.size()!=1)return null; // a path argument would be re-evaluated on the replacement
            String doc=args.get(0),type="JSON_TYPE("+doc+")";
            args.set(0,"(CASE "+type
                    +" WHEN 'integer' THEN '0' WHEN 'real' THEN '0.0' WHEN 'text' THEN '\"pst\"'"
                    +" WHEN 'object' THEN '{}' WHEN 'array' THEN '[]' WHEN 'true' THEN 'true'"
                    +" WHEN 'false' THEN 'false' WHEN 'null' THEN 'null' ELSE ("+doc+") END)");
            break;
        }
        case "P052": { // Root JSON_ARRAY_LENGTH is zero for every valid non-array and empty array.
            if(args.size()!=1)return null;
            String doc=args.get(0);
            args.set(0,"(CASE WHEN typeof("+doc+")='text' AND JSON_VALID("+doc+")=1"
                    +" AND JSON_ARRAY_LENGTH("+doc+")=0 THEN 'null' ELSE ("+doc+") END)");
            break;
        }
        case "P060": { // A valid document has error position zero after trailing whitespace too.
            if(args.size()!=1)return null;
            String doc=args.get(0);
            args.set(0,"(CASE WHEN typeof("+doc+")='text' AND JSON_ERROR_POSITION("+doc+")=0"
                    +" THEN ("+doc+")||' ' ELSE ("+doc+") END)");
            break;
        }
        case "P061": { // DATE consumes the date while ignoring an in-day time suffix.
            // Only a one-argument call qualifies: 'unixepoch'/'julianday'/'auto'/'subsec' or a
            // timezone conversion changes how the first argument is parsed, so re-feeding the
            // formatted result back into DATE would return NULL instead of the same date.
            if(args.size()!=1)return null;
            String value=args.get(0);
            args.set(0,"(CASE WHEN DATE("+value+") IS NOT NULL THEN DATE("+value+")||' 12:34:56'"
                    +" ELSE ("+value+") END)");
            break;
        }
        case "P222": { // DATETIME is idempotent on its successful normalized result.
            if(args.size()!=1)return null; // modifier arguments change the parse of arg0
            String value=args.get(0);
            args.set(0,"(CASE WHEN DATETIME("+value+") IS NOT NULL THEN DATETIME("+value+")"
                    +" ELSE ("+value+") END)");
            break;
        }
        case "P223": { // A successful JULIANDAY result is itself the same Julian-day input.
            if(args.size()!=1)return null;
            String value=args.get(0);
            args.set(0,"(CASE WHEN JULIANDAY("+value+") IS NOT NULL THEN JULIANDAY("+value+")"
                    +" ELSE ("+value+") END)");
            break;
        }
        case "P224": { // TIME ignores the calendar date of a valid time value.
            if(args.size()!=1)return null; // 'localtime'/'utc' would convert the stamped value twice
            String value=args.get(0);
            args.set(0,"(CASE WHEN TIME("+value+") IS NOT NULL THEN '2000-01-01 '||TIME("+value+")"
                    +" ELSE ("+value+") END)");
            break;
        }
        case "P246": { // Scalar MIN is commutative in value, but on a numeric tie the winner keeps its
            // own storage class and that class follows argument order.  The swap is therefore taken
            // only when the two arguments cannot form a "numerically equal, different typeof" pair;
            // on such a tie the original order is preserved, so the tie's type never changes.
            if(args.size()<2)return null;
            String first=args.get(0);
            String second=args.get(1);
            if(!repeatableOperand(first)||!repeatableOperand(second))return null;
            String tie="(("+first+")=("+second+") AND typeof("+first+")<>typeof("+second+"))";
            args.set(0,"(CASE WHEN "+tie+" THEN ("+first+") ELSE ("+second+") END)");
            args.set(1,"(CASE WHEN "+tie+" THEN ("+second+") ELSE ("+first+") END)");
            break;
        }
        case "P247": { // Scalar MAX with three or more arguments: swap first and last only, under
            // the same tie guard as P246.
            if(args.size()<3)return null;
            int last=args.size()-1;
            String first=args.get(0);
            String lastArg=args.get(last);
            if(!repeatableOperand(first)||!repeatableOperand(lastArg))return null;
            String tie="(("+first+")=("+lastArg+") AND typeof("+first+")<>typeof("+lastArg+"))";
            args.set(0,"(CASE WHEN "+tie+" THEN ("+first+") ELSE ("+lastArg+") END)");
            args.set(last,"(CASE WHEN "+tie+" THEN ("+lastArg+") ELSE ("+first+") END)");
            break;
        }
        case "P067": { // COUNT observes only whether its argument is NULL on each input row.
            String value=args.get(0);
            args.set(0,"(CASE WHEN ("+value+") IS NULL THEN NULL ELSE 1 END)");
            break;
        }
        case "P135":case "P136":case "P138":case "P139": {
            // At offset zero LEAD/LAG always select the current row; default is unconsumed.
            if(args.size()!=3||!stripParens(args.get(1)).trim().matches("[+]?0(?:\\.0+)?"))return null;
            args.set(2,unconsumedAst("'pst_window_default_free'",2,name+"_OFFSET_ZERO"));
            break;
        }
        case "P199": { // HEX observes bytes; HEX->UNHEX reconstructs those exact bytes.
            // For TEXT input HEX returns a TEXT hex string and UNHEX returns a BLOB, which
            // changes the storage class that HEX's own result exposes.  Restrict to BLOBs.
            if(args.size()!=1)return null;
            String value=args.get(0);
            args.set(0,"(SELECT CASE WHEN typeof(__pst_hex.v)='blob' THEN UNHEX(HEX(__pst_hex.v))"
                    +" ELSE __pst_hex.v END FROM (SELECT ("+value+") AS v) AS __pst_hex)");
            break;
        }
        case "P202": { // QUOTE(TEXT) stops at the first embedded NUL byte.
            String value=args.get(0);
            args.set(0,"(CASE WHEN typeof("+value+")='text' AND instr(("+value+"),char(0))>0"
                    +" THEN ("+value+")||'pst_unobserved_tail' ELSE ("+value+") END)");
            break;
        }
        case "P203": { // ZEROBLOB truncates a bounded non-negative REAL length to INTEGER.
            String value=args.get(0);
            args.set(0,"(CASE WHEN typeof("+value+")='integer' AND ("+value+") BETWEEN 0 AND 1048576"
                    +" THEN ("+value+")+0.75 ELSE ("+value+") END)");
            break;
        }
        case "P230": // JSON normalization is idempotent.
            args.set(0,"JSON("+args.get(0)+")");break;
        case "P231": // JSONB normalization is idempotent for the current implementation.
            args.set(0,"JSONB("+args.get(0)+")");break;
        case "P027": { // ABS is even; retain the minimum integer to preserve its error state.
            String e=args.get(0);
            args.set(0,"(SELECT CASE typeof(__pst_abs.v) WHEN 'integer' THEN CASE WHEN __pst_abs.v="
                    +"-9223372036854775808 THEN __pst_abs.v ELSE -__pst_abs.v END "
                    +"WHEN 'real' THEN -__pst_abs.v ELSE __pst_abs.v END "
                    +"FROM (SELECT ("+e+") AS v) AS __pst_abs)");
            break;
        }
        case "P028": { // Multiplication by a positive constant preserves the numeric sign bucket.
            String e=args.get(0);
            args.set(0,"(SELECT CASE WHEN typeof(__pst_sign.v) IN ('integer','real') "
                    +"THEN __pst_sign.v*2 ELSE __pst_sign.v END "
                    +"FROM (SELECT ("+e+") AS v) AS __pst_sign)");
            break;
        }
        case "P029":args.set(0,"CEIL("+args.get(0)+")");break;
        case "P161":args.set(0,"CEILING("+args.get(0)+")");break;
        case "P030":args.set(0,"FLOOR("+args.get(0)+")");break;
        case "P031":args.set(0,"TRUNC("+args.get(0)+")");break;
        case "P032": {
            String inner="ROUND("+String.join(", ",args)+")";
            args.set(0,inner);break;
        }
        case "P033":args.set(0,"LOWER("+args.get(0)+")");break;
        case "P162":args.set(0,"UPPER("+args.get(0)+")");break;
        case "P201": { // TYPEOF observes the storage class, not the represented value.
            if(args.size()!=1)return null;
            String e=args.get(0);
            args.set(0,"(SELECT CASE typeof(__pst_type.v) WHEN 'null' THEN NULL "
                    +"WHEN 'integer' THEN 0 WHEN 'real' THEN 0.0 WHEN 'text' THEN '' "
                    +"ELSE __pst_type.v END "
                    +"FROM (SELECT ("+e+") AS v) AS __pst_type)");
            break;
        }
        case "P204": // Capability probe establishes CHAR(NULL)==CHAR(0) for this connection.
            for(int i=0;i<args.size();i++)args.set(i,"COALESCE(("+args.get(i)+"),0)");
            break;
        case "P205":case "P207":case "P208": { // Outside [-1,1], both inputs remain invalid.
            // Compare directly instead of via abs(): abs(INT64_MIN) raises "integer overflow" and
            // made the rewrite itself fail.  Scale only where the product stays representable.
            if(args.size()!=1)return null;
            String e=args.get(0);
            args.set(0,"(SELECT CASE WHEN typeof(__pst_domain.v)='integer' "
                    +"AND (__pst_domain.v>1 OR __pst_domain.v<-1) "
                    +"AND __pst_domain.v BETWEEN -4611686018427387904 AND 4611686018427387903 "
                    +"THEN __pst_domain.v*2 "
                    +"WHEN typeof(__pst_domain.v)='real' "
                    +"AND (__pst_domain.v>1 OR __pst_domain.v<-1) "
                    +"AND __pst_domain.v<1.0e100 AND __pst_domain.v>-1.0e100 "
                    +"THEN __pst_domain.v*2 ELSE __pst_domain.v END "
                    +"FROM (SELECT ("+e+") AS v) AS __pst_domain)");
            break;
        }
        case "P206": { // ACOSH is undefined below one; keep the value below one after mutation.
            // v-1 would underflow at INT64_MIN, so that single integer is left untouched.
            if(args.size()!=1)return null;
            String e=args.get(0);
            args.set(0,"(SELECT CASE WHEN typeof(__pst_domain.v)='integer' "
                    +"AND __pst_domain.v<1 AND __pst_domain.v<>-9223372036854775808 "
                    +"THEN __pst_domain.v-1 "
                    +"WHEN typeof(__pst_domain.v)='real' "
                    +"AND __pst_domain.v<1 AND __pst_domain.v>-1.0e100 "
                    +"THEN __pst_domain.v-1 ELSE __pst_domain.v END "
                    +"FROM (SELECT ("+e+") AS v) AS __pst_domain)");
            break;
        }
        case "P211":case "P212":case "P213":case "P214": { // Logs remain undefined at <=0.
            if(args.size()!=1)return null;
            String e=args.get(0);
            args.set(0,"(SELECT CASE WHEN typeof(__pst_domain.v)='integer' "
                    +"AND __pst_domain.v<=0 AND __pst_domain.v<>-9223372036854775808 "
                    +"THEN __pst_domain.v-1 "
                    +"WHEN typeof(__pst_domain.v)='real' "
                    +"AND __pst_domain.v<=0 AND __pst_domain.v>-1.0e100 "
                    +"THEN __pst_domain.v-1 ELSE __pst_domain.v END "
                    +"FROM (SELECT ("+e+") AS v) AS __pst_domain)");
            break;
        }
        case "P215": { // SQRT remains undefined for bounded negative numeric inputs.
            if(args.size()!=1)return null;
            String e=args.get(0);
            args.set(0,"(SELECT CASE WHEN typeof(__pst_domain.v)='integer' "
                    +"AND __pst_domain.v<0 AND __pst_domain.v<>-9223372036854775808 "
                    +"THEN __pst_domain.v-1 "
                    +"WHEN typeof(__pst_domain.v)='real' "
                    +"AND __pst_domain.v<0 AND __pst_domain.v>-1.0e100 "
                    +"THEN __pst_domain.v-1 ELSE __pst_domain.v END "
                    +"FROM (SELECT ("+e+") AS v) AS __pst_domain)");
            break;
        }
        case "P209":case "P210": { // Preserve BLOB/TEXT coercion; negate only numeric storage classes.
            if(args.size()!=1)return null;
            String e=args.get(0);
            args.set(0,"(SELECT CASE WHEN typeof(__pst_even.v) IN ('integer','real') "
                    +"THEN -__pst_even.v ELSE __pst_even.v END "
                    +"FROM (SELECT ("+e+") AS v) AS __pst_even)");
            break;
        }
        case "P216": { // For a non-zero non-minimum INTEGER divisor, MOD ignores its sign.
            if(args.size()!=2)return null;
            String divisor=args.get(1);
            args.set(1,"(SELECT CASE WHEN typeof(__pst_mod.v)='integer' AND __pst_mod.v<>0 "
                    +"AND __pst_mod.v<>-9223372036854775808 THEN -__pst_mod.v ELSE __pst_mod.v END "
                    +"FROM (SELECT ("+divisor+") AS v) AS __pst_mod)");
            break;
        }
        case "P217":case "P218": { // A syntactic zero exponent makes a safe numeric base immaterial.
            if(args.size()!=2) { semanticRecord("in-place/reject/"+rule.caseId+"/arity-"+args.size()); return null; }
            String exponent=stripParens(args.get(1)).trim();
            if(!exponent.matches("[+]?0(?:\\.0+)?")) {
                debugInPlaceArgs(rule.caseId,args); semanticRecord("in-place/reject/"+rule.caseId+"/exponent-not-literal-zero"); return null;
            }
            String base=args.get(0);
            args.set(0,"(SELECT CASE WHEN typeof(__pst_pow.v)='integer' "
                    +"AND __pst_pow.v<1.0e100 AND __pst_pow.v>-1.0e100 "
                    +"AND __pst_pow.v<>9223372036854775807 THEN __pst_pow.v+1 "
                    +"WHEN typeof(__pst_pow.v)='real' "
                    +"AND __pst_pow.v<1.0e100 AND __pst_pow.v>-1.0e100 "
                    +"THEN __pst_pow.v+1 ELSE __pst_pow.v END "
                    +"FROM (SELECT ("+base+") AS v) AS __pst_pow)");
            break;
        }
        case "P220": // Without ESCAPE, adjacent LIKE '%' wildcards are language-equivalent.
            if(args.size()!=2)return null;
            args.set(0,"REPLACE(("+args.get(0)+"),'%','%%')");break;
        case "P221": { // Avoid bracket classes, where '*' is a literal rather than a wildcard.
            if(args.size()!=2)return null;
            String pattern=stripParens(args.get(0)).trim();
            if(!pattern.matches("'(?:(?:'')|[^'])*'")||pattern.contains("["))return null;
            args.set(0,"REPLACE(("+args.get(0)+"),'*','**')");break;
        }
        case "P075":case "P078":case "P081":case "P082":case "P083":case "P084":
        case "P085":case "P086":case "P087":case "P046":case "P195":
        case "P123":case "P141":case "P142":case "P227":case "P228":case "P229":
        case "P241": { // Function-specific NULL interpretation; non-NULL storage values are untouched.
            args.set(0,semanticNullAlternative(args.get(0),0,name,fold));
            break;
        }
        case "P219":case "P226": { // Either NULL argument determines a NULL result.
            if(args.size()!=2)return null;
            args.set(0,semanticNullAlternative(args.get(0),0,name,fold));
            args.set(1,semanticNullAlternative(args.get(1),1,name,fold));
            break;
        }
        case "P062":case "P225": { // NULL time-values/modifiers dominate SQLite date/time functions.
            for(int i=0;i<args.size();i++)
                args.set(i,semanticNullAlternative(args.get(i),i,name,fold));
            break;
        }
        case "P124":case "P126": { // GROUP_CONCAT/STRING_AGG skip NULL value rows; separator is preserved.
            args.set(0,semanticNullAlternative(args.get(0),0,name+"_VALUE",fold));
            break;
        }
        case "P143": { // Preserve the selected value's exact NULL state; position remains unchanged.
            if(args.size()!=2)return null;
            args.set(0,semanticNullAlternative(args.get(0),0,name+"_VALUE",fold));
            break;
        }
        case "P144": { // NTILE truncates a positive INTEGER bucket count before distributing rows.
            String e=args.get(0);
            args.set(0,"(CASE WHEN typeof("+e+")='integer' AND ("+e+") BETWEEN 1 AND 1000000"
                    +" THEN ("+e+")+0.25 ELSE ("+e+") END)");
            break;
        }
        case "P039":case "P165": { // A NULL document dominates every JSON_SET edit pair.
            args.set(0,semanticNullAlternative(args.get(0),0,name+"_DOCUMENT",fold));
            break;
        }
        case "P040":case "P050":case "P055":case "P167":case "P175":case "P176":
        case "P183":case "P240":case "P242": { // NULL document propagation is operation-specific.
            args.set(0,semanticNullAlternative(args.get(0),0,name+"_DOCUMENT",fold));
            break;
        }
        case "P047":case "P170": { // INSERT does not consume the value when the path already exists.
            if(args.size()!=3) {
                args.set(0,semanticNullAlternative(args.get(0),0,name+"_DOCUMENT",fold));
                break;
            }
            String doc=args.get(0),path=args.get(1),value=args.get(2);
            String free=unconsumedAst("'pst_json_insert_free'",2,name+"_EXISTING_PATH");
            args.set(2,"(CASE WHEN JSON_TYPE(("+doc+"),("+path+")) IS NOT NULL THEN ("+free+")"
                    +" ELSE ("+value+") END)");
            break;
        }
        case "P048":case "P172": { // REPLACE ignores the value when the path is absent.
            if(args.size()!=3) {
                args.set(0,semanticNullAlternative(args.get(0),0,name+"_DOCUMENT",fold));
                break;
            }
            String doc=args.get(0),path=args.get(1),value=args.get(2);
            String free=unconsumedAst("'pst_json_replace_free'",2,name+"_MISSING_PATH");
            args.set(2,"(CASE WHEN JSON_TYPE(("+doc+"),("+path+")) IS NULL THEN ("+free+")"
                    +" ELSE ("+value+") END)");
            break;
        }
        case "P232":case "P233": { // JSON array constructors interpret every SQL NULL as JSON null.
            for(int i=0;i<args.size();i++)args.set(i,semanticNullAlternative(args.get(i),i,name,fold));
            break;
        }
        case "P234":case "P235": { // Preserve keys; transform only value positions.
            for(int i=1;i<args.size();i+=2)
                args.set(i,semanticNullAlternative(args.get(i),i,name+"_VALUE",fold));
            break;
        }
        case "P236":case "P237": { // JSON array aggregates encode SQL NULL rows as JSON null.
            args.set(0,semanticNullAlternative(args.get(0),0,name+"_VALUE",fold));
            break;
        }
        case "P238":case "P239": { // Keep object keys exact; preserve the value's SQL NULL state.
            args.set(1,semanticNullAlternative(args.get(1),1,name+"_VALUE",fold));
            break;
        }
        case "P243":case "P244":case "P245": { // Percentile aggregates ignore NULL Y values; P is fixed.
            args.set(0,semanticNullAlternative(args.get(0),0,name+"_Y",fold));
            break;
        }
        default:return null;
        }
        String originalCall=fold.originalSQL.substring(fold.callStart,fold.callEnd);
        int open=originalCall.indexOf('(');
        if(open<0)return null;
        // The folded argument list carries only the call's arguments.  An aggregate may own a
        // trailing clause inside its parentheses (e.g. GROUP_CONCAT(x,'|' ORDER BY x)); re-joining
        // the arguments alone would silently drop that clause and turn an equivalent pair into a
        // re-ordered one.  The clause is therefore carried over verbatim.
        String tail=trailingCallClause(open,originalCall.lastIndexOf(')'),originalCall);
        mutatedCall=originalCall.substring(0,open+1)+String.join(", ",args)+tail+")";
        String mutated=fold.replaceCall(mutatedCall);
        if(!SQLite3_PST_ParameterFolder.meaningfulChange(fold.originalSQL,mutated))
            { semanticRecord("in-place/reject/"+rule.caseId+"/no-meaningful-change"); return null; }
        semanticRecord("in-place/"+mode+"/"+rule.caseId);
        semanticRecord("in-place/function/"+name);
        lastStatus=MutationStatus.APPLIED;
        return checkedPair(rule,fold.originalSQL,fold.originalSQL,mutated,
                "original query; mode="+mode+"; q-equals-p=true");
    }

    /**
     * Returns the aggregate's own trailing clause ({@code " ORDER BY ..."}) when the call carries
     * one at its own nesting level, or the empty string.  The folded argument list cannot carry it,
     * so it is re-attached when the call is rebuilt from its arguments.
     */
    private static String trailingCallClause(int open,int close,String call) {
        if(open<0||close<=open||close>call.length())return "";
        int depth=0;
        boolean inQuote=false;
        for(int i=open+1;i<close;i++) {
            char c=call.charAt(i);
            if(inQuote) {
                if(c=='\'') {
                    if(i+1<close&&call.charAt(i+1)=='\'')i++;
                    else inQuote=false;
                }
                continue;
            }
            if(c=='\'') { inQuote=true; continue; }
            if(c=='(') { depth++; continue; }
            if(c==')') { depth--; continue; }
            if(depth==0&&i+8<=close&&call.regionMatches(true,i,"order by",0,8)
                    &&(i==open+1||!Character.isLetterOrDigit(call.charAt(i-1)))) {
                return " "+call.substring(i,close).trim();
            }
        }
        return "";
    }

    private static String unconsumedAst(String fallback,int argument,String salt) {
        List<SQLite3_PST_AstComplexifier.Variant> variants=
                SQLite3_PST_AstComplexifier.generateUnconsumed(fallback,argument,salt);
        return variants.isEmpty()?fallback:variants.get(Math.floorMod(salt.hashCode()+argument,variants.size())).scalarExpression;
    }

    /**
     * Aggregates whose result order is observable through their own {@code ORDER BY}.  An anchor that
     * lives inside one of them may only receive a pure in-place substitution: the free NULL-state
     * witness below is normally an AST-shaped expression, and that extra shape lets SQLite re-plan the
     * ordering key, so an equivalent pair can differ in element order only.
     */
    private static final java.util.regex.Pattern ORDERED_AGGREGATE=
            java.util.regex.Pattern.compile("(?i)\\b(?:GROUP_CONCAT|STRING_AGG|JSON_GROUP_ARRAY|"
                    +"JSONB_GROUP_ARRAY|JSON_GROUP_OBJECT|JSONB_GROUP_OBJECT)\\s*(?:/\\*[^*]*\\*/\\s*)*\\(");
    private static final java.util.regex.Pattern INTERNAL_ORDER=
            java.util.regex.Pattern.compile("(?i)\\border\\s+by\\b");

    /** True when the anchor call of this fold sits inside an aggregate carrying its own ORDER BY. */
    private static boolean hasInternalOrderBy(ParameterFoldResult fold) {
        if(fold==null||fold.originalSQL==null||fold.callEnd<=fold.callStart)return false;
        String sql=fold.originalSQL;
        java.util.regex.Matcher matcher=ORDERED_AGGREGATE.matcher(sql);
        while(matcher.find()) {
            int open=sql.indexOf('(',matcher.start());
            if(open<0)continue;
            int close=SQLite3_PST_ParameterFolder.findMatchingParen(sql,open);
            if(close<0)continue;
            if(!INTERNAL_ORDER.matcher(sql.substring(open+1,close)).find())continue;
            if(fold.callStart<=close&&fold.callEnd>=open)return true;
        }
        return false;
    }

// [PST_F] 封存包里的 3 参重载无调用者，ecj 的 never-used 会阻断 mvn（已由 4 参版本取代）：    private static String semanticNullAlternative(String expression,int argument,String salt) {
// [PST_F] 封存包里的 3 参重载无调用者，ecj 的 never-used 会阻断 mvn（已由 4 参版本取代）：        return semanticNullAlternative(expression,argument,salt,null);
// [PST_F] 封存包里的 3 参重载无调用者，ecj 的 never-used 会阻断 mvn（已由 4 参版本取代）：    }

    private static String semanticNullAlternative(String expression,int argument,String salt,
            ParameterFoldResult fold) {
        // Inside an ordered aggregate the witness has to stay a bare literal; an AST-shaped
        // expression there is a second shape change on top of the parameter substitution.
        String free=hasInternalOrderBy(fold)?"'pst_null_state'"
                :unconsumedAst("'pst_null_state'",argument,salt+"_NULL");
        String guaranteedNull="(CASE WHEN ("+free+") IS NULL THEN NULL ELSE NULL END)";
        return "(CASE WHEN ("+expression+") IS NULL THEN "+guaranteedNull
                +" ELSE ("+expression+") END)";
    }

    /** Index by function/kind, then select a rule before constructing its SQL. */
    public SemanticPair generateSemanticPair(ParameterFoldResult fold) {
        return generateSemanticPair(fold,null);
    }

    /** Persistent feedback is optional for focused construction tests, but the production Oracle
     * always supplies it so strict-rule selection survives process restarts. */
    public SemanticPair generateSemanticPair(ParameterFoldResult fold,SQLite3_PST_PatentState feedback) {
        if (fold == null || fold.seed == null || fold.kind == null) return null;
        if (fold.seed.preferredRule != null) {
            if ((!CONSTRUCTED_SEMANTIC_MODE&&!isInPlaceRule(fold.seed.preferredRule))
                    || !fold.seed.preferredRule.parameterSemantic
                    || !SQLite3_PST_FPSMRegistry.enabledForDiscovery(fold.seed.preferredRule)
                    || !fold.seed.supports(fold.seed.preferredRule)) {
                semanticRecord("preferred-rule-not-in-place");
            } else {
                SemanticPair preferred=constructSemanticPair(fold,fold.seed.preferredRule);
                if(preferred!=null)return preferred;
            }
        }
        FunctionSemanticModel model=SQLite3_PST_FPSMRegistry.getModel(fold.funcName);
        if (model == null) return null;
        List<SQLite3_PST_FPSMRegistry.SemanticRule> candidates=new ArrayList<>(model.rulesFor(fold.kind));
        candidates.removeIf(r -> !r.parameterSemantic);
        if(!CONSTRUCTED_SEMANTIC_MODE)candidates.removeIf(r -> !isInPlaceRule(r));
        for(SQLite3_PST_FPSMRegistry.SemanticRule candidate:candidates) {
            if(candidate.parameterSemantic && !fold.seed.supports(candidate))
                semanticRecord("capability/"+candidate.caseId+"/unavailable");
        }
        candidates.removeIf(r -> !SQLite3_PST_FPSMRegistry.enabledForDiscovery(r) || !fold.seed.supports(r));
        if (candidates.isEmpty()) { semanticRecord("no-rule"); return null; }
        Map<String,List<SQLite3_PST_FPSMRegistry.SemanticRule>> groups=new LinkedHashMap<>();
        for (SQLite3_PST_FPSMRegistry.SemanticRule r:candidates)
            groups.computeIfAbsent(r.id,k -> new ArrayList<>()).add(r);
        java.util.concurrent.ThreadLocalRandom random=java.util.concurrent.ThreadLocalRandom.current();
        List<List<SQLite3_PST_FPSMRegistry.SemanticRule>> choices=new ArrayList<>(groups.values());
        List<SQLite3_PST_FPSMRegistry.SemanticRule> group=choices.get(random.nextInt(choices.size()));
        SQLite3_PST_FPSMRegistry.SemanticRule rule=group.get(random.nextInt(group.size()));
        // Keep exploration, but spend most attempts on scenarios with fewer completed pairs.
        if(random.nextInt(4)!=0) {
            long minimum=Long.MAX_VALUE;
            for(SQLite3_PST_FPSMRegistry.SemanticRule candidate:candidates) {
                int argument=fold.targetIndex<0?0:fold.targetIndex;
                long completed=feedback==null?0:feedback.effectiveCount(
                        candidate.function,argument,candidate.caseId);
                if(feedback==null)
                    for(SQLite3_PST_FPSMRegistry.ObservationMode mode:SQLite3_PST_FPSMRegistry.ObservationMode.values())
                        completed+=semanticStats.getOrDefault("observable/"+candidate.function+"/"+candidate.caseId+"/"+mode,0L);
                if(completed<minimum || completed==minimum && random.nextBoolean()) {
                    minimum=completed;rule=candidate;
                }
            }
        }
        SemanticPair pair = constructSemanticPair(fold,rule);
        if (pair != null) return pair;
        // A bounded alternative selection avoids discarding an otherwise useful seed.
        for (int retry = 0; retry < Math.min(2, candidates.size() - 1); retry++) {
            SQLite3_PST_FPSMRegistry.SemanticRule other = candidates.get(random.nextInt(candidates.size()));
            if (other == rule) continue;
            pair = constructSemanticPair(fold,other);
            if (pair != null) return pair;
        }
        return null;
    }
    private SemanticPair checkedPair(SQLite3_PST_FPSMRegistry.SemanticRule rule,String original,
            String a,String b,String provenance) {
        SemanticPair pair=new SemanticPair(rule,original,a,b,provenance);
        if(provenance.contains("q-equals-p=true")) {
            if(!original.equals(a)) {
                semanticRecord("in-place/rejected/baseline-not-original");
                return null;
            }
            if(pair.contractPlan.baselineArity!=pair.contractPlan.mutatedArity) {
                semanticRecord("in-place/rejected/arity-changed");
                return null;
            }
            if(!pair.contractPlan.mutatedFunction.equals(rule.function)) {
                semanticRecord("in-place/rejected/function-changed");
                return null;
            }
        }
        String failure=pair.contractPlan.validationFailure();
        if(failure!=null){semanticRecord("contract/"+rule.caseId+"/rejected/"+failure);return null;}
        semanticRecord("contract/"+rule.caseId+"/validated-construction");
        return pair;
    }

    /** Deterministic entry point for rule-by-rule verification; rejects mismatched targets. */
    public SemanticPair constructSemanticPair(ParameterFoldResult fold,
            SQLite3_PST_FPSMRegistry.SemanticRule rule) {
        if (fold==null || fold.seed==null || rule==null || !rule.function.equals(fold.funcName)
                || rule.kind!=fold.kind) return null;
        semanticRecord(rule.id+"/selected");
        SemanticPair inPlace=constructInPlacePair(fold,rule);
        if(inPlace!=null)return inPlace;
        if(!CONSTRUCTED_SEMANTIC_MODE) {
            semanticRecord("constructed/disabled/"+rule.caseId);
            return null;
        }
        if (rule.id.equals("W08")) return windowReferencePair(fold, rule);
        SemanticPair nativeWindow=nativeZeroOffsetPair(fold,rule);
        if(nativeWindow!=null)return nativeWindow;
        String a=null,b=null,source=null;
        TemplatePair dynamic=instantiate(rule);
        if (rule.id.equals("V10") && fold.seed.source==SQLite3_PST_SelectGenerator.SeedSource.NATIVE_FULL) {
            semanticRecord("V10/deferred-to-live-parameter-plan"); return null;
        }
        String localReason="rule-needs-controlled-context";
        // Local replacement retains the complete SQLancer query.  A scalar function equivalence
        // is valid at the call site even when the surrounding SELECT has GROUP BY, HAVING,
        // LIMIT/OFFSET or window expressions; those clauses are context, not a reason to replace
        // the whole query with a synthetic p0 source.  Controlled rules retain their own explicit
        // cardinality, key, aggregate and frame assumptions instead.
        boolean local=!rule.controlledInput && fold.kind==SQLite3_PST_FPSMRegistry.InjectionKind.SCALAR
                && !UNSAFE.matcher(SQLite3_PST_ParameterFolder.maskSQL(fold.originalSQL)).find();
        if (local) {
            List<String> columns=SQLite3_PST_ParameterFolder.visibleParameterColumns(fold);
            String column=columns.isEmpty()?null:columns.get(java.util.concurrent.ThreadLocalRandom.current().nextInt(columns.size()));
            String carrier=column;
            if(column!=null)for(String expression:fold.paramMap.values())
                if(expression.contains(column)){carrier="("+expression+")";break;}
            String ac=firstCall(dynamic.a,rule.function),bc=firstCall(dynamic.b,rule.function);
            boolean materialized=false;
            if(rule.requiresSingleEvaluation && (occurrences(ac,"p0.c")>1 || occurrences(bc,"p0.c")>1)) {
                // Retain the SQLancer query and materialize its actual parameter once inside a
                // correlated scalar subquery.  Reusing that one-column value is equivalent to the
                // controlled p0.c constructor without discarding FROM/JOIN/WHERE/ORDER context.
                if(carrier!=null && ac!=null && bc!=null) {
                    ac=singleEvaluationCall(ac,carrier);
                    bc=singleEvaluationCall(bc,carrier);
                    carrier=null; // p0.c has already been replaced by the materialized alias.
                    materialized=true;
                    semanticRecord("safety/"+rule.caseId+"/native-single-evaluation");
                } else {
                    ac=null;bc=null;localReason="single-evaluation-not-provable";
                    semanticRecord("safety/"+rule.caseId+"/controlled-source-required");
                }
            }
            if(carrier!=null && ac!=null && bc!=null) {
                a=fold.replaceCall(ac.replace("p0.c",carrier));
                b=fold.replaceCall(bc.replace("p0.c",carrier));
                source="original query; column="+column+"; carrier=original-parameter";
            } else if(materialized && ac!=null && bc!=null) {
                a=fold.replaceCall(ac);b=fold.replaceCall(bc);
                source="original query; column="+column+"; carrier=single-evaluation-subquery";
            } else localReason=column==null?"no-visible-parameter-column":"different-call-shape";
        } else if(!rule.controlledInput) localReason="volatile-or-unsafe-context";
        if (a==null && fold.seed.source==SQLite3_PST_SelectGenerator.SeedSource.NATIVE_FULL
                && Boolean.parseBoolean(System.getProperty("pst.sqlite.preserveNativeStructure","true"))) {
            // Never silently replace a native SQLancer query for an ordinary scalar rule.  Such a
            // replacement loses its tables, joins, predicates and expression context, defeating
            // the purpose of generating the original query.  Let the caller try another semantic
            // rule/seed.  Explicit controlled-input rules still proceed below because their proof
            // genuinely depends on a particular cardinality, ordering or aggregate context.
            boolean hasNativeFrom=SQLite3_PST_ParameterFolder.topLevelKeyword(fold.originalSQL,"FROM")>=0;
            if (!rule.controlledInput && fold.kind==SQLite3_PST_FPSMRegistry.InjectionKind.SCALAR
                    && hasNativeFrom) {
                semanticRecord("native-context/rejected/"+localReason);
                semanticRecord("native-context/retained-no-synthetic-fallback");
                return null;
            }
            semanticRecord("fallback/explicit-controlled/"+localReason);
        }
        if (a==null) {
            SQLite3_PST_SelectGenerator.SourceBinding binding=fold.seed.controlledSource;
            if (binding==null) binding=SQLite3_PST_SelectGenerator.SourceBinding.synthetic();
            if(binding.numericDistinct>=0 && binding.numericDistinct<=1
                    && dynamic.a.contains("CAST(p0.c AS INTEGER)"))binding=binding.withBoundaryRows();
            if (!binding.uniqueKey) { semanticRecord(rule.id+"/missing-key"); return null; }
            a=bindSource(dynamic.a,binding.sql);
            b=bindSource(dynamic.b,binding.sql);
            source=binding.description;
            semanticRecord("fallback/"+localReason);
            semanticRecord(binding.description.startsWith("constructed")?"path/constructed":"path/real-source");
            if(binding.description.contains("boundaries"))semanticRecord("path/boundary-augmented");
        }
        if (rule.function.equals("IF") || rule.function.equals("IIF")) {
            String call=firstCall(a,rule.function);
            int open=call==null?-1:call.indexOf('(');
            int arity=open<0?Integer.MAX_VALUE:SQLite3_PST_ParameterFolder.splitArguments(
                    call.substring(open+1,call.length()-1)).size();
            if (arity>fold.seed.supportedConditionalArities.getOrDefault(rule.function,0)) {
                semanticRecord(rule.id+"/unsupported-arity"); return null;
            }
        }
        if (a.length()>MAX_SQL_LENGTH || b.length()>MAX_SQL_LENGTH || a.equals(b)) {
            lastStatus = MutationStatus.BUDGET_EXCEEDED;
            semanticRecord(rule.id+"/budget-rejected"); return null;
        }
        if (!withinStructureBudget(a,b)) return null;
        if(source.startsWith("original query;"))semanticRecord("path/local");
        source+="; scenario="+dynamic.scenario;
        semanticRecord(rule.id+"/constructed");
        semanticRecord("contract/"+rule.caseId+"/constructed");
        semanticRecord(dynamic.scenario.contains("budget-fallback")?"composition/budget-fallback":
            dynamic.scenario.contains("original-proof-only")?"composition/original-proof-only":"composition/applied");
        lastStatus = MutationStatus.APPLIED;
        // Both sides remain foldable.  The Oracle uses the P' side as the root for the
        // existing value-preserving planner when it builds P*, so dropping the anchor from
        // the transformed side would silently split semantic PST and generic complexity.
        return checkedPair(rule,fold.originalSQL,anchor(a,rule.function),anchor(b,rule.function),source);
    }

    private static int occurrences(String value,String needle) {
        if(value==null || needle.isEmpty())return 0;
        int count=0,from=0;
        while((from=value.indexOf(needle,from))>=0){count++;from+=needle.length();}
        return count;
    }

    private static String singleEvaluationCall(String call,String carrier) {
        String body=call.replace("p0.c","__pst_once.v");
        return "(SELECT "+body+" FROM (SELECT "+carrier+" AS v) AS __pst_once)";
    }


    /** Small data-dependent partition; reference never uses the moving aggregate's inverse path. */
    private SemanticPair windowReferencePair(ParameterFoldResult fold, SQLite3_PST_FPSMRegistry.SemanticRule rule) {
        SQLite3_PST_SelectGenerator.SourceBinding binding = fold.seed.controlledSource;
        if (binding == null) return null;
        java.util.concurrent.ThreadLocalRandom random = java.util.concurrent.ThreadLocalRandom.current();
        int before = random.nextInt(3), after = random.nextInt(1,3);
        boolean variableSeparator = random.nextBoolean();
        String separator = variableSeparator ? "CASE WHEN a%2=0 THEN '|' ELSE '-' END" : "'-'";
        String data = "WITH __pst_sample AS (SELECT c,k FROM ("+binding.sql+") ORDER BY k LIMIT 8), "
            +"__pst_numbered AS (SELECT ROW_NUMBER() OVER (ORDER BY k)+3 AS a,"
            +"COALESCE(SUBSTR(CAST(c AS TEXT),1,24),'') AS b FROM __pst_sample), "
            +"__pst_input AS (SELECT 1 AS a,'a' AS b UNION ALL SELECT 2,'' UNION ALL SELECT 3,'b' "
            +"UNION ALL SELECT a,CASE WHEN a%3=0 THEN '' ELSE b END FROM __pst_numbered), "
            +"__pst_values AS (SELECT a,b,"+separator+" AS sep FROM __pst_input) ";
        String start = before == 0 ? "CURRENT ROW" : before+" PRECEDING";
        String a = data+"SELECT a,GROUP_CONCAT/*PST_ANCHOR:GROUP_CONCAT*/(b,sep) OVER (ORDER BY a ROWS BETWEEN "
            +start+" AND "+after+" FOLLOWING) AS ref0 FROM __pst_values ORDER BY a;";
        String b = data+"SELECT p.a,(SELECT GROUP_CONCAT(q.b,q.sep ORDER BY q.a) FROM __pst_values q "
            +"WHERE q.a BETWEEN p.a-"+before+" AND p.a+"+after+") AS ref0 FROM __pst_values p ORDER BY p.a;";
        if (a.length()>MAX_SQL_LENGTH || b.length()>MAX_SQL_LENGTH) { semanticRecord("W08/budget-rejected"); return null; }
        if (!withinStructureBudget(a,b)) return null;
        semanticRecord("W08/constructed");
        lastStatus = MutationStatus.APPLIED;
        return checkedPair(rule,fold.originalSQL,a,b,"controlled moving ROWS; unique consecutive positions; <=11 rows; "
            +"preceding="+before+", following="+after+", variableSeparator="+variableSeparator);
    }

    private SemanticPair nativeZeroOffsetPair(ParameterFoldResult fold,SQLite3_PST_FPSMRegistry.SemanticRule rule) {
        if(fold.seed.source!=SQLite3_PST_SelectGenerator.SeedSource.NATIVE_FULL
                || fold.kind!=SQLite3_PST_FPSMRegistry.InjectionKind.WINDOW
                || !(rule.id.equals("W01")||rule.id.equals("W03"))
                || !(fold.funcName.equals("LEAD")||fold.funcName.equals("LAG")))return null;
        List<String> args=new ArrayList<>(fold.paramMap.values());
        if(args.size()<2)return null;
        String offset=stripParens(args.get(1));
        if(!offset.matches("(?is)(?:[+]?0(?:\\.0+)?|SELECT\\s+[+]?0(?:\\.0+)?\\s+WHERE\\s+1)"))return null;
        String changed=integerReconstruction("(COALESCE(CAST(("+args.get(0)+") AS INTEGER)%997,0)+37)",
                java.util.concurrent.ThreadLocalRandom.current().nextInt(5),COMPLEX_DEPTH);
        if(args.size()==2)args.add(changed);else args.set(2,changed);
        String mutated=fold.replaceCall(fold.funcName+"("+String.join(",",args)+")");
        if(mutated.length()>MAX_SQL_LENGTH){semanticRecord(rule.id+"/budget-rejected");return null;}
        if (!withinStructureBudget(fold.originalSQL,mutated)) return null;
        semanticRecord("path/local");semanticRecord(rule.id+"/constructed");
        return checkedPair(rule,fold.originalSQL,fold.originalSQL,mutated,
                "original query; native window offset=0 proven syntactically; complex default parameter");
    }

    private static final class TemplatePair {
        final String a,b,scenario;
        TemplatePair(String x,String y,String details){a=x;b=y;scenario=details;}
    }
    /** Change only constants whose relationships are explicitly reconstructed here. */
    private static TemplatePair instantiate(SQLite3_PST_FPSMRegistry.SemanticRule rule) {
        String a=rule.baselineTemplate,b=rule.mutatedTemplate;
        java.util.concurrent.ThreadLocalRandom random=java.util.concurrent.ThreadLocalRandom.current();
        String scenario="bounded-template";
        if(rule.id.startsWith("W")) {
            int n=random.nextInt(2,9);
            StringBuilder q=new StringBuilder("SELECT 1 AS k");
            for(int i=2;i<=n;i++)q.append(" UNION ALL SELECT ").append(i);
            String old="SELECT 1 AS k UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4";
            a=a.replace(old,q);b=b.replace(old,q);
            if(rule.id.equals("W02")) {a=replaceArgument(a,rule.function,1,Integer.toString(n+1));
                b=replaceArgument(b,rule.function,1,Integer.toString(n+1));}
            if(rule.id.equals("W04")) {a=a.replace("q.k=4","q.k="+n);b=b.replace("q.k=4","q.k="+n);}
            if(rule.id.equals("W05")) {a=replaceArgument(a,rule.function,1,Integer.toString(n+1));
                b=replaceArgument(b,rule.function,1,Integer.toString(n+1));}
            if(rule.id.equals("W06")) {a=replaceArgument(a,rule.function,0,Integer.toString(n));
                b=replaceArgument(b,rule.function,0,Integer.toString(n+1));}
            scenario="partitionRows="+n;
            if(rule.id.equals("W02")||rule.id.equals("W05"))scenario+=", offsetOrPosition="+(n+1);
            if(rule.id.equals("W06"))scenario+=", buckets="+n+"/"+(n+1);
        } else if(rule.id.startsWith("J")) {
            String key="pst_"+random.nextInt(1000000);
            a=renameJSONKeys(a,key);b=renameJSONKeys(b,key);
            scenario="JSON key namespace="+key;
        } else if(rule.id.equals("C04")) {
            String chars="mnpqrsxyz";int i=random.nextInt(chars.length()),j=(i+random.nextInt(1,chars.length()))%chars.length();
            String x=""+chars.charAt(i),y=""+chars.charAt(j);
            a=trimCharacters(a,x,y);b=trimCharacters(b,x,y);
            scenario="trim character set={space,"+x+","+y+"}";
        } else if(rule.id.equals("G08")) {
            int percent=random.nextInt(0,101);String value=rule.function.equals("PERCENTILE")
                ?percent+".0":Double.toString(percent/100.0);
            a=replaceArgument(a,rule.function,1,value);
            b=replaceArgument(b,rule.function,1,"(SELECT "+value+" WHERE (p0.c IS NULL OR p0.c IS NOT NULL))");
            scenario="percentile="+value;
        } else if(rule.id.equals("S01")) {
            int fallback=random.nextInt(1,1000);
            a=a.replace("COALESCE(p0.c,7)","COALESCE(p0.c,"+fallback+")");
            b=b.replace("COALESCE(p0.c,7)","COALESCE(p0.c,"+fallback+")");
            String[] ignored={"(SELECT TYPEOF(p0.c) WHERE 1)","HEX(SUBSTR(CAST(p0.c AS BLOB),1,16))",
                "(CASE WHEN p0.c IS NULL THEN 'pst_"+fallback+"' ELSE LENGTH(CAST(p0.c AS TEXT)) END)"};
            int v=random.nextInt(ignored.length);b=replaceArgument(b,rule.function,1,ignored[v]);
            scenario="nonNullFallback="+fallback+", ignoredVariant="+v;
        } else if(rule.id.equals("S02")) {
            String[] zero={"(CASE WHEN TYPEOF(p0.c)='null' THEN NULL ELSE NULL END)",
                "(SELECT NULL WHERE (p0.c IS NULL OR p0.c IS NOT NULL))",
                "NULLIF(p0.c IS NULL,p0.c IS NULL)"};
            int v=random.nextInt(zero.length);b=replaceArgument(b,rule.function,0,zero[v]);
            scenario="nullConstructor="+v;
        }
        // Strict PST stops at the function-specific relation P -> P'.  Generic reconstruction
        // belongs exclusively to the Oracle's following P' -> P* planner; performing it here
        // made complex P' arguments ineligible for that planner and blurred the proof boundary.
        TemplatePair pair=rule.parameterSemantic
                ?new TemplatePair(a,b,scenario+", original-proof-only")
                :complexify(rule,new TemplatePair(a,b,scenario));
        // One shared modulus preserves corresponding occurrences on both sides.
        int modulus=random.nextInt(127,998);
        String randomizedA=pair.a.replace("%997,0)","%"+modulus+",0)");
        String randomizedB=pair.b.replace("%997,0)","%"+modulus+",0)");
        SQLite3_PST_ExpressionCarrierGenerator.CarrierPair carrier=
                SQLite3_PST_ExpressionCarrierGenerator.diversify(rule,randomizedA,randomizedB);
        return new TemplatePair(carrier.baseline,carrier.mutated,
                pair.scenario+", modulus="+modulus+", "+carrier.trace);
    }

    private static final String BOUNDED_INT="COALESCE(CAST(p0.c AS INTEGER)%997,0)";
    private static final int COMPLEX_DEPTH=Math.max(1,Math.min(2,Integer.getInteger("pst.sqlite.semanticComplexDepth",1)));
    /** Rule-specific value freedom, followed by type-preserving reconstruction of proven integers. */
    private static TemplatePair complexify(SQLite3_PST_FPSMRegistry.SemanticRule rule,TemplatePair pair) {
        String a=pair.a,b=pair.b;java.util.concurrent.ThreadLocalRandom random=java.util.concurrent.ThreadLocalRandom.current();
        String trace=pair.scenario;
        if(rule.id.equals("W01")||rule.id.equals("W03")||rule.id.equals("W07")) {
            String rowValue="("+BOUNDED_INT+" + 101*q.k)";
            a=a.replace(BOUNDED_INT,rowValue);b=b.replace(BOUNDED_INT,rowValue);
            trace+=", rowDependentValue=true";
        }
        MutationPlan plan=new MutationPlan(rule,a,b);
        int family=random.nextInt(5);
        int ignored=plan.chooseValueFree();
        if(ignored>=0) {
            String changed="("+BOUNDED_INT+" + "+random.nextInt(1,1000)+")";
            b=replaceArgument(b,rule.function,ignored,integerReconstruction(changed,family,COMPLEX_DEPTH));
            trace+=", freeArg="+ignored+", role="+rule.contract.roleAt(rule.id,ignored,plan.mutantArguments.size());
        }
        if(rule.id.equals("W04")) {
            String changed=integerReconstruction("("+BOUNDED_INT+" + "+random.nextInt(5,500)+"*q.k)",family,COMPLEX_DEPTH);
            b=b.replace("ELSE 9 END","ELSE "+changed+" END");
            trace+=", nonSelectedRows=true";
        }
        TemplatePair rebuilt=composePreserved(rule,new TemplatePair(a,b,trace),family);
        a=rebuilt.a;b=rebuilt.b;trace=rebuilt.scenario;
        // Roll back only the additional composition when its growth exceeds the shared budget.
        int growth=Math.max(512,Integer.getInteger("pst.sqlite.semanticGrowthBudget",3000));
        if(structuralBudgetRejection(pair.a,a)!=null || structuralBudgetRejection(pair.b,b)!=null
                || Math.max(a.length(),b.length())>MAX_SQL_LENGTH
                || Math.max(a.length()-pair.a.length(),b.length()-pair.b.length())>growth)
            return new TemplatePair(pair.a,pair.b,pair.scenario+", composition=budget-fallback");
        return new TemplatePair(a,b,trace);
    }

    /** One plan per concrete template. Selection precedes SQL construction; no stage product. */
    private static final class MutationPlan {
        final SQLite3_PST_FPSMRegistry.SemanticRule rule;
        final List<String> originalArguments,mutantArguments;
        MutationPlan(SQLite3_PST_FPSMRegistry.SemanticRule r,String a,String b) {
            rule=r;originalArguments=callArguments(a,r.function);mutantArguments=callArguments(b,r.function);
            if(!r.caseId.equals(r.contract.caseId))throw new IllegalArgumentException("Contract mismatch");
        }
        int chooseValueFree() {
            List<Integer> free=new ArrayList<>();
            for(int i=0;i<mutantArguments.size();i++) {
                SQLite3_PST_FPSMRegistry.MutationRole role=rule.contract.roleAt(rule.id,i,mutantArguments.size());
                SQLite3_PST_FPSMRegistry.ParameterSpec signature=SQLite3_PST_FPSMRegistry.getModel(rule.function)
                        .parameterAt(rule.kind,mutantArguments.size(),i);
                if(rule.contract.operations(role).contains(SQLite3_PST_FPSMRegistry.StructureOperation.BOUNDED_VALUE)
                        && !signature.constraints.contains(SQLite3_PST_FPSMRegistry.ParameterConstraint.LITERAL_ONLY)
                        && !signature.constraints.contains(SQLite3_PST_FPSMRegistry.ParameterConstraint.GROUP_CONSTANT))free.add(i);
            }
            return free.isEmpty()?-1:free.get(java.util.concurrent.ThreadLocalRandom.current().nextInt(free.size()));
        }
    }

    /** Compose only a typed leaf or an explicitly shared selected value. Preserve original
     * consumer boundaries: never insert a scalar boundary around arbitrary JSON/COLLATE values. */
    private static TemplatePair composePreserved(SQLite3_PST_FPSMRegistry.SemanticRule rule,
            TemplatePair pair,int family) {
        String a=pair.a,b=pair.b,trace=pair.scenario+", contract="+rule.caseId;
        MutationPlan plan=new MutationPlan(rule,a,b);
        // The non-NULL COALESCE carrier is a value-selected branch. A shared boundary is
        // established on both sides; internal relation changes preserve exactly one row.
        for(int i=0;i<Math.min(plan.originalArguments.size(),plan.mutantArguments.size());i++) {
            SQLite3_PST_FPSMRegistry.MutationRole role=rule.contract.roleAt(rule.id,i,plan.mutantArguments.size());
            String x=plan.originalArguments.get(i),y=plan.mutantArguments.get(i);
            if(rule.contract.operations(role).contains(SQLite3_PST_FPSMRegistry.StructureOperation.SELECTED_VALUE_RELATION) && x.equals(y)) {
                RelationPlan relation=new RelationPlan();
                return new TemplatePair(replaceArgument(a,rule.function,i,relation.scalar(x,false)),
                    replaceArgument(b,rule.function,i,relation.scalar(y,true)),
                    trace+", preservedArg="+i+", relationFamily="+relation.family);
            }
        }
        // This exact INTEGER constructor has no affinity/collation/subtype to lose. Rebuild
        // one leaf, including leaves inside conditional/aggregate/window arguments.
        int index=b.indexOf(BOUNDED_INT);
        if(index>=0) {
            b=b.substring(0,index)+integerReconstruction(BOUNDED_INT,(family+1)%5,COMPLEX_DEPTH)
                +b.substring(index+BOUNDED_INT.length());
            return new TemplatePair(a,b,trace+", preservedLeaf=boundedInteger");
        }
        // Existing binary NULL-exhaustive tests can move into an EXISTS without changing
        // three-valued behavior, input cardinality or any consumer metadata.
        String truth="p0.c IS NULL OR p0.c IS NOT NULL";
        index=b.indexOf(truth);
        if(index>=0) {
            RelationPlan relation=new RelationPlan();
            String exists="EXISTS (SELECT "+relation.other+" FROM (SELECT "+relation.key+" AS k) AS "
                +relation.alias+" WHERE ("+truth+"))";
            return new TemplatePair(a,b.substring(0,index)+exists+b.substring(index+truth.length()),
                trace+", preservedLeaf=binaryTruth");
        }
        // Literal arguments are typed values, not source columns. Never reconstruct a
        // LIKELIHOOD probability: SQLite requires that argument to remain a literal.
        for(int i=0;i<plan.mutantArguments.size();i++) {
            if(rule.function.equals("LIKELIHOOD") && i==1)continue;
            String e=stripParens(plan.mutantArguments.get(i).trim());
            if(NUMERIC.matcher(e).matches() || e.equalsIgnoreCase("NULL")
                    || e.matches("(?is)(?:X)?'(?:[^']|'')*'")) {
                RelationPlan relation=new RelationPlan();
                return new TemplatePair(a,replaceArgument(b,rule.function,i,relation.scalar(e,true)),
                    trace+", preservedLiteralArg="+i+", relationFamily="+relation.family);
            }
        }
        // Approved ordinary TEXT/BLOB constructors, and the inner alias used by B03/B05.
        // Rebuild the complete typed leaf, not an arbitrary column or JSON function result.
        String[] typedLeaves={
            "COALESCE(CAST(s.c AS INTEGER)%997,0)",
            "COALESCE(SUBSTR(COALESCE(CAST(p0.c AS TEXT),'fallback'),1,32),'')",
            "COALESCE(SUBSTR(CAST(COALESCE(p0.c,'') AS BLOB),1,32),ZEROBLOB(0))"
        };
        for(String leaf:typedLeaves) {
            int at=b.indexOf(leaf);
            if(at<0)continue;
            RelationPlan relation=new RelationPlan();
            return new TemplatePair(a,b.substring(0,at)+relation.scalar(leaf,true)+b.substring(at+leaf.length()),
                trace+", preservedLeaf=ordinaryTyped, relationFamily="+relation.family);
        }
        String nullConstructor="CASE WHEN p0.c IS NULL THEN NULL ELSE NULL END";
        int at=b.indexOf(nullConstructor);
        if(at>=0) {
            RelationPlan relation=new RelationPlan();
            return new TemplatePair(a,b.substring(0,at)+relation.scalar("NULL",true)
                +b.substring(at+nullConstructor.length()),trace+", preservedLeaf=provenNull");
        }
        return new TemplatePair(a,b,trace+", composition=original-proof-only");
    }

    /** A tiny relation with exactly one surviving row; random keys are shared, never independent. */
    private static final class RelationPlan {
        final int key,other,family;
        final String alias;
        RelationPlan() {
            java.util.concurrent.ThreadLocalRandom r=java.util.concurrent.ThreadLocalRandom.current();
            key=r.nextInt(-100000,100001);other=key+r.nextInt(1,1000);family=r.nextInt(5);
            alias="__pst_rel_"+r.nextInt(1000000);
        }
        String scalar(String e,boolean changed) {
            String relation="(SELECT "+key+" AS k UNION ALL SELECT "+other+") AS "+alias;
            String selected=alias+".k="+key;
            String truth="EXISTS (SELECT "+other+" FROM (SELECT "+key+" AS k) AS "+alias
                +"_g WHERE "+alias+"_g.k="+alias+".k)";
            if(!changed)return "(SELECT "+e+" FROM "+relation+" WHERE "+selected+")";
            switch(family) {
            case 0:return "(SELECT "+e+" FROM "+relation+" WHERE ("+selected+") AND ("+truth+"))";
            case 1:return "(SELECT "+e+" FROM "+relation+" JOIN (SELECT "+key+" AS k) AS "+alias
                +"_j ON "+alias+".k="+alias+"_j.k WHERE "+selected+")";
            case 2:return "(WITH "+alias+"_cte(k) AS (SELECT "+key+" UNION ALL SELECT "+other
                +") SELECT "+e+" FROM "+alias+"_cte AS "+alias+" WHERE "+selected+")";
            case 3:return "(SELECT DISTINCT "+e+" FROM "+relation+" WHERE "+selected+")";
            default:return "(SELECT "+e+" FROM "+relation+" WHERE "+selected+" ORDER BY "+alias
                +".k LIMIT 1 OFFSET 0)";
            }
        }
    }
    /** Each family returns exactly the same bounded INTEGER, using <=3 local rows per level. */
    private static String integerReconstruction(String expression,int family,int depth) {
        String e=expression;
        for(int level=0;level<depth;level++) {
            RelationPlan plan=new RelationPlan();
            String v=plan.alias;
            int k=plan.key,other=plan.other;
            switch((family+level)%5) {
            case 0:e="(SELECT "+e+" FROM (SELECT "+k+" AS k) AS "+v+" WHERE "+v+".k="+k+")";break;
            case 1:e="(SELECT "+e+" FROM (SELECT "+k+" AS k UNION ALL SELECT "+other
                +" UNION ALL SELECT "+(other+1)+") AS "+v+" ORDER BY "+v+".k LIMIT 1 OFFSET 1)";break;
            case 2:e="(WITH "+v+"(k) AS (SELECT "+k+" UNION ALL SELECT "+other+") SELECT "+e
                +" FROM "+v+" WHERE "+v+".k="+k+")";break;
            case 3:e="(SELECT MAX(CASE WHEN "+v+".k="+k+" THEN "+e+" ELSE NULL END) FROM (SELECT "
                +k+" AS k UNION ALL SELECT "+other+") AS "+v+")";break;
            default:e="(SELECT "+e+" FROM (SELECT "+k+" AS k) AS "+v+" JOIN (SELECT "+k
                +" AS k) AS "+v+"_b ON "+v+".k="+v+"_b.k)";break;
            }
        }
        return e;
    }
    private static List<String> callArguments(String sql,String function) {
        Matcher m=Pattern.compile("(?i)\\b"+Pattern.quote(function)+"\\s*\\(").matcher(SQLite3_PST_ParameterFolder.maskSQL(sql));
        int marker=sql.toUpperCase(java.util.Locale.ROOT).indexOf("/*PST_ANCHOR:"+function.toUpperCase(java.util.Locale.ROOT)+"*/");
        if(marker>=function.length())m.region(marker-function.length(),sql.length());
        if(!m.find())return Collections.emptyList();
        int end=SQLite3_PST_ParameterFolder.findMatchingParen(sql,m.end()-1);
        if(end<0)return Collections.emptyList();
        String body=sql.substring(m.end(),end);int order=SQLite3_PST_ParameterFolder.topLevelKeyword(body,"ORDER");
        return SQLite3_PST_ParameterFolder.splitArguments(order<0?body:body.substring(0,order));
    }
    private static String renameJSONKeys(String sql,String key) {
        // All renamed keys are simple object member names; no path syntax is injected.
        return sql.replace("'a'","'"+key+"a'").replace("'b'","'"+key+"b'")
            .replace("$.a","$."+key+"a").replace("$.b","$."+key+"b")
            .replace("\"a\":","\""+key+"a\":").replace("\"b\":","\""+key+"b\":");
    }
    private static String trimCharacters(String sql,String x,String y) {
        return sql.replace("' ab'","' "+x+y+"'").replace("'ba '","'"+y+x+" '")
            .replace("'b aa'","'"+y+" "+x+x+"'");
    }
    private static String replaceArgument(String sql,String function,int index,String value) {
        Matcher m=Pattern.compile("(?i)\\b"+Pattern.quote(function)+"\\s*\\(").matcher(sql);
        if(!m.find())return sql;
        int end=SQLite3_PST_ParameterFolder.findMatchingParen(sql,m.end()-1);
        if(end<0)return sql;
        String body=sql.substring(m.end(),end);
        int order=SQLite3_PST_ParameterFolder.topLevelKeyword(body,"ORDER");
        String suffix=order<0?"":" "+body.substring(order);
        List<String> args=SQLite3_PST_ParameterFolder.splitArguments(order<0?body:body.substring(0,order));
        if(index>=args.size())return sql;
        args.set(index,value);
        return sql.substring(0,m.end())+String.join(",",args)+suffix+sql.substring(end);
    }
    private static String anchor(String sql,String function) {
        Matcher m=Pattern.compile("(?i)\\b"+Pattern.quote(function)+"\\s*\\(").matcher(sql);
        if (!m.find()) return sql;
        int nameEnd=m.start()+function.length();
        return sql.substring(0,nameEnd)+"/*PST_ANCHOR:"+function+"*/"+sql.substring(nameEnd);
    }
    private static String bindSource(String sql,String source) {
        String result=sql.replace("p0.rowid","p0.k").replace("s.rowid","s.k");
        return result.replaceAll("(?i)\\bFROM\\s+t\\s+(?:AS\\s+)?(p0|s)\\b",
                "FROM ("+Matcher.quoteReplacement(source)+") AS $1");
    }
    private static String firstCall(String sql,String name) {
        Matcher m=Pattern.compile("(?i)\\b"+Pattern.quote(name)+"\\s*\\(").matcher(sql);
        if (!m.find()) return null;
        int close=SQLite3_PST_ParameterFolder.findMatchingParen(sql,m.end()-1);
        return close<0?null:sql.substring(m.start(),close+1);
    }

    private Map<String, String> generate(ParameterFoldResult fold, int selectedStage) {
        lastStatus = MutationStatus.NOT_APPLICABLE;
        boolean full = selectedStage < 0;
        java.util.concurrent.ThreadLocalRandom random = java.util.concurrent.ThreadLocalRandom.current();
        int selectedFamily = random.nextInt(6);
        int selectedTransform = random.nextInt(5);
        int symmetricVariant = selectedStage == 3 ? random.nextInt(9) - 5 : -1;
        if (selectedStage == 2 && Boolean.parseBoolean(System.getProperty("pst.sqlite.commentProbe", "false"))
                && random.nextInt(7) == 0) selectedStage = 4;
        Map<String, String> result = new LinkedHashMap<>();
        if (fold == null || fold.foldedSQL == null || fold.funcName == null) { return result; }
        FunctionSemanticModel model = SQLite3_PST_FPSMRegistry.getModel(fold.funcName);
        if (model == null || !model.acceptsArity(fold.paramPlaceholders.size())) { return result; }
        String original = SQLite3_PST_ParameterFolder.unfold(fold.foldedSQL, fold.paramMap);
        List<String> columns = new ArrayList<>();
        for (String expr : fold.paramMap.values()) {
            for (String column : outerColumns(expr)) { if (!column.startsWith("__pst_") && !columns.contains(column)) { columns.add(column); } }
        }
        { // Restrict correlation seeds to qualifiers visible in the original outer FROM.
            int from = SQLite3_PST_ParameterFolder.topLevelKeyword(fold.foldedSQL, "FROM");
            int end = fold.foldedSQL.length();
            for (String clause : new String[] { "WHERE", "GROUP", "HAVING", "ORDER", "LIMIT", "UNION", "INTERSECT", "EXCEPT" }) {
                int position = SQLite3_PST_ParameterFolder.topLevelKeyword(fold.foldedSQL, clause);
                if (position > from && position < end) end = position;
            }
            String source = from < 0 ? "" : fold.foldedSQL.substring(from, end);
            final String visibleSource = SQLite3_PST_ParameterFolder.maskSQL(source);
            columns.removeIf(c -> !Pattern.compile("(?i)(?<![A-Za-z_0-9])"
                    + Pattern.quote(c.substring(0, c.indexOf('.'))) + "(?![A-Za-z_0-9])")
                    .matcher(visibleSource).find());
        }
        // Reject volatility anywhere: distribution or COALESCE may evaluate an expression more than once.
        if (UNSAFE.matcher(SQLite3_PST_ParameterFolder.maskSQL(original)).find()) { return result; }
        if (selectedStage == 3 && symmetricVariant >= 0 && symmetricVariant < 2) {
            addSymmetricPermutations(result, fold, model, original, Collections.emptyMap(), false, symmetricVariant);
            if (!result.isEmpty()) return result;
            symmetricVariant = -1;
        }
        String stage1 = fold.foldedSQL;
        Map<String, String> activeValues = new LinkedHashMap<>();
        for (int i = 0; i < fold.paramPlaceholders.size(); i++) {
            if (fold.targetIndex >= 0 && i != fold.targetIndex) continue;
            if (model.getParameterActivity(i) == ActivityStatus.INACTIVE) { continue; }
            String key = fold.paramPlaceholders.get(i), expr = fold.paramMap.get(key);
            if (expr == null || !SQLite3_PST_ParameterFolder.hasOrderedLimits(expr)) { continue; }
            String replacement = rewriteSubqueries(expr, columns, 0);
            if (replacement.equals(expr) && !containsSelect(expr)) {
                replacement = introducePlainParameter(expr, columns, selectedFamily, fold.funcName);
            }
            if (!replacement.equals(expr)) {
                activeValues.put(key, replacement);
                stage1 = replaceToken(stage1, key, replacement);
                // Isolated variants are useful for reduction; cap them so later stages keep budget.
                if (full && activeValues.size() <= 3) {
                    add(result, "Stage1_Active_p" + i, replaceToken(fold.foldedSQL, key, replacement), fold, original);
                }
            }
        }
        if (activeValues.isEmpty()) { return result; }
        if (full || selectedStage == 1) add(result, "Stage1_Active", stage1, fold, original);
        if (selectedStage == 1) return result;

        List<String> stage2Seeds = new ArrayList<>();
        List<Map<String, String>> stage2Parameters = new ArrayList<>();
        String[] families = { "PredicateChain", "CaseReconstruction", "CoalesceReconstruction",
                "NestedScalar", "BranchFusion", "ProjectionReconstruction" };
        int familyStart = stage2FamilyCursor;
        if (full) stage2FamilyCursor = (stage2FamilyCursor + VARIANTS) % families.length;
        for (int slot = 0; slot < (full ? VARIANTS : 1); slot++) {
            int variant = full ? (familyStart + slot) % families.length : selectedFamily;
            // Most sampled Stage3 cases transform Stage1 directly. Retain occasional
            // composed Stage2+Stage3 cases and full reconstruction for confirmed witnesses.
            if (!full && selectedStage == 3 && random.nextInt(4) != 0) {
                stage2Seeds.add(stage1);
                stage2Parameters.add(activeValues);
                break;
            }
            String stage2 = fold.foldedSQL;
            Map<String, String> rebuiltParameters = new LinkedHashMap<>();
            for (Map.Entry<String, String> parameter : activeValues.entrySet()) {
                String key = parameter.getKey();
                String value = parameter.getValue();
                boolean reconstructable = canReconstruct(value);
                for (int depth = 0; depth < RECONSTRUCTION_DEPTH; depth++) {
                    // Avoid building expensive duplicated text that would only be discarded later.
                    if (value.length() > MAX_SQL_LENGTH / 2) { semanticRecord("budget/preflight-length"); break; }
                    if (structuralBudgetRejection(parameter.getValue(), value) != null) break;
                    String previous = value;
                    SQLite3_PST_ConditionGenerator.PredicateNode truth =
                            (reconstructable && variant >= 1 && variant <= 4)
                                    ? SQLite3_PST_ConditionGenerator.complexIdentity(columns, variant + depth)
                                    : SQLite3_PST_ConditionGenerator.atom("1");
                    value = rewriteSubqueries(value, columns, variant + depth + 1);
                    if (variant == 5) { value = reconstructProjections(value, columns, depth); }
                    else { value = reconstructValue(value, columns, truth.sql(), variant, depth, reconstructable); }
                    if (value.length() > MAX_SQL_LENGTH) { value = previous; break; }
                }
                rebuiltParameters.put(key, value);
                stage2 = replaceToken(stage2, key, value);
            }
            stage2Seeds.add(stage2);
            stage2Parameters.add(rebuiltParameters);
            if (full || selectedStage == 2) {
                add(result, variant == 0 ? "Stage2_IdentityComplex" : "Stage2_" + families[variant], stage2, fold, original);
            }
        }

        if (selectedStage == 2) {
            if (result.isEmpty()) add(result, "Stage1_BudgetFallback", stage1, fold, original);
            return result;
        }
        if (selectedStage == 3 && symmetricVariant >= 2) {
            addSymmetricPermutations(result, fold, model, original, stage2Parameters.get(0), true, symmetricVariant - 2);
            if (!result.isEmpty()) return result;
        }
        String[] rewrites = { "ReverseTree", "Reassociate", "DeMorgan", "Distribute", "DoubleNegation" };
        for (int strategy = 0; strategy < rewrites.length; strategy++) {
            if (!full && (selectedStage != 3 || strategy != selectedTransform)) continue;
            Map<String, String> parameters = stage2Parameters.get(strategy % stage2Parameters.size());
            String stage3 = fold.foldedSQL;
            for (Map.Entry<String, String> parameter : parameters.entrySet()) {
                stage3 = replaceToken(stage3, parameter.getKey(),
                        transformSubqueryPredicates(parameter.getValue(), strategy));
            }
            add(result, strategy == 0 ? "Stage3_ReorderAndPermute" : "Stage3_" + rewrites[strategy],
                    stage3, fold, original);
        }
        if (selectedStage == 3) {
            if (result.isEmpty()) add(result, "Stage1_BudgetFallback", stage1, fold, original);
            return result;
        }
        if (full) {
            addSymmetricPermutations(result, fold, model, original, Collections.emptyMap(), false, -1);
            addSymmetricPermutations(result, fold, model, original, stage2Parameters.get(0), true, -1);
        }
        if ((full || selectedStage == 4) && Boolean.parseBoolean(System.getProperty("pst.sqlite.commentProbe", "true"))) {
            String seed = stage2Seeds.get(stage2Seeds.size() - 1);
            String payload = " /* PST probe: CASE WHEN 0 THEN (SELECT NULL) ELSE 1 END */ ";
            // Insert at a real token boundary in a parameter SELECT, rather than after the query.
            String masked = SQLite3_PST_ParameterFolder.maskSQL(seed);
            Matcher target = Pattern.compile("(?i)\\b" + Pattern.quote(fold.funcName) + "\\s*\\(").matcher(masked);
            Matcher select = Pattern.compile("(?i)\\bSELECT\\b").matcher(masked);
            if (target.find()) {
                int open = masked.indexOf('(', target.start());
                int close = SQLite3_PST_ParameterFolder.findMatchingParen(seed, open);
                if (close > open) { select.region(open + 1, close); }
            }
            if (select.find()) {
                add(result, "Stage2_CommentProbe", seed.substring(0, select.end()) + payload
                        + seed.substring(select.end()), fold, original);
            }
        }
        return result;
    }

    public java.util.Set<Integer> changedArguments(ParameterFoldResult fold,String candidate) {
        java.util.Set<Integer> changed=new java.util.LinkedHashSet<>();
        if(candidate==null||fold.callStart>=candidate.length())return changed;
        List<String> after=callArguments(candidate.substring(fold.callStart),fold.funcName);
        List<String> before=new ArrayList<>(fold.paramMap.values());
        for(int i=0;i<Math.max(before.size(),after.size());i++)
            if(i>=before.size()||i>=after.size()||!before.get(i).equals(after.get(i)))changed.add(i);
        return changed;
    }

    private void add(Map<String, String> result, String tag, String folded,
                            ParameterFoldResult fold, String original) {
        if (result.size() >= MAX_MUTATIONS) { return; }
        String sql = SQLite3_PST_ParameterFolder.unfold(folded, fold.paramMap);
        if(fold.targetIndex>=0 && !tag.contains("Joint") && !changedArguments(fold,sql).contains(fold.targetIndex))return;
        long growthBudget = Math.max(2048L, (long) original.length() * 3L);
        if (!withinStructureBudget(original, sql)) return;
        if (sql.length() <= MAX_SQL_LENGTH && sql.length() <= growthBudget && SQLite3_PST_ParameterFolder.meaningfulChange(original,sql) && !result.containsValue(sql)
                && SQLite3_PST_ParameterFolder.hasOrderedLimits(sql)) {
            result.put(tag, sql); lastStatus = MutationStatus.APPLIED;
        } else if (result.isEmpty() && (sql.length() > MAX_SQL_LENGTH || sql.length() > growthBudget)) {
            lastStatus = MutationStatus.BUDGET_EXCEEDED;
            semanticRecord("legacy/budget-rejected");
        }
    }

    /** Affinity-sensitive values retain their projection. Reconstruct only proven affinity-free values. */
    private static String reconstructValue(String value, List<String> columns, String truth, int family, int depth, boolean reconstructable) {
        if (family == 0 || !reconstructable) { return value; }
        // Even levels of family 2 duplicate the live expression. Keep its reconstruction
        // rather than copying a large SELECT tree. Other families remain available.
        if (family == 2 && depth % 2 == 0 && value.length() > DUPLICATION_LIMIT) return value;
        String dead = SQLite3_PST_ConditionGenerator.inactiveExpression(columns, family + depth);
        String falsity = SQLite3_PST_ConditionGenerator.generateAlwaysFalse(columns);
        switch (family) {
            case 1:
                return depth % 2 == 0 ? "(CASE WHEN " + truth + " THEN " + value + " ELSE " + dead + " END)"
                        : "(CASE WHEN " + falsity + " THEN " + dead + " ELSE " + value + " END)";
            case 2:
                return depth % 2 == 0 ? "COALESCE(" + value + ", " + value + ")"
                        : "IFNULL((CASE WHEN " + falsity + " THEN " + dead + " ELSE NULL END), " + value + ")";
            case 3:
                return "(SELECT " + value + " WHERE " + truth + ")";
            case 4:
                return "COALESCE((SELECT " + dead + " WHERE " + falsity + "), "
                        + "(CASE WHEN " + truth + " THEN " + value + " ELSE " + dead + " END))";
            default: return value;
        }
    }
    private static boolean canReconstruct(String value) {
        String s = stripParens(value.trim());
        if (NUMERIC.matcher(s).matches() || s.equalsIgnoreCase("NULL")) { return true; }
        String mask = SQLite3_PST_ParameterFolder.maskSQL(s);
        if (Pattern.compile("(?i)\\bJSON[A-Z_0-9]*\\s*\\(").matcher(mask).find()) return false;
        // Raw JSON functions may carry a subtype. Existing scalar SELECT boundaries erase that subtype.
        if (!mask.trim().matches("(?is)^SELECT\\b.*")) { return false; }
        return affinityFreeProjection(selectProjection(s), 0)
                && !Pattern.compile("(?i)\\bCOLLATE\\b").matcher(mask).find();
    }
    private static boolean affinityFreeProjection(String projection, int depth) {
        if (projection == null || depth >= 8) { return false; }
        String s = stripParens(projection.trim()), masked = SQLite3_PST_ParameterFolder.maskSQL(s).trim();
        if (Pattern.compile("(?i)\\bJSON[A-Z_0-9]*\\s*\\(").matcher(masked).find()) return false;
        if (NUMERIC.matcher(s).matches() || s.equalsIgnoreCase("NULL")) { return true; }
        if (s.matches("(?is)(?:X)?'(?:[^']|'')*'")) { return true; }
        if (masked.matches("(?is)^SELECT\\b.*")) { return affinityFreeProjection(selectProjection(s), depth + 1); }
        if (Pattern.compile("(?i)\\bCOLLATE\\b").matcher(masked).find()) { return false; }
        if (masked.matches("(?is)^CAST\\s*\\(.*")) {
            int open = masked.indexOf('(');
            if (SQLite3_PST_ParameterFolder.findMatchingParen(s, open) == s.length() - 1) { return false; }
            return numericFamily(s) != null;
        }
        if (masked.matches("(?is)^CASE\\b.*END$")) { return true; }
        if (SQLite3_PST_SelectGenerator.isPlainArithmeticValue(s)) { return true; }
        // SQLite function results have no affinity. Scalar subqueries returning columns/CASTs are excluded.
        return masked.matches("(?is)^[A-Za-z_][A-Za-z_0-9]*\\s*\\(.*\\)$");
    }
    /** True for a bare (optionally qualified) column reference; such an argument may inherit a
     *  COLLATE declared on the column itself, which no SQL-text check can see. */
    private static boolean isBareColumnRef(String expression) {
        String s=stripParens(expression).trim();
        if(s.isEmpty())return false;
        if(Character.isDigit(s.charAt(0))||s.charAt(0)=='\''||s.charAt(0)=='X'
                ||s.charAt(0)=='x')return false;
        if(!s.matches("(?:[A-Za-z_][A-Za-z0-9_]*\\s*\\.\\s*)?(?:\"[A-Za-z0-9_]+\"|[A-Za-z_][A-Za-z0-9_]*)"))return false;
        String upper=s.toUpperCase(java.util.Locale.ROOT);
        for(String keyword:new String[]{"NULL","TRUE","FALSE","ROWID","OID","_ROWID_"})
            if(upper.equals(keyword))return true;
        return !s.contains(" ");
    }
    private static String stripParens(String expression) {
        String s = expression.trim();
        while (s.startsWith("(") && SQLite3_PST_ParameterFolder.findMatchingParen(s, 0) == s.length() - 1) {
            s = s.substring(1, s.length() - 1).trim();
        }
        return s;
    }
    /** True when an operand may be evaluated several times without changing its own value. */
    private static boolean repeatableOperand(String expression) {
        if (expression == null) return false;
        String lower = expression.toLowerCase(java.util.Locale.ROOT);
        return !(lower.contains("random(") || lower.contains("randomblob(") || lower.contains("changes(")
                || lower.contains("last_insert_rowid(") || lower.contains("total_changes("));
    }
    private static String selectProjection(String select) {
        String s = select.trim();
        if (!SQLite3_PST_ParameterFolder.maskSQL(s).matches("(?is)^SELECT\\b.*")) { return null; }
        int end = s.length();
        for (String clause : new String[] { "FROM", "WHERE", "GROUP", "HAVING", "ORDER", "LIMIT", "WINDOW",
                "UNION", "EXCEPT", "INTERSECT" }) {
            int pos = SQLite3_PST_ParameterFolder.topLevelKeyword(s, clause);
            if (pos >= 0) { end = Math.min(end, pos); }
        }
        String projection = s.substring(6, end).trim();
        if (projection.matches("(?is)^(?:DISTINCT|ALL)\\b.*")) { return null; }
        return SQLite3_PST_ParameterFolder.splitArguments(projection).size() == 1 ? projection : null;
    }

    /** Projection rewrites stay inside their original SELECT; no bare-column/CAST affinity is erased. */
    private static String reconstructProjections(String expression, List<String> columns, int depth) {
        return mapSelectBlocks(expression, (body) -> {
            String projection = selectProjection(body);
            if (!affinityFreeProjection(projection, 0)
                    || depth % 2 == 0 && projection.length() > DUPLICATION_LIMIT) { return body; }
            int start = body.toUpperCase(java.util.Locale.ROOT).indexOf("SELECT") + 6;
            int offset = body.indexOf(projection, start);
            if (offset < 0) { return body; }
            List<String> scoped = scopedColumns(body, columns);
            String truth = SQLite3_PST_ConditionGenerator.generateAlwaysTrue(scoped);
            String dead = SQLite3_PST_ConditionGenerator.inactiveExpression(scoped, depth);
            String replacement = depth % 2 == 0 ? "COALESCE(" + projection + ", " + projection + ")"
                    : "CASE WHEN " + truth + " THEN " + projection + " ELSE " + dead + " END";
            return body.substring(0, offset) + replacement + body.substring(offset + projection.length());
        });
    }
    private interface SelectRewrite { String apply(String body); }
    private static String mapSelectBlocks(String expression, SelectRewrite rewrite) {
        return mapSelectBlocks(expression, rewrite, 0);
    }
    private static String mapSelectBlocks(String expression, SelectRewrite rewrite, int depth) {
        if (depth >= 32 || expression.length() > MAX_SQL_LENGTH) { return expression; }
        String masked = SQLite3_PST_ParameterFolder.maskSQL(expression);
        StringBuilder out = new StringBuilder();
        int cursor = 0;
        for (int i = 0; i < masked.length(); i++) {
            if (masked.charAt(i) != '(') { continue; }
            int close = SQLite3_PST_ParameterFolder.findMatchingParen(expression, i);
            if (close < 0) { return expression; }
            out.append(expression, cursor, i + 1);
            String body = expression.substring(i + 1, close);
            String rewritten = mapSelectBlocks(body, rewrite, depth + 1);
            if (body.length() <= MAX_SQL_LENGTH / 2 && SQLite3_PST_ParameterFolder.maskSQL(body).trim().matches("(?is)^SELECT\\b.*")) {
                rewritten = rewrite.apply(rewritten);
            }
            out.append(rewritten).append(')'); cursor = close + 1; i = close;
            if (out.length() > MAX_SQL_LENGTH) { return expression; }
        }
        String rebuilt = out.append(expression.substring(cursor)).toString();
        return rebuilt.length() > MAX_SQL_LENGTH ? expression : rebuilt;
    }
    private static String transformSubqueryPredicates(String expression, int strategy) {
        return mapSelectBlocks(expression, body -> {
            int where = SQLite3_PST_ParameterFolder.topLevelKeyword(body, "WHERE");
            if (where < 0) { return body; }
            int end = body.length();
            for (String word : new String[] { "GROUP", "HAVING", "WINDOW", "ORDER", "LIMIT", "OFFSET",
                    "UNION", "EXCEPT", "INTERSECT" }) {
                int pos = SQLite3_PST_ParameterFolder.topLevelKeyword(body, word);
                if (pos >= 0 && pos > where) { end = Math.min(end, pos); }
            }
            String predicate = body.substring(where + 5, end).trim();
            if (predicate.isEmpty()) { return body; }
            SQLite3_PST_ConditionGenerator.PredicateNode tree = SQLite3_PST_ConditionGenerator.parsePredicate(predicate);
            String replacement = SQLite3_PST_ConditionGenerator.transform(tree, strategy).sql();
            return body.substring(0, where + 5) + " " + replacement + " " + body.substring(end);
        });
    }

    /** Permute only equal storage-class numeric arguments, avoiding collation and INTEGER/REAL tie changes. */
    private void addSymmetricPermutations(Map<String, String> result, ParameterFoldResult fold,
                                                 FunctionSemanticModel model, String original, Map<String, String> stage2, boolean composed, int requestedPermutation) {
        if (model.symmetricSubsets.isEmpty() || fold.paramPlaceholders.size() < 2) { return; }
        String family = null;
        for (String key : fold.paramPlaceholders) {
            String next = numericFamily(fold.paramMap.get(key));
            if (next == null || family != null && !family.equals(next)) { return; }
            family = next;
        }
        for (int permutation = 0; permutation < 2; permutation++) {
            if (requestedPermutation >= 0 && requestedPermutation != permutation) continue;
            String folded = fold.foldedSQL;
            int size = fold.paramPlaceholders.size();
            for (int i = 0; i < size; i++) {
                // Use opaque temporary tokens to avoid accidental replacement inside another argument.
                folded = replaceToken(folded, fold.paramPlaceholders.get(i), "PST_PERMUTED_SLOT_" + i);
            }
            for (int i = 0; i < size; i++) {
                String source = fold.paramPlaceholders.get(permutation == 0 ? size - 1 - i : (i + 1) % size);
                String value = stage2.containsKey(source) ? stage2.get(source) : fold.paramMap.get(source);
                folded = replaceToken(folded, "PST_PERMUTED_SLOT_" + i, value);
            }
            add(result, (composed ? "Stage3_JointComposed" : "Stage3_JointSymmetric")
                    + (permutation == 0 ? "Reverse" : "Rotate"), folded, fold, original);
        }
    }
    private static String numericFamily(String value) {
        String s = stripParens(value.trim());
        if (SQLite3_PST_ParameterFolder.maskSQL(s).matches("(?is)^SELECT\\b.*")) {
            String projection = selectProjection(s);
            return projection == null ? null : numericFamily(projection);
        }
        if (NUMERIC.matcher(s).matches()) {
            if (!s.matches("[+-]?[0-9]+")) { return "REAL"; }
            try { Long.parseLong(s); return "INTEGER"; } catch (NumberFormatException ex) { return "REAL"; }
        }
        String masked = SQLite3_PST_ParameterFolder.maskSQL(s);
        if (Pattern.compile("(?i)\\bCOLLATE\\b").matcher(masked).find()) { return null; }
        if (masked.matches("(?is)^\\(?CAST\\s*\\(.* AS INTEGER\\)\\s*%\\s*1000\\)?$")) { return "INTEGER"; }
        if (masked.matches("(?is)^\\(?CAST\\s*\\(.* AS REAL\\)\\s*%\\s*1000\\)?$")) { return "REAL"; }
        return null;
    }

    private static final Pattern QUALIFIED_COLUMN = Pattern.compile(
            "\\b[A-Za-z_][A-Za-z_0-9]*\\.(?:[A-Za-z_][A-Za-z_0-9]*|\"(?:[^\"]|\"\")+\")");
    private static List<String> outerColumns(String expr) {
        List<String> columns = new ArrayList<>();
        String masked = SQLite3_PST_ParameterFolder.maskSQL(expr);
        Matcher m = QUALIFIED_COLUMN.matcher(expr);
        while (m.find()) {
            if (!Character.isWhitespace(masked.charAt(m.start())) && !columns.contains(m.group())) columns.add(m.group());
        }
        return columns;
    }


    private static boolean containsSelect(String expression) {
        for(SQLite3_PST_ParameterFolder.SQLToken token:SQLite3_PST_ParameterFolder.tokens(expression))
            if(token.text.equalsIgnoreCase("SELECT")||token.text.equalsIgnoreCase("WITH"))return true;
        return false;
    }
    /** Plain inputs no longer depend on a SELECT preinstalled by the generator. */
    private static String introducePlainParameter(String expression,List<String> columns,int family,String function) {
        String value=stripParens(expression.trim());
        String mask=SQLite3_PST_ParameterFolder.maskSQL(value);
        boolean metadataSensitive=Pattern.compile("(?i)\\b(?:COLLATE|JSON[A-Z_0-9]*)\\b").matcher(mask).find();
        boolean literal=NUMERIC.matcher(value).matches()||value.equalsIgnoreCase("NULL")
                ||value.matches("(?is)(?:X)?'(?:[^']|'')*'");
        boolean knownValue=!metadataSensitive && (SQLite3_PST_ParameterFolder.permitsScalarBoundary(function, value)
                || literal||numericFamily(value)!=null
                ||SQLite3_PST_SelectGenerator.isPlainArithmeticValue(value));
        if(!knownValue) {
            // Parentheses preserve the expression's existing affinity/collation/subtype.
            // Do not invent a general metadata-transparency rule for raw columns or CASTs.
            return expression; // NOT_APPLICABLE: never count parentheses as semantic work.
        }
        String truth=SQLite3_PST_ConditionGenerator.generateAlwaysTrue(columns);
        RelationPlan plan=new RelationPlan();
        String v=plan.alias;
        switch(family%3) {
        case 0:return "(SELECT "+expression+" WHERE "+truth+")";
        case 1:return "(SELECT "+expression+" FROM (SELECT "+plan.key+" AS k) AS "+v
            +" WHERE "+v+".k="+plan.key+" AND ("+truth+"))";
        default:return "(SELECT "+expression+" FROM (SELECT "+plan.key+" AS k UNION ALL SELECT "+plan.other
            +") AS "+v+" WHERE "+v+".k="+plan.key+" AND ("+truth+") ORDER BY "+v+".k LIMIT 1)";
        }
    }

    /** Recursive predicate expansion with explicit depth and output-size bounds. */
    private static String rewriteSubqueries(String expression, List<String> columns, int strategy) {
        final int[] block = {0};
        return mapSelectBlocks(expression, body -> {
            List<String> scoped = scopedColumns(body, columns);
            String truth = strategy == 0
                    ? SQLite3_PST_ConditionGenerator.generateAlwaysTrue(scoped)
                    : SQLite3_PST_ConditionGenerator.complexIdentity(scoped, strategy + block[0]).sql();
            block[0]++;
            return rewriteSelect(body, truth);
        });
    }

    // Suppress correlation seeds when an inner SELECT redeclares a referenced qualifier.
    private static List<String> scopedColumns(String body, List<String> columns) {
        String masked = SQLite3_PST_ParameterFolder.maskSQL(body);
        for (String column : columns) {
            String qualifier = Pattern.quote(column.substring(0, column.indexOf('.')));
            Matcher shadow = Pattern.compile("(?i)\\b(?:AS|FROM|JOIN)\\s+(?:\"" + qualifier
                    + "\"|" + qualifier + "\\b)").matcher(body);
            while (shadow.find()) {
                if (!Character.isWhitespace(masked.charAt(shadow.start()))) return Collections.emptyList();
            }
        }
        return columns;
    }

    private static String rewriteSelect(String body, String truth) {
        for (String word : new String[] { "UNION", "EXCEPT", "INTERSECT", "WITH", "GROUP", "HAVING", "WINDOW" }) {
            if (SQLite3_PST_ParameterFolder.topLevelKeyword(body, word) >= 0) { return body; }
        }
        int where = SQLite3_PST_ParameterFolder.topLevelKeyword(body, "WHERE");
        int boundary = body.length();
        for (String word : new String[] { "ORDER", "LIMIT", "OFFSET" }) {
            int pos = SQLite3_PST_ParameterFolder.topLevelKeyword(body, word);
            if (pos >= 0) { boundary = Math.min(boundary, pos); }
        }
        // Templates only contain scalar projections; skip aggregates in any externally supplied fold.
        int from = SQLite3_PST_ParameterFolder.topLevelKeyword(body, "FROM");
        int projectionEnd = from >= 0 ? from : where >= 0 ? where : boundary;
        String projection = SQLite3_PST_ParameterFolder.maskSQL(body.substring(0, projectionEnd));
        if (Pattern.compile("(?i)\\b(?:COUNT|SUM|AVG|TOTAL|GROUP_CONCAT|MIN|MAX|JSON_GROUP_ARRAY|JSON_GROUP_OBJECT)\\s*\\(")
                .matcher(projection).find()) { return body; }
        if (where >= 0) {
            if (where >= boundary) { return body; }
            String predicate = body.substring(where + 5, boundary).trim();
            if (predicate.isEmpty()) { return body; }
            return body.substring(0, where + 5) + " (" + predicate + ") AND (" + truth + ") " + body.substring(boundary);
        }
        return body.substring(0, boundary) + " WHERE " + truth + " " + body.substring(boundary);
    }
    private static String replaceToken(String sql, String key, String value) {
        return sql.replaceAll("(?<![A-Za-z0-9_])" + Pattern.quote(key) + "(?![A-Za-z0-9_])", Matcher.quoteReplacement(value));
    }
    public List<String> getSupportedStages() {
        List<String> stages = new ArrayList<>();
        Collections.addAll(stages, "Stage1_Active_p<index>", "Stage1_Active", "Stage2_IdentityComplex",
                "Stage2_CaseReconstruction", "Stage2_CoalesceReconstruction", "Stage2_NestedScalar",
                "Stage2_BranchFusion", "Stage2_ProjectionReconstruction", "Stage3_ReorderAndPermute",
                "Stage3_Reassociate", "Stage3_DeMorgan", "Stage3_Distribute", "Stage3_DoubleNegation",
                "Stage3_SymmetricReverse", "Stage3_SymmetricRotate", "Stage3_ComposedReverse",
                "Stage3_ComposedRotate", "Stage2_CommentProbe");
        return Collections.unmodifiableList(stages);
    }
}
