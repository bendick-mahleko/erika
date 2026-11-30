-- MARA Stage 11 (operations): photos whose file hasn't arrived from the phone within a given
-- time, over all workspaces, for the alert ErikaMaraPhotoFilesMissing. Only a count leaves the
-- function, as erika_owner (not subject to RLS). Expand-only.
CREATE FUNCTION mara_pending_photo_files(p_older interval) RETURNS bigint
    LANGUAGE sql STABLE SECURITY DEFINER
    SET search_path = erika, pg_temp
    AS $$ SELECT count(*) FROM photo WHERE state = 'PENDING_FILE' AND deleted_at IS NULL AND created_at < now() - p_older $$;
REVOKE ALL ON FUNCTION mara_pending_photo_files(interval) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION mara_pending_photo_files(interval) TO erika_app;
