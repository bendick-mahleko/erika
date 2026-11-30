package de.erika.creator

import de.erika.invoicecore.InvoiceParser
import de.erika.support.ApiIntegrationTest
import de.erika.support.CreatorSupport
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * MARA Release 1.1 (M-IV-08): Abschlagsrechnungen (type 326) and a Schlussrechnung that deducts
 * them (§ 14 Abs. 5 UStG): BG-3, BT-113 and a note with their amounts and VAT; each partial
 * invoice is deducted once, only for the same customer.
 */
class PartialInvoicesIT : ApiIntegrationTest() {
    private fun key() = "Idempotency-Key" to UUID.randomUUID().toString()

    private fun line(
        name: String,
        price: String,
    ) = listOf(mapOf("name" to name, "quantity" to "1", "unitCode" to "LS", "netPrice" to price, "vatRate" to "STANDARD_19"))

    @Test
    fun `two partial invoices, then the final invoice deducts their gross amounts`() {
        val client = client()
        accounts.enrolled("partial", client)
        val c = CreatorSupport(client, port)
        c.completeSeller()
        val customer =
            client
                .post("/api/v1/customers", mapOf("name" to "Bauherr Kunde AG", "countryCode" to "DE", "vatTreatment" to "DOMESTIC"), key())
                .tree
                .path("id")
                .asString()
        val other =
            client
                .post("/api/v1/customers", mapOf("name" to "Anderer Kunde", "countryCode" to "DE", "vatTreatment" to "DOMESTIC"), key())
                .tree
                .path("id")
                .asString()

        fun issue(content: Map<String, Any?>) = c.createAndIssue(content)

        val first =
            issue(c.content(lines = line("1. Abschlag Rohbau", "1000.00")) + ("customerId" to customer) + ("invoiceType" to "PARTIAL"))
        assertEquals("ISSUED", first.tree.path("state").asString(), first.toString())
        assertEquals("PARTIAL", first.tree.path("kind").asString())
        val firstFile = c.rawGet("/api/v1/documents/${first.tree.path("issued").path("documentId").asString()}/original").body()
        assertEquals("326", InvoiceParser.parse(firstFile).invoice!!.typeCode)
        val second =
            issue(c.content(lines = line("2. Abschlag Ausbau", "500.00")) + ("customerId" to customer) + ("invoiceType" to "PARTIAL"))
        val foreign = issue(c.content(lines = line("Abschlag", "100.00")) + ("customerId" to other) + ("invoiceType" to "PARTIAL"))

        val open =
            client
                .get("/api/v1/invoices/partials?customerId=$customer")
                .tree
                .path("items")
                .values()
                .toList()
        assertEquals(listOf(first, second).map { it.tree.path("id").asString() }, open.map { it.path("invoiceId").asString() })
        assertEquals("1190.00", BigDecimal(open[0].path("gross").asString()).setScale(2).toPlainString())

        // A final invoice without deductions can't be issued.
        val incomplete =
            c.createDraft(c.content(lines = line("Gesamtleistung", "2000.00")) + ("customerId" to customer) + ("invoiceType" to "FINAL"))
        assertTrue(
            incomplete.tree
                .path("problems")
                .values()
                .any { it.path("field").asString() == "deductedInvoiceIds" },
            incomplete.toString(),
        )

        // The final invoice: 2,000.00 net + 380.00 VAT = 2,380.00, minus 1,190.00 + 595.00 = 595.00 due.
        val finalContent =
            c.content(lines = line("Gesamtleistung Neubau", "2000.00")) +
                ("customerId" to customer) +
                ("invoiceType" to "FINAL") +
                ("deductedInvoiceIds" to listOf(first, second).map { it.tree.path("id").asString() })
        val final = issue(finalContent)
        assertEquals("ISSUED", final.tree.path("state").asString(), final.toString())
        assertEquals("FINAL", final.tree.path("kind").asString())
        val parsed =
            InvoiceParser
                .parse(
                    c.rawGet("/api/v1/documents/${final.tree.path("issued").path("documentId").asString()}/original").body(),
                ).invoice!!
        assertEquals("380", parsed.typeCode)
        assertEquals(0, BigDecimal("1785.00").compareTo(parsed.totals.paidAmount), "BT-113: both partial invoices' gross")
        assertEquals(0, BigDecimal("595.00").compareTo(parsed.totals.amountDue), "BT-115")
        assertEquals(
            first.tree
                .path("issued")
                .path("number")
                .asString(),
            parsed.precedingInvoices.first().number,
        )
        val note = parsed.notes.single { it.text.startsWith("Abzüglich Abschlagsrechnungen") }.text
        assertTrue(
            second.tree
                .path("issued")
                .path("number")
                .asString() in note && "190,00" in note,
            note,
        )
        assertTrue(
            client
                .get("/api/v1/invoices/partials?customerId=$customer")
                .tree
                .path("items")
                .isEmpty,
            "both deducted",
        )

        // Deducted again, or another customer's partial invoice: refused when issuing.
        val again = issue(finalContent)
        assertEquals("DRAFT", again.tree.path("state").asString())
        assertTrue(
            again.tree
                .path("issueError")
                .values()
                .any { it.path("ruleId").asString() == "ERIKA-DEDUCTION-USED" },
            again.toString(),
        )
        val wrongCustomer =
            issue(
                c.content(lines = line("Gesamt", "300.00")) + ("customerId" to customer) + ("invoiceType" to "FINAL") +
                    ("deductedInvoiceIds" to listOf(foreign.tree.path("id").asString())),
            )
        assertTrue(
            wrongCustomer.tree.path("issueError").values().any {
                it.path("ruleId").asString() == "ERIKA-DEDUCTION-OTHER-CUSTOMER"
            },
            wrongCustomer.toString(),
        )
    }
}
