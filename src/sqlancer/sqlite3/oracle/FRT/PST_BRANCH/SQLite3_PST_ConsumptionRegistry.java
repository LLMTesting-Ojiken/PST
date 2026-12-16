package sqlancer.sqlite3.oracle.FRT.PST_BRANCH;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_FPSMRegistry.ParameterSpec;
import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_FunctionParameterLaw.Law;

import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_ParameterFolder.ParameterFoldResult;

/**
 * Function-specific parameter-consumption relations. Unlike value-preserving complexification,
 * these rules may deliberately change the value of a parameter after another parameter proves
 * that it is not consumed by the function.
 */
public final class SQLite3_PST_ConsumptionRegistry {
    public enum ConsumptionState {
        SELECTED, CONDITION, UNCONSUMED, UNKNOWN
    }

    private enum Policy {
        FIRST_NON_NULL, CONDITIONAL_PAIRS
    }

    private static final Map<String, Policy> POLICIES;
    static {
        Map<String, Policy> policies=new LinkedHashMap<>();
        policies.put("IFNULL",Policy.FIRST_NON_NULL);
        policies.put("COALESCE",Policy.FIRST_NON_NULL);
        policies.put("IIF",Policy.CONDITIONAL_PAIRS);
        policies.put("IF",Policy.CONDITIONAL_PAIRS);
        POLICIES=Collections.unmodifiableMap(policies);
    }

    public static final class Variant {
        public final int argument;
        public final String expression;
        public final String ruleId;
        public final String sourceKind;
        public final String proof;

        private Variant(String function,int target,String replacement,String evidence,int ordinal) {
            argument=target;
            expression=replacement;
            ruleId="R_CONSUMPTION_FREE_"+function+"_V"+ordinal+"@p"+target;
            sourceKind="CONSUMPTION_FREE_"+function+"_ARG"+target;
            proof=evidence+"; argument "+target
                    +" is not evaluated; replacement need only be legal and preparation-safe";
        }

        private Variant(String function,int target,SQLite3_PST_AstComplexifier.Variant ast,
                String evidence,int ordinal,ConsumptionState state) {
            argument=target;
            expression=ast.scalarExpression;
            String family=state==ConsumptionState.UNCONSUMED?"CONSUMPTION_FREE":"CONDITION_TRUTH";
            ruleId="R_"+family+"_AST_"+function+"_V"+ordinal+"@p"+target;
            sourceKind=family+"_"+function+"_ARG"+target+"_"+ast.sourceKind;
            proof=evidence+"; argument "+target+" is "+state+"; "+ast.proof;
        }
    }

    private SQLite3_PST_ConsumptionRegistry() {
    }

    /** Free-replacement variants for parameters whose law proves they never reach the result. */
    private static List<Variant> lawDeadVariants(ParameterFoldResult fold) {
        List<Variant> result=new ArrayList<>();
        String function=fold.funcName;
        int arity=fold.paramPlaceholders.size();
        List<String> arguments=new ArrayList<>();
        for(String placeholder:fold.paramPlaceholders)arguments.add(fold.paramMap.get(placeholder));
        for(int argument=0;argument<arity;argument++) {
            Law law=lawOf(function,arity,argument);
            if(law!=Law.DEAD&&!(law==Law.PATH_DEAD&&SQLite3_PST_FunctionParameterLaw.staticallyDead(function,arity,argument,
                    arguments)==Law.DEAD))
                continue;
            String original=arguments.get(argument);
            if(original==null||"<absent>".equals(original))continue;
            int salt=31*function.hashCode()+17*argument+original.hashCode();
            // The AST layer filters out flat substitutes, so a dead position is complexified into
            // a nested subquery like every other contract-aware candidate.
            List<String> replacements=new ArrayList<>(freeExpressions(original,salt));
            ParameterSpec parameter=parameterOf(fold,argument);
            if(parameter!=null)
                for(SQLite3_PST_AstComplexifier.Variant ast:SQLite3_PST_AstComplexifier
                        .generateForSemanticContract(original,parameter,argument,function,
                                SQLite3_PST_FPSMRegistry.MutationRole.NOT_EVALUATED))
                    replacements.add(ast.scalarExpression);
            for(int i=0;i<replacements.size();i++)if(!sameShape(original,replacements.get(i))) {
                result.add(new Variant(function,argument,replacements.get(i),
                        lawEvidence(function,arity,argument)+"; parameter "+argument
                                +" cannot reach the result, so its replacement is unconstrained",
                        i));
            }
        }
        return result;
    }

    private static ParameterSpec parameterOf(ParameterFoldResult fold,int argument) {
        SQLite3_PST_FPSMRegistry.FunctionSemanticModel model=SQLite3_PST_FPSMRegistry.getModel(fold.funcName);
        return model==null?null:model.parameterAt(fold.kind,fold.paramPlaceholders.size(),argument);
    }

    private static Law lawOf(String function,int arity,int argument) {
        return SQLite3_PST_FunctionParameterLaw.law(function,arity,argument);
    }

    private static String lawEvidence(String function,int arity,int argument) {
        return "parameter law "+lawOf(function,arity,argument)+"; "
                +SQLite3_PST_FunctionParameterLaw.evidence(function,arity);
    }

    public static List<Variant> variants(ParameterFoldResult fold) {
        if(fold==null||fold.funcName==null)return Collections.emptyList();
        Policy policy=POLICIES.get(fold.funcName.toUpperCase(Locale.ROOT));
        if(policy==null)return lawDeadVariants(fold);
        List<String> arguments=new ArrayList<>();
        for(String placeholder:fold.paramPlaceholders)arguments.add(fold.paramMap.get(placeholder));
        ConsumptionAnalysis analysis=policy==Policy.FIRST_NON_NULL
                ?firstNonNull(arguments):conditionalPairs(arguments);
        List<Variant> result=new ArrayList<>();
        // Documented non-consumption is decided by the parameter law, not by a four-function
        // policy list: any position whose law says it cannot reach the result carries an arbitrary
        // expression, and a PATH_DEAD position does so once its guard is a literal.
        result.addAll(lawDeadVariants(fold));
        for(int argument:analysis.unconsumed) {
            String original=arguments.get(argument);
            int salt=31*fold.funcName.hashCode()+17*argument+original.hashCode();
            // The AST layer filters out flat substitutes, so a dead position is complexified into
            // a nested subquery like every other contract-aware candidate.
            List<String> replacements=new ArrayList<>(freeExpressions(original,salt));
            for(int i=0;i<replacements.size();i++)if(!sameShape(original,replacements.get(i)))
                result.add(new Variant(fold.funcName,argument,replacements.get(i),analysis.proof,i));
            List<SQLite3_PST_AstComplexifier.Variant> astVariants=
                    SQLite3_PST_AstComplexifier.generateUnconsumed(original,argument,fold.funcName);
            for(int i=0;i<astVariants.size();i++)
                result.add(new Variant(fold.funcName,argument,astVariants.get(i),analysis.proof,i,
                        ConsumptionState.UNCONSUMED));
        }
        for(int argument=0;argument<analysis.states.size();argument++) {
            if(analysis.states.get(argument)!=ConsumptionState.CONDITION)continue;
            String original=arguments.get(argument);
            List<SQLite3_PST_AstComplexifier.Variant> truthVariants=
                    SQLite3_PST_AstComplexifier.generateTruthPreserving(original,argument,fold.funcName);
            for(int i=0;i<truthVariants.size();i++)
                result.add(new Variant(fold.funcName,argument,truthVariants.get(i),analysis.proof,i,
                        ConsumptionState.CONDITION));
        }
        return result;
    }

    /** Snapshot used by the planner, diagnostics and tests; UNKNOWN is the conservative default. */
    public static List<ConsumptionState> states(ParameterFoldResult fold) {
        if(fold==null||fold.funcName==null)return Collections.emptyList();
        List<String> arguments=new ArrayList<>();
        for(String placeholder:fold.paramPlaceholders)arguments.add(fold.paramMap.get(placeholder));
        Policy policy=POLICIES.get(fold.funcName.toUpperCase(Locale.ROOT));
        if(policy==null)return Collections.nCopies(arguments.size(),ConsumptionState.UNKNOWN);
        return Collections.unmodifiableList((policy==Policy.FIRST_NON_NULL
                ?firstNonNull(arguments):conditionalPairs(arguments)).states);
    }

    private static final class ConsumptionAnalysis {
        final List<Integer> unconsumed=new ArrayList<>();
        final List<ConsumptionState> states=new ArrayList<>();
        String proof;

        ConsumptionAnalysis(int count) {
            for(int i=0;i<count;i++)states.add(ConsumptionState.UNKNOWN);
        }

        void set(int argument,ConsumptionState state) {
            states.set(argument,state);
            if(state==ConsumptionState.UNCONSUMED&&!unconsumed.contains(argument))unconsumed.add(argument);
        }
    }

    private static ConsumptionAnalysis firstNonNull(List<String> arguments) {
        ConsumptionAnalysis result=new ConsumptionAnalysis(arguments.size());
        for(int i=0;i<arguments.size();i++) {
            if(provenNull(arguments.get(i))){result.set(i,ConsumptionState.SELECTED);continue;}
            if(!provenNonNull(arguments.get(i)))return result;
            result.set(i,ConsumptionState.SELECTED);
            for(int j=i+1;j<arguments.size();j++)result.set(j,ConsumptionState.UNCONSUMED);
            result.proof="FIRST_NON_NULL: arguments 0.."+(i-1)
                    +" are proven NULL and argument "+i+" is proven non-NULL";
            return result;
        }
        return result;
    }

    private static ConsumptionAnalysis conditionalPairs(List<String> arguments) {
        ConsumptionAnalysis result=new ConsumptionAnalysis(arguments.size());
        int pairLimit=arguments.size()-(arguments.size()%2==1?1:0);
        for(int condition=0;condition<pairLimit;condition+=2) {
            Boolean truth=provenTruth(arguments.get(condition));
            if(truth==null)return result;
            result.set(condition,ConsumptionState.CONDITION);
            if(!truth) {
                if(condition+1<arguments.size())result.set(condition+1,ConsumptionState.UNCONSUMED);
                continue;
            }
            result.set(condition+1,ConsumptionState.SELECTED);
            for(int i=condition+2;i<arguments.size();i++)result.set(i,ConsumptionState.UNCONSUMED);
            result.proof="CONDITIONAL_PAIRS: condition argument "+condition
                    +" is proven true; all later conditions and values are unconsumed";
            return result;
        }
        if(pairLimit<arguments.size()) {
            result.set(pairLimit,ConsumptionState.SELECTED);
            result.proof="CONDITIONAL_PAIRS: every condition is proven false; default argument is selected";
        } else {
            result.proof="CONDITIONAL_PAIRS: every condition is proven false; implicit NULL is selected";
        }
        return result;
    }

    private static List<String> freeExpressions(String original,int salt) {
        int integer=2+Math.floorMod(salt,1000003);
        String text="'pst_dead_"+Integer.toUnsignedString(salt,36)+"'";
        // No BLOB alternative: a free expression can land in a JSON value position, where SQLite
        // raises "JSON cannot hold BLOB values" - a defect of the rewrite, not of the engine.
        List<String> result=new ArrayList<>();
        result.add(Integer.toString(integer));
        result.add(text);
        result.add("'pst_dead_b_"+Integer.toUnsignedString(salt,36)+"'");
        result.add("(SELECT "+(-integer)+" FROM (SELECT 1 AS k) WHERE k=1)");
        result.add("(CASE WHEN ("+original+") IS NULL OR ("+original+") IS NOT NULL THEN "
                +text+" ELSE "+integer+" END)");
        return result;
    }

    private static boolean provenNonNull(String expression) {
        String value=strip(expression);
        if(value.matches("(?is)[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:e[+-]?[0-9]+)?")
                || value.matches("(?is)'(?:''|[^'])*'") || value.matches("(?is)x'[0-9a-f]*'"))return true;
        String upper=value.toUpperCase(Locale.ROOT);
        for(String function:new String[]{"COALESCE","IFNULL"})if(upper.startsWith(function+"(")
                && value.endsWith(")")) {
            List<String> args=SQLite3_PST_ParameterFolder.splitArguments(
                    value.substring(value.indexOf('(')+1,value.length()-1));
            if(!args.isEmpty()&&provenNonNull(args.get(args.size()-1)))return true;
        }
        return false;
    }

    private static boolean provenNull(String expression) {
        String value=strip(expression);
        if(value.equalsIgnoreCase("NULL"))return true;
        if(!safeForRepeatedProof(value))return false;
        String compact=value.replaceAll("\\s+","").toUpperCase(Locale.ROOT);
        if(compact.matches("CASEWHEN.+THENNULLELSENULLEND"))return true;
        if(compact.startsWith("NULLIF(")&&compact.endsWith(")")) {
            List<String> args=SQLite3_PST_ParameterFolder.splitArguments(
                    value.substring(value.indexOf('(')+1,value.length()-1));
            return args.size()==2&&sameShape(args.get(0),args.get(1));
        }
        return false;
    }

    private static Boolean provenTruth(String expression) {
        String value=strip(expression),compact=value.replaceAll("\\s+","").toUpperCase(Locale.ROOT);
        if(!safeForRepeatedProof(value))return null;
        if(provenNull(value)||compact.equals("0")||compact.matches("[+-]?0+\\.0+"))return Boolean.FALSE;
        if(compact.matches("[+-]?[1-9][0-9]*(?:\\.0*)?"))return Boolean.TRUE;
        if(compact.matches("\\(?(.+)ISNULLOR\\1ISNOTNULL\\)?"))return Boolean.TRUE;
        if(compact.matches("\\(?(.+)ISNULLAND\\1ISNOTNULL\\)?"))return Boolean.FALSE;
        return null;
    }

    private static String strip(String expression) {
        String value=expression==null?"":expression.trim();
        while(value.length()>1&&value.charAt(0)=='('
                && SQLite3_PST_ParameterFolder.findMatchingParen(value,0)==value.length()-1)
            value=value.substring(1,value.length()-1).trim();
        return value;
    }

    private static boolean sameShape(String left,String right) {
        // Whitespace and case inside SQL literals are data, not formatting.
        return strip(left).equals(strip(right));
    }

    private static boolean safeForRepeatedProof(String expression) {
        String masked=SQLite3_PST_ParameterFolder.maskSQL(expression);
        return !java.util.regex.Pattern.compile(
                "(?i)\\b(?:RANDOM|RANDOMBLOB|CHANGES|TOTAL_CHANGES|LAST_INSERT_ROWID|SELECT|WITH|RAISE|LOAD_EXTENSION)\\b")
                .matcher(masked).find();
    }
}
