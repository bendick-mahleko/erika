package de.erika.creator

import de.erika.platform.audit.AuditableEvent
import de.erika.platform.web.ErikaException
import de.erika.sync.ChangeFeed
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.math.RoundingMode
import java.nio.charset.Charset
import java.util.UUID

data class DatanormResult(
    val created: Int,
    val updated: Int,
    val archived: Int,
    val pricesUpdated: Int,
    val skipped: Int,
    val problems: List<Datanorm.Problem>,
)

/** A DATANORM file was imported (counts only). */
data class ArticlesImported(
    override val workspaceId: UUID,
    override val actorId: UUID,
    val created: Int,
    val updated: Int,
    val archived: Int,
) : AuditableEvent {
    override val action = "creator.articles.imported"
    override val details get() = mapOf("created" to "$created", "updated" to "$updated", "archived" to "$archived")
}

/**
 * Imports a wholesaler's DATANORM file into the articles (MARA Release 1.1, M-OF-06). Articles
 * are matched by article number. The file's price becomes the purchase price; the selling price
 * (net) is the purchase price plus [markupPercent]. New articles get 19 % VAT; for existing ones
 * VAT, description and the archived flag the office set stay, except that a delete record (`L`)
 * archives the article. Phones get the changes with their next sync (one change-feed batch).
 */
@Service
class DatanormImport internal constructor(
    private val jdbc: JdbcClient,
    private val feed: ChangeFeed,
    private val events: ApplicationEventPublisher,
) {
    @Transactional(propagation = Propagation.MANDATORY)
    fun import(
        workspaceId: UUID,
        actorId: UUID,
        bytes: ByteArray,
        markupPercent: BigDecimal,
        charset: Charset? = null,
    ): DatanormResult {
        if (markupPercent < BigDecimal.ZERO || markupPercent > BigDecimal(1000)) {
            throw ErikaException("MARKUP_INVALID", HttpStatus.BAD_REQUEST, "The markup must be between 0 and 1000 %.")
        }
        val parsed = Datanorm.parse(bytes, charset)
        if (parsed.records.isEmpty()) {
            throw ErikaException("DATANORM_EMPTY", HttpStatus.BAD_REQUEST, "The file has no DATANORM article or price records.")
        }
        val factor = BigDecimal.ONE + markupPercent.movePointLeft(2)
        var created = 0
        var updated = 0
        var archived = 0
        var prices = 0
        var skipped = 0
        val changed = mutableSetOf<UUID>()
        for (r in parsed.records) {
            when (r) {
                is Datanorm.ArticleRecord -> {
                    if (r.operation == 'L') {
                        archive(r.number)?.let {
                            changed += it
                            archived++
                        } ?: skipped++
                    } else {
                        val price = r.price
                        if (price == null) {
                            skipped++
                            continue
                        }
                        val (id, inserted) = upsert(workspaceId, r, price, sell(price, factor))
                        changed += id
                        if (inserted) created++ else updated++
                    }
                }

                is Datanorm.PriceRecord -> {
                    price(r.number, r.price, sell(r.price, factor))?.let {
                        changed += it
                        prices++
                    } ?: skipped++
                }
            }
        }
        if (changed.isNotEmpty()) feed.changedAll(ArticleSyncEntity.NAME, changed)
        events.publishEvent(ArticlesImported(workspaceId, actorId, created, updated + prices, archived))
        return DatanormResult(created, updated, archived, prices, skipped, parsed.problems.take(MAX_PROBLEMS))
    }

    private fun sell(
        purchase: BigDecimal,
        factor: BigDecimal,
    ): BigDecimal = purchase.multiply(factor).setScale(2, RoundingMode.HALF_UP)

    private fun upsert(
        workspaceId: UUID,
        r: Datanorm.ArticleRecord,
        purchase: BigDecimal,
        net: BigDecimal,
    ): Pair<UUID, Boolean> =
        jdbc
            .sql(
                """
                INSERT INTO article (id, workspace_id, article_number, name, unit_code, net_price, purchase_price, vat_rate)
                VALUES (:id, :ws, :number, :name, :unit, :net, :purchase, 'STANDARD_19')
                ON CONFLICT (workspace_id, article_number) DO UPDATE
                   SET name = EXCLUDED.name, unit_code = EXCLUDED.unit_code, net_price = EXCLUDED.net_price,
                       purchase_price = EXCLUDED.purchase_price, version = article.version + 1, updated_at = now()
                RETURNING id, (xmax = 0) AS inserted
                """.trimIndent(),
            ).param("id", UUID.randomUUID())
            .param("ws", workspaceId)
            .param("number", r.number)
            .param("name", r.name)
            .param("unit", r.unitCode)
            .param("net", net)
            .param("purchase", purchase)
            .query { rs, _ -> rs.getObject("id", UUID::class.java) to rs.getBoolean("inserted") }
            .single()

    private fun archive(number: String): UUID? =
        jdbc
            .sql(
                """
                UPDATE article SET archived = true, version = version + 1, updated_at = now()
                 WHERE article_number = :number AND workspace_id = current_workspace_id() AND NOT archived
                RETURNING id
                """.trimIndent(),
            ).param("number", number)
            .query(UUID::class.java)
            .optional()
            .orElse(null)

    private fun price(
        number: String,
        purchase: BigDecimal,
        net: BigDecimal,
    ): UUID? =
        jdbc
            .sql(
                """
                UPDATE article SET purchase_price = :purchase, net_price = :net, version = version + 1, updated_at = now()
                 WHERE article_number = :number AND workspace_id = current_workspace_id()
                RETURNING id
                """.trimIndent(),
            ).param("number", number)
            .param("purchase", purchase)
            .param("net", net)
            .query(UUID::class.java)
            .optional()
            .orElse(null)

    private companion object {
        const val MAX_PROBLEMS = 50
    }
}
