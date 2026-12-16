package sqlancer.sqlite3.oracle.FRT.PST_BRANCH;

import java.io.IOException;
import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;

/** Persistent S104/S106 coverage, execution-path and result-quality feedback. */
public final class SQLite3_PST_PatentState {
    private static final Set<Path> RESET_IN_THIS_PROCESS=Collections.synchronizedSet(new HashSet<Path>());
    public enum StateMode { RESET, CONTINUE;
        static StateMode configured(){
            String value=System.getProperty("pst.sqlite.branchStateMode","reset").trim();
            return "continue".equalsIgnoreCase(value)?CONTINUE:RESET;
        }
    }
    private static final int Q_ATTEMPT=0,Q_COMPLETED=1,Q_PATH=2,Q_SQL_ERROR=3,Q_TIMEOUT=4,
            Q_ORDER_ONLY=5,Q_RECHECK_REJECTED=6,Q_STABLE_DIFFERENCE=7;
    /**
     * Feedback keys are function/argument/item triples, and the item is often a composite plan id
     * such as "P222+P015" or an AST source string.  Distinct combinations grow without bound on
     * long runs, so the four per-key tables are access-ordered and evict the coldest key instead.
     */
    private static final int FEEDBACK_KEYS=Math.max(512,
            Integer.getInteger("pst.sqlite.feedbackKeys",20000));
    private static <V> Map<String,V> bounded(){
        return new LinkedHashMap<String,V>(16,0.75f,true) {
            private static final long serialVersionUID=1L;
            @Override protected boolean removeEldestEntry(Map.Entry<String,V> eldest){return size()>FEEDBACK_KEYS;}
        };
    }
    private final Map<String,Long> effective=bounded();
    // Running totals for the two coverage queries.  They are maintained by increment() so that
    // functionCoverage/argumentCoverage stay O(1); scanning all effective keys on every candidate
    // signature was the dominant cost once the feedback map reached tens of thousands of keys.
    private final Map<String,Long> functionTotals=new LinkedHashMap<>();
    private final Map<String,Long> argumentTotals=new LinkedHashMap<>();
    private final Map<String,Long> rejected=new LinkedHashMap<>();
    private final Map<String,Long> stimulationAttempts=bounded();
    private final Map<String,Long> stimulationReward=bounded();
    private final Map<String,long[]> quality=bounded();
    private static final int JOURNAL_BATCH_SIZE=Math.max(1,
            Integer.getInteger("pst.sqlite.feedbackJournalBatch",256));
    /** Above this line count the journal is rewritten as an aggregated snapshot (0 disables). */
    private static final int COMPACT_THRESHOLD=Math.max(0,
            Integer.getInteger("pst.sqlite.feedbackJournalCompactAfter",40000));
    /** Runtime growth is capped far higher: a rewrite stalls every oracle that shares the file. */
    private static final long RUNTIME_COMPACT_LINES=COMPACT_THRESHOLD*10L;
    private static final long COMPACT_MIN_INTERVAL_NANOS=10_000_000_000L;
    private static volatile long LAST_COMPACTION_NANOS;
    private static final String SNAPSHOT_HEADER="#PST-STATE-SNAPSHOT";
    /** One process-wide lock: several oracles of the same run share one journal file. */
    private static final Object JOURNAL_LOCK=new Object();
    private static final int STRUCTURE_HISTORY_LIMIT=Math.max(0,
            Integer.getInteger("pst.sqlite.structureHistoryLimit",8192));
    private final ArrayDeque<int[]> acceptedStructures=new ArrayDeque<>();
    private final List<String> pendingJournal=new ArrayList<>();
    private long journalLines;
    private final Path journal;
    private final StateMode mode;

    public SQLite3_PST_PatentState(){this(null);}
    public SQLite3_PST_PatentState(Path journal){this(journal,StateMode.configured());}
    public SQLite3_PST_PatentState(Path journal,StateMode mode){
        this.journal=journal;
        this.mode=mode==null?StateMode.RESET:mode;
        if(journal!=null&&this.mode==StateMode.CONTINUE&&Files.isRegularFile(journal))load(journal);
        else if(journal!=null&&this.mode==StateMode.RESET
                &&RESET_IN_THIS_PROCESS.add(journal.toAbsolutePath().normalize()))resetJournal();
        if(journal!=null)Runtime.getRuntime().addShutdownHook(new Thread(this::flush,
                "sqlite-pst-feedback-flush"));
    }
    public StateMode mode(){return mode;}

    public synchronized int chooseSourceFamily(String function,int argument,int familyCount){
        int best=0;long count=Long.MAX_VALUE;
        for(int family=0;family<familyCount;family++){
            long value=effective.getOrDefault(key(function,argument,"source-"+family),0L);
            if(value<count){best=family;count=value;}
        }
        return best;
    }
    public synchronized long effectiveCount(String function,int argument,String item){return effective.getOrDefault(key(function,argument,item),0L);}
    /** Diagnostic: live entry counts of every long-lived map (property pst.sqlite.memDebug). */
    public synchronized String sizeReport(){
        return "state={effective="+effective.size()+",attempts="+stimulationAttempts.size()
                +",reward="+stimulationReward.size()+",quality="+quality.size()
                +",funcTotals="+functionTotals.size()+",argTotals="+argumentTotals.size()
                +",rejected="+rejected.size()+",structures="+acceptedStructures.size()
                +",pending="+pendingJournal.size()+"}";
    }
    public synchronized long argumentCoverage(String function,int argument){return argumentTotals.getOrDefault(function+"/arg="+argument,0L);}
    public synchronized long functionCoverage(String function){return functionTotals.getOrDefault(function,0L);}

    public boolean compatible(int left,String leftRelation,int right,String rightRelation){
        return left!=right&&!("ORDERED".equals(leftRelation)&&"REVERSED".equals(rightRelation))
                &&!("REVERSED".equals(leftRelation)&&"ORDERED".equals(rightRelation));
    }
    public synchronized <T extends Candidate>T mostStructurallyDifferent(List<T> candidates){
        return candidates.stream().filter(Candidate::valid).max(Comparator
                .comparingInt((T c)->minimumDistance(c.features())).thenComparingInt(c->-c.cost())).orElse(null);
    }
    public synchronized void comparable(String function,int argument,String rule,String source,String combination,int[] features){
        increment(key(function,argument,rule));increment(key(function,argument,source));
        append("E\t"+escape(function)+"\t"+argument+"\t"+escape(rule)+"\t"+escape(source)+"\t"+escape(combination)+"\t"+vector(features));
    }
    public synchronized void stimulation(String function,int argument,String rule,String source,String diversity){
        stimulation(function,argument,rule,diversity);stimulation(function,argument,source,diversity);
        append("D\t"+escape(function)+"\t"+argument+"\t"+escape(rule)+"\t"+escape(source)+"\t"+escape(diversity));
    }
    private void stimulation(String function,int argument,String item,String diversity){
        String k=key(function,argument,item);stimulationAttempts.merge(k,1L,Long::sum);
        long reward="PLAN_DIVERSE".equals(diversity)?1000L:"VDBE_DIVERSE".equals(diversity)?700L:0L;
        stimulationReward.merge(k,reward,Long::sum);
    }
    /** Confidence-aware path-stimulation score. A neutral prior and uncertainty bonus preserve
     * exploration, while repeated plan diversity eventually outranks untested rules. */
    public synchronized long stimulationScore(String function,int argument,String item){
        String k=key(function,argument,item);long attempts=stimulationAttempts.getOrDefault(k,0L);
        long reward=stimulationReward.getOrDefault(k,0L);
        double posteriorMean=(reward+500.0)/(1000.0*(attempts+1.0));
        double exploration=300.0/Math.sqrt(attempts+1.0);
        return Math.round(Math.min(1000.0,700.0*posteriorMean+exploration));
    }

    /** Record one outcome for both the concrete rule and its source family. */
    public synchronized void quality(String function,int argument,String rule,String source,String event){
        int slot=qualitySlot(event);if(slot<0)return;
        quality(function,argument,rule,slot);quality(function,argument,source,slot);
        append("Q\t"+escape(function)+"\t"+argument+"\t"+escape(rule)+"\t"+escape(source)+"\t"+escape(event));
    }
    private void quality(String function,int argument,String item,int slot){quality.computeIfAbsent(key(function,argument,item),k->new long[8])[slot]++;}

    /** Smoothed quality adjustment: exploration remains valuable and rare stable differences do
     * not monopolize selection. Positive is useful; execution/instability outcomes are penalties. */
    public synchronized long qualityAdjustment(String function,int argument,String item){
        long[] q=quality.get(key(function,argument,item));if(q==null)return 200;
        double attempts=q[Q_ATTEMPT],completed=q[Q_COMPLETED];
        double success=(completed+1.0)/(attempts+2.0);
        double path=(q[Q_PATH]+1.0)/(completed+2.0);
        double stable=(q[Q_STABLE_DIFFERENCE]+0.5)/(completed+10.0);
        double error=(q[Q_SQL_ERROR]+q[Q_TIMEOUT]+1.0)/(attempts+10.0);
        double unstable=(q[Q_ORDER_ONLY]+q[Q_RECHECK_REJECTED]+1.0)/(completed+10.0);
        return Math.round(150*success+300*path+1000*stable-400*error-200*unstable);
    }
    public synchronized Map<String,long[]> qualitySnapshot(){
        Map<String,long[]> copy=new LinkedHashMap<>();for(Map.Entry<String,long[]> e:quality.entrySet())copy.put(e.getKey(),e.getValue().clone());
        return Collections.unmodifiableMap(copy);
    }
    synchronized int retainedStructureCount(){return acceptedStructures.size();}

    public synchronized void completedTest(String combination,int[] features){
        if(combination!=null&&!combination.isEmpty())increment("combination/"+combination);
        rememberStructure(features);append("C\t"+escape(combination)+"\t"+vector(features));
    }
    public synchronized void rejected(String reason){rejected.merge(reason,1L,Long::sum);append("R\t"+escape(reason));}
    public synchronized Map<String,Long> effectiveSnapshot(){return Collections.unmodifiableMap(new LinkedHashMap<>(effective));}
    public synchronized long combinationCount(String combination){
        return effective.getOrDefault("combination/"+(combination==null?"":combination),0L);
    }
    public synchronized Map<String,Long> rejectedSnapshot(){return Collections.unmodifiableMap(new LinkedHashMap<>(rejected));}

    private int minimumDistance(int[] candidate){
        if(acceptedStructures.isEmpty())return Integer.MAX_VALUE/4;int minimum=Integer.MAX_VALUE;
        for(int[] old:acceptedStructures){int distance=0;for(int i=0;i<Math.min(candidate.length,old.length);i++)distance+=Math.abs(candidate[i]-old[i]);minimum=Math.min(minimum,distance);}
        return minimum;
    }
    private void increment(String k){addEffective(k,1L);}
    /** Adds one observed outcome, keeping the O(1) per-function/per-argument totals in step. */
    private void addEffective(String k,long count){
        if(k==null||count<=0)return;
        effective.merge(k,count,Long::sum);
        // Keys look like function/arg=N/item; combination/... keys only feed effective.
        int arg=k.indexOf("/arg=");
        if(arg<=0)return;
        functionTotals.merge(k.substring(0,arg),count,Long::sum);
        int end=k.indexOf('/',arg+5);
        argumentTotals.merge(end<0?k:k.substring(0,end),count,Long::sum);
    }
    private static String key(String function,int argument,String item){return function+"/arg="+argument+"/"+normalizeItem(item);}
    /**
     * Feedback items are rule ids, AST source strings and event names.  Plan ids carry decorations
     * ("P015->R_AST_SEQ_..." , "P015@p2") that are distinct per generated query, so keep the stable
     * prefix: dropping it here would let the key space grow with every query of a long run.
     */
    private static final java.util.regex.Pattern RULE_TOKEN=java.util.regex.Pattern.compile("P\\d{3}");
    private static String normalizeItem(String item){
        if(item==null)return "";
        int arrow=item.indexOf("->");if(arrow>0)item=item.substring(0,arrow);
        int at=item.indexOf('@');if(at>0)item=item.substring(0,at);
        java.util.regex.Matcher rule=RULE_TOKEN.matcher(item);
        if(rule.find())return rule.group();
        return item.length()>48?item.substring(0,48):item;
    }
    private static int qualitySlot(String event){
        switch(event){case "attempt":return Q_ATTEMPT;case "completed":return Q_COMPLETED;case "path-diverse":return Q_PATH;
        case "sql-error":return Q_SQL_ERROR;case "timeout":return Q_TIMEOUT;case "order-only":return Q_ORDER_ONLY;
        case "recheck-rejected":return Q_RECHECK_REJECTED;case "stable-difference":return Q_STABLE_DIFFERENCE;default:return -1;}
    }
    public interface Candidate{boolean valid();int[] features();int cost();}

    /**
     * Replay the journal.  A file starting with SNAPSHOT_HEADER holds one aggregated line per
     * feedback key (KS) followed by raw event lines appended after the snapshot, which are
     * replayed the normal way.  Once the file has grown past COMPACT_THRESHOLD it is rewritten as
     * a snapshot so that the next start does not have to parse tens of thousands of events.
     */
    private void load(Path path){
        int lines=0;
        synchronized(JOURNAL_LOCK){
            try(BufferedReader reader=Files.newBufferedReader(path,StandardCharsets.UTF_8)){
                String line;boolean first=true;while((line=reader.readLine())!=null){
                    lines++;
                    if(first){first=false;if(SNAPSHOT_HEADER.equals(line.trim()))continue;}
                    try{replay(line);}catch(RuntimeException ignored){/* skip one malformed line */}
                }
            }catch(IOException|RuntimeException ignored){rejected.merge("state/load",1L,Long::sum);}
            journalLines=lines;
            if(COMPACT_THRESHOLD>0&&lines>COMPACT_THRESHOLD)compact();
        }
    }
    private void replay(String line){
        String[] p=line.split("\\t",-1);
        if(p.length<2)return;
        switch(p[0]){
        case "KS": if(p.length>=6){replaySnapshotLine(p);}return;
        case "RS": if(p.length>=3)rejected.merge(p[2],Long.parseLong(p[1]),Long::sum);return;
        case "R": rejected.merge(p[1],1L,Long::sum);return;
        case "E": if(p.length>=7){int arg=Integer.parseInt(p[2]);increment(key(p[1],arg,p[3]));increment(key(p[1],arg,p[4]));}return;
        case "C": if(p.length>=3){if(!p[1].isEmpty())increment("combination/"+p[1]);
                    String[] values=p[2].split(",");int[] v=new int[values.length];
                    for(int i=0;i<v.length;i++)v[i]=Integer.parseInt(values[i]);rememberStructure(v);}return;
        case "D": if(p.length>=6){int arg=Integer.parseInt(p[2]);stimulation(p[1],arg,p[3],p[5]);stimulation(p[1],arg,p[4],p[5]);}return;
        case "Q": if(p.length>=6){int slot=qualitySlot(p[5]);if(slot>=0){int arg=Integer.parseInt(p[2]);
                    quality(p[1],arg,p[3],slot);quality(p[1],arg,p[4],slot);}}return;
        default:return;
        }
    }
    private void replaySnapshotLine(String[] p){
        String key=p[5];
        long effectiveCount=Long.parseLong(p[1]);
        if(effectiveCount>0)addEffective(key,effectiveCount);
        long attempts=Long.parseLong(p[2]),reward=Long.parseLong(p[3]);
        if(attempts>0)stimulationAttempts.merge(key,attempts,Long::sum);
        if(reward>0)stimulationReward.merge(key,reward,Long::sum);
        if("-".equals(p[4]))return;
        String[] slots=p[4].split(",");
        long[] q=quality.computeIfAbsent(key,k->new long[8]);
        for(int i=0;i<slots.length&&i<q.length;i++)q[i]+=Long.parseLong(slots[i]);
    }
    /** Rewrites the journal as one aggregated line per feedback key.  Caller holds JOURNAL_LOCK. */
    private void compact(){
        StringBuilder batch=new StringBuilder(SNAPSHOT_HEADER).append('\n');
        Set<String> keys=new java.util.LinkedHashSet<>(effective.keySet());
        keys.addAll(stimulationAttempts.keySet());
        keys.addAll(quality.keySet());
        for(String k:keys) {
            long effectiveCount=effective.getOrDefault(k,0L);
            long attempts=stimulationAttempts.getOrDefault(k,0L);
            long reward=stimulationReward.getOrDefault(k,0L);
            long[] slots=quality.get(k);
            if(effectiveCount==0&&attempts==0&&slots==null)continue;
            batch.append("KS\t").append(effectiveCount).append('\t').append(attempts).append('\t')
                    .append(reward).append('\t');
            if(slots==null)batch.append('-');
            else for(int i=0;i<slots.length;i++){if(i>0)batch.append(',');batch.append(slots[i]);}
            batch.append('\t').append(k).append('\n');
        }
        for(Map.Entry<String,Long> e:rejected.entrySet())
            batch.append("RS\t").append(e.getValue()).append('\t').append(escape(e.getKey())).append('\n');
        // Events still waiting in this instance are newer than the counters above.
        for(String line:pendingJournal)batch.append(line).append('\n');
        try{
            Path parent=journal.toAbsolutePath().getParent();if(parent!=null)Files.createDirectories(parent);
            Files.write(journal,batch.toString().getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE,StandardOpenOption.TRUNCATE_EXISTING,StandardOpenOption.WRITE);
            journalLines=countNewlines(batch);
            pendingJournal.clear();
        }catch(IOException ignored){rejected.merge("state/compact",1L,Long::sum);}
    }
    private void rememberStructure(int[] features){
        if(STRUCTURE_HISTORY_LIMIT==0)return;
        while(acceptedStructures.size()>=STRUCTURE_HISTORY_LIMIT)acceptedStructures.removeFirst();
        acceptedStructures.addLast(features.clone());
    }
    private void resetJournal(){
        synchronized(JOURNAL_LOCK){
            try{
                Path parent=journal.toAbsolutePath().getParent();if(parent!=null)Files.createDirectories(parent);
                Files.write(journal,new byte[0],StandardOpenOption.CREATE,StandardOpenOption.TRUNCATE_EXISTING);
                journalLines=0;
            }catch(IOException ignored){rejected.merge("state/reset",1L,Long::sum);}
        }
    }
    private void append(String line){
        if(journal==null)return;
        pendingJournal.add(line);journalLines++;
        if(pendingJournal.size()>=JOURNAL_BATCH_SIZE)flush();
    }
    /** Flush is public for report/archive boundaries and deterministic tests. */
    public synchronized void flush(){
        if(journal==null||pendingJournal.isEmpty())return;
        StringBuilder batch=new StringBuilder();
        for(String line:pendingJournal)batch.append(line).append(System.lineSeparator());
        try{
            Path parent=journal.toAbsolutePath().getParent();if(parent!=null)Files.createDirectories(parent);
            synchronized(JOURNAL_LOCK){
                Files.write(journal,batch.toString().getBytes(StandardCharsets.UTF_8),
                        StandardOpenOption.CREATE,StandardOpenOption.APPEND);
            }
            pendingJournal.clear();
            // Mid-run compaction only for RESET journals: that file is this run's scratch and is
            // never replayed, so collapsing it here cannot drop another thread's events.  In
            // CONTINUE mode several oracles share one file and the next process will replay it.
            synchronized(JOURNAL_LOCK){
                if(mode==StateMode.RESET&&COMPACT_THRESHOLD>0&&journalLines>RUNTIME_COMPACT_LINES
                        &&System.nanoTime()-LAST_COMPACTION_NANOS>COMPACT_MIN_INTERVAL_NANOS) {
                    LAST_COMPACTION_NANOS=System.nanoTime();
                    compact();
                }
            }
        }catch(IOException ignored){rejected.merge("state/write",1L,Long::sum);}
    }
    private static String vector(int[] v){StringBuilder b=new StringBuilder();for(int x:v){if(b.length()>0)b.append(',');b.append(x);}return b.toString();}
    private static long countNewlines(CharSequence text){
        long lines=0;for(int i=0;i<text.length();i++)if(text.charAt(i)=='\n')lines++;
        return lines;
    }    private static String escape(String s){return s==null?"":s.replace('\t',' ').replace('\n',' ');}
}
