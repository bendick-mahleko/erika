"use client";

import { useState, type FormEvent } from "react";
import { useRouter } from "next/navigation";
import { useTranslations } from "next-intl";
import { problemCode } from "@/lib/api/browser";
import { useErrorText } from "@/lib/useErrorText";
import { ErrorAlert, SubmitButton } from "@/components/forms";

type Result = {
  created: number;
  updated: number;
  archived: number;
  pricesUpdated: number;
  skipped: number;
  problems: { line: number; reason: string }[];
};

/** MARA Release 1.1 (M-OF-06): a wholesaler's DATANORM 4/5 file into the articles. */
export function DatanormImport() {
  const t = useTranslations("Datanorm");
  const te = useErrorText();
  const router = useRouter();
  const [file, setFile] = useState<File | null>(null);
  const [markup, setMarkup] = useState("25");
  const [encoding, setEncoding] = useState("CP850");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [result, setResult] = useState<Result | null>(null);

  async function submit(e: FormEvent) {
    e.preventDefault();
    if (!file) return;
    setBusy(true);
    setError(null);
    setResult(null);
    try {
      // multipart/form-data: openapi-fetch doesn't build it, so a plain fetch with the CSRF header.
      const form = new FormData();
      form.append("markupPercent", markup.trim().replace(",", "."));
      form.append("encoding", encoding);
      form.append("file", file);
      const token = document.cookie
        .split("; ")
        .find((c) => c.startsWith("XSRF-TOKEN="))
        ?.slice("XSRF-TOKEN=".length);
      const response = await fetch("/api/v1/articles/datanorm", {
        method: "POST",
        body: form,
        credentials: "same-origin",
        headers: token ? { "X-XSRF-TOKEN": decodeURIComponent(token) } : {},
      });
      const body = await response.json().catch(() => null);
      if (response.ok) {
        setResult(body as Result);
        router.refresh();
      } else {
        setError(te(problemCode(body)));
      }
    } catch {
      setError(te("generic"));
    } finally {
      setBusy(false);
    }
  }

  return (
    <section aria-labelledby="datanorm-title" className="space-y-3 border-t border-slate-200 pt-6">
      <h2 id="datanorm-title" className="text-xl font-semibold">
        {t("title")}
      </h2>
      <p className="max-w-3xl text-slate-700">{t("intro")}</p>
      <ErrorAlert message={error} />
      <form method="post" onSubmit={submit} className="flex flex-wrap items-end gap-4">
        <div className="space-y-1">
          <label htmlFor="datanorm-file" className="block font-medium">
            {t("file")}
          </label>
          <input id="datanorm-file" type="file" required onChange={(e) => setFile(e.target.files?.[0] ?? null)} />
        </div>
        <div className="space-y-1">
          <label htmlFor="datanorm-markup" className="block font-medium">
            {t("markup")}
          </label>
          <input
            id="datanorm-markup"
            inputMode="decimal"
            value={markup}
            onChange={(e) => setMarkup(e.target.value)}
            className="w-24 rounded border px-2 py-1"
          />
        </div>
        <div className="space-y-1">
          <label htmlFor="datanorm-encoding" className="block font-medium">
            {t("encoding")}
          </label>
          <select
            id="datanorm-encoding"
            value={encoding}
            onChange={(e) => setEncoding(e.target.value)}
            className="rounded border px-2 py-1"
          >
            <option value="CP850">{t("encodings.CP850")}</option>
            <option value="ISO_8859_1">{t("encodings.ISO_8859_1")}</option>
            <option value="UTF_8">{t("encodings.UTF_8")}</option>
          </select>
        </div>
        <SubmitButton busy={busy}>{t("import")}</SubmitButton>
      </form>
      {result && (
        <div role="status" className="space-y-1 text-green-900" data-testid="datanorm-result">
          <p>
            {t("result", {
              created: result.created,
              updated: result.updated,
              pricesUpdated: result.pricesUpdated,
              archived: result.archived,
              skipped: result.skipped,
            })}
          </p>
          {result.problems.length > 0 && (
            <ul className="list-disc pl-6 text-sm text-amber-900">
              {result.problems.map((p) => (
                <li key={p.line}>{t("problem", { line: p.line })}</li>
              ))}
            </ul>
          )}
        </div>
      )}
    </section>
  );
}
