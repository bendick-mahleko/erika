"use client";

import { useState, type FormEvent } from "react";
import { useFormatter, useTranslations } from "next-intl";
import {
  browserApi,
  idempotencyKey,
  problemCode,
  type RecurringWorkOrder,
  type RecurringWorkOrderInput,
} from "@/lib/api/browser";
import { useErrorText } from "@/lib/useErrorText";
import { ErrorAlert, SubmitButton } from "@/components/forms";

type Option = { id: string; name: string };
const INTERVALS = ["MONTHLY", "QUARTERLY", "HALF_YEARLY", "YEARLY"] as const;

function emptyInput(): RecurringWorkOrderInput {
  return {
    name: "",
    customerId: "",
    title: "",
    assigneeIds: [],
    interval: "YEARLY",
    nextDue: new Date().toISOString().slice(0, 10),
    leadDays: 14,
    active: true,
  };
}

/** M-OF-07: list, create, change, pause and delete recurring service jobs. */
export function RecurringWorkOrdersManager({
  initial,
  customers,
  templates,
  staff,
  canEdit,
}: {
  initial: RecurringWorkOrder[];
  customers: Option[];
  templates: Option[];
  staff: Option[];
  canEdit: boolean;
}) {
  const t = useTranslations("RecurringWorkOrders");
  const te = useErrorText();
  const format = useFormatter();
  const [items, setItems] = useState(initial);
  const [editing, setEditing] = useState<RecurringWorkOrder | "new" | null>(null);
  const [form, setForm] = useState<RecurringWorkOrderInput>(emptyInput());
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [status, setStatus] = useState("");

  const date = (d?: string) => (d ? format.dateTime(new Date(`${d}T00:00:00`), { dateStyle: "medium" }) : "");
  const customerName = (id: string) => customers.find((c) => c.id === id)?.name ?? "";

  function edit(r: RecurringWorkOrder | "new") {
    setEditing(r);
    setError(null);
    setForm(
      r === "new"
        ? emptyInput()
        : {
            name: r.name,
            customerId: r.customerId,
            siteId: r.siteId,
            title: r.title,
            description: r.description,
            checklistTemplateId: r.checklistTemplateId,
            assigneeIds: r.assigneeIds,
            interval: r.interval,
            nextDue: r.nextDue,
            leadDays: r.leadDays,
            active: r.active,
          },
    );
  }

  async function save(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    setStatus("");
    const body = {
      ...form,
      description: form.description?.trim() || undefined,
      checklistTemplateId: form.checklistTemplateId || undefined,
    };
    try {
      const { data, error: problem } =
        editing === "new"
          ? await browserApi.POST("/recurring-work-orders", {
              params: { header: { "Idempotency-Key": idempotencyKey() } },
              body,
            })
          : await browserApi.PUT("/recurring-work-orders/{recurringWorkOrderId}", {
              params: {
                path: { recurringWorkOrderId: (editing as RecurringWorkOrder).id },
                header: { "If-Match": `"${(editing as RecurringWorkOrder).version}"` },
              },
              body,
            });
      if (data) {
        setItems((list) => [data, ...list.filter((x) => x.id !== data.id)]);
        setEditing(null);
        setStatus(t("saved", { name: data.name }));
      } else {
        setError(te(problemCode(problem)));
      }
    } catch {
      setError(te("generic"));
    } finally {
      setBusy(false);
    }
  }

  async function remove(r: RecurringWorkOrder) {
    if (!window.confirm(t("deleteConfirm", { name: r.name }))) return;
    setBusy(true);
    try {
      const { response } = await browserApi.DELETE("/recurring-work-orders/{recurringWorkOrderId}", {
        params: { path: { recurringWorkOrderId: r.id } },
      });
      if (response.ok) {
        setItems((list) => list.filter((x) => x.id !== r.id));
        setStatus(t("deleted", { name: r.name }));
      } else {
        setError(te("generic"));
      }
    } finally {
      setBusy(false);
    }
  }

  const input = "w-full rounded border px-2 py-1";
  return (
    <div className="space-y-4">
      <ErrorAlert message={error} />
      <p role="status" className="text-green-800">
        {status}
      </p>
      {canEdit && editing === null && (
        <button
          type="button"
          onClick={() => edit("new")}
          className="rounded bg-brand-700 px-4 py-2 font-medium text-white"
          data-testid="new-recurring"
        >
          {t("new")}
        </button>
      )}
      {editing !== null && (
        <form
          method="post"
          onSubmit={save}
          className="grid max-w-3xl gap-3 rounded border border-slate-200 p-4 sm:grid-cols-2"
        >
          <label className="space-y-1 sm:col-span-2">
            <span className="block font-medium">{t("name")}</span>
            <input
              required
              maxLength={200}
              value={form.name}
              onChange={(e) => setForm({ ...form, name: e.target.value })}
              className={input}
            />
          </label>
          <label className="space-y-1">
            <span className="block font-medium">{t("customer")}</span>
            <select
              required
              value={form.customerId}
              onChange={(e) => setForm({ ...form, customerId: e.target.value })}
              className={input}
            >
              <option value="">{t("choose")}</option>
              {customers.map((c) => (
                <option key={c.id} value={c.id}>
                  {c.name}
                </option>
              ))}
            </select>
          </label>
          <label className="space-y-1">
            <span className="block font-medium">{t("workTitle")}</span>
            <input
              required
              maxLength={200}
              value={form.title}
              onChange={(e) => setForm({ ...form, title: e.target.value })}
              className={input}
            />
          </label>
          <label className="space-y-1 sm:col-span-2">
            <span className="block font-medium">{t("description")}</span>
            <textarea
              maxLength={4000}
              value={form.description ?? ""}
              onChange={(e) => setForm({ ...form, description: e.target.value })}
              className={input}
            />
          </label>
          <label className="space-y-1">
            <span className="block font-medium">{t("interval")}</span>
            <select
              value={form.interval}
              onChange={(e) => setForm({ ...form, interval: e.target.value as RecurringWorkOrderInput["interval"] })}
              className={input}
            >
              {INTERVALS.map((i) => (
                <option key={i} value={i}>
                  {t(`intervals.${i}`)}
                </option>
              ))}
            </select>
          </label>
          <label className="space-y-1">
            <span className="block font-medium">{t("nextDue")}</span>
            <input
              type="date"
              required
              value={form.nextDue}
              onChange={(e) => setForm({ ...form, nextDue: e.target.value })}
              className={input}
            />
          </label>
          <label className="space-y-1">
            <span className="block font-medium">{t("leadDays")}</span>
            <input
              type="number"
              min={0}
              max={90}
              value={form.leadDays ?? 14}
              onChange={(e) => setForm({ ...form, leadDays: Number(e.target.value) })}
              className={input}
            />
          </label>
          <label className="space-y-1">
            <span className="block font-medium">{t("checklist")}</span>
            <select
              value={form.checklistTemplateId ?? ""}
              onChange={(e) => setForm({ ...form, checklistTemplateId: e.target.value || undefined })}
              className={input}
            >
              <option value="">{t("noChecklist")}</option>
              {templates.map((c) => (
                <option key={c.id} value={c.id}>
                  {c.name}
                </option>
              ))}
            </select>
          </label>
          <fieldset className="space-y-1 sm:col-span-2">
            <legend className="font-medium">{t("assignees")}</legend>
            {staff.map((s) => (
              <label key={s.id} className="mr-4 inline-flex items-center gap-2">
                <input
                  type="checkbox"
                  checked={form.assigneeIds.includes(s.id)}
                  onChange={(e) =>
                    setForm({
                      ...form,
                      assigneeIds: e.target.checked
                        ? [...form.assigneeIds, s.id]
                        : form.assigneeIds.filter((x) => x !== s.id),
                    })
                  }
                />
                {s.name}
              </label>
            ))}
          </fieldset>
          <label className="flex items-center gap-2">
            <input
              type="checkbox"
              checked={form.active ?? true}
              onChange={(e) => setForm({ ...form, active: e.target.checked })}
            />
            {t("active")}
          </label>
          <div className="flex gap-3 sm:col-span-2">
            <SubmitButton busy={busy}>{t("save")}</SubmitButton>
            <button type="button" onClick={() => setEditing(null)} className="rounded border px-4 py-2">
              {t("cancel")}
            </button>
          </div>
        </form>
      )}
      {items.length === 0 ? (
        <p className="text-slate-700">{t("empty")}</p>
      ) : (
        <div className="overflow-x-auto">
          <table className="w-full min-w-[44rem] text-left text-sm" data-testid="recurring-work-orders">
            <thead className="border-b border-slate-300">
              <tr>
                <th scope="col" className="py-2 pr-3">
                  {t("name")}
                </th>
                <th scope="col" className="py-2 pr-3">
                  {t("customer")}
                </th>
                <th scope="col" className="py-2 pr-3">
                  {t("interval")}
                </th>
                <th scope="col" className="py-2 pr-3">
                  {t("nextDue")}
                </th>
                <th scope="col" className="py-2 pr-3">
                  {t("nextCreation")}
                </th>
                <th scope="col" className="py-2">
                  <span className="sr-only">{t("actions")}</span>
                </th>
              </tr>
            </thead>
            <tbody>
              {items.map((r) => (
                <tr key={r.id} className="border-b border-slate-100">
                  <td className="py-2 pr-3">
                    {r.name}
                    {!r.active && <span className="ml-2 text-amber-800">{t("paused")}</span>}
                  </td>
                  <td className="py-2 pr-3">{customerName(r.customerId)}</td>
                  <td className="py-2 pr-3">{t(`intervals.${r.interval}`)}</td>
                  <td className="py-2 pr-3">{date(r.nextDue)}</td>
                  <td className="py-2 pr-3">{r.active ? date(r.nextCreation) : "–"}</td>
                  <td className="space-x-3 py-2">
                    {canEdit && (
                      <>
                        <button type="button" onClick={() => edit(r)} className="text-brand-700 underline">
                          {t("edit")}
                        </button>
                        <button
                          type="button"
                          disabled={busy}
                          onClick={() => remove(r)}
                          className="text-red-700 underline"
                        >
                          {t("delete")}
                        </button>
                      </>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}
