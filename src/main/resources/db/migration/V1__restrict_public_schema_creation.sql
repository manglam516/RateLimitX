-- Only explicitly authorized roles should be able to create schema objects.
-- PostgreSQL 17 already defaults to this on fresh databases.
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
