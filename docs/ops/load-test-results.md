# Load-test results (NF-07, AR-04)

Scripts and procedure: [loadtest/README.md](../../loadtest/README.md). Thresholds are the acceptance criteria. The run that counts for go-live is on **staging** (production-like servers); local runs show the software has no bottleneck.

## 24 Nov 2026: local Compose stack (Stage 11)

Environment: developer laptop (Windows, Docker Desktop, 19 GB for Docker). All services on one machine: API, worker, PostgreSQL, SeaweedFS, ClamAV. Data: one workspace with **10,001 documents** (seed plus one real upload as the view template).

**Users: `browse.js`, 50 concurrent users, 5 minutes.** Each iteration: inbox list, search, filtered list, open one invoice (details and view).

| Metric | Threshold | Result |
|---|---|---|
| Inbox list, p95 | < 1 s | **46 ms** (median 18 ms) |
| Search over 10,000 invoices, p95 | < 1 s (AR-04) | **80 ms** (median 22 ms) |
| Open invoice (details + view), p95 | < 2 s (NF-07) | **73 ms** (median 31 ms) |
| Failed requests | < 1 % | **0.01 %** (1 of ≈ 10,000) |

One document request took 30 s and failed: a single outlier, not repeated. Watch for it in the staging run.

**Intake: `intake.js`, 1,000 emails per hour, 10 minutes.** XRechnung attachment, delivered through the internal intake endpoint as Postfix does.

| Metric | Threshold | Result |
|---|---|---|
| Mails sent | 167 (1,000/h × 10 min) | 167 |
| Acceptance time, p95 | < 2 s | **89 ms** |
| Failed deliveries | < 1 % | **0 %** |
| Processed by the worker (virus scan, archive, parse, validate) | all, queue empty afterwards | **167 of 167**; no job queued or failed one minute after the run |

**Verdict:** passed locally.

## 27 Nov 2026: MARA sync, local Compose stack (MARA Stage 11)

Environment: the same developer laptop and stack as above. Data (`loadtest/sync-seed.sql`): **80 firms × 5 phones = 400 phones** (target at launch 54 × 5 = 270, plus headroom), each firm with 20 customers and 40 work orders (8 per technician); not yet in the change feed, so the first phone of each firm bootstrapped it.

**`loadtest/sync.js`, 400 phones, 15 minutes.** Each phone: first sync (spread over the first minute), then a pull every ~30 s and every ~5 minutes a push (work notes on an assigned work order), as the app behaves while open.

| Metric | Threshold | Result |
|---|---|---|
| Requests | – | 13,144 (14/s), 11,750 sync cycles |
| Failed requests | < 0.5 % (field-test target 99.5 %) | **0 %** |
| First sync incl. bootstrap of the firm's feed, p95 | < 10 s | **105 ms** (max 251 ms) |
| Pull, p95 | < 1 s | **23 ms** (median 10 ms) |
| Push, p95 | < 1 s | **43 ms** (median 22 ms) |
| Mutations pushed | – | 976, all APPLIED (no conflicts: each technician edits own work orders) |
| Change feed after the run | all records of 80 firms | 5,200 rows; 80 of 80 firms bootstrapped |

**Verdict:** passed locally, with a large margin. Repeat on staging with the launch configuration.

## Staging run (open)

| Date | Users / duration | List p95 | Search p95 | View p95 | Errors | Intake processed | Verdict |
|---|---|---|---|---|---|---|---|
| | 50 / 15 min | | | | | | |

| Date | Phones / duration (MARA sync) | First sync p95 | Pull p95 | Push p95 | Errors | Verdict |
|---|---|---|---|---|---|---|
| | 400 / 15 min | | | | | |
