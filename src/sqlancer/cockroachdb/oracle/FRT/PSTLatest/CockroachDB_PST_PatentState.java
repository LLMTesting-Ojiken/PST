package sqlancer.cockroachdb.oracle.FRT.PSTLatest;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Persistent coverage and result-quality feedback for CockroachDB PST_BRANCH. */
public final class CockroachDB_PST_PatentState {
    private static final int ATTEMPT=0,COMPLETED=1,ERROR=2,ORDER_ONLY=3,RECHECK_REJECTED=4,STABLE=5,PATH=6;
    private static final Map<Path,CockroachDB_PST_PatentState> SHARED_STATES=new ConcurrentHashMap<>();
    private final Map<String,long[]> quality=new LinkedHashMap<>();
    private final Path journal;
    private final StringBuilder pending=new StringBuilder();
    private final int flushEvery=Math.max(1,Integer.getInteger("pst.cockroachdb.branchStateFlushEvery",1000));
    private int pendingRecords;

    public static CockroachDB_PST_PatentState shared() {
        Path journal=Paths.get(System.getProperty("pst.cockroachdb.branchState",
                "logs/cockroachdb-pst-branch-state.tsv")).toAbsolutePath().normalize();
        return SHARED_STATES.computeIfAbsent(journal,CockroachDB_PST_PatentState::new);
    }

    private CockroachDB_PST_PatentState(Path journal) {
        this.journal=journal;
        if(Files.isRegularFile(journal))load();
        Runtime.getRuntime().addShutdownHook(new Thread(this::flush,"cockroach-pst-state-flush"));
    }

    public synchronized void record(String function,String rule,String event) {
        int slot=slot(event);if(slot<0)return;
        quality.computeIfAbsent(key(function,rule),ignored->new long[7])[slot]++;
        append(function,rule,event);
    }

    public synchronized void recordPlan(String function,CockroachDB_PST_TransformationPlan plan,String event) {
        if(plan==null){record(function,"UNKNOWN",event);return;}
        if(plan.targetArguments.isEmpty()){record(function,plan.ruleId,event);return;}
        for(int i=0;i<plan.targetArguments.size();i++) {
            record(function,"arg="+plan.targetArguments.get(i)+"/rule="+plan.ruleAt(i)
                    +"/source="+plan.sourceAt(i),event);
        }
        if(plan.isCombination())record(function,"combination="+plan.combinationId(),event);
    }

    public synchronized long scorePlan(String function,CockroachDB_PST_TransformationPlan plan) {
        if(plan==null)return 500;
        if(plan.targetArguments.isEmpty())return score(function,plan.ruleId);
        long total=0;
        for(int i=0;i<plan.targetArguments.size();i++)total+=score(function,
                "arg="+plan.targetArguments.get(i)+"/rule="+plan.ruleAt(i)+"/source="+plan.sourceAt(i));
        return total/plan.targetArguments.size();
    }

    /** Smoothed score keeps unseen rules attractive and penalizes invalid/unstable outcomes. */
    public synchronized long score(String function,String rule) {
        long[] q=quality.get(key(function,rule));if(q==null)return 500;
        double attempts=q[ATTEMPT],completed=q[COMPLETED];
        double success=(completed+1.0)/(attempts+2.0);
        double stable=(q[STABLE]+0.5)/(completed+10.0);
        double invalid=(q[ERROR]+1.0)/(attempts+10.0);
        double unstable=(q[ORDER_ONLY]+q[RECHECK_REJECTED]+1.0)/(completed+10.0);
        double path=(q[PATH]+1.0)/(completed+2.0);
        return Math.round(300*success+350*path+1000*stable-500*invalid-200*unstable-5*attempts);
    }

    private static String key(String function,String rule){return function+"/"+rule;}
    private static int slot(String event){
        switch(event){case "attempt":return ATTEMPT;case "completed":return COMPLETED;case "error":return ERROR;
        case "order-only":return ORDER_ONLY;case "recheck-rejected":return RECHECK_REJECTED;
        case "stable-difference":return STABLE;case "path-diverse":return PATH;default:return -1;}
    }
    private void load(){
        try(BufferedReader reader=Files.newBufferedReader(journal,StandardCharsets.UTF_8)){
            for(String line;(line=reader.readLine())!=null;){
                int first=line.indexOf('\t');if(first<0)continue;
                int second=line.indexOf('\t',first+1);if(second<0||line.indexOf('\t',second+1)>=0)continue;
                int s=slot(line.substring(second+1));if(s<0)continue;
                String function=line.substring(0,first),rule=line.substring(first+1,second);
                quality.computeIfAbsent(key(function,rule),ignored->new long[7])[s]++;
            }
        }catch(IOException|RuntimeException ignored){/* Start with empty feedback on a damaged journal. */}
    }
    private void append(String function,String rule,String event){
        pending.append(clean(function)).append('\t').append(clean(rule)).append('\t').append(event)
                .append(System.lineSeparator());
        if(++pendingRecords>=flushEvery)flushPending();
    }
    public synchronized void flush(){flushPending();}
    private void flushPending(){
        if(pendingRecords==0)return;
        try{Path parent=journal.toAbsolutePath().getParent();if(parent!=null)Files.createDirectories(parent);
            Files.write(journal,pending.toString().getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE,StandardOpenOption.APPEND);
            pending.setLength(0);pendingRecords=0;
        }catch(IOException ignored){/* Retain pending feedback and retry on the next flush. */}
    }
    private static String clean(String value){return value==null?"unknown":value.replace('\t',' ').replace('\n',' ');}
}
