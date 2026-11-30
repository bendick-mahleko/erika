-- MARA Release 1.1 (M-MO-12): the technician's own signature next to the customer's. Optional;
-- written once with the signature (the V17 trigger keeps the row unchanged). The name is the
-- signed-in technician's, set by the server. Expand-only.
ALTER TABLE report_signature ADD COLUMN technician_name text;
ALTER TABLE report_signature ADD COLUMN technician_signature_png bytea;
ALTER TABLE report_signature ADD COLUMN technician_strokes jsonb;
ALTER TABLE report_signature ADD CONSTRAINT report_signature_technician_check
    CHECK ((technician_signature_png IS NULL) = (technician_name IS NULL));
