import { expect, test } from "@playwright/test";
import { apiCall, expectAccessible, signedInAccount } from "./support";

/**
 * MARA Stage 11 (M-NF-11): every page of the MARA office area passes axe (WCAG 2.1 A and AA),
 * on desktop and mobile, with data on it. The manual keyboard and screen-reader pass is in
 * docs/mara/go-live.md.
 */
test.describe("MARA office pages are accessible (full stack)", () => {
  test.skip(() => process.env.E2E_EXPECT_API !== "true", "API not part of this run");
  test.setTimeout(180_000);

  test("work orders, calendar, recurring jobs, articles, report, invoicing, settings, billing and the legal pages", async ({
    page,
  }) => {
    await signedInAccount(page, "e2e-mara-a11y");
    const key = () => ({ "Idempotency-Key": crypto.randomUUID() });
    const customer = (
      await apiCall(
        page,
        "POST",
        "/api/v1/customers",
        { name: "Familie Barrierefrei", countryCode: "DE", vatTreatment: "DOMESTIC" },
        key(),
      )
    ).body.id as string;
    await apiCall(
      page,
      "POST",
      "/api/v1/checklist-templates",
      { name: "Wartung", items: [{ key: "druck", label: "Druck (bar)", kind: "VALUE", required: true }] },
      key(),
    );
    await apiCall(page, "POST", "/api/v1/staff-levels", { name: "Geselle", hourlyRate: "58.00" }, key());
    const order = (
      await apiCall(
        page,
        "POST",
        "/api/v1/work-orders",
        { customerId: customer, title: "Heizung prüfen", assigneeIds: [] },
        key(),
      )
    ).body.id as string;

    await apiCall(
      page,
      "POST",
      "/api/v1/recurring-work-orders",
      {
        name: "Heizungswartung",
        customerId: customer,
        title: "Wartung",
        assigneeIds: [],
        interval: "YEARLY",
        nextDue: "2030-10-01",
      },
      key(),
    );

    const pages = [
      "/work-orders",
      "/work-orders/calendar",
      "/work-orders/recurring",
      "/articles",
      "/work-orders/new",
      `/work-orders/${order}`,
      "/work-orders/invoicing",
      "/settings/staff",
      "/settings/checklists",
      "/settings/devices",
      "/settings/report-invoicing",
      "/settings/billing",
      "/invoices/overdue",
      "/mara/betriebsrat",
      "/mara/mitarbeiterinformation",
    ];
    for (const path of pages) {
      await page.goto(path);
      await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
      await test.step(path, () => expectAccessible(page));
    }
  });
});
