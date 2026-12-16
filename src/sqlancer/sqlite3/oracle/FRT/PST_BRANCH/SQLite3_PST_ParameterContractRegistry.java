package sqlancer.sqlite3.oracle.FRT.PST_BRANCH;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_ConsumptionRegistry.ConsumptionState;
import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_FunctionParameterLaw.EvalMode;
import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_FunctionParameterLaw.Law;
import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_FPSMRegistry.FunctionSemanticModel;
import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_FPSMRegistry.InjectionKind;
import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_FPSMRegistry.ParameterSpec;
import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_FPSMRegistry.SemanticRule;
import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_ParameterFolder.ParameterFoldResult;

/**
 * One declarative contract surface for every registered SQLite function parameter.  A capability
 * describes what function semantics could support; {@code activeContract} is deliberately more
 * conservative and is the only permission consumed by AST generation.
 */
public final class SQLite3_PST_ParameterContractRegistry {
    public enum ContractKind {
        VALUE_PRESERVING,
        TRUTH_PRESERVING,
        NULLNESS_PRESERVING,
        TYPE_PRESERVING,
        UNCONSUMED_FREE,
        PARTIALLY_CONSUMED,
        NORMALIZED_EQUIVALENT,
        CROSS_ARGUMENT_RELATION,
        UNKNOWN_CONSERVATIVE
    }

    public static final class ParameterContract {
        public final String function;
        public final int argument;
        public final ParameterSpec parameter;
        public final ConsumptionState consumptionState;
        public final ContractKind activeContract;
        public final EnumSet<ContractKind> semanticCapabilities;
        public final String evidence;
        /** Documented per-argument law; null when the function signature is not transcribed. */
        public final Law law;
        /** False when the documentation leaves this parameter open, so nothing here is reportable. */
        public final boolean documented;
        public final EvalMode eval;

        private ParameterContract(String name,int index,ParameterSpec spec,ConsumptionState state,
                ContractKind active,EnumSet<ContractKind> capabilities,String proof,Law law,
                boolean documented,EvalMode eval) {
            function=name;argument=index;parameter=spec;consumptionState=state;
            activeContract=active;semanticCapabilities=capabilities.clone();evidence=proof;
            this.law=law;this.documented=documented;this.eval=eval;
        }
    }

    private SQLite3_PST_ParameterContractRegistry() {
    }

    public static List<ParameterContract> resolve(ParameterFoldResult fold) {
        if(fold==null||fold.funcName==null)return Collections.emptyList();
        FunctionSemanticModel model=SQLite3_PST_FPSMRegistry.getModel(fold.funcName);
        if(model==null)return Collections.emptyList();
        int arity=fold.paramPlaceholders.size();
        List<ConsumptionState> states=SQLite3_PST_ConsumptionRegistry.states(fold);
        EnumSet<ContractKind> functionCapabilities=capabilities(model,fold.kind);
        List<ParameterContract> result=new java.util.ArrayList<>();
        for(int argument=0;argument<arity;argument++) {
            ConsumptionState state=argument<states.size()?states.get(argument):ConsumptionState.UNKNOWN;
            // The documented law is the authority: it says what this parameter position is allowed
            // to be replaced by, independent of what the current query happens to observe.
            Law law=SQLite3_PST_FunctionParameterLaw.law(fold.funcName,arity,argument);
            // A conditional law becomes unconditional when the branch condition is a literal, so
            // the skipped side can be replaced by anything at all.
            if(law==Law.PATH_DEAD) {
                List<String> argumentTexts=new ArrayList<>();
                for(String placeholder:fold.paramPlaceholders)
                    argumentTexts.add(String.valueOf(fold.paramMap.get(placeholder)));
                Law staticallyDead=SQLite3_PST_FunctionParameterLaw.staticallyDead(fold.funcName,
                        arity,argument,argumentTexts);
                if(staticallyDead!=null)law=staticallyDead;
            }
            ContractKind active;
            if(law!=null) {
                switch(law) {
                case DEAD:active=ContractKind.UNCONSUMED_FREE;break;
                case TRUTH:active=ContractKind.TRUTH_PRESERVING;break;
                case NULL_STATE:active=ContractKind.NULLNESS_PRESERVING;break;
                case STORAGE_CLASS:active=ContractKind.TYPE_PRESERVING;break;
                case RANGE:active=ContractKind.NORMALIZED_EQUIVALENT;break;
                // Skipped on some paths only: the value still has to survive where it is used,
                // but the replacement is allowed to be a delayed computation.
                case PATH_DEAD:active=ContractKind.VALUE_PRESERVING;break;
                case UNDEFINED:active=ContractKind.UNKNOWN_CONSERVATIVE;break;
                default:active=ContractKind.VALUE_PRESERVING;break;
                }
            } else switch(state) {
            case UNCONSUMED:active=ContractKind.UNCONSUMED_FREE;break;
            case CONDITION:active=ContractKind.TRUTH_PRESERVING;break;
            case SELECTED:active=ContractKind.VALUE_PRESERVING;break;
            default:active=ContractKind.UNKNOWN_CONSERVATIVE;break;
            }
            // These consumers intentionally observe less than the complete argument value.
            // Keep this whitelist explicit: a generic NULL/type rule must not leak to every
            // function that merely happens to own a NULL-related FPSM example.
            if(law==null&&active==ContractKind.UNKNOWN_CONSERVATIVE&&"COUNT".equals(model.funcName))
                active=ContractKind.NULLNESS_PRESERVING;
            if(law==null&&active==ContractKind.UNKNOWN_CONSERVATIVE&&"TYPEOF".equals(model.funcName))
                active=ContractKind.TYPE_PRESERVING;
            EnumSet<ContractKind> available=functionCapabilities.clone();
            available.add(ContractKind.VALUE_PRESERVING);
            if(active!=ContractKind.UNKNOWN_CONSERVATIVE)available.add(active);
            // "Undetermined" is a decision, not a fallback: a parameter whose semantics are not
            // documented must not license a rewrite, otherwise every attempt is blind.
            boolean documented=law!=null&&law!=Law.UNDEFINED;
            if(law==null)documented=state!=ConsumptionState.UNKNOWN;
            result.add(new ParameterContract(fold.funcName.toUpperCase(Locale.ROOT),argument,
                    model.parameterAt(fold.kind,arity,argument),state,active,available,
                    "law="+(law==null?"none":law)+"; eval="
                            +SQLite3_PST_FunctionParameterLaw.eval(fold.funcName,arity)
                            +"; consumption="+state+"; active="+active+"; doc="
                            +SQLite3_PST_FunctionParameterLaw.evidence(fold.funcName,arity),
                    law,documented,SQLite3_PST_FunctionParameterLaw.eval(fold.funcName,arity)));
        }
        return Collections.unmodifiableList(result);
    }

    /** Capability inventory for all registered functions, including conservative-only entries. */
    public static Map<String,EnumSet<ContractKind>> inventory(InjectionKind kind) {
        Map<String,EnumSet<ContractKind>> result=new TreeMap<>();
        for(String function:SQLite3_PST_FPSMRegistry.getAllRegisteredFunctions()) {
            FunctionSemanticModel model=SQLite3_PST_FPSMRegistry.getModel(function);
            EnumSet<ContractKind> values=capabilities(model,kind);
            values.add(ContractKind.VALUE_PRESERVING);
            result.put(function,values);
        }
        return Collections.unmodifiableMap(result);
    }

    private static EnumSet<ContractKind> capabilities(FunctionSemanticModel model,InjectionKind kind) {
        EnumSet<ContractKind> result=EnumSet.noneOf(ContractKind.class);
        String function=model.funcName;
        if("IFNULL".equals(function)||"COALESCE".equals(function))
            result.add(ContractKind.UNCONSUMED_FREE);
        if("IF".equals(function)||"IIF".equals(function)) {
            result.add(ContractKind.TRUTH_PRESERVING);
            result.add(ContractKind.UNCONSUMED_FREE);
        }
        for(SemanticRule rule:model.rulesFor(kind))switch(rule.category) {
        case CONSUMPTION_RANGE:result.add(ContractKind.PARTIALLY_CONSUMED);break;
        case VALUE_EQUIVALENCE:result.add(ContractKind.NORMALIZED_EQUIVALENT);break;
        case ARGUMENT_ORDER:result.add(ContractKind.CROSS_ARGUMENT_RELATION);break;
        case CONDITIONAL_SELECTION:result.add(ContractKind.TRUTH_PRESERVING);break;
        case NULL_BEHAVIOR:result.add(ContractKind.NULLNESS_PRESERVING);break;
        default:break;
        }
        // These functions consume the complete value but observe only its character/byte count;
        // their safe non-value relation is normalization, not an unconsumed input region.
        if("LENGTH".equals(function)||"OCTET_LENGTH".equals(function)) {
            result.remove(ContractKind.PARTIALLY_CONSUMED);
            result.add(ContractKind.NORMALIZED_EQUIVALENT);
        }
        if("TRIM".equals(function)||"LTRIM".equals(function)||"RTRIM".equals(function)) {
            result.remove(ContractKind.PARTIALLY_CONSUMED);
            result.add(ContractKind.CROSS_ARGUMENT_RELATION);
        }
        if("LIKE".equals(function)||"GLOB".equals(function)) {
            result.remove(ContractKind.PARTIALLY_CONSUMED);
            result.add(ContractKind.NORMALIZED_EQUIVALENT);
            if("LIKE".equals(function))result.add(ContractKind.CROSS_ARGUMENT_RELATION);
        }
        if("REPLACE".equals(function)) {
            result.remove(ContractKind.PARTIALLY_CONSUMED);
            result.add(ContractKind.CROSS_ARGUMENT_RELATION);
        }
        return result;
    }
}
