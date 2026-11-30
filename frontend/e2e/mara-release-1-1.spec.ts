import { expect, test } from "@playwright/test";
import { apiCall, signedInAccount } from "./support";

/**
 * MARA Stage 12 (Release 1.1) in the browser, against the full stack: a recurring service job
 * (M-OF-07), the personal calendar feed (iCal) and the DATANORM article import (M-OF-06).
 */
test.describe("MARA Release 1.1 (full stack)", () => {
  test.skip(() => process.env.E2E_EXPECT_API !== "true", "API not part of this run");
  test.setTimeout(180_000);

  test("recurring job, calendar feed and DATANORM import", async ({ page }) => {
    await signedInAccount(page, "e2e-mara-11");
    await apiCall(
      page,
      "POST",
      "/api/v1/customers",
      { name: "Familie Wartung", countryCode: "DE", vatTreatment: "DOMESTIC" },
      { "Idempotency-Key": crypto.randomUUID() },
    );

    // M-OF-07: a yearly boiler service, created 14 days before it is due.
    await page.goto("/work-orders/recurring");
    await page.getByTestId("new-recurring").click();
    await page.getByRole("textbox", { name: "Bezeichnung", exact: true }).fill("Heizungswartung jährlich");
    await page.getByRole("combobox", { name: "Kunde", exact: true }).selectOption({ label: "Familie Wartung" });
    await page.getByLabel("Titel des Auftrags").fill("Heizungswartung");
    await page.getByLabel("Nächste Fälligkeit").fill("2030-10-15");
    await page.getByRole("button", { name: "Speichern" }).click();
    const table = page.getByTestId("recurring-work-orders");
    await expect(table).toContainText("Heizungswartung jährlich");
    await expect(table).toContainText("jährlich");

    // The calendar feed: the URL is shown once and serves text/calendar without a session.
    await page.goto("/work-orders/calendar");
    await page.getByRole("button", { name: "Kalender-Adresse erstellen" }).click();
    const url = await page.getByTestId("calendar-feed-url").getByRole("textbox").inputValue();
    expect(url).toMatch(/\/api\/v1\/public\/calendar\/[A-Za-z0-9_-]{43}$/);
    const ics = await page.request.fetch(new URL(url).pathname, { headers: { cookie: "" } });
    expect(ics.status()).toBe(200);
    expect(ics.headers()["content-type"]).toContain("text/calendar");
    expect(await ics.text()).toContain("BEGIN:VCALENDAR");

    // M-OF-06: a DATANORM file with two articles, 25 % markup.
    await page.goto("/articles");
    const datanorm = [
      "V;050;Großhandel Test;",
      "A;N;KR15;00;Kupferrohr 15 mm;hart, Stange 5 m;1;2;m;43900;R12;210;",
      "A;N;DI12;00;Flachdichtung 1/2 Zoll;;2;0;Stck;125;;300;",
      "",
    ].join("\r\n");
    await page.getByLabel("DATANORM-Datei").setInputFiles({
      name: "datanorm.001",
      mimeType: "application/octet-stream",
      buffer: Buffer.from(datanorm, "latin1"),
    });
    await page.getByLabel("Zeichenkodierung").selectOption("ISO_8859_1");
    await page.getByRole("button", { name: "Importieren" }).click();
    await expect(page.getByTestId("datanorm-result")).toContainText("2 neu");
    await expect(page.getByText("Kupferrohr 15 mm").first()).toBeVisible();
  });
});
