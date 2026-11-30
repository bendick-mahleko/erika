package de.erika.creator

import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.nio.charset.Charset
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** DATANORM 4/5 records as wholesalers deliver them (MARA Release 1.1, M-OF-06). */
class DatanormTest {
    private val cp850 = Charset.forName("IBM850")

    @Test
    fun `articles with price unit, unit of quantity and umlauts in Cp850`() {
        val file =
            listOf(
                "V;050;Großhandel Muster GmbH;Preisliste 2027;EUR",
                "A;N;KR15;00;Kupferrohr 15 mm;hart, Stange 5 m;1;2;m;43900;R12;210;",
                "A;N;DI12;00;Flachdichtung 1/2\";;2;0;Stck;125;;300;",
                "A;A;FL10;00;Fliesenkleber;Sack 25 kg;1;0;Sack;1999;;400;",
                "A;L;ALT1;00;;;1;0;Stck;;;;",
                "T;N;KR15;1;Langtext wird übersprungen",
                "P;A;KR15;1;45000;0;;;;DI12;2;130;0;;;",
                "A;N;;00;Ohne Nummer;;1;0;Stck;100;;;",
                "Ä kaputt",
            ).joinToString("\r\n").toByteArray(cp850)
        val parsed = Datanorm.parse(file)
        assertEquals(cp850, parsed.charset, "not UTF-8: read as Cp850")
        val articles = parsed.records.filterIsInstance<Datanorm.ArticleRecord>()
        assertEquals(listOf("KR15", "DI12", "FL10", "ALT1"), articles.map { it.number })
        val copper = articles[0]
        assertEquals("Kupferrohr 15 mm hart, Stange 5 m", copper.name)
        assertEquals(BigDecimal("4.3900"), copper.price, "439.00 per 100 m")
        assertEquals("MTR", copper.unitCode)
        assertEquals(false, copper.netPrice)
        assertEquals("R12", copper.discountGroup)
        assertEquals("Flachdichtung 1/2\"", articles[1].name)
        assertEquals(true, articles[1].netPrice)
        assertEquals("C62", articles[1].unitCode)
        assertEquals('A', articles[2].operation)
        assertEquals('L', articles[3].operation)
        val prices = parsed.records.filterIsInstance<Datanorm.PriceRecord>()
        assertEquals(listOf("KR15" to BigDecimal("450.0000"), "DI12" to BigDecimal("1.3000")), prices.map { it.number to it.price })
        assertEquals(listOf(8), parsed.problems.map { it.line }, "the A record without a number")
    }

    @Test
    fun `a UTF-8 file is read as UTF-8, units map to UN ECE codes`() {
        val parsed = Datanorm.parse("A;N;X1;00;Rohrschelle für Kühlleitung;;1;0;Stk;250;;;".toByteArray(Charsets.UTF_8))
        assertEquals(Charsets.UTF_8, parsed.charset)
        assertEquals("Rohrschelle für Kühlleitung", (parsed.records.single() as Datanorm.ArticleRecord).name)
        assertEquals(
            listOf("MTK", "KGM", "LTR", "HUR", "PK", "RO", "C62"),
            listOf("m²", "kg", "Ltr", "Std", "Pak", "Rolle", "Karton").map(Datanorm::unitCode),
        )
        assertTrue(Datanorm.parse("nichts\r\n".toByteArray()).records.isEmpty())
    }

    @Test
    fun `a byte order mark before the first record is ignored`() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val parsed = Datanorm.parse(bom + "A;N;X1;00;Schelle;;1;0;Stk;250;;;".toByteArray(Charsets.UTF_8))
        assertEquals("X1", (parsed.records.single() as Datanorm.ArticleRecord).number)
        assertTrue(parsed.problems.isEmpty())
    }
}
