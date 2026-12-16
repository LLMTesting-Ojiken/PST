# Requirements

| Item | Requirement | Notes |
|---|---|---|
| OS | Linux, macOS, or Windows | the harness is pure Python and runs on all three |
| JDK | 11 or newer | the bundled `harness/lib/sqlancer-2.0.0.jar` is Java 8 bytecode, so a newer runtime works too |
| Python | 3.8 or newer | standard library only, no pip install |
| SQLite | any build with the CLI | only needed to replay `bugs/repro.sql`; the campaign uses the bundled JDBC driver |
| Maven | 3.6 or newer, optional | only needed to rebuild `src/` instead of using the bundled jar |
| Disk | about 60 MB | 17 MB jars, 9 MB sources, logs |
| Network | not needed | the campaign and the replays are fully offline |

Memory: the default heap is 6 GB per campaign process (`--heap 6g`). Lower it with
`--heap 2g` on a smaller machine; the campaign still runs, it just allocates less.

Ports and services: none. The SQLite campaign creates its databases in a temporary
directory.

## Rebuilding from source

```bash
mvn -DskipTests package
cp target/sqlancer-*.jar harness/lib/
```

The prebuilt jar in `harness/lib/` was produced this way from `src/` and is
included so that a review does not depend on a successful Maven download.