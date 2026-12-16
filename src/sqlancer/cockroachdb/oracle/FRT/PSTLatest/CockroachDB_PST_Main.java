
package sqlancer.cockroachdb.oracle.FRT.PSTLatest;

import sqlancer.cockroachdb.CockroachDBProvider.CockroachDBGlobalState;
import sqlancer.common.oracle.TestOracle;

public class CockroachDB_PST_Main implements TestOracle<CockroachDBGlobalState> {

    private final CockroachDBGlobalState globalState;

    public CockroachDB_PST_Main(CockroachDBGlobalState globalState) {
        this.globalState = globalState;
    }

    @Override
    public void check() throws Exception {
        CockroachDB_PST_Oracle pipeline = new CockroachDB_PST_Oracle(globalState);
        pipeline.runPSTPipeline(1);
    }
}
