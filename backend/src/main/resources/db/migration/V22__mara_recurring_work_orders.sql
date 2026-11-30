-- MARA Release 1.1 (M-OF-07): recurring service jobs, e.g. the annual boiler maintenance. A daily
-- worker job creates each work order `lead_days` before it is due and moves `next_due` on by the
-- interval, in one transaction, so a due date is never created twice. Expand-only.
CREATE TABLE recurring_work_order (
    id                     uuid        PRIMARY KEY,
    workspace_id           uuid        NOT NULL REFERENCES workspace (id),
    name                   text        NOT NULL CHECK (length(name) BETWEEN 1 AND 200),
    customer_id            uuid        NOT NULL,              -- creator's customer, checked by the module
    site_id                uuid        REFERENCES site (id),
    title                  text        NOT NULL CHECK (length(title) BETWEEN 1 AND 200),
    description            text,
    checklist_template_id  uuid        REFERENCES checklist_template (id),
    assignee_ids           uuid[]      NOT NULL DEFAULT '{}',
    interval               text        NOT NULL CHECK (interval IN ('MONTHLY', 'QUARTERLY', 'HALF_YEARLY', 'YEARLY')),
    next_due               date        NOT NULL,
    lead_days              integer     NOT NULL DEFAULT 14 CHECK (lead_days BETWEEN 0 AND 90),
    active                 boolean     NOT NULL DEFAULT true,
    last_due               date,
    last_work_order_id     uuid,
    created_by             uuid,
    version                integer     NOT NULL DEFAULT 0,
    created_at             timestamptz NOT NULL DEFAULT now(),
    updated_at             timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX recurring_work_order_workspace_idx ON recurring_work_order (workspace_id, next_due) WHERE active;
ALTER TABLE recurring_work_order ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON recurring_work_order
    USING (workspace_id = current_workspace_id())
    WITH CHECK (workspace_id = current_workspace_id());
