"use client";

import { useState } from "react";
import { useFormatter, useTranslations } from "next-intl";
import { browserApi, problemCode } from "@/lib/api/browser";
import { useErrorText } from "@/lib/useErrorText";
import { ErrorAlert } from "@/components/forms";

/**
 * MARA Release 1.1: the user's read-only calendar feed of their work orders (iCal), for Outlook,
 * Google or Apple calendars. The URL is the access, so it is shown once, right after it is made.
 */
export function CalendarFeedSection({
  initial,
}: {
  initial: { active: boolean; createdAt?: string; lastUsedAt?: string } | null;
}) {
  const t = useTranslations("CalendarFeed");
  const te = useErrorText();
  const format = useFormatter();
  const [active, setActive] = useState(initial?.active ?? false);
  const [url, setUrl] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  async function renew() {
    if (active && !window.confirm(t("renewConfirm"))) return;
    setBusy(true);
    setError(null);
    try {
      const { data, error: problem } = await browserApi.PUT("/calendar-feed");
      if (data) {
        setUrl(data.url);
        setActive(true);
      } else {
        setError(te(problemCode(problem)));
      }
    } catch {
      setError(te("generic"));
    } finally {
      setBusy(false);
    }
  }

  async function remove() {
    setBusy(true);
    setError(null);
    try {
      const { response } = await browserApi.DELETE("/calendar-feed");
      if (response.ok) {
        setActive(false);
        setUrl(null);
      } else {
        setError(te("generic"));
      }
    } catch {
      setError(te("generic"));
    } finally {
      setBusy(false);
    }
  }

  return (
    <section aria-labelledby="calendar-feed-title" className="space-y-3 border-t border-slate-200 pt-4">
      <h2 id="calendar-feed-title" className="text-lg font-semibold">
        {t("title")}
      </h2>
      <p className="max-w-3xl text-slate-700">{t("intro")}</p>
      <ErrorAlert message={error} />
      {url && (
        <div className="space-y-1 rounded border border-slate-300 bg-slate-50 p-3" data-testid="calendar-feed-url">
          <p className="text-sm">{t("urlHint")}</p>
          <input
            readOnly
            value={url}
            aria-label={t("url")}
            className="w-full rounded border px-2 py-1 font-mono text-sm"
            onFocus={(e) => e.target.select()}
          />
        </div>
      )}
      {active && !url && initial?.lastUsedAt && (
        <p className="text-sm text-slate-700">
          {t("lastUsed", {
            date: format.dateTime(new Date(initial.lastUsedAt), { dateStyle: "medium", timeStyle: "short" }),
          })}
        </p>
      )}
      <div className="flex flex-wrap gap-3">
        <button
          type="button"
          disabled={busy}
          onClick={renew}
          className="rounded border border-brand-700 px-3 py-1 text-brand-700 disabled:opacity-60"
        >
          {active ? t("renew") : t("create")}
        </button>
        {active && (
          <button
            type="button"
            disabled={busy}
            onClick={remove}
            className="rounded border px-3 py-1 disabled:opacity-60"
          >
            {t("delete")}
          </button>
        )}
      </div>
    </section>
  );
}
