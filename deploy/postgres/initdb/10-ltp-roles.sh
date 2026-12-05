#!/bin/sh
# Database roles of LTP (database/roles-and-access.md). Runs as the PostgreSQL superuser:
#
#   * automatically, the first time the postgres container starts on an empty data directory
#     (deploy/docker-compose.yml mounts this folder into /docker-entrypoint-initdb.d);
#   * by hand, on a database created before the roles existed, or to change a password after editing
#     deploy/.env (recreate the container first, so it sees the new values):
#       docker compose -f deploy/docker-compose.yml exec postgres sh /docker-entrypoint-initdb.d/10-ltp-roles.sh
#
# Safe to run any number of times. The passwords come from Docker secrets (values in deploy/.env), never from Git;
# PostgreSQL stores them as SCRAM-SHA-256 verifiers. Which table each role may use is decided by the Flyway
# migrations (V10__roles_and_privileges.sql), not here.
#
# The postgres image sources this file when it is not executable, so it must not call `exit` or `set -u`.

# Each password comes from the file named in <NAME>_FILE (a Docker secret, as in deploy/docker-compose.yml)
# or else from the variable <NAME> itself.
ltp_read_secret() {
    eval "ltp_secret_file=\${${1}_FILE:-}"
    if [ -n "$ltp_secret_file" ]; then
        eval "${1}=\$(cat \"\$ltp_secret_file\")"
    fi
}
ltp_read_secret LTP_DB_MIGRATOR_PASSWORD
ltp_read_secret LTP_DB_APP_PASSWORD
ltp_read_secret LTP_DB_READONLY_PASSWORD

: "${LTP_DB_MIGRATOR_PASSWORD:?is not set (deploy/.env)}"
: "${LTP_DB_APP_PASSWORD:?is not set (deploy/.env)}"
: "${LTP_DB_READONLY_PASSWORD:?is not set (deploy/.env)}"

psql -v ON_ERROR_STOP=1 --no-psqlrc --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
    --set=migrator_password="$LTP_DB_MIGRATOR_PASSWORD" \
    --set=app_password="$LTP_DB_APP_PASSWORD" \
    --set=readonly_password="$LTP_DB_READONLY_PASSWORD" <<'EOSQL'
-- Group roles say what may be done. Nobody signs in as them (NOLOGIN).
--   ltp_owner      owns the schema: creates and changes tables (Flyway)
--   ltp_app_write  reads and writes data, as the Control Service needs (grants in V10)
--   ltp_app_read   reads data without secrets and personal data (reports, support)
SELECT 'CREATE ROLE ltp_owner NOLOGIN'     WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'ltp_owner') \gexec
SELECT 'CREATE ROLE ltp_app_write NOLOGIN' WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'ltp_app_write') \gexec
SELECT 'CREATE ROLE ltp_app_read NOLOGIN'  WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'ltp_app_read') \gexec

-- Login roles say who signs in; each gets the privileges of one group. None is a superuser or may create
-- roles or databases.
--   ltp_migrator  Flyway, when the Control Service starts (switches to ltp_owner: spring.flyway.init-sqls)
--   ltp_app       the Control Service at run time
--   ltp_readonly  people and tools that only read
SELECT 'CREATE ROLE ltp_migrator' WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'ltp_migrator') \gexec
SELECT 'CREATE ROLE ltp_app'      WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'ltp_app') \gexec
SELECT 'CREATE ROLE ltp_readonly' WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'ltp_readonly') \gexec

SELECT format('ALTER ROLE ltp_migrator LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD %L',
              :'migrator_password') \gexec
SELECT format('ALTER ROLE ltp_app LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD %L',
              :'app_password') \gexec
SELECT format('ALTER ROLE ltp_readonly LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD %L',
              :'readonly_password') \gexec

GRANT ltp_owner     TO ltp_migrator;
GRANT ltp_app_write TO ltp_app;
GRANT ltp_app_read  TO ltp_readonly;

-- Only these roles may connect to the LTP database (the superuser always can)
SELECT format('REVOKE ALL ON DATABASE %I FROM PUBLIC', current_database()) \gexec
SELECT format('GRANT CONNECT ON DATABASE %I TO ltp_owner, ltp_app_write, ltp_app_read', current_database()) \gexec

-- Only the owner creates objects in the schema; the others may only use what they are granted
REVOKE ALL ON SCHEMA public FROM PUBLIC;
GRANT USAGE, CREATE ON SCHEMA public TO ltp_owner;
GRANT USAGE ON SCHEMA public TO ltp_app_write, ltp_app_read;

-- A database created before the roles existed: its tables (with their identity sequences) and functions
-- belong to the superuser that ran the migrations until then. Hand them to ltp_owner, so Flyway can go on
-- changing them. Nothing to do on a new database.
SELECT format('ALTER TABLE public.%I OWNER TO ltp_owner', c.relname)
FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p') AND pg_get_userbyid(c.relowner) <> 'ltp_owner' \gexec
SELECT format('ALTER FUNCTION %s OWNER TO ltp_owner', p.oid::regprocedure)
FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace
WHERE n.nspname = 'public' AND pg_get_userbyid(p.proowner) <> 'ltp_owner' \gexec
EOSQL
