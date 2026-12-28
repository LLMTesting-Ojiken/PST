FROM ubuntu:22.04 AS build
RUN apt-get update \
    && apt-get install -y --no-install-recommends build-essential ca-certificates python3 \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /tmp/sqlite-build
ADD https://sqlite.org/2026/sqlite-autoconf-3540100.tar.gz sqlite.tar.gz
RUN python3 -c 'from hashlib import sha3_256; from pathlib import Path; assert sha3_256(Path("sqlite.tar.gz").read_bytes()).hexdigest() == "b6ced585c750916b1052667239a12c25a7ff34e7f06e1e6e01ecb0427657d9c4"' \
    && tar -xzf sqlite.tar.gz --strip-components=1 \
    && ./configure --prefix=/opt/sqlite --disable-static --disable-readline \
    && make -j2 \
    && make install

WORKDIR /src
COPY . .
RUN SQLITE_CFLAGS=-I/opt/sqlite/include \
    SQLITE_LIBS="-L/opt/sqlite/lib -Wl,-rpath,/opt/sqlite/lib -lsqlite3" \
    bash build_eet.sh

FROM ubuntu:22.04
RUN apt-get update \
    && apt-get install -y --no-install-recommends libstdc++6 python3 \
    && rm -rf /var/lib/apt/lists/*
COPY --from=build /opt/sqlite/bin/sqlite3 /opt/sqlite/bin/sqlite3
COPY --from=build /opt/sqlite/lib/ /opt/sqlite/lib/
ENV LD_LIBRARY_PATH=/opt/sqlite/lib \
    EET_SQLITE3=/opt/sqlite/bin/sqlite3 \
    OUT=/results
WORKDIR /opt/eet
COPY --from=build /src/eet /src/run_eet_24h.sh /src/parse_eet.py ./
RUN /opt/sqlite/bin/sqlite3 --version \
    && test "$(/opt/sqlite/bin/sqlite3 :memory: 'SELECT sqlite_version()')" = "3.54.1" \
    && ldd ./eet | tee /dev/stderr \
       | grep -E 'libsqlite3\.so[^[:space:]]* => /opt/sqlite/lib/libsqlite3\.so'
CMD ["bash"]
