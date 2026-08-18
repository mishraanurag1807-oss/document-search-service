#!/bin/sh
# Runs once, automatically, when the primary's data directory is first
# initialized (standard postgres-image behavior for anything mounted at
# /docker-entrypoint-initdb.d/). Creates the role postgres-replica's
# pg_basebackup uses, and grants it access explicitly rather than relying
# on POSTGRES_HOST_AUTH_METHOD=trust's auto-generated pg_hba.conf entry to
# happen to also cover replication connections (it does not, in general —
# "replication" is matched by pg_hba's literal `replication` database
# keyword, not by `all`).
set -e

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" <<-EOSQL
    CREATE ROLE replicator WITH REPLICATION LOGIN;
EOSQL

echo "host replication all all trust" >> "$PGDATA/pg_hba.conf"
