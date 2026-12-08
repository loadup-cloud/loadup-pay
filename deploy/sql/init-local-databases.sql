-- Create fresh local PostgreSQL databases with the existing admin role.
-- Connect to the postgres maintenance database. Flyway creates the application schema and tables.
\set ON_ERROR_STOP on

CREATE DATABASE loadup_authserver OWNER admin;
CREATE DATABASE loadup_admin OWNER admin;
CREATE DATABASE loadup_merchantcenter OWNER admin;
CREATE DATABASE loadup_productcenter OWNER admin;
CREATE DATABASE loadup_limitcenter OWNER admin;
CREATE DATABASE loadup_payment OWNER admin;
CREATE DATABASE loadup_acquire OWNER admin;
CREATE DATABASE loadup_realtime OWNER admin;
CREATE DATABASE loadup_notificationcenter OWNER admin;
