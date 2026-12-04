-- Test database only (TestcontainersConfiguration), after deploy/postgres/initdb/10-ltp-roles.sh.
-- Lets the application's login switch to the owner role with SET LOCAL ROLE ltp_owner, for the tests of the
-- schema itself (AsDatabaseOwner) and for clean-up (DatabaseOwner). INHERIT FALSE: without that switch,
-- ltp_app has exactly the privileges of ltp_app_write, as in production, so every other test checks them.
GRANT ltp_owner TO ltp_app WITH INHERIT FALSE, SET TRUE;
