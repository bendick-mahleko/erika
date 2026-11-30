-- Sync load test data (MARA Stage 11): :firms firms, each with :devices technicians and one phone
-- each, 20 customers and 40 work orders (8 per technician). Run as the schema owner against a TEST
-- database only:
--   psql -v firms=80 -v devices=5 -f loadtest/sync-seed.sql
-- Each phone gets an access token 'ltsync_<firm>_<device>_xxx…' (43 characters like a real one;
-- only its SHA-256 is stored, as the
-- app's would be), valid for two days. The records aren't in the change feed yet: the first
-- phone of each firm bootstraps it, as for a firm that had data before its first sync (ADR 0038).
\set ON_ERROR_STOP on
SET search_path = erika;

CREATE TEMP TABLE lt_firm AS
SELECT f, md5('lt-sync-ws-' || f)::uuid AS ws FROM generate_series(1, :firms) f;

INSERT INTO workspace (id, name, country_code)
SELECT ws, 'Lasttest Handwerk ' || f, 'DE' FROM lt_firm ON CONFLICT DO NOTHING;

INSERT INTO app_user (id, email, display_name, password_hash, email_verified_at)
SELECT md5('lt-sync-user-' || f || '-' || d)::uuid, 'lt-sync-' || f || '-' || d || '@example.test',
       'Techniker ' || f || '/' || d, 'not-a-real-hash', now()
  FROM lt_firm, generate_series(1, :devices) d
ON CONFLICT DO NOTHING;

INSERT INTO membership (id, workspace_id, user_id, role)
SELECT md5('lt-sync-member-' || f || '-' || d)::uuid, ws, md5('lt-sync-user-' || f || '-' || d)::uuid, 'TECHNICIAN'
  FROM lt_firm, generate_series(1, :devices) d
ON CONFLICT DO NOTHING;

INSERT INTO mobile_device (id, workspace_id, user_id, name, platform, app_version)
SELECT md5('lt-sync-device-' || f || '-' || d)::uuid, ws, md5('lt-sync-user-' || f || '-' || d)::uuid,
       'Lasttest ' || d, CASE WHEN d % 2 = 0 THEN 'IOS' ELSE 'ANDROID' END, '0.2.0'
  FROM lt_firm, generate_series(1, :devices) d
ON CONFLICT DO NOTHING;

INSERT INTO mobile_token (token_hash, workspace_id, device_id, kind, expires_at)
SELECT sha256(convert_to(rpad('ltsync_' || f || '_' || d || '_', 43, 'x'), 'UTF8')), ws, md5('lt-sync-device-' || f || '-' || d)::uuid,
       'ACCESS', now() + interval '2 days'
  FROM lt_firm, generate_series(1, :devices) d
ON CONFLICT (token_hash) DO UPDATE SET expires_at = EXCLUDED.expires_at;

INSERT INTO party (id, workspace_id, name, street, postal_code, city, country_code)
SELECT md5('lt-sync-customer-' || f || '-' || c)::uuid, ws, 'Kunde ' || c || ' von Firma ' || f,
       'Hauptstraße ' || c, '10115', 'Berlin', 'DE'
  FROM lt_firm, generate_series(1, 20) c
ON CONFLICT DO NOTHING;

INSERT INTO work_order (id, workspace_id, customer_id, title, description, planned_from, planned_to, status)
SELECT md5('lt-sync-order-' || f || '-' || o)::uuid, ws, md5('lt-sync-customer-' || f || '-' || (1 + o % 20))::uuid,
       'Auftrag ' || o, 'Wartung und Reparatur, Lasttest', now() + make_interval(hours => o), now() + make_interval(hours => o + 2),
       'PLANNED'
  FROM lt_firm, generate_series(1, 8 * :devices) o
ON CONFLICT DO NOTHING;

INSERT INTO work_order_assignment (workspace_id, work_order_id, user_id)
SELECT ws, md5('lt-sync-order-' || f || '-' || o)::uuid, md5('lt-sync-user-' || f || '-' || (1 + o % :devices))::uuid
  FROM lt_firm, generate_series(1, 8 * :devices) o
ON CONFLICT DO NOTHING;

ANALYZE work_order;
ANALYZE change_log;
SELECT count(*) AS firms, :devices * count(*) AS phones FROM lt_firm;
