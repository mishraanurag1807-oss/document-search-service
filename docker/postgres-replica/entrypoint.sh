#!/bin/sh
# Standard Postgres streaming-replication bootstrap: on first boot (empty
# data dir), pg_basebackup clones the primary's current state and, with
# -R, writes standby.signal + postgresql.auto.conf (primary_conninfo)
# automatically — that's what makes this instance start in standby/replica
# mode on every subsequent boot instead of running its own initdb. Once the
# data directory is populated, the normal postgres image entrypoint takes
# over unchanged.
set -e

if [ -z "$(ls -A "$PGDATA" 2>/dev/null)" ]; then
    echo "Replica data directory empty — cloning from primary via pg_basebackup..."
    until pg_basebackup -h postgres-primary -p 5432 -U replicator -D "$PGDATA" -Fp -Xs -P -R; do
        echo "Primary not ready yet, retrying in 2s..."
        sleep 2
    done
    chmod 0700 "$PGDATA"
    echo "Base backup complete, starting as streaming replica."
fi

exec docker-entrypoint.sh postgres
