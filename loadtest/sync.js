// Sync load test (MARA Stage 11): every virtual user is one phone, as the app behaves while open
// (ADR 0038): a full first sync, then a pull every 30 seconds and, every few minutes, a change
// pushed (work notes on an assigned work order). Data from sync-seed.sql; see README.md.
//
// Target at launch: 54 firms × ~5 phones = 270; default 80 × 5 = 400 phones for headroom.
import http from "k6/http";
import { check, sleep } from "k6";
import { Counter, Trend } from "k6/metrics";

const API = __ENV.LT_API_URL || "http://host.docker.internal:8080";
const FIRMS = Number(__ENV.LT_FIRMS || 80);
const DEVICES = Number(__ENV.LT_DEVICES || 5);
const PHONES = FIRMS * DEVICES;
const PUSH_EVERY = Number(__ENV.LT_PUSH_EVERY || 10); // iterations of ~30 s

const firstSync = new Trend("mara_first_sync", true);
const pullTime = new Trend("mara_pull", true);
const pushTime = new Trend("mara_push", true);
const pushed = new Counter("mara_mutations_applied");
const conflicts = new Counter("mara_mutations_conflict");

export const options = {
  scenarios: {
    phones: {
      executor: "constant-vus",
      vus: PHONES,
      duration: __ENV.LT_DURATION || "15m",
      gracefulStop: "30s",
    },
  },
  thresholds: {
    // The field-test target is 99.5 % successful syncs; requests are held to the same.
    http_req_failed: ["rate<0.005"],
    mara_pull: ["p(95)<1000"],
    mara_push: ["p(95)<1000"],
    mara_first_sync: ["p(95)<10000"],
  },
};

const phone = {};

function headers(token) {
  return { headers: { Authorization: `Bearer ${token}`, "X-App-Version": "0.2.0", "Content-Type": "application/json" } };
}

function pull(state) {
  let hasMore = true;
  while (hasMore) {
    const url = `${API}/api/v1/mobile/sync/pull?protocolVersion=1${state.cursor ? `&cursor=${state.cursor}` : ""}`;
    const r = http.get(url, Object.assign(headers(state.token), { tags: { name: "pull" } }));
    pullTime.add(r.timings.duration);
    if (!check(r, { "pull 200": (x) => x.status === 200 })) return false;
    const page = r.json();
    for (const rec of page.records) {
      if (rec.entity === "work_order") state.orders[rec.id] = rec;
    }
    state.cursor = page.nextCursor;
    hasMore = page.hasMore;
  }
  return true;
}

export default function () {
  const vu = __VU - 1;
  if (!phone.token) {
    const firm = 1 + Math.floor(vu / DEVICES);
    const device = 1 + (vu % DEVICES);
    phone.token = `ltsync_${firm}_${device}_`.padEnd(43, "x"); // the format of a real token
    phone.cursor = "";
    phone.orders = {};
    phone.iteration = 0;
    // Spread the first syncs over the first minute, as phones are unlocked through the morning.
    sleep(Math.random() * 60);
    const start = Date.now();
    if (pull(phone)) firstSync.add(Date.now() - start);
  }
  phone.iteration += 1;
  if (phone.iteration % PUSH_EVERY === 0) {
    const ids = Object.keys(phone.orders);
    if (ids.length > 0) {
      const rec = phone.orders[ids[Math.floor(Math.random() * ids.length)]];
      const mutation = {
        mutationId: crypto.randomUUID(),
        entity: "work_order",
        entityId: rec.id,
        op: "UPDATE",
        values: { workNotes: `Notiz ${new Date().toISOString()} (${phone.token})` },
        baseVersions: { workNotes: (rec.fieldVersions && rec.fieldVersions.workNotes) || 0 },
      };
      const r = http.post(
        `${API}/api/v1/mobile/sync/push`,
        JSON.stringify({ protocolVersion: 1, mutations: [mutation] }),
        Object.assign(headers(phone.token), { tags: { name: "push" } }),
      );
      pushTime.add(r.timings.duration);
      if (check(r, { "push 200": (x) => x.status === 200 })) {
        const result = r.json().results[0];
        if (result.status === "APPLIED") pushed.add(1);
        else if (result.status === "CONFLICT") conflicts.add(1);
        if (result.record) phone.orders[rec.id] = result.record;
      }
    }
  }
  pull(phone);
  sleep(25 + Math.random() * 10);
}
