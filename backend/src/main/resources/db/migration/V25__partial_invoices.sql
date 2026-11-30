-- MARA Release 1.1 (M-IV-08): partial invoices (Abschlagsrechnung, type 326) and final invoices
-- (Schlussrechnung) that deduct them. A partial invoice can be deducted by one final invoice only.
-- Expand-only: the kind check gets two values.
ALTER TABLE invoice DROP CONSTRAINT invoice_kind_check;
ALTER TABLE invoice ADD CONSTRAINT invoice_kind_check
    CHECK (kind IN ('INVOICE', 'CREDIT_NOTE', 'CANCELLATION', 'CORRECTION', 'PARTIAL', 'FINAL'));

CREATE TABLE invoice_deduction (
    workspace_id        uuid        NOT NULL REFERENCES workspace (id),
    partial_invoice_id  uuid        NOT NULL,
    final_invoice_id    uuid        NOT NULL,
    created_at          timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (workspace_id, partial_invoice_id)
);
CREATE INDEX invoice_deduction_final_idx ON invoice_deduction (workspace_id, final_invoice_id);
ALTER TABLE invoice_deduction ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON invoice_deduction
    USING (workspace_id = current_workspace_id())
    WITH CHECK (workspace_id = current_workspace_id());
REVOKE UPDATE, DELETE, TRUNCATE ON invoice_deduction FROM erika_app;
