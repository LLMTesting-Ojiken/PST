package sqlancer.sqlite3.oracle.FRT.PST_BRANCH;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.regex.Pattern;

import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_FPSMRegistry.ParameterSpec;
import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_ParameterFolder.ParameterFoldResult;

/** S103-S105: explicit parameter-source rules, applicability checks and compatible combinations. */
public final class SQLite3_PST_RulePlanner {
    private static final int MAX_CANDIDATES=Math.max(4,Integer.getInteger("pst.sqlite.maxComplexCandidates",24));
    private static final int MAX_LENGTH=Math.max(4096,Integer.getInteger("pst.sqlite.maxMutationLength",6000));
    private static final int SEMANTIC_AST_VARIANTS=Math.max(1,Math.min(8,
            Integer.getInteger("pst.sqlite.semanticAstVariants",3)));
    /** One baseline in N carries the dead-branch injection; it is the costliest family per query. */
    private static final boolean CONST_SUBQUERY_WRAP=
            Boolean.parseBoolean(System.getProperty("pst.sqlite.constSubqueryWrap","false"));

    private static final int DEAD_BRANCH_CADENCE=
            Math.max(1,Integer.getInteger("pst.sqlite.deadBranchCadence",5));

    /**
     * Aggregates whose output order is directly observable through an internal {@code ORDER BY}.
     * Wrapping the value expression of such a call in a CASE / CTE / scalar-subquery shape leaves the
     * aggregate result set unchanged but lets the engine re-evaluate the ordering key through a
     * different plan shape, so an equivalent pair can legitimately differ in element order only.
     * For those anchors the AST decoration layer is withdrawn and the pure in-place substitution is
     * kept, which is the pair shape the aggregate comparison rule was proved for.
     */
    private static final Pattern ORDERED_AGGREGATE_CALL=Pattern.compile(
            "(?i)\\b(?:GROUP_CONCAT|STRING_AGG|JSON_GROUP_ARRAY|JSONB_GROUP_ARRAY|"
                    +"JSON_GROUP_OBJECT|JSONB_GROUP_OBJECT)\\s*(?:/\\*[^*]*\\*/\\s*)*\\(");
    private static final Pattern INTERNAL_ORDER_BY=Pattern.compile("(?i)\\border\\s+by\\b");
    /** Per-function count of anchors whose AST decoration was withdrawn for the reason above. */
    private static final ConcurrentHashMap<String,LongAdder> AST_SKIP_ORDERED=new ConcurrentHashMap<>();

    public static String astSkipTop(int limit) {
        List<String> rows=new ArrayList<>();
        for(Map.Entry<String,LongAdder> entry:AST_SKIP_ORDERED.entrySet()) {
            rows.add(entry.getKey()+":"+entry.getValue().sum());
        }
        rows.sort((a,b)->{
            long x=Long.parseLong(a.substring(a.lastIndexOf(':')+1));
            long y=Long.parseLong(b.substring(b.lastIndexOf(':')+1));
            return x!=y?Long.compare(y,x):a.compareTo(b);
        });
        return new ArrayList<>(rows.subList(0,Math.min(limit,rows.size()))).toString();
    }

    /** Guards whose truth value is a documented constant, so the skipped branch is dead code. */
    private static final String[] GUARD_TRUE= {"1","-1","2","(1=1)","(abs(-1))",
            "(length('abc')>2)","(CASE WHEN 1 THEN 1 ELSE 0 END)",
            "(coalesce(1,NULL))","(SELECT 1 FROM (SELECT 1 AS k) WHERE k=1)"};
    /** Expressions that must stay unevaluated; a result change proves the branch ran anyway. */
    private static final String[] BAIT_FILLERS= {"NULL","(abs(-9223372036854775808))",
            "(1/0)","(9223372036854775807+1)","(SELECT MAX(v) FROM (SELECT 1 AS v WHERE 0))",
            "(substr('abc',9007199254740993))","(zeroblob(-1))","(json_extract('{}','$..x'))"};

    private static final String[] GUARD_FALSE= {"0","(1=0)","(CASE WHEN 0 THEN 1 ELSE 0 END)",
            "(SELECT 0 FROM (SELECT 1 AS k) WHERE k=0)"};

    private static final AtomicInteger WINDOW_CURSOR=new AtomicInteger();
    private static final ConcurrentHashMap<String,LongAdder> REAL_LOOKUP_DIAGNOSTICS=
            new ConcurrentHashMap<>();

    private static void realLookupDiagnostic(String event) {
        REAL_LOOKUP_DIAGNOSTICS.computeIfAbsent(event,ignored->new LongAdder()).increment();
    }

    public static Map<String,Long> realLookupDiagnostics() {
        Map<String,Long> snapshot=new java.util.TreeMap<>();
        REAL_LOOKUP_DIAGNOSTICS.forEach((key,value)->snapshot.put(key,value.sum()));
        return snapshot;
    }

    public enum SourceRule {
        R_SRC_SCALAR("SIMPLE_SCALAR",false) {
            String apply(String e,String a){return "(SELECT "+e+" FROM (SELECT 1 AS k) AS "+a+" WHERE "+a+".k=1)";}
        },
        R_SRC_JOIN("SIMPLE_JOIN",false) {
            String apply(String e,String a){return "(SELECT "+e+" FROM (SELECT 1 AS k) AS "+a
                    +" JOIN (SELECT 1 AS k) AS "+a+"_j ON "+a+".k="+a+"_j.k)";}
        },
        R_SRC_CTE("SIMPLE_CTE",false) {
            String apply(String e,String a){return "(WITH "+a+"(v) AS (SELECT "+e+") SELECT v FROM "+a+")";}
        },
        R_SRC_DISTINCT("SIMPLE_DISTINCT",false) {
            String apply(String e,String a){return "(SELECT DISTINCT "+e+")";}
        },
        R_SRC_LIMIT("SIMPLE_LIMIT",false) {
            String apply(String e,String a){return "(SELECT "+e+" ORDER BY 1 LIMIT 1 OFFSET 0)";}
        },
        R_SRC_AGGREGATE("SIMPLE_AGGREGATE",false) {
            String apply(String e,String a){return "(SELECT MAX(v) FROM (SELECT "+e+" AS v) AS "+a+")";}
        },
        R_MULTI_DISTINCT("MULTI_ROW",true) {
            String apply(String e,String a){return "(SELECT DISTINCT v FROM (SELECT "+e+" AS v UNION ALL SELECT "+e+") AS "+a+")";}
        },
        R_MULTI_FILTER("MULTI_ROW",true) {
            String apply(String e,String a){return "(SELECT MAX(v) FILTER (WHERE live=1) FROM (SELECT "+e
                    +" AS v,1 AS live UNION ALL SELECT NULL,0) AS "+a+")";}
        },
        R_CTX_CASE("CASE_CONTEXT",true) {
            String apply(String e,String a){return "(CASE WHEN (1=1 AND COALESCE(1,0)=1) THEN "+e+" ELSE NULL END)";}
        },
        R_CTX_COALESCE("CASE_CONTEXT",true) {
            String apply(String e,String a){return "COALESCE((SELECT NULL WHERE 1=0), "+e+")";}
        },
        R_CTX_PREDICATE("CASE_CONTEXT",true) {
            String apply(String e,String a){return "(SELECT "+e+" WHERE (1=1 AND NOT (1=0 OR NULL IS NOT NULL)))";}
        };
        public final String sourceKind;
        public final boolean complex;
        SourceRule(String source,boolean isComplex){sourceKind=source;complex=isComplex;}
        abstract String apply(String expression,String alias);
    }

    public static final class PlannedCandidate {
        public final String sql;
        public final SQLite3_PST_TransformationPlan plan;
        PlannedCandidate(String sql,SQLite3_PST_TransformationPlan plan){this.sql=sql;this.plan=plan;}
    }

    public List<PlannedCandidate> generate(ParameterFoldResult fold) {
        return generate(fold,null);
    }

    /**
     * Generate P* from the already-proved P' root.  When a semantic pair owns the root, its
     * executable per-argument contract is authoritative; live registries remain additive and
     * continue to serve native/generic-only queries.
     */
    public List<PlannedCandidate> generate(ParameterFoldResult fold,
            SQLite3_PST_MutatorEngine.ContractPlan semanticContract) {
        List<PlannedCandidate> all=new ArrayList<>();
        List<Integer> eligible=eligibleArguments(fold);
        for(int argument:eligible)for(SourceRule rule:SourceRule.values()) {
            if(rule==SourceRule.R_MULTI_FILTER&&!aggregateSafe(fold,argument))continue;
            add(all,fold,Arrays.asList(argument),Arrays.asList(rule));
        }
        for(int argument:eligible)addParameterAware(all,fold,argument);
        // Function-level consumption proofs are stronger than value preservation: an argument
        // proven unconsumed may deliberately receive a different, preparation-safe expression.
        addConsumptionFree(all,fold);
        addPartialConsumption(all,fold);
        addNormalizedArguments(all,fold);
        addCrossArgumentRelations(all,fold);
        addSemanticContractAst(all,fold,semanticContract);
        addContractAst(all,fold);
        addLawAssertNull(all,fold);
        addConstantSubqueryWrap(all,fold);
        addDeadBranchInjection(all,fold);
        // The AST family is additive: legacy fixed shapes, function-semantic rules and all
        // feedback-guided families remain available while compositional candidates are learned.
        for(int argument:eligible)addAstComplexified(all,fold,argument);
        for(int argument:eligible)addValueEquivalent(all,fold,argument);
        for(int argument:eligible)addRealLookup(all,fold,argument);
        // Pairwise combinations are real simultaneous changes to two distinct parameters.
        for(int left=0;left<eligible.size();left++)for(int right=left+1;right<eligible.size();right++)
            for(SourceRule a:SourceRule.values())for(SourceRule b:SourceRule.values()) {
                if((a.complex||b.complex)&&compatible(fold,eligible.get(left),a,eligible.get(right),b))
                    add(all,fold,Arrays.asList(eligible.get(left),eligible.get(right)),Arrays.asList(a,b));
            }
        // Direct semantic P' is scheduled by the Oracle. Every additional P* admitted by the
        // unified contract path must contain a compositional AST layer.
        if(semanticContract!=null)all.removeIf(candidate -> !containsAstLayer(candidate.plan));
        if(all.size()<=MAX_CANDIDATES)return all;
        List<PlannedCandidate> window=new ArrayList<>(MAX_CANDIDATES);
        Set<Integer> selected=new HashSet<>();
        // Preserve at least one candidate from every v8 family before rotating the remainder.
        for(String family:Arrays.asList("SEMANTIC_CONTRACT_AST","CONDITION_TRUTH","CONSUMPTION_FREE","DEAD_BRANCH","CONST_SUBQUERY","LAW_ASSERT","PARTIAL_CONSUMED","NORMALIZED_ARGUMENT","CROSS_ARGUMENT","REAL_LOOKUP","VALUE_EQUIVALENT","PARAM_ROLE","AST_COMPOSED","MULTI_ROW",
                "CASE_CONTEXT","JOINT","SIMPLE")) {
            for(int i=0;i<all.size();i++)if(family.equals(family(all.get(i)))) {
                window.add(all.get(i));selected.add(i);break;
            }
        }
        // VALUE_EQUIVALENT contains materially different typed relations. Candidate growth from
        // AST descendants must not collapse all of them to the first rule in the family.
        Set<String> retainedValueRules=new HashSet<>();
        for(int i=0;i<all.size()&&retainedValueRules.size()<8;i++) {
            PlannedCandidate candidate=all.get(i);
            if(!"VALUE_EQUIVALENT".equals(family(candidate)))continue;
            String rule=candidate.plan.ruleId.replaceAll("->R_AST_.*$","");
            if(retainedValueRules.add(rule)&&selected.add(i))window.add(candidate);
        }
        // A direct P' and its P'->P* descendant share the same semantic family. Preserve one of
        // each before rotation; otherwise the family-level window keeps only P' and silently
        // discards the contract-aware AST work.
        for(String family:Arrays.asList("PARTIAL_CONSUMED","NORMALIZED_ARGUMENT","CROSS_ARGUMENT")) {
            for(int i=0;i<all.size();i++)if(!selected.contains(i)&&family.equals(family(all.get(i)))
                    &&all.get(i).plan.sourceKind.contains("->AST_COMPOSED")) {
                window.add(all.get(i));selected.add(i);break;
            }
        }
        int start=Math.floorMod(WINDOW_CURSOR.getAndAdd(MAX_CANDIDATES),all.size());
        for(int i=0;window.size()<MAX_CANDIDATES&&i<all.size();i++) {
            int index=(start+i)%all.size();if(selected.add(index))window.add(all.get(index));
        }
        return window;
    }

    private static boolean containsAstLayer(SQLite3_PST_TransformationPlan plan) {
        if(plan==null)return false;
        for(String source:plan.sourceKinds)if(source!=null&&source.contains("AST_"))return true;
        return false;
    }

    /**
     * True when the anchor call overlaps an aggregate call that carries its own {@code ORDER BY}.
     * The folded pair for such an anchor must stay a pure in-place substitution: an added CASE / CTE
     * layer around the value expression is a second shape change on top of the parameter change, and
     * the aggregate comparison property does not survive it.
     */
    private boolean astDecorationAllowed(ParameterFoldResult fold) {
        if(fold==null||fold.originalSQL==null||fold.callEnd<=fold.callStart)return true;
        String sql=fold.originalSQL;
        java.util.regex.Matcher matcher=ORDERED_AGGREGATE_CALL.matcher(sql);
        while(matcher.find()) {
            int open=sql.indexOf('(',matcher.start());
            if(open<0)continue;
            int close=SQLite3_PST_ParameterFolder.findMatchingParen(sql,open);
            if(close<0)continue;
            if(!INTERNAL_ORDER_BY.matcher(sql.substring(open+1,close)).find())continue;
            if(fold.callStart<=close && fold.callEnd>=open) {
                AST_SKIP_ORDERED.computeIfAbsent(fold.funcName,ignored->new LongAdder()).increment();
                return false;
            }
        }
        return true;
    }

    private void addSemanticContractAst(List<PlannedCandidate> out,ParameterFoldResult fold,
            SQLite3_PST_MutatorEngine.ContractPlan contractPlan) {
        if(contractPlan==null)return;
        if(!astDecorationAllowed(fold))return;
        int arity=fold.paramPlaceholders.size();
        for(SQLite3_PST_MutatorEngine.ArgumentPlan argument:contractPlan.arguments) {
            if(argument.index<0||argument.index>=arity
                    ||"<absent>".equals(argument.mutatedExpression))continue;
            // NOT_EVALUATED / VALUE_FREE_EVALUATED describe a *per-row* consumption property:
            // IFNULL's fallback, an IIF branch, a JSON edit value and LEAD's default are skipped
            // only on the rows where the pattern holds.  A static rewrite of the argument here
            // drops that guard (the in-place constructors in MutatorEngine build the guarded
            // CASE themselves), so these two roles are not eligible for the AST layer.
            if(argument.guardedRowWise&&(argument.role==SQLite3_PST_FPSMRegistry.MutationRole.NOT_EVALUATED
                    ||argument.role==SQLite3_PST_FPSMRegistry.MutationRole.VALUE_FREE_EVALUATED))continue;
            String key=fold.paramPlaceholders.get(argument.index);
            String expression=fold.paramMap.get(key);
            if(expression==null)continue;
            List<SQLite3_PST_AstComplexifier.Variant> variants=
                    SQLite3_PST_AstComplexifier.generateForSemanticContract(
                            expression,argument.parameter,argument.index,fold.funcName,argument.role);
            for(SQLite3_PST_AstComplexifier.Variant variant:variants) {
                Map<String,String> values=new LinkedHashMap<>(fold.paramMap);
                values.put(key,variant.scalarExpression);
                String sql=SQLite3_PST_ParameterFolder.unfold(fold.foldedSQL,values);
                addPlan(out,fold,Arrays.asList(argument.index),
                        Arrays.asList("R_SEMANTIC_CONTRACT_"+contractPlan.caseId+"_"
                                +argument.role+"_"+variant.ruleSuffix+"@p"+argument.index),
                        Arrays.asList("SEMANTIC_CONTRACT_AST_"+argument.role+"_"
                                +variant.sourceKind),sql,
                        contractPlan.evidence+"; role="+argument.role+"; preservation="
                                +argument.preservation+"; "+variant.proof);
            }
        }
    }

    private void addPartialConsumption(List<PlannedCandidate> out,ParameterFoldResult fold) {
        List<SQLite3_PST_ParameterContractRegistry.ParameterContract> contracts=
                SQLite3_PST_ParameterContractRegistry.resolve(fold);
        for(SQLite3_PST_PartialConsumptionRegistry.Variant variant:
                SQLite3_PST_PartialConsumptionRegistry.variants(fold)) {
            if(variant.argument<0||variant.argument>=contracts.size()
                    ||!contracts.get(variant.argument).semanticCapabilities.contains(
                            SQLite3_PST_ParameterContractRegistry.ContractKind.PARTIALLY_CONSUMED))continue;
            Map<String,String> values=new LinkedHashMap<>(fold.paramMap);
            values.put(fold.paramPlaceholders.get(variant.argument),variant.expression);
            String sql=SQLite3_PST_ParameterFolder.unfold(fold.foldedSQL,values);
            addPlan(out,fold,Arrays.asList(variant.argument),Arrays.asList(variant.ruleId),
                    Arrays.asList(variant.sourceKind),sql,variant.proof);
            addSemanticAstDecorations(out,fold,variant.argument,variant.expression,variant.ruleId,
                    variant.sourceKind,variant.proof);
        }
    }

    private void addNormalizedArguments(List<PlannedCandidate> out,ParameterFoldResult fold) {
        List<SQLite3_PST_ParameterContractRegistry.ParameterContract> contracts=
                SQLite3_PST_ParameterContractRegistry.resolve(fold);
        for(SQLite3_PST_NormalizationRegistry.Variant variant:
                SQLite3_PST_NormalizationRegistry.variants(fold)) {
            if(variant.argument<0||variant.argument>=contracts.size()
                    ||!contracts.get(variant.argument).semanticCapabilities.contains(
                            SQLite3_PST_ParameterContractRegistry.ContractKind.NORMALIZED_EQUIVALENT))continue;
            Map<String,String> values=new LinkedHashMap<>(fold.paramMap);
            values.put(fold.paramPlaceholders.get(variant.argument),variant.expression);
            String sql=SQLite3_PST_ParameterFolder.unfold(fold.foldedSQL,values);
            addPlan(out,fold,Arrays.asList(variant.argument),Arrays.asList(variant.ruleId),
                    Arrays.asList(variant.sourceKind),sql,variant.proof);
            addSemanticAstDecorations(out,fold,variant.argument,variant.expression,variant.ruleId,
                    variant.sourceKind,variant.proof);
        }
    }

    private void addCrossArgumentRelations(List<PlannedCandidate> out,ParameterFoldResult fold) {
        List<SQLite3_PST_ParameterContractRegistry.ParameterContract> contracts=
                SQLite3_PST_ParameterContractRegistry.resolve(fold);
        for(SQLite3_PST_CrossArgumentRegistry.Variant variant:
                SQLite3_PST_CrossArgumentRegistry.variants(fold)) {
            if(variant.argument<0||variant.argument>=contracts.size()
                    ||!contracts.get(variant.argument).semanticCapabilities.contains(
                            SQLite3_PST_ParameterContractRegistry.ContractKind.CROSS_ARGUMENT_RELATION))continue;
            Map<String,String> values=new LinkedHashMap<>(fold.paramMap);
            values.put(fold.paramPlaceholders.get(variant.argument),variant.expression);
            String sql=SQLite3_PST_ParameterFolder.unfold(fold.foldedSQL,values);
            addPlan(out,fold,Arrays.asList(variant.argument),Arrays.asList(variant.ruleId),
                    Arrays.asList(variant.sourceKind),sql,variant.proof);
            addSemanticAstDecorations(out,fold,variant.argument,variant.expression,variant.ruleId,
                    variant.sourceKind,variant.proof);
        }
    }

    private void addSemanticAstDecorations(List<PlannedCandidate> out,ParameterFoldResult fold,
            int argument,String semanticExpression,String semanticRule,String semanticSource,String proof) {
        if(!astDecorationAllowed(fold))return;
        SQLite3_PST_FPSMRegistry.FunctionSemanticModel model=
                SQLite3_PST_FPSMRegistry.getModel(fold.funcName);
        if(model==null)return;
        ParameterSpec parameter=model.parameterAt(fold.kind,fold.paramPlaceholders.size(),argument);
        List<SQLite3_PST_AstComplexifier.Variant> ast=
                SQLite3_PST_AstComplexifier.generateProvenScalar(semanticExpression,parameter,argument);
        String key=fold.paramPlaceholders.get(argument);
        for(int i=0;i<Math.min(SEMANTIC_AST_VARIANTS,ast.size());i++) {
            SQLite3_PST_AstComplexifier.Variant variant=ast.get(i);
            Map<String,String> values=new LinkedHashMap<>(fold.paramMap);
            values.put(key,variant.scalarExpression);
            String sql=SQLite3_PST_ParameterFolder.unfold(fold.foldedSQL,values);
            addPlan(out,fold,Arrays.asList(argument),
                    Arrays.asList(semanticRule+"->R_"+variant.ruleSuffix+"@p"+argument),
                    Arrays.asList(semanticSource+"->"+variant.sourceKind),sql,
                    proof+"; then value-preserving AST over proved scalar P'; structure="
                            +variant.structureFingerprint);
        }
    }

    private void addConsumptionFree(List<PlannedCandidate> out,ParameterFoldResult fold) {
        List<SQLite3_PST_ParameterContractRegistry.ParameterContract> contracts=
                SQLite3_PST_ParameterContractRegistry.resolve(fold);
        for(SQLite3_PST_ConsumptionRegistry.Variant variant:
                SQLite3_PST_ConsumptionRegistry.variants(fold)) {
            if(variant.argument<0||variant.argument>=contracts.size())continue;
            SQLite3_PST_ParameterContractRegistry.ContractKind required=
                    variant.sourceKind.contains("CONDITION_TRUTH")
                    ?SQLite3_PST_ParameterContractRegistry.ContractKind.TRUTH_PRESERVING
                    :SQLite3_PST_ParameterContractRegistry.ContractKind.UNCONSUMED_FREE;
            if(contracts.get(variant.argument).activeContract!=required)continue;
            Map<String,String> values=new LinkedHashMap<>(fold.paramMap);
            values.put(fold.paramPlaceholders.get(variant.argument),variant.expression);
            String sql=SQLite3_PST_ParameterFolder.unfold(fold.foldedSQL,values);
            addPlan(out,fold,Arrays.asList(variant.argument),Arrays.asList(variant.ruleId),
                    Arrays.asList(variant.sourceKind),sql,variant.proof+"; contractRegistry="
                            +contracts.get(variant.argument).evidence);
        }
    }

    private void addAstComplexified(List<PlannedCandidate> out,ParameterFoldResult fold,int argument) {
        if(!astDecorationAllowed(fold))return;
        SQLite3_PST_FPSMRegistry.FunctionSemanticModel model=SQLite3_PST_FPSMRegistry.getModel(fold.funcName);
        if(model==null)return;
        ParameterSpec parameter=model.parameterAt(fold.kind,fold.paramPlaceholders.size(),argument);
        String key=fold.paramPlaceholders.get(argument),expression=fold.paramMap.get(key);
        for(SQLite3_PST_AstComplexifier.Variant variant:
                SQLite3_PST_AstComplexifier.generate(expression,parameter,argument)) {
            Map<String,String> values=new LinkedHashMap<>(fold.paramMap);
            values.put(key,variant.scalarExpression);
            String sql=SQLite3_PST_ParameterFolder.unfold(fold.foldedSQL,values);
            addPlan(out,fold,Arrays.asList(argument),
                    Arrays.asList("R_"+variant.ruleSuffix+"@p"+argument),
                    Arrays.asList(variant.sourceKind),sql,
                    variant.proof+"; structure="+variant.structureFingerprint);
        }
    }

    /**
     * Injects an arbitrary deep expression into a branch that provably never runs: {@code x} becomes
     * {@code iif(<constant true>, x, <free>)}.  The wrapper returns exactly the original value, so the
     * pair is equivalent by construction while the nested dead expression may be as deep as the AST
     * productions allow.  The mirror form {@code iif(<constant false>, <free>, x)} exercises the
     * other side of the evaluator.
     */
    private void addDeadBranchInjection(List<PlannedCandidate> out,ParameterFoldResult fold) {
        SQLite3_PST_FPSMRegistry.FunctionSemanticModel model=
                SQLite3_PST_FPSMRegistry.getModel(fold.funcName);
        if(model==null)return;
        int arity=fold.paramPlaceholders.size();
        // Deep filler trees are expensive to build, so the channel runs on a cadence instead of on
        // every baseline; the reserved selection slot still guarantees exposure when it runs.
        if(Math.floorMod(fold.originalSQL.hashCode(),DEAD_BRANCH_CADENCE)!=0)return;
        for(int argument:eligibleArguments(fold)) {
            String key=fold.paramPlaceholders.get(argument),original=fold.paramMap.get(key);
            if(original==null||original.isBlank())continue;
            ParameterSpec parameter=model.parameterAt(fold.kind,arity,argument);
            // Cheap but adversarial fillers: never evaluated, so they may be anything that would
            // be a defect if it *were* evaluated - an overflow, a division by zero, an aggregate
            // over an empty set. Deep trees are left to the AST families that budget them explicitly.
            List<String> fillers=new ArrayList<>();
            fillers.add(parameter==null?"NULL":BAIT_FILLERS[Math.floorMod(
                    fold.originalSQL.hashCode()+31*argument,BAIT_FILLERS.length)]);
            int budget=1;
            for(int i=0;i<budget;i++) {
                String filler=fillers.get(i);
                int salt=Math.floorMod(31*fold.originalSQL.hashCode()+17*argument+i,1<<20);
                for(boolean positive:new boolean[] {true,false}) {
                    String guard=positive
                            ?GUARD_TRUE[Math.floorMod(salt,GUARD_TRUE.length)]
                            :GUARD_FALSE[Math.floorMod(salt,GUARD_FALSE.length)];
                    String replacement=positive
                            ?"IIF("+guard+", "+original+", "+filler+")"
                            :"IIF("+guard+", "+filler+", "+original+")";
                    Map<String,String> values=new LinkedHashMap<>(fold.paramMap);
                    values.put(key,replacement);
                    String sql=SQLite3_PST_ParameterFolder.unfold(fold.foldedSQL,values);
                    addPlan(out,fold,Arrays.asList(argument),
                            Arrays.asList("R_DEAD_BRANCH_"+(positive?"TRUE":"FALSE")+"_V"+i+"@p"+argument),
                            Arrays.asList("DEAD_BRANCH_AST_INJECTION_"+fold.funcName+"_ARG"+argument),
                            sql,"parameter "+argument+" keeps its value; the added branch is guarded by "
                                    +guard+", whose truth value is a documented constant, so the nested "
                                    +"expression is never evaluated");
                }
            }
        }
    }

    /**
     * {@code k} becomes {@code (SELECT k)}.  A scalar subquery with an empty FROM clause is
     * documented to evaluate to its expression, so the pair is equivalent, while the query now has
     * the shape that makes the planner treat a constant as a run-time value - which is where the
     * documented-versus-actual divergence of constant folding shows up.
     */
    /**
     * Turns a documented NULL contract into something a differential oracle can see.  The math
     * function page says a blob argument must yield NULL; the probe hands the same digits over as
     * a blob, so a non-NULL answer is a violation of the documentation rather than a rewrite
     * mismatch.  Only literal arguments qualify: the value has to stay recognisable.
     */
    private void addLawAssertNull(List<PlannedCandidate> out,ParameterFoldResult fold) {
        if(!MATH_STRICT.contains(fold.funcName.toUpperCase(java.util.Locale.ROOT)))return;
        int arity=fold.paramPlaceholders.size();
        for(int argument:eligibleArguments(fold)) {
            if(SQLite3_PST_FunctionParameterLaw.law(fold.funcName,arity,argument)!=
                    SQLite3_PST_FunctionParameterLaw.Law.STORAGE_CLASS)continue;
            String key=fold.paramPlaceholders.get(argument),original=fold.paramMap.get(key);
            if(original==null)continue;
            String digits=original.trim();
            String blob=(digits.matches("[+-]?[0-9]+(\\.[0-9]+)?"))?asBlobLiteral(digits):null;
            if(blob==null)blob="x'38'";
            List<String> classes=SQLite3_PST_FunctionParameterLaw.valueClasses(fold.funcName,arity,argument);
            int start=(int)Math.floorMod((long)fold.funcName.hashCode()+argument*31L,Math.max(1,classes.size()));
            for(int k=0;k<2&&k<classes.size();k++) {
                String cls=classes.get((start+k)%classes.size());
                String probe=classProbe(cls,blob);
                if(probe==null)continue;
                Map<String,String> values=new LinkedHashMap<>(fold.paramMap);
                values.put(key,probe);
                String sql=SQLite3_PST_ParameterFolder.unfold(fold.foldedSQL,values);
                addPlan(out,fold,Arrays.asList(argument),
                        Arrays.asList("R_LAW_ASSERT_NULL@p"+argument+"_"+cls),
                        Arrays.asList("LAW_ASSERT_NULL_AST_"+fold.funcName+"_ARG"+argument+"_"+cls),sql,
                        "the documented contract of "+fold.funcName+" fixes the answer for a "
                                +cls+" argument, so handing one over exercises a class the data pool "
                                +"may never contain");
            }
        }
    }

    /** One representative per contract-relevant value class, so the law sees every class it names. */
    private static String classProbe(String cls,String blob) {
        switch(cls) {
        case "NULL": return "NULL";
        case "BLOB": return blob;
        case "TEXT_NONNUMERIC": return "'8abc'";
        case "TEXT_NUMERIC": return "'8'";
        case "INTEGER": return "8";
        case "REAL": return "8.5";
        case "TEXT": return "'pst_class_probe'";
        default: return null;
        }
    }

    /** The same digits as a blob value, e.g. 8 becomes x'38'. */
    /** Only these carry the documented "blob or non-numeric string yields NULL" contract. */
    private static final Set<String> MATH_STRICT=new HashSet<>(Arrays.asList(
            "SIGN","CEIL","CEILING","FLOOR","EXP","SQRT","LN","LOG","LOG10","LOG2",
            "DEGREES","RADIANS","ACOS","ACOSH","ASIN","ASINH","ATAN","ATANH","COS",
            "COSH","SIN","SINH","TAN","TANH","ATAN2","POW","POWER","MOD"));

    private static String asBlobLiteral(String digits) {
        if(digits.length()>20)return null;
        StringBuilder hex=new StringBuilder();
        for(char c:digits.toCharArray())hex.append(String.format("%02X",(int)c));
        return "x'"+hex+"'";
    }

    private void addConstantSubqueryWrap(List<PlannedCandidate> out,ParameterFoldResult fold) {
        // Opt-in: the first run of this channel produced a batch of divergences that still have to
        // be triaged, so it stays off until they are explained.
        if(!CONST_SUBQUERY_WRAP||fold.paramPlaceholders.isEmpty())return;
        for(int argument:eligibleArguments(fold)) {
            String key=fold.paramPlaceholders.get(argument),original=fold.paramMap.get(key);
            if(original==null||original.isBlank())continue;
            // An aggregate or window expression is not allowed inside a scalar subquery.
            String upper=original.toUpperCase(java.util.Locale.ROOT);
            for(String banned:new String[] {"OVER(","GROUP_CONCAT(","SUM(","COUNT(","AVG(",
                    "TOTAL(","MIN(","MAX(","MEDIAN(","JSON_GROUP"})
                if(upper.contains(banned)) { original=null; break; }
            if(original==null)continue;
            Map<String,String> values=new LinkedHashMap<>(fold.paramMap);
            values.put(key,"(SELECT "+original+")");
            String sql=SQLite3_PST_ParameterFolder.unfold(fold.foldedSQL,values);
            addPlan(out,fold,Arrays.asList(argument),
                    Arrays.asList("R_CONST_SUBQUERY@p"+argument),
                    Arrays.asList("CONST_SUBQUERY_AST_WRAP_"+fold.funcName+"_ARG"+argument),
                    sql,"the argument is still the same value; a scalar subquery with an empty "
                            +"FROM clause is documented to evaluate to its expression");
        }
    }

    private void addContractAst(List<PlannedCandidate> out,ParameterFoldResult fold) {
        for(SQLite3_PST_ParameterContractRegistry.ParameterContract contract:
                SQLite3_PST_ParameterContractRegistry.resolve(fold)) {
            List<SQLite3_PST_AstComplexifier.Variant> variants;
            String key=fold.paramPlaceholders.get(contract.argument);
            String expression=fold.paramMap.get(key);
            if(contract.activeContract==SQLite3_PST_ParameterContractRegistry.ContractKind.NULLNESS_PRESERVING)
                variants=SQLite3_PST_AstComplexifier.generateNullnessPreserving(
                        expression,contract.argument,fold.funcName);
            else if(contract.activeContract==SQLite3_PST_ParameterContractRegistry.ContractKind.TYPE_PRESERVING)
                variants=SQLite3_PST_AstComplexifier.generateTypePreserving(
                        expression,contract.argument,fold.funcName);
            else continue;
            for(SQLite3_PST_AstComplexifier.Variant variant:variants) {
                Map<String,String> values=new LinkedHashMap<>(fold.paramMap);
                values.put(key,variant.scalarExpression);
                String sql=SQLite3_PST_ParameterFolder.unfold(fold.foldedSQL,values);
                addPlan(out,fold,Arrays.asList(contract.argument),
                        Arrays.asList("R_"+variant.ruleSuffix+"@p"+contract.argument),
                        Arrays.asList(variant.sourceKind),sql,
                        variant.proof+"; contractRegistry="+contract.evidence);
            }
        }
    }

    private void addValueEquivalent(List<PlannedCandidate> out,ParameterFoldResult fold,int argument) {
        SQLite3_PST_FPSMRegistry.FunctionSemanticModel model=SQLite3_PST_FPSMRegistry.getModel(fold.funcName);
        if(model==null)return;
        ParameterSpec parameter=model.parameterAt(fold.kind,fold.paramPlaceholders.size(),argument);
        String key=fold.paramPlaceholders.get(argument),expression=fold.paramMap.get(key);
        for(SQLite3_PST_ValueEquivalenceRegistry.Variant variant:
                SQLite3_PST_ValueEquivalenceRegistry.variants(expression,parameter)) {
            Map<String,String> values=new LinkedHashMap<>(fold.paramMap);
            values.put(key,variant.expression);
            String sql=SQLite3_PST_ParameterFolder.unfold(fold.foldedSQL,values);
            addPlan(out,fold,Arrays.asList(argument),
                    Arrays.asList("R_VALUE_EQUIVALENT_"+variant.ruleSuffix+"@p"+argument),
                    Arrays.asList("VALUE_EQUIVALENT"),sql,variant.proof);
            addSemanticAstDecorations(out,fold,argument,variant.expression,
                    "R_VALUE_EQUIVALENT_"+variant.ruleSuffix+"@p"+argument,
                    "VALUE_EQUIVALENT",variant.proof);
        }
    }

    /** Parameter-role-aware phase between equivalence-template selection and generic structural
     * expansion. It reuses FPSM metadata rather than maintaining a second function catalogue. */
    private void addParameterAware(List<PlannedCandidate> out,ParameterFoldResult fold,int argument) {
        SQLite3_PST_FPSMRegistry.FunctionSemanticModel model=SQLite3_PST_FPSMRegistry.getModel(fold.funcName);
        if(model==null)return;
        ParameterSpec parameter=model.parameterAt(fold.kind,fold.paramPlaceholders.size(),argument);
        String key=fold.paramPlaceholders.get(argument),expression=fold.paramMap.get(key);
        String alias="__pst_role_"+argument;
        for(SQLite3_PST_TemplateComplexifier.Variant variant:
                SQLite3_PST_TemplateComplexifier.parameterAware(expression,parameter,alias)) {
            Map<String,String> values=new LinkedHashMap<>(fold.paramMap);
            values.put(key,variant.scalarExpression);
            String sql=SQLite3_PST_ParameterFolder.unfold(fold.foldedSQL,values);
            addPlan(out,fold,Arrays.asList(argument),
                    Arrays.asList("R_"+variant.ruleSuffix+"@p"+argument),
                    Arrays.asList(variant.sourceKind+"_L"+variant.complexityLevel),sql,
                    variant.proof+"; exact original value is projected unchanged");
            addSemanticAstDecorations(out,fold,argument,variant.scalarExpression,
                    "R_"+variant.ruleSuffix+"@p"+argument,
                    variant.sourceKind+"_L"+variant.complexityLevel,variant.proof);
        }
    }

    private static String family(PlannedCandidate candidate) {
        if(candidate.plan.isCombination())return "JOINT";
        String source=candidate.plan.sourceKind;
        if(source.contains("SEMANTIC_CONTRACT_AST"))return "SEMANTIC_CONTRACT_AST";
        if(source.contains("CONDITION_TRUTH"))return "CONDITION_TRUTH";
        if(source.contains("PARTIAL_CONSUMED"))return "PARTIAL_CONSUMED";
        if(source.contains("NORMALIZED_ARGUMENT"))return "NORMALIZED_ARGUMENT";
        if(source.contains("CROSS_ARGUMENT"))return "CROSS_ARGUMENT";
        if(source.contains("VALUE_EQUIVALENT"))return "VALUE_EQUIVALENT";
        if(source.contains("DEAD_BRANCH"))return "DEAD_BRANCH";
        if(source.contains("CONSUMPTION_FREE"))return "CONSUMPTION_FREE";
        if(source.contains("PARAM_ROLE"))return "PARAM_ROLE";
        if(source.contains("AST_COMPOSED"))return "AST_COMPOSED";
        if(source.contains("REAL_LOOKUP"))return "REAL_LOOKUP";
        if(source.contains("MULTI_ROW"))return "MULTI_ROW";
        if(source.contains("CASE_CONTEXT"))return "CASE_CONTEXT";
        return "SIMPLE";
    }

    /** Edge predicate for the S104 compatibility graph. All current rules preserve one
     * ordinary scalar value, so distinct positions and identical expected relations suffice. */
    private static boolean compatible(ParameterFoldResult fold,int left,SourceRule a,int right,SourceRule b) {
        if(left==right||a==null||b==null)return false;
        SQLite3_PST_FPSMRegistry.FunctionSemanticModel model=SQLite3_PST_FPSMRegistry.getModel(fold.funcName);
        if(model==null)return false;
        SQLite3_PST_FPSMRegistry.ParameterRole l=model.parameterAt(fold.kind,fold.paramPlaceholders.size(),left).role;
        SQLite3_PST_FPSMRegistry.ParameterRole r=model.parameterAt(fold.kind,fold.paramPlaceholders.size(),right).role;
        // v8 combines distinct semantic roles (for example position+length, document+path).
        return l!=r;
    }

    private static boolean aggregateSafe(ParameterFoldResult fold,int argument) {
        String e=fold.paramMap.get(fold.paramPlaceholders.get(argument));
        if(e==null)return false;
        String code=SQLite3_PST_ParameterFolder.maskSQL(e).toUpperCase(java.util.Locale.ROOT);
        return !code.contains("JSON")&&!code.contains("COLLATE")
                &&!Pattern.compile("(?i)(?:NAN|INFINITY|9E\\+?999)").matcher(code).find();
    }

    /** Real correlated lookup accepts a deterministic expression when every column reference
     * belongs to one qualified outer-table binding. The complete expression is re-evaluated on
     * the same physical row, rather than limiting this family to the exact form t.c0. */
    private void addRealLookup(List<PlannedCandidate> out,ParameterFoldResult fold,int argument) {
        realLookupDiagnostic("eligible");
        String expression=fold.paramMap.get(fold.paramPlaceholders.get(argument));
        if(expression==null){realLookupDiagnostic("no-expression");return;}
        String maskedExpression=SQLite3_PST_ParameterFolder.maskSQL(expression);
        if(Pattern.compile("(?i)\\b(?:SELECT|WITH|OVER|COLLATE|JSON[A-Z_0-9]*)\\b")
                .matcher(maskedExpression).find()){
            realLookupDiagnostic("unsafe-expression");return;
        }
        QualifiedExpression qualified=qualifiedExpression(expression);
        if(qualified==null){realLookupDiagnostic("no-qualified-expression");return;}
        realLookupDiagnostic("qualified-expression");
        SourceRelation relation=resolveRelation(fold,qualified.qualifier);
        if(relation==null){realLookupDiagnostic("relation-unresolved");return;}
        realLookupDiagnostic("relation-resolved");
        String identityKey=null;
        if(fold.seed!=null)for(Map.Entry<String,String> key:fold.seed.lookupKeys.entrySet())
            if(key.getKey().equalsIgnoreCase(relation.tableName)){identityKey=key.getValue();break;}
        if(identityKey==null){realLookupDiagnostic("identity-unavailable");return;}
        realLookupDiagnostic("identity-available");
        String alias="__pst_real_"+argument;
        String rewritten=rewriteQualifier(expression,qualified.qualifier,alias);
        List<SQLite3_PST_TemplateComplexifier.Variant> variants=SQLite3_PST_TemplateComplexifier.realLookup(
                rewritten,relation.tableSQL,alias,relation.qualifierSQL,qualified.firstColumn,
                identityKey,relation.nullable,expression);
        if(variants.isEmpty()){realLookupDiagnostic("no-variants");return;}
        for(SQLite3_PST_TemplateComplexifier.Variant variant:variants) {
            Map<String,String> values=new LinkedHashMap<>(fold.paramMap);
            values.put(fold.paramPlaceholders.get(argument),variant.scalarExpression);
            String sql=SQLite3_PST_ParameterFolder.unfold(fold.foldedSQL,values);
            int before=out.size();
            addPlan(out,fold,Arrays.asList(argument),
                    Arrays.asList("R_REAL_LOOKUP_"+variant.ruleSuffix+"@p"+argument),
                    Arrays.asList(variant.sourceKind+"_L"+variant.complexityLevel),sql,
                    "single-table deterministic expression; "+variant.proof);
            addSemanticAstDecorations(out,fold,argument,variant.scalarExpression,
                    "R_REAL_LOOKUP_"+variant.ruleSuffix+"@p"+argument,
                    variant.sourceKind+"_L"+variant.complexityLevel,variant.proof);
            realLookupDiagnostic(out.size()>before?"candidate-generated":"candidate-rejected");
        }
    }

    private static final class QualifiedExpression {
        final String qualifier,firstColumn;
        QualifiedExpression(String q,String column){qualifier=q;firstColumn=column;}
    }
    private static QualifiedExpression qualifiedExpression(String expression) {
        List<SQLite3_PST_ParameterFolder.SQLToken> tokens=SQLite3_PST_ParameterFolder.tokens(expression);
        String qualifier=null,column=null;
        Set<Integer> consumed=new HashSet<>();
        for(int i=0;i+2<tokens.size();i++)if(tokens.get(i+1).is(".")) {
            String current=unquoteIdentifier(tokens.get(i).text);
            if(!identifierToken(tokens.get(i).text)||!identifierToken(tokens.get(i+2).text))return null;
            if(qualifier==null){qualifier=current;
                column=unquoteIdentifier(tokens.get(i+2).text);}
            else if(!qualifier.equalsIgnoreCase(current))return null;
            consumed.add(i);consumed.add(i+1);consumed.add(i+2);i+=2;
        }
        if(qualifier==null)return null;
        Set<String> keywords=new HashSet<>(Arrays.asList("NULL","TRUE","FALSE","CAST","AS","INTEGER",
                "REAL","TEXT","BLOB","NUMERIC","CASE","WHEN","THEN","ELSE","END","IS","NOT",
                "AND","OR","IN","BETWEEN","LIKE","GLOB","ESCAPE","DISTINCT","FILTER","WHERE"));
        for(int i=0;i<tokens.size();i++) {
            SQLite3_PST_ParameterFolder.SQLToken token=tokens.get(i);
            if(consumed.contains(i)||"#literal".equals(token.text)||!identifierToken(token.text))continue;
            if(keywords.contains(token.text.toUpperCase(java.util.Locale.ROOT)))continue;
            if(i+1<tokens.size()&&tokens.get(i+1).is("("))continue; // deterministic function name
            return null; // an unqualified column or alias could bind in a different scope
        }
        return new QualifiedExpression(qualifier,column);
    }
    private static String rewriteQualifier(String expression,String qualifier,String alias) {
        List<SQLite3_PST_ParameterFolder.SQLToken> tokens=SQLite3_PST_ParameterFolder.tokens(expression);
        StringBuilder rewritten=new StringBuilder(expression);
        for(int i=tokens.size()-3;i>=0;i--)if(tokens.get(i+1).is(".")
                &&unquoteIdentifier(tokens.get(i).text).equalsIgnoreCase(qualifier))
            rewritten.replace(tokens.get(i).start,tokens.get(i).end,alias);
        return rewritten.toString();
    }

    private static final class SourceRelation {
        final String tableName,tableSQL,qualifierSQL;boolean nullable;
        SourceRelation(String table,String sql,String qualifier,boolean n) {
            tableName=table;tableSQL=sql;qualifierSQL=qualifier;nullable=n;
        }
    }
    private static SourceRelation resolveRelation(ParameterFoldResult fold,String wantedQualifier) {
        List<SQLite3_PST_ParameterFolder.SQLToken> tokens=SQLite3_PST_ParameterFolder.tokens(fold.originalSQL);
        int select=SQLite3_PST_ParameterFolder.enclosingSelect(tokens,fold.callStart);
        if(select<0)return null;
        int depth=tokens.get(select).depth;List<SourceRelation> relations=new ArrayList<>();
        String joinType="FROM";boolean inFrom=false;
        Set<String> boundaries=new HashSet<>(Arrays.asList("WHERE","GROUP","HAVING","ORDER","LIMIT",
                "OFFSET","WINDOW","UNION","EXCEPT","INTERSECT"));
        for(int i=select+1;i<tokens.size();i++) {
            SQLite3_PST_ParameterFolder.SQLToken token=tokens.get(i);
            if(token.depth<depth)break;if(token.depth!=depth)continue;
            String upper=token.text.toUpperCase(java.util.Locale.ROOT);
            if(inFrom&&boundaries.contains(upper))break;
            if(Arrays.asList("LEFT","RIGHT","FULL","INNER","CROSS","NATURAL").contains(upper)) {
                joinType=upper;continue;
            }
            boolean relationStart=token.is("FROM")||token.is("JOIN")||token.is(",");
            if(!relationStart)continue;
            if(token.is("FROM")){inFrom=true;joinType="FROM";}
            else if(token.is(","))joinType="COMMA";
            if(!inFrom||i+1>=tokens.size())continue;
            int j=i+1;SQLite3_PST_ParameterFolder.SQLToken first=tokens.get(j);
            if(first.is("("))continue; // derived/table-valued sources have no schema rowid proof
            if(!identifierToken(first.text))continue;
            int tableStart=first.start,tableEnd=first.end;String tableName=unquoteIdentifier(first.text);j++;
            if(j+1<tokens.size()&&tokens.get(j).is(".")&&identifierToken(tokens.get(j+1).text)) {
                tableName=unquoteIdentifier(tokens.get(j+1).text);tableEnd=tokens.get(j+1).end;j+=2;
            }
            if(j<tokens.size()&&tokens.get(j).is("("))continue; // table-valued function
            String qualifierToken=fold.originalSQL.substring(tableStart,tableEnd);
            if(j<tokens.size()&&tokens.get(j).is("AS"))j++;
            if(j<tokens.size()&&tokens.get(j).depth==depth&&identifierToken(tokens.get(j).text)
                    &&!isReservedAlias(unquoteIdentifier(tokens.get(j).text))) {
                qualifierToken=tokens.get(j).text;
            }
            boolean nullable="LEFT".equals(joinType)||"FULL".equals(joinType);
            if("RIGHT".equals(joinType))for(SourceRelation relation:relations)relation.nullable=true;
            if("FULL".equals(joinType))for(SourceRelation previous:relations)previous.nullable=true;
            SourceRelation relation=new SourceRelation(tableName,
                    fold.originalSQL.substring(tableStart,tableEnd),qualifierToken,nullable);
            relations.add(relation);joinType="INNER";
        }
        for(SourceRelation relation:relations)if(relation.tableName.equalsIgnoreCase(wantedQualifier)
                ||unquoteIdentifier(relation.qualifierSQL).equalsIgnoreCase(wantedQualifier))return relation;
        return null;
    }
    private static boolean identifierToken(String value) {
        if(value==null||value.isEmpty()||"#literal".equals(value))return false;
        char c=value.charAt(0);return Character.isLetter(c)||c=='_'||c=='"'||c=='`'||c=='[';
    }
    private static String unquoteIdentifier(String value) {
        String v=value==null?null:value.trim();
        if(v==null||v.length()<2)return v;
        if(v.charAt(0)=='\"'&&v.charAt(v.length()-1)=='\"')return v.substring(1,v.length()-1).replace("\"\"","\"");
        if(v.charAt(0)=='`'&&v.charAt(v.length()-1)=='`')return v.substring(1,v.length()-1).replace("``","`");
        if(v.charAt(0)=='['&&v.charAt(v.length()-1)==']')return v.substring(1,v.length()-1);
        return v;
    }
    private static boolean isReservedAlias(String value) {
        return value!=null&&Pattern.compile("(?i)^(?:WHERE|JOIN|LEFT|RIGHT|FULL|INNER|OUTER|CROSS|NATURAL|ON|USING|GROUP|HAVING|ORDER|LIMIT|OFFSET|WINDOW|UNION|INTERSECT|EXCEPT|INDEXED|NOT)$")
                .matcher(value).matches();
    }

    private List<Integer> eligibleArguments(ParameterFoldResult fold) {
        List<Integer> result=new ArrayList<>();
        SQLite3_PST_FPSMRegistry.FunctionSemanticModel model=SQLite3_PST_FPSMRegistry.getModel(fold.funcName);
        if(model==null)return result;
        for(int i=0;i<fold.paramPlaceholders.size();i++) {
            String expression=fold.paramMap.get(fold.paramPlaceholders.get(i));
            ParameterSpec spec=model.parameterAt(fold.kind,fold.paramPlaceholders.size(),i);
            if(spec.allowsInitialSubquery()
                    && SQLite3_PST_ParameterFolder.permitsScalarBoundary(fold.funcName,expression))result.add(i);
        }
        return result;
    }

    private void add(List<PlannedCandidate> out,ParameterFoldResult fold,List<Integer> arguments,List<SourceRule> rules) {
        Map<String,String> values=new LinkedHashMap<>(fold.paramMap);
        List<String> ids=new ArrayList<>(),sources=new ArrayList<>();
        for(int i=0;i<arguments.size();i++) {
            int argument=arguments.get(i);SourceRule rule=rules.get(i);
            String key=fold.paramPlaceholders.get(argument),expression=values.get(key);
            String alias="__pst_r"+argument+"_"+rule.ordinal();
            values.put(key,rule.apply(expression,alias));ids.add(rule.name()+"@p"+argument);sources.add(rule.sourceKind);
        }
        String sql=SQLite3_PST_ParameterFolder.unfold(fold.foldedSQL,values);
        addPlan(out,fold,arguments,ids,sources,sql,"deterministic expression; scalar cardinality exactly one; volatility and subtype risks excluded");
        if(arguments.size()==1) {
            int argument=arguments.get(0);
            addSemanticAstDecorations(out,fold,argument,
                    values.get(fold.paramPlaceholders.get(argument)),ids.get(0),sources.get(0),
                    "source transformation followed by value-preserving contract AST");
        }
    }

    private void addPlan(List<PlannedCandidate> out,ParameterFoldResult fold,List<Integer> arguments,
                         List<String> ids,List<String> sources,String sql,String guard) {
        if(sql.equals(fold.originalSQL)||sql.length()>MAX_LENGTH||!SQLite3_PST_ParameterFolder.hasOrderedLimits(sql))return;
        String ruleId=String.join("+",ids),source=String.join("+",sources);
        SQLite3_PST_TransformationPlan plan=new SQLite3_PST_TransformationPlan(ruleId,
                "TYPED_ROW_BAG_EQUAL",source,guard,
                "reject candidate and retain q0",arguments,sql,ids,sources);
        out.add(new PlannedCandidate(sql,plan));
    }
}
