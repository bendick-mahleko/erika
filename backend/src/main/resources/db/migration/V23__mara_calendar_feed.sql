-- MARA Release 1.1: a read-only iCal feed of each user's work orders. The URL carries a random
-- token; only its SHA-256 is stored. A calendar app fetches without a session, so the token is
-- looked up before a workspace is known (SECURITY DEFINER, returns only the owner). Expand-only.
CREATE TABLE calendar_feed (
    workspace_id  uuid        NOT NULL REFERENCES workspace (id),
    user_id       uuid        NOT NULL REFERENCES app_user (id),
    token_hash    bytea       NOT NULL UNIQUE,
    created_at    timestamptz NOT NULL DEFAULT now(),
    last_used_at  timestamptz,
    PRIMARY KEY (workspace_id, user_id)
);
ALTER TABLE calendar_feed ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON calendar_feed
    USING (workspace_id = current_workspace_id())
    WITH CHECK (workspace_id = current_workspace_id());

CREATE FUNCTION calendar_feed_owner(p_hash bytea) RETURNS TABLE (workspace_id uuid, user_id uuid)
    LANGUAGE sql STABLE SECURITY DEFINER
    SET search_path = erika, pg_temp
    AS $$ SELECT workspace_id, user_id FROM calendar_feed WHERE token_hash = p_hash $$;
REVOKE ALL ON FUNCTION calendar_feed_owner(bytea) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION calendar_feed_owner(bytea) TO erika_app;
