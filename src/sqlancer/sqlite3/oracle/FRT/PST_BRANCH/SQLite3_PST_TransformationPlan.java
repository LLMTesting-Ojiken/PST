package sqlancer.sqlite3.oracle.FRT.PST_BRANCH;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Explicit S105 plan carried from construction through coverage and replay evidence. */
public final class SQLite3_PST_TransformationPlan {
    public static final class FeedbackLayer {
        public final String rule,source;
        private FeedbackLayer(String rule,String source){this.rule=rule;this.source=source;}
    }
    public final String ruleId, expectedRelation, sourceKind, guard, fallback;
    public final List<Integer> targetArguments;
    public final List<String> ruleIds,sourceKinds;
    private final List<List<FeedbackLayer>> feedbackLayers;
    public final String derivedSQL;

    public SQLite3_PST_TransformationPlan(String ruleId,String expectedRelation,String sourceKind,
            String guard,String fallback,List<Integer> targets,String derivedSQL) {
        this(ruleId,expectedRelation,sourceKind,guard,fallback,targets,derivedSQL,
                Collections.singletonList(ruleId),Collections.singletonList(sourceKind));
    }
    public SQLite3_PST_TransformationPlan(String ruleId,String expectedRelation,String sourceKind,
            String guard,String fallback,List<Integer> targets,String derivedSQL,List<String> rules,List<String> sources) {
        this.ruleId=ruleId;this.expectedRelation=expectedRelation;this.sourceKind=sourceKind;
        this.guard=guard;this.fallback=fallback;
        this.targetArguments=Collections.unmodifiableList(new ArrayList<>(targets));
        this.ruleIds=Collections.unmodifiableList(new ArrayList<>(rules));
        this.sourceKinds=Collections.unmodifiableList(new ArrayList<>(sources));
        this.derivedSQL=derivedSQL;
        List<List<FeedbackLayer>> cached=new ArrayList<>();
        int rulePlus=ruleId.indexOf('+');
        String semanticPrefix="FUNCTION_SEMANTIC+";
        for(int i=0;i<this.targetArguments.size();i++) {
            List<FeedbackLayer> layers=new ArrayList<>();
            layers.add(new FeedbackLayer(ruleAt(i),sourceAt(i)));
            if(rulePlus>0&&sourceKind.startsWith(semanticPrefix)) {
                layers.add(new FeedbackLayer(ruleId.substring(0,rulePlus),"FUNCTION_SEMANTIC"));
                layers.add(new FeedbackLayer(ruleId.substring(rulePlus+1),
                        sourceKind.substring(semanticPrefix.length())));
            }
            cached.add(Collections.unmodifiableList(layers));
        }
        feedbackLayers=Collections.unmodifiableList(cached);
    }
    public boolean isCombination(){return targetArguments.size()>1;}
    public String combinationId(){return isCombination()?ruleId+"@"+targetArguments:"";}
    public String ruleAt(int index){return ruleIds.get(Math.min(index,ruleIds.size()-1));}
    public String sourceAt(int index){return sourceKinds.get(Math.min(index,sourceKinds.size()-1));}
    public List<FeedbackLayer> feedbackLayersAt(int index){
        return feedbackLayers.get(Math.min(index,feedbackLayers.size()-1));
    }
    @Override public String toString(){return "rule="+ruleId+"; args="+targetArguments+"; source="+sourceKind
            +"; guard="+guard+"; fallback="+fallback+"; expected="+expectedRelation;}
}
