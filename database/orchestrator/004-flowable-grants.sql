-- После bootstrap схемы Flowable 7.2.0 её владельцем.
-- Передать psql -v app_role=orchestration_app; schema flowable принадлежит отдельному владельцу.
BEGIN;
REVOKE ALL ON SCHEMA flowable FROM PUBLIC;
GRANT USAGE ON SCHEMA flowable TO :"app_role";
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA flowable TO :"app_role";
GRANT USAGE, SELECT, UPDATE ON ALL SEQUENCES IN SCHEMA flowable TO :"app_role";
COMMIT;
-- Приложение использует JDBC currentSchema=flowable; доменные таблицы квалифицированы orchestration.*.
-- Не предоставлять CREATE, DROP или роль владельца приложению. Повторный upgrade требует отдельной процедуры.
