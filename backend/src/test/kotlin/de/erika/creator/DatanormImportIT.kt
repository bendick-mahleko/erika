package de.erika.creator

import de.erika.support.ApiIntegrationTest
import de.erika.support.MultipartFile
import de.erika.support.TestClient
import org.junit.jupiter.api.Test
import java.nio.charset.Charset
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** MARA Release 1.1 (M-OF-06): a wholesaler's DATANORM file through the API into the articles. */
class DatanormImportIT : ApiIntegrationTest() {
    private fun upload(
        client: TestClient,
        lines: List<String>,
        markup: String = "25",
    ) = client.post(
        "/api/v1/articles/datanorm",
        MultipartFile(
            "file",
            "DATANORM.001",
            "application/octet-stream",
            lines.joinToString("\r\n").toByteArray(Charset.forName("IBM850")),
            mapOf("markupPercent" to markup),
        ),
    )

    private fun article(
        client: TestClient,
        number: String,
    ) = client
        .get("/api/v1/articles?includeArchived=true&limit=200")
        .tree
        .path("items")
        .values()
        .single { it.path("articleNumber").asString() == number }

    @Test
    fun `articles are created with purchase price and markup, updated by number, archived by delete records`() {
        val owner = client()
        accounts.enrolled("datanorm", owner)
        val first =
            upload(
                owner,
                listOf(
                    "V;050;Großhandel Muster GmbH;Preisliste 2027;EUR",
                    "A;N;KR15;00;Kupferrohr 15 mm;hart;1;2;m;43900;R12;210;",
                    "A;N;DI12;00;Flachdichtung 1/2 Zoll;;2;0;Stck;125;;300;",
                    "A;N;ALT1;00;Auslaufartikel;;1;0;Stck;500;;;",
                    "A;N;;00;kaputt;;1;0;Stck;1;;;",
                ),
            )
        assertEquals(200, first.status, first.toString())
        assertEquals(3, first.tree.path("created").asInt())
        assertEquals(1, first.tree.path("problems").size())
        val copper = article(owner, "KR15")
        assertEquals("Kupferrohr 15 mm hart", copper.path("name").asString())
        assertEquals("MTR", copper.path("unitCode").asString())
        assertEquals(
            "4.39",
            java.math
                .BigDecimal(copper.path("purchasePrice").asString())
                .setScale(2)
                .toPlainString(),
        )
        assertEquals(
            "5.49",
            copper.path("netPrice").asString().let {
                java.math
                    .BigDecimal(it)
                    .setScale(2)
                    .toPlainString()
            },
            "4.39 + 25 %",
        )
        assertEquals("STANDARD_19", copper.path("vatRate").asString())

        // The next delivery: a changed price, a delete, a price record; the office's VAT choice stays.
        val second =
            upload(
                owner,
                listOf(
                    "A;A;KR15;00;Kupferrohr 15 mm;hart;1;2;m;45000;R12;210;",
                    "A;L;ALT1;00;;;1;0;Stck;;;;",
                    "P;A;DI12;2;150;0;;;",
                    "A;L;UNBEKANNT;00;;;1;0;Stck;;;;",
                ),
                markup = "20",
            )
        assertEquals(200, second.status, second.toString())
        assertEquals(1, second.tree.path("updated").asInt())
        assertEquals(1, second.tree.path("archived").asInt())
        assertEquals(1, second.tree.path("pricesUpdated").asInt())
        assertEquals(1, second.tree.path("skipped").asInt(), "the delete of an unknown article")
        assertEquals(
            "5.40",
            java.math
                .BigDecimal(article(owner, "KR15").path("netPrice").asString())
                .setScale(2)
                .toPlainString(),
            "4.50 + 20 %",
        )
        assertTrue(article(owner, "ALT1").path("archived").asBoolean())
        assertEquals(
            "1.80",
            java.math
                .BigDecimal(article(owner, "DI12").path("netPrice").asString())
                .setScale(2)
                .toPlainString(),
        )

        val empty = upload(owner, listOf("V;050;nur ein Kopf"))
        assertEquals(400, empty.status)
        assertEquals("DATANORM_EMPTY", empty.code)
        val (_, advisor) = accounts.invited(owner, "ADVISOR", "datanorm-advisor")
        assertEquals(403, upload(advisor, listOf("A;N;X;00;X;;1;0;Stck;1;;;")).status)
    }
}
