# MARA operations

Runbook sections for the MARA add-on (job reports from the technician app).

## Signature refused (ErikaMaraSignatureHashMismatch)

**What happened:** a phone sent a customer's signature for a report, together with the SHA-256 of
the report as the phone showed it (canonical form, `mara-rules/vectors/report/canonical.json`).
The server rebuilt the report from its own data, got a different hash and refused the signature
(`HASH_MISMATCH`, ADR 0038/0040). The report is not signed on the server; the technician sees the
refusal in the app's inbox.

**Usual causes:**
- Something in the report changed on the server between the technician's last sync and the
  signature: another technician's entry, a renamed customer, a renamed person or checklist item.
- An app version whose canonical form differs from the server's (a bug: both must pass the shared
  vectors).

**What to do:**
1. Find the report: the API log has `Signature for report <id> refused` (no content is logged).
2. Ask the firm what changed (the work order page shows the report; the audit log shows who
   changed what and when, by record ID).
3. If the content is right on the server, the technician syncs and asks the customer to sign
   again, or sends the report unsigned with a reason ("nicht unterschrieben", M-BR-03).
4. If several firms are affected at once after an app release, compare the app's and the server's
   canonical form against the vectors and stop the rollout (minimum app version, ADR 0038).

## Sync runs failing (ErikaMaraSyncFailureRate)

**What happened:** over the last day, more than 0.5 % of the MARA app's sync runs failed (runs
that stopped for lack of a connection don't count). The numbers come from the phones' content-free
counters (`PUT /mobile/devices/me/telemetry`, table `mobile_telemetry_day`), so they arrive with
a delay of up to an hour. The field-test target is ≥ 99.5 % success (MARA build plan, Stage 9).

**Usual causes:**
- Server errors on `/api/v1/mobile/sync/**` (5xx in the API log, `erika-api` dashboard).
- A token problem: many `401` answers after a release (refresh, device revocation, ADR 0037).
- One phone stuck in a loop (a mutation the server can't process): the counters per device show it.

**What to do:**
1. Find the affected firms and phones, as the schema owner (row-level security doesn't apply):
   ```sql
   SELECT workspace_id, device_id,
          sum((counters->>'syncDone')::int)   AS done,
          sum((counters->>'syncFailed')::int) AS failed
     FROM mobile_telemetry_day
    WHERE day >= current_date - 1
    GROUP BY 1, 2
    ORDER BY failed DESC
    LIMIT 20;
   ```
2. Check the API log around those devices' requests (`device=<id>`; no content is logged) and
   GlitchTip (project "mara-app") for crashes or errors from the app.
3. If one phone fails alone: ask the technician to open the app online and look at the inbox;
   if that doesn't help, revoke and sign the phone in again only after its outbox is empty
   (the outbox is lost with the device's data).
4. If many phones fail after an app release: raise the minimum app version (`ERIKA_MOBILE_MIN_APP_VERSION`)
   once a fixed version is out, or roll the server back.

**Field-test report:** the success rate over the whole field test, per firm:
```sql
SELECT workspace_id,
       sum((counters->>'syncDone')::int)   AS done,
       sum((counters->>'syncFailed')::int) AS failed,
       round(100.0 * sum((counters->>'syncDone')::int)
             / nullif(sum((counters->>'syncDone')::int) + sum((counters->>'syncFailed')::int), 0), 2) AS success_percent,
       sum((counters->>'pushConflict')::int) AS conflicts
  FROM mobile_telemetry_day
 WHERE day BETWEEN :start AND :end
 GROUP BY workspace_id;
```

## Outbox stuck (ErikaMaraOutboxStuck)

**What happened:** a phone reached the server, but its push failed and the oldest of its waiting
changes was more than 4 hours old (the app's counter `outboxStuckMinutes`, sent with the
telemetry). Offline phones and read-only firms (MARA not booked) don't count. The technician's
changes are safe on the phone, but the office doesn't see them.

**What to do:**
1. Find the phone (as the schema owner):
   ```sql
   SELECT workspace_id, device_id, day, counters->>'outboxStuckMinutes' AS stuck, counters->>'syncFailed' AS failed
     FROM mobile_telemetry_day WHERE (counters->>'outboxStuckMinutes')::int > 240 ORDER BY day DESC LIMIT 20;
   ```
2. Look at the API log for that device's pushes (`device=<id>`): a 5xx points to a server problem
   (one mutation the server can't process), a 4xx to a client problem (old app version, protocol).
3. GlitchTip project "mara-app" for crashes of that app version.
4. If one mutation blocks the push, fix the server side; never ask the technician to reinstall
   (that deletes the waiting changes).

## Photo scan backlog (ErikaMaraPhotoScanBacklog)

**What happened:** complete photo uploads have waited more than 15 minutes for the worker's
virus scan and thumbnail (`media.process-photo`). Photos stay UPLOADED and aren't shown in the
office; reports can still be signed (the hash covers the photo's SHA-256).

**What to do:** as for the intake queue ([intake.md](intake.md#intake-queue-older-than-5-minutes-erikaintakequeuestuck)):
check the worker is running and ClamAV answers (`docker compose logs worker clamav`), look at
`erika_jobs_failed_recent{type="media.process-photo"}`, restart the worker if it hangs. The jobs
are idempotent; they continue once the worker is back.

## Photo files missing (ErikaMaraPhotoFilesMissing)

**What happened:** more than 10 photos (all firms together) whose record reached the server more
than two days ago still have no file. Usually phones that were switched off, lost, or set to
"Wi-Fi only" and never on Wi-Fi; sometimes uploads that keep failing.

**What to do:**
1. Per firm, as the schema owner:
   ```sql
   SELECT workspace_id, count(*) FROM photo
    WHERE state = 'PENDING_FILE' AND deleted_at IS NULL AND created_at < now() - interval '48 hours'
    GROUP BY 1 ORDER BY 2 DESC;
   ```
2. Compare with the devices' last sync (`/settings/devices` of that firm, or `mobile_device.last_seen_at`)
   and the upload counters in `mobile_telemetry_day` (`uploadOffline`, `uploadRestarts`).
3. Tell the firm which technician's phone holds unsent photos (the office sees "wartet auf Upload"
   on the report). If uploads fail on a phone that is online, check `/api/v1/mobile/uploads` errors
   in the API log.

## Push messages failing (ErikaMaraPushFailures)

**What happened:** more than 20 % of the "sync now" messages to phones failed in the last hour
(`erika_mara_push_messages_total{outcome="failed"}`, from the worker). Phones still sync on
start, in the foreground and every 30 seconds while open, so office changes arrive later, not never.

**What to do:**
1. Check the Firebase project (FCM) status and credentials: an expired or revoked service account
   key fails every message. Rotate it in the secrets (SOPS) and redeploy the worker.
2. `token_invalid` answers aren't failures: those tokens are removed and the app registers a new one.
3. If FCM is down, nothing to do; the alert resolves when it recovers.

