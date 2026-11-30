import 'dart:async';

import '../api/auth_api.dart';
import '../telemetry/telemetry.dart';
import 'sync_api.dart';
import 'sync_store.dart';

enum SyncOutcome {
  /// Outbox empty and every change pulled.
  done,

  /// No connection (or the server is unreachable): try again later; nothing is lost.
  offline,

  /// Something else went wrong (e.g. sign-in needed); the session handles it.
  failed,

  /// The firm's MARA add-on is read-only (trial over, cancelled): changes stay in the outbox,
  /// everything was pulled (MARA Stage 10).
  readOnly,
}

/// Runs a sync with a valid access token (renews it once when needed; reacts to revocation).
typedef Authorized = Future<T> Function<T>(Future<T> Function(String accessToken) call);

/// One sync run (ADR 0038): first the outbox in batches of up to 200, oldest first, then pull
/// until there is nothing more. Only one run at a time; a request while one runs joins it.
/// A run that dies half-way (no network, app killed) leaves the outbox and the cursor as they
/// were, so the next run resends and the server answers resends from its idempotency log.
class SyncEngine {
  SyncEngine({
    required this.store,
    required this.transport,
    required this.authorized,
    this.telemetry,
  });

  final SyncStore store;
  final SyncTransport transport;
  final Authorized authorized;

  /// Content-free counters of how runs end (MARA Stage 9); null in most tests.
  final Telemetry? telemetry;

  Future<SyncOutcome>? _running;

  Future<SyncOutcome> sync() => _running ??= _counted().whenComplete(() => _running = null);

  Future<SyncOutcome> _counted() async {
    final t = telemetry;
    final oldest = t == null ? null : await store.oldestPending();
    if (t != null) await t.max(TelemetryCounter.outboxMax, await store.pendingCount());
    final outcome = await _run();
    if (t != null && oldest != null && outcome == SyncOutcome.failed) {
      await t.max(TelemetryCounter.outboxStuckMinutes, DateTime.now().difference(oldest).inMinutes);
    }
    await t?.count(switch (outcome) {
      SyncOutcome.done => TelemetryCounter.syncDone,
      SyncOutcome.offline => TelemetryCounter.syncOffline,
      SyncOutcome.failed => TelemetryCounter.syncFailed,
      SyncOutcome.readOnly => TelemetryCounter.syncReadOnly,
    });
    return outcome;
  }

  Future<SyncOutcome> _run() async {
    var readOnly = false;
    try {
      while (true) {
        final batch = await store.pending();
        if (batch.isEmpty) break;
        final List<MutationResultDto> results;
        try {
          results = await authorized((token) => transport.push(token, batch));
        } on ApiProblem catch (problem) {
          if (!problem.readOnly) rethrow;
          // Nothing was applied: keep the outbox, still fetch what the office changed.
          readOnly = true;
          break;
        }
        await store.applyPushResults(results);
        await _countResults(results);
      }
      while (true) {
        final cursor = await store.cursor();
        final page = await authorized((token) => transport.pull(token, cursor));
        await store.applyPull(page);
        if (!page.hasMore) break;
      }
      if (readOnly) return SyncOutcome.readOnly;
      await store.db.putSetting(SyncStore.lastSyncKey, DateTime.now().toUtc().toIso8601String());
      return SyncOutcome.done;
    } on ApiProblem catch (problem) {
      return problem.isNetwork ? SyncOutcome.offline : SyncOutcome.failed;
    }
  }

  Future<void> _countResults(List<MutationResultDto> results) async {
    final t = telemetry;
    if (t == null) return;
    for (final (status, counter) in const [
      ('APPLIED', TelemetryCounter.pushApplied),
      ('CONFLICT', TelemetryCounter.pushConflict),
      ('REJECTED', TelemetryCounter.pushRejected),
    ]) {
      final n = results.where((r) => r.status == status).length;
      if (n > 0) await t.count(counter, n);
    }
  }
}
