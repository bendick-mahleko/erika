package de.erika.creator

import java.math.BigDecimal
import java.math.RoundingMode
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * DATANORM 4 and 5 article files from wholesalers (MARA Release 1.1, M-OF-06), in the usual
 * semicolon-separated form. Read:
 * - `A` records (articles): processing flag (N new, A changed, L deleted), article number, two
 *   short texts, price flag (1 list price, 2 net price), price unit (0 = per 1, 1 = per 10,
 *   2 = per 100, 3 = per 1000), unit of quantity, price in cents, discount group, main group;
 * - `P` records (price updates): `P;A` followed by groups of article number, price flag, price in
 *   cents and four discount fields.
 * Other records (header `V`, texts `T`, `B`, product groups `R`/`S`, …) are skipped.
 */
object Datanorm {
    sealed interface Record {
        val line: Int
    }

    data class ArticleRecord(
        override val line: Int,
        val operation: Char,
        val number: String,
        val name: String,
        val netPrice: Boolean,
        /** Price per one unit of quantity, already divided by the price unit. */
        val price: BigDecimal?,
        val unitCode: String,
        val discountGroup: String?,
    ) : Record

    data class PriceRecord(
        override val line: Int,
        val number: String,
        val netPrice: Boolean,
        val price: BigDecimal,
    ) : Record

    data class Problem(
        val line: Int,
        val reason: String,
    )

    data class Parsed(
        val records: List<Record>,
        val problems: List<Problem>,
        val charset: Charset,
    )

    /** Cp850 is the classic DATANORM charset; a file that is valid UTF-8 is read as UTF-8. */
    fun parse(
        bytes: ByteArray,
        charset: Charset? = null,
    ): Parsed {
        val cs = charset ?: (if (isUtf8(bytes)) Charsets.UTF_8 else Charset.forName("IBM850"))
        val records = mutableListOf<Record>()
        val problems = mutableListOf<Problem>()
        String(bytes, cs).removePrefix("\uFEFF").lineSequence().forEachIndexed { index, raw ->
            val n = index + 1
            val line = raw.trimEnd('\r')
            if (line.isBlank()) return@forEachIndexed
            val f = line.split(';')
            when (f[0].trim()) {
                "A" -> {
                    article(n, f)?.let(records::add) ?: problems.add(Problem(n, "invalid A record"))
                }

                "P" -> {
                    val prices = prices(n, f)
                    if (prices == null) problems.add(Problem(n, "invalid P record")) else records.addAll(prices)
                }

                else -> {
                    Unit
                }
            }
        }
        return Parsed(records, problems, cs)
    }

    private fun article(
        line: Int,
        f: List<String>,
    ): ArticleRecord? {
        if (f.size < 10) return null
        val operation =
            f[1]
                .trim()
                .uppercase()
                .firstOrNull()
                ?.takeIf { it in "NAL" } ?: return null
        val number = f[2].trim().takeIf { it.isNotEmpty() && it.length <= 50 } ?: return null
        val name =
            listOf(f[4], f[5])
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString(" ")
                .take(200)
        if (operation != 'L' && name.isEmpty()) return null
        val cents = f[9].trim().takeIf { it.isNotEmpty() }?.let { it.toLongOrNull() ?: return null }
        val unit = PRICE_UNITS[f[7].trim().ifEmpty { "0" }] ?: return null
        return ArticleRecord(
            line = line,
            operation = operation,
            number = number,
            name = name,
            netPrice = f[6].trim() == "2",
            price = cents?.let { perUnit(it, unit) },
            unitCode = unitCode(f[8]),
            discountGroup = f.getOrNull(10)?.trim()?.ifEmpty { null },
        )
    }

    private fun prices(
        line: Int,
        f: List<String>,
    ): List<PriceRecord>? {
        if (f.size < 5 || f[1].trim().uppercase() != "A") return null
        val out = mutableListOf<PriceRecord>()
        var i = 2
        while (i + 2 < f.size) {
            val number = f[i].trim()
            if (number.isEmpty()) break
            val cents = f[i + 2].trim().toLongOrNull() ?: return null
            out += PriceRecord(line, number, f[i + 1].trim() == "2", perUnit(cents, 1))
            i += GROUP
        }
        return out.takeIf { it.isNotEmpty() }
    }

    private fun perUnit(
        cents: Long,
        unit: Int,
    ): BigDecimal = BigDecimal.valueOf(cents, 2).divide(BigDecimal(unit), 4, RoundingMode.HALF_UP)

    /** DATANORM units of quantity to UN/ECE Recommendation 20 codes; unknown ones count as pieces. */
    fun unitCode(raw: String): String =
        when (raw.trim().lowercase().removeSuffix(".")) {
            "m", "mtr", "lfm", "lfdm" -> "MTR"
            "m2", "m²", "qm" -> "MTK"
            "m3", "m³", "cbm" -> "MTQ"
            "kg" -> "KGM"
            "g", "gr" -> "GRM"
            "t", "to" -> "TNE"
            "l", "ltr", "liter" -> "LTR"
            "h", "std" -> "HUR"
            "paar", "pa" -> "PR"
            "satz", "set" -> "SET"
            "pak", "pck", "paket", "pac" -> "PK"
            "rol", "rolle", "rl" -> "RO"
            else -> "C62"
        }

    private fun isUtf8(bytes: ByteArray): Boolean =
        try {
            Charsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
            true
        } catch (e: CharacterCodingException) {
            false
        }

    private val PRICE_UNITS = mapOf("0" to 1, "1" to 10, "2" to 100, "3" to 1000)

    /** Fields per article in a `P` record: number, price flag, price, discount flag, three discounts. */
    private const val GROUP = 7
}
