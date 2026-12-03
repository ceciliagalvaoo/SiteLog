#!/usr/bin/env bash
# Measures the compliance report queries before and after V11__compliance_indexes.sql
# (docs/performance.md, section 2).
#
#   1. starts a DISPOSABLE PostgreSQL container (name sitelog-perf-<pid>, no published port,
#      data in tmpfs) - never the docker-compose database and never Supabase;
#   2. applies every Flyway migration EXCEPT the index migration, in version order, each in one
#      transaction (as Flyway does);
#   3. loads scripts/perf/large-dataset.sql (VACUUM ANALYZE at the end);
#   4. runs EXPLAIN (ANALYZE, BUFFERS) of each query in scripts/perf/queries/ RUNS times;
#   5. applies the index migration, ANALYZE, and runs the same queries again;
#   6. runs queries/_generic-plan.sql (why one query per site and one for all sites);
#   7. prints median execution time and buffers before / after side by side, saves every plan
#      under target/perf/<timestamp>/ and removes the container.
#
# Usage:   scripts/perf/measure.sh
# Options (environment variables):
#   RUNS=7                  executions per query and phase (the median is reported)
#   PG_IMAGE=postgres:17-alpine
#   KEEP=1                  keep the container afterwards (to explore with psql); remove it with
#                           docker rm -f <name>
#   SITES=200 INCIDENTS_PER_SITE=250 ACTIONS_PER_INCIDENT=3   dataset volume
# Needs: docker, bash, awk, sort. Takes about one minute (the dataset load is most of it).

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
PERF="$ROOT/scripts/perf"
MIGRATIONS="$ROOT/src/main/resources/db/migration"
IMAGE="${PG_IMAGE:-postgres:17-alpine}"
RUNS="${RUNS:-7}"
SITES="${SITES:-200}"
INCIDENTS_PER_SITE="${INCIDENTS_PER_SITE:-250}"
ACTIONS_PER_INCIDENT="${ACTIONS_PER_INCIDENT:-3}"
NAME="sitelog-perf-$$"
OUT="$ROOT/target/perf/$(date +%Y%m%d-%H%M%S)"

INDEX_MIGRATION="$(cd "$MIGRATIONS" && ls V*__compliance_indexes.sql 2>/dev/null | head -n 1)"
if [[ -z "$INDEX_MIGRATION" ]]; then
    echo "No V*__compliance_indexes.sql in $MIGRATIONS" >&2
    exit 1
fi

cleanup() {
    if [[ "${KEEP:-0}" == "1" ]]; then
        echo "Container kept: $NAME   (psql: docker exec -it $NAME psql -U postgres -d sitelog; remove: docker rm -f $NAME)"
    else
        docker rm -f "$NAME" >/dev/null 2>&1 || true
    fi
}
trap cleanup EXIT

# psql inside the container, over TCP (the init server of the image only listens on the socket,
# so a successful TCP query also means the real server is up). sitelog.disposable=on is what
# large-dataset.sql checks before it writes anything.
psql_c() {
    docker exec -i -e PGOPTIONS='-c sitelog.disposable=on' "$NAME" \
        psql -h 127.0.0.1 -U postgres -d sitelog -X -q -v ON_ERROR_STOP=1 "$@"
}

echo "== Starting disposable PostgreSQL ($IMAGE) as $NAME"
docker run -d --rm --name "$NAME" -e POSTGRES_PASSWORD=perf -e POSTGRES_DB=sitelog \
    --tmpfs /var/lib/postgresql/data "$IMAGE" >/dev/null
for _ in $(seq 1 60); do
    if psql_c -Atc 'select 1' >/dev/null 2>&1; then break; fi
    sleep 1
done
psql_c -Atc 'select version()'
docker exec "$NAME" mkdir -p /migrations /perf
docker cp "$MIGRATIONS/." "$NAME:/migrations" >/dev/null
docker cp "$PERF/." "$NAME:/perf" >/dev/null

echo "== Applying migrations (all except $INDEX_MIGRATION)"
for file in $(cd "$MIGRATIONS" && ls V*__*.sql | sort -t_ -k1.2 -n); do
    if [[ "$file" == "$INDEX_MIGRATION" ]]; then continue; fi
    echo "   $file"
    psql_c -1 -f "/migrations/$file" >/dev/null
done

echo "== Loading the dataset (scripts/perf/large-dataset.sql)"
psql_c -v sites="$SITES" -v incidents_per_site="$INCIDENTS_PER_SITE" \
    -v actions_per_incident="$ACTIONS_PER_INCIDENT" -f /perf/large-dataset.sql

QUERIES=()
while IFS= read -r q; do QUERIES+=("$q"); done < <(cd "$PERF/queries" && ls [0-9]*.sql | sort)

# Runs one query RUNS times; prints "<median ms> <shared buffers of the plan root>" and saves the
# last plan in $2.
measure() {
    local query="$1" plan_file="$2" times=() plan
    for _ in $(seq 1 "$RUNS"); do
        plan="$({ cat "$PERF/queries/_params.sql"; echo 'EXPLAIN (ANALYZE, BUFFERS)'; cat "$PERF/queries/$query"; } \
            | psql_c -At)"
        times+=("$(awk '/^Execution Time:/ {print $3}' <<<"$plan")")
    done
    printf '%s\n' "$plan" >"$plan_file"
    local median buffers
    median="$(printf '%s\n' "${times[@]}" | sort -n | awk '{a[NR]=$1} END {print a[int((NR+1)/2)]}')"
    # first "Buffers:" line = the root node: hit + read = pages touched by the whole query
    buffers="$(awk '/Buffers: shared/ {
            h=0; r=0
            if (match($0, /hit=[0-9]+/)) h=substr($0, RSTART+4, RLENGTH-4)
            if (match($0, /read=[0-9]+/)) r=substr($0, RSTART+5, RLENGTH-5)
            print h+r; exit }' "$plan_file")"
    echo "$median ${buffers:-0}"
}

run_phase() {
    local phase="$1"
    mkdir -p "$OUT/$phase"
    for q in "${QUERIES[@]}"; do
        measure "$q" "$OUT/$phase/${q%.sql}.txt" >"$OUT/$phase/${q%.sql}.result"
        echo "   $q  ->  $(cat "$OUT/$phase/${q%.sql}.result") (ms, buffers)"
    done
}

echo "== BEFORE $INDEX_MIGRATION: $RUNS runs per query"
run_phase before

echo "== Applying $INDEX_MIGRATION"
psql_c -1 -f "/migrations/$INDEX_MIGRATION"
psql_c -c 'ANALYZE incident; ANALYZE daily_log; ANALYZE corrective_action;'

echo "== AFTER $INDEX_MIGRATION: $RUNS runs per query"
run_phase after

echo "== Generic plan: single (? is null or site_id = ?) query vs. query of one site (queries/_generic-plan.sql)"
{ cat "$PERF/queries/_params.sql"; cat "$PERF/queries/_generic-plan.sql"; } | psql_c -At >"$OUT/after/generic-plan.txt"
grep -E '^---|Scan|Index Cond|Filter:|Rows Removed|Execution Time' "$OUT/after/generic-plan.txt" | sed 's/^/   /'

echo
echo "== Result ($RUNS runs each, median execution time; buffers = shared pages hit + read)"
printf '%-24s %12s %12s %9s %14s %14s\n' "query" "before ms" "after ms" "speed-up" "before bufs" "after bufs"
for q in "${QUERIES[@]}"; do
    read -r b_ms b_buf <"$OUT/before/${q%.sql}.result"
    read -r a_ms a_buf <"$OUT/after/${q%.sql}.result"
    speedup="$(awk -v b="$b_ms" -v a="$a_ms" 'BEGIN { if (a > 0) printf "%.1fx", b / a; else print "-" }')"
    printf '%-24s %12s %12s %9s %14s %14s\n' "${q%.sql}" "$b_ms" "$a_ms" "$speedup" "$b_buf" "$a_buf"
done
echo
echo "Plans saved in $OUT/{before,after}/ (one file per query; generic-plan.txt in after/)."
