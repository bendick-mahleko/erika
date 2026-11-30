# 0044. MARA Release 1.1: recurring jobs, calendar feed, technician signature, DATANORM, partial and final invoices

- Status: Accepted (MARA Stage 12). Still open: the DATANORM price-record layout needs checking with a real wholesaler file, and the GPS stamp (M-MO-13) is not built.
- Date: 2026-11-30
- Extends: ADR 0031 (invoice creator), ADR 0038 (sync), ADR 0040 (signatures), ADR 0041 (invoicing from reports)

## Context
Stage 12 holds the Should items of the MARA plan:
- recurring service jobs (M-OF-07);
- a read-only calendar feed per user (interfaces list);
- the technician's own signature (M-MO-12);
- DATANORM 4/5 article import (M-OF-06);
- partial and final invoices (M-IV-08).

The GPS stamp at sign-off (M-MO-13, a Could) depends on firms asking for it and on an employee-data review first, so it is not built.

## Decision
- **Recurring service jobs** (`workorders.RecurringWorkOrders`, table `recurring_work_order`, V22).
  - Each job has a customer, an optional site, a title, an optional checklist and assignees, plus:
    - an interval: monthly, quarterly, half-yearly or yearly;
    - the next due date;
    - lead days (0–90, default 14).
  - A daily idempotent worker job (`workorders.recurring-work-orders`, 05:45) creates the work order `lead_days` before it is due.
    - The work order has no time, so the office plans it in the calendar.
    - Its description names the due date.
    - It goes through `WorkOrders.create`, so the audit, sync and push to the assignees work as for any other work order.
    - After each run, `next_due` moves on by one interval. The job catches up at most 12 intervals.
  - If the job can no longer be created (for example, the customer was deleted or an assignee left), the job is paused instead of failing the whole run.
    - The checks run first, through `WorkOrders.validate` (no rollback).
  - Like recurring invoices, this creates work orders only. It never plans or invoices them.
- **Calendar feed** (`workorders.CalendarFeeds`, table `calendar_feed`, V23).
  - Each user has one feed per workspace. It contains the user's planned work orders from 30 days back to 180 days ahead, without cancelled ones.
  - The feed is served at `GET /api/v1/public/calendar/{token}` without a session (`text/calendar`, nosniff, `Cache-Control: private, max-age=300`).
  - The token is 32 random bytes in base64url. Only its SHA-256 hash is stored, and lookup goes through the SECURITY DEFINER function `calendar_feed_owner`.
  - The URL is shown once. Making a new one turns the old one off; deleting the feed turns it off too.
  - Office users manage their feed on the calendar page. Technicians use the app menu, which calls `PUT /mobile/calendar-feed` and opens a `webcal://` link.
  - Each event holds the work order's title, its times, the site (or customer) address and the customer's name. There are no prices, notes or report content.
  - The feed is behind `MaraFeatureGuard`. Reading it needs no add-on, because reads always work (ADR 0043).
  - When a member is removed, their feed is deleted in the same transaction (listener on `MemberRemoved`).
- **Technician signature** (V24).
  - On the signature screen, the technician can sign on a second pad next to the customer's. This is optional.
  - The technician's strokes and PNG go into the same `report_signature` record.
  - The name comes from the server (the signed-in user's display name), never from the app.
  - The report PDF shows both signatures ("Kunde" and "Monteur").
  - The canonical report the customer signs does not change: the technician's signature confirms the same version.
- **DATANORM import** (`creator.Datanorm`, `creator.DatanormImport`, `POST /articles/datanorm`, multipart, up to 20 MB).
  - Supported records:
    - A records (article): N = new, A = change, L = delete;
    - P records (prices): groups of seven fields.
  - Price units 0–3 are scaled to the price per unit, and units are mapped to UN/ECE codes.
  - Encoding: CP850 by default. A file that is valid UTF-8 is read as UTF-8, and the office can choose the encoding. A UTF-8 byte order mark is ignored.
  - Articles are matched by article number:
    - new ones are created and existing ones updated;
    - deleted ones are archived, never removed, because invoices and reports refer to them.
  - The file price becomes the purchase price. The selling price is the purchase price plus the markup the office enters.
  - One import is one transaction, with one audit event (`ArticlesImported`) and one change-feed entry per changed article.
  - At most 50 unreadable lines are reported back.
  - Only OWNER and MEMBER may import.
- **Partial and final invoices** (`creator`, invoice-core 0.7.0, V25).
  - A draft has an invoice type:
    - INVOICE;
    - PARTIAL: type code 326, "Abschlagsrechnung";
    - FINAL: type code 380, "Schlussrechnung".
  - A final invoice states the whole service and lists the partial invoices it deducts:
    - as preceding invoices (BG-3);
    - their gross sum as the amount already paid (BT-113);
    - a note naming each partial invoice with its net amount and VAT (§ 14 Abs. 5 UStG).
  - `InvoiceIssuer` checks at issue time that each deducted invoice:
    - is an issued partial invoice;
    - is for the same customer;
    - is not cancelled;
    - is not deducted already.
  - The deduction is stored in the write-once table `invoice_deduction`, so a partial invoice can be deducted only once.
  - Invoicing from reports can issue a partial invoice (`partial`). A report sits on one invoice only (ADR 0041), so the final invoice for such a job is made in the invoice creator.
  - CII (D16B) carries one BG-3 reference, so ZUGFeRD and XRechnung-CII carry the first partial invoice only. UBL carries all of them, and the note lists all of them in every format. `GeneratedInvoicesConformanceIT` checks all formats (KoSIT).

## Consequences
- The new tables have RLS policies, are listed in `TenancyDatabaseIT`, and appear in the full export (`calendarFeeds`, `recurringWorkOrders`, `deductions`).
- The public calendar path is added to `TenantIsolationIT.publicAllowed`.
- The new path parameter has fixtures in `TenantIsolationIT` and `AdvisorReadOnlyIT`.
- A calendar URL is a bearer secret that a calendar provider (Google, Microsoft, Apple) fetches and stores. The feed therefore holds no report content, prices or employee times, and the page warns that anyone with the address can read it.
- A real wholesaler's DATANORM file has to confirm the P-record layout before DATANORM is advertised.
- The GPS stamp stays in the plan. It is built only after firms ask for it and the employee-data review (works council, lawyer) is done.
