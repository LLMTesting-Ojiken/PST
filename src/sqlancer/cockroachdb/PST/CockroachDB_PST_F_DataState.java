package sqlancer.cockroachdb.PST;

import sqlancer.cockroachdb.CockroachDBProvider.CockroachDBGlobalState;

public final class CockroachDB_PST_F_DataState {

    private final CockroachDBGlobalState state;
    private boolean prepared;

    public CockroachDB_PST_F_DataState(CockroachDBGlobalState state) {
        this.state = state;
    }

    public void prepare() throws Exception {
        if (prepared) {
            return;
        }
        prepared = true;
        CockroachDB_PST_F_DataEnrich.ensure(state);
    }
}
