# MARA go-live checklist (Stage 11)

Exit criterion of MARA Stage 11: every item of the MVP acceptance list is ticked, no open high findings (MASVS, ASVS, ZAP, Trivy), launch in both app stores in January 2028. This page is the list; tick an item only with the evidence named. Automated evidence runs in CI on every push; manual evidence needs a date and a name.

Legend: ✅ automated evidence passes · 🔲 manual step or decision still open.

## 1. Must requirements (27)

| Requirement | Evidence | State |
|---|---|---|
| M-OF-01 Customer records, business default e-invoice | `WorkOrdersIT` (customer types), Playwright `mara.spec.ts` | ✅ |
| M-OF-02 Work orders with status, visible within 1 min | `WorkOrdersIT`, `SyncIT` (office work order reaches the phone), app syncs every 30 s and on push | ✅ |
| M-OF-03 Calendar, drag to reassign | Playwright `mara.spec.ts` (drag and drop survives reload), `SyncIT` (reassigned order leaves the phone) | ✅ |
| M-OF-04 Articles and rates applied on invoicing | `LineVectorsTest`, `ReportInvoicingIT` | ✅ |
| M-OF-05 Checklist templates | `WorkOrdersIT`, `ReportsSyncIT` | ✅ |
| M-MO-01 Job list offline, maps, call | `auth_flow_test.dart` (status on site, geo/tel launch), `report_flow_test.dart` (flight mode) | ✅ |
| M-MO-02 New job and customer on site | `SyncIT` (technician creates customer and work order, office told) | ✅ (app screen tested by hand in the field test) |
| M-MO-03 Time recording | `report_flow_test.dart`, `ReportsSyncIT` | ✅ |
| M-MO-04 Materials in ≤ 3 taps | `report_flow_test.dart` (three taps) | ✅ |
| M-MO-05 20 photos on a weak connection | `photo_upload_test.dart`, `PhotoNetworkFaultIT` (toxiproxy) | ✅ |
| M-MO-06 Aufmaß | `AufmassVectorsTest`, `aufmass_vectors_test.dart` (shared vectors) | ✅ |
| M-MO-07 Checklists with mandatory items | `report_flow_test.dart`, `ReportsSyncIT` | ✅ |
| M-MO-08 Dictation | the phone's keyboard dictation in all text fields; manual check on D1–D5 | 🔲 |
| M-MO-09 Preview shows exactly what is signed | `ReportCanonicalVectorsTest`, `report_canonical_test.dart`, `signing_flow_test.dart` | ✅ |
| M-MO-10 Signature locks the report | `SignaturesIT` (triggers, version 2) | ✅ |
| M-MO-11 Signed PDF by email, logged | `SignaturesIT` (Mailpit, delivery log) | ✅ |
| M-IV-01 Invoice from several reports | `ReportInvoicingIT`, Playwright `mara.spec.ts` | ✅ |
| M-IV-02 Output through invoice-core | `GeneratedInvoicesConformanceIT` (KoSIT, veraPDF) | ✅ |
| M-IV-03 § 35a labour share | `ReportInvoicingIT`; example invoices `docs/mara/examples/`; tax advisor's check | 🔲 tax advisor |
| M-IV-04 Signed report embedded | `GeneratedInvoicesConformanceIT` with attachment, `ReportInvoicingIT` | ✅ |
| M-IV-05 Numbering, credit notes, archive | `CreatorIT`, `IssueConcurrencyIT` | ✅ |
| M-IV-06 Sending, status, reminders | `ReportInvoicingIT` (overdue, three reminders) | ✅ |
| M-IV-07 Export ZIP, DATEV CSV, time CSV | `ExportIT`, `ReportInvoicingIT` (time CSV); DATEV import by a tax advisor | 🔲 tax advisor (DATEV import) |
| M-AC-01 Roles, invitations, technician visibility | `WorkOrdersIT`, `MobileDevicesIT`, `MobileContractIT`, `SyncIT`, `EmployeeDataIT` | ✅ |
| M-AC-02 Stripe add-on with seats, trial | `MaraAddonIT`; Stripe test-mode run ([docs/ops/billing.md](../ops/billing.md) C) | 🔲 Stripe test mode |
| M-AC-03 Firm settings, logo on reports and invoices | `Release11CreatorIT` (logo), report PDF with logo (`FinalizeReportJob`) | ✅ |
| M-AC-04 Export of all data, account closure | `ExportIT` (all `AccountDataSection`s) | ✅ |

## 2. Non-functional requirements

| Requirement | Evidence | State |
|---|---|---|
| M-NF-01–03 Offline, sync without loss, conflicts | `sync_test.dart` (random faults), `SyncFaultIT`, `SyncNetworkFaultIT`, field test (sync success ≥ 99.5 %) | 🔲 field-test result |
| M-NF-04 Devices, app size < 60 MB | 30.6 MB (CI check); reference devices [field-test/devices.md](field-test/devices.md) | 🔲 device tests A1–A8 |
| M-NF-05/06 Report evidence, immutability | `SignaturesIT`, V17 triggers, archive Object Lock | ✅ |
| M-NF-07 Device security | `MobileDevicesIT`, `auth_flow_test.dart`, [MASVS L1](../security/masvs-l1.md) | 🔲 manual tests M1–M7 |
| M-NF-08 No people or documents on photos | hint before the first photo (`report_flow_test.dart`) | ✅ |
| M-NF-09 Employee data | `EmployeeDataIT`, ADR 0043 | ✅ (lawyer, question 12) |
| M-NF-10 Security | ASVS L1 ([docs/security/asvs-l1.md](../security/asvs-l1.md)), MASVS L1, ZAP baseline and API scans, Trivy in CI | 🔲 MASVS manual tests |
| M-NF-11 Accessibility | web: axe in Playwright on every MARA office page (`mara-a11y.spec.ts`) plus a manual keyboard and screen-reader pass; app: `accessibility_test.dart` (tap targets, labels, contrast, 200 % text) plus TalkBack/VoiceOver on D1 and D4 | 🔲 manual pass |
| M-NF-12 German first, English | messages de/en key-identical (lint), app l10n de/en | ✅ |
| M-NF-13 Store and MDM distribution | [stores/](stores/README.md), release workflow | 🔲 store review |

## 3. Go-live gates

| Gate | Evidence | State |
|---|---|---|
| No open high findings: MASVS L1, ASVS L1, ZAP (baseline and API scans), Trivy | the three documents and CI; ZAP API scans of both contracts without FAIL alerts (27 Nov 2026, after fixing F-13) | 🔲 after manual MASVS tests |
| Alerts for sync failure rate, stuck outboxes, photo scan backlog, missing photo files, push failures, each with a promtool test and a runbook section | `infra/monitoring/alerts.yml`, `tests/alerts.test.yml`, [docs/ops/mara.md](../ops/mara.md) | ✅ |
| Backups include the MARA tables (PostgreSQL, all tables) and photos (media bucket mirror) | [docs/ops/backup.md](../ops/backup.md); restore drill with MARA data | 🔲 drill on staging |
| Load: sync with 400 phones (54 firms × 5 at launch, with headroom) | [docs/ops/load-test-results.md](../ops/load-test-results.md): local run 0 % errors, pull p95 23 ms, push p95 43 ms; staging run | 🔲 staging run |
| Offline and robustness tests on the reference devices | [field-test/acceptance-tests.md](field-test/acceptance-tests.md) | 🔲 |
| KoSIT and § 35a checked | CI conformance; tax advisor on the example invoices | 🔲 tax advisor |
| Lawyer's reviews done (signature, AVV, privacy, works council, terms) | [docs/legal/lawyer-review.md](../legal/lawyer-review.md); `draft: false` in the content modules | 🔲 |
| 3 field-test firms willing to pay | [field-test/interviews.md](field-test/interviews.md) | 🔲 |
| Store review passed (Google, Apple) | [stores/README.md](stores/README.md) | 🔲 |
| Production: `ERIKA_FEATURE_MARA=true`, MARA prices set, beta firms exempt | [docs/ops/billing.md](../ops/billing.md), [docs/ops/beta.md](../ops/beta.md) | 🔲 |
| **Launch in both app stores, January 2028** | | 🔲 |
