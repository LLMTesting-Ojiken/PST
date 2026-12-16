package sqlancer.tidb.PST;

import sqlancer.tidb.TiDBProvider.TiDBGlobalState;

public final class TiDB_PST_F_DataState {

    private final TiDBGlobalState state;
    private boolean prepared;

    public TiDB_PST_F_DataState(TiDBGlobalState state) {
        this.state = state;
    }

    public void prepare() throws Exception {
        if (prepared) {
            return;
        }
        prepared = true;
        TiDB_PST_F_DataEnrich.ensure(state);
    }
}
