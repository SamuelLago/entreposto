#!/bin/sh
set -eu

for service in commercial catalog payment; do
  case "$service" in
    commercial)
      export APP_ROLE_PASSWORD="$COMMERCIAL_APP_PASSWORD" OWNER_ROLE_PASSWORD="$COMMERCIAL_OWNER_PASSWORD"
      ;;
    catalog)
      export APP_ROLE_PASSWORD="$CATALOG_APP_PASSWORD" OWNER_ROLE_PASSWORD="$CATALOG_OWNER_PASSWORD"
      ;;
    payment)
      export APP_ROLE_PASSWORD="$PAYMENT_APP_PASSWORD" OWNER_ROLE_PASSWORD="$PAYMENT_OWNER_PASSWORD"
      ;;
  esac

  psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres -v service="$service" <<'SQL'
\getenv owner_password OWNER_ROLE_PASSWORD
\getenv app_password APP_ROLE_PASSWORD
\set owner_role :service '_owner'
\set app_role :service '_app'
CREATE ROLE :"owner_role" LOGIN PASSWORD :'owner_password';
CREATE ROLE :"app_role" LOGIN PASSWORD :'app_password';
CREATE DATABASE :"service" OWNER :"owner_role";
REVOKE CONNECT ON DATABASE :"service" FROM PUBLIC;
GRANT CONNECT ON DATABASE :"service" TO :"app_role";
SQL
  psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$service" -v service="$service" <<'SQL'
\set owner_role :service '_owner'
\set app_role :service '_app'
GRANT USAGE ON SCHEMA public TO :"app_role";
ALTER DEFAULT PRIVILEGES FOR ROLE :"owner_role" IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO :"app_role";
ALTER DEFAULT PRIVILEGES FOR ROLE :"owner_role" IN SCHEMA public GRANT USAGE, SELECT ON SEQUENCES TO :"app_role";
SQL
done
