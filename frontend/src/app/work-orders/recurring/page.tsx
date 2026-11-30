import type { Metadata } from "next";
import { notFound, redirect } from "next/navigation";
import { getTranslations } from "next-intl/server";
import {
  fetchChecklistTemplates,
  fetchCustomers,
  fetchRecurringWorkOrders,
  fetchSession,
  fetchStaff,
} from "@/lib/api/client";
import { WorkOrdersNav } from "../WorkOrdersNav";
import { RecurringWorkOrdersManager } from "./RecurringWorkOrdersManager";

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("RecurringWorkOrders");
  return { title: `${t("title")} – ERIKA` };
}

export const dynamic = "force-dynamic";

/** MARA Release 1.1 (M-OF-07): recurring service jobs, e.g. the annual boiler maintenance. */
export default async function RecurringWorkOrdersPage() {
  const session = await fetchSession();
  if (session.state !== "AUTHENTICATED") redirect("/login");
  if (!session.features?.mara) notFound();
  const canEdit = session.role === "OWNER" || session.role === "MEMBER";
  const [items, customers, templates, staff] = await Promise.all([
    fetchRecurringWorkOrders(),
    fetchCustomers(),
    fetchChecklistTemplates(),
    fetchStaff(),
  ]);
  const t = await getTranslations("RecurringWorkOrders");
  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-semibold">{t("title")}</h1>
        <p className="mt-2 max-w-3xl text-slate-700">{t("intro")}</p>
      </div>
      <WorkOrdersNav current="recurring" canEdit={canEdit} />
      <RecurringWorkOrdersManager
        initial={items}
        customers={customers.map((c) => ({ id: c.id, name: c.name }))}
        templates={templates.map((c) => ({ id: c.id, name: c.name }))}
        staff={staff.map((s) => ({ id: s.userId, name: s.displayName }))}
        canEdit={canEdit}
      />
    </div>
  );
}
