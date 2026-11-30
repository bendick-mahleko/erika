package de.erika.workorders

import de.erika.creator.CustomerDirectory
import de.erika.identity.MemberRemoved
import de.erika.platform.audit.AuditableEvent
import de.erika.platform.mail.MailProperties
import de.erika.platform.tenancy.TenantContext
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.event.EventListener
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.UUID

data class CalendarFeedState(
    val createdAt: OffsetDateTime,
    val lastUsedAt: OffsetDateTime?,
)

data class CalendarFeedChanged(
    override val workspaceId: UUID,
    override val actorId: UUID,
    val change: String,
) : AuditableEvent {
    override val action = "workorders.calendar_feed.$change"
}

@Repository
internal class CalendarFeedRepository(
    private val jdbc: JdbcClient,
) {
    fun find(userId: UUID): CalendarFeedState? =
        jdbc
            .sql("SELECT created_at, last_used_at FROM calendar_feed WHERE user_id = :u AND workspace_id = current_workspace_id()")
            .param("u", userId)
            .query { rs, _ ->
                CalendarFeedState(
                    rs.getObject("created_at", OffsetDateTime::class.java),
                    rs.getObject("last_used_at", OffsetDateTime::class.java),
                )
            }.optional()
            .orElse(null)

    fun replace(
        workspaceId: UUID,
        userId: UUID,
        hash: ByteArray,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO calendar_feed (workspace_id, user_id, token_hash) VALUES (:ws, :u, :h)
                ON CONFLICT (workspace_id, user_id) DO UPDATE SET token_hash = EXCLUDED.token_hash, created_at = now(), last_used_at = NULL
                """.trimIndent(),
            ).param("ws", workspaceId)
            .param("u", userId)
            .param("h", hash)
            .update()
    }

    fun delete(userId: UUID): Boolean =
        jdbc
            .sql("DELETE FROM calendar_feed WHERE user_id = :u AND workspace_id = current_workspace_id()")
            .param("u", userId)
            .update() == 1

    /** The feed's owner, before a workspace is known (SECURITY DEFINER, V23). */
    fun owner(hash: ByteArray): Pair<UUID, UUID>? =
        jdbc
            .sql("SELECT workspace_id, user_id FROM calendar_feed_owner(:h)")
            .param("h", hash)
            .query { rs, _ -> rs.getObject("workspace_id", UUID::class.java) to rs.getObject("user_id", UUID::class.java) }
            .optional()
            .orElse(null)

    fun touch(userId: UUID) {
        jdbc
            .sql("UPDATE calendar_feed SET last_used_at = now() WHERE user_id = :u AND workspace_id = current_workspace_id()")
            .param("u", userId)
            .update()
    }
}

/**
 * Read-only iCal feeds of each user's work orders (MARA Release 1.1, interfaces list). The URL's
 * token is the access, so only its SHA-256 is stored and a new one replaces the old. The feed has
 * titles, times and addresses only: no prices, notes or report content.
 */
@Service
class CalendarFeeds internal constructor(
    private val repo: CalendarFeedRepository,
    private val orders: WorkOrderRepository,
    private val sites: SiteRepository,
    private val customers: CustomerDirectory,
    private val tenant: TenantContext,
    private val tx: TransactionTemplate,
    private val mail: MailProperties,
    private val events: ApplicationEventPublisher,
) {
    private val random = SecureRandom()

    @Transactional(propagation = Propagation.MANDATORY)
    fun state(userId: UUID): CalendarFeedState? = repo.find(userId)

    /** A new feed URL for [userId]; the old one stops working. */
    @Transactional(propagation = Propagation.MANDATORY)
    fun renew(
        workspaceId: UUID,
        userId: UUID,
    ): String {
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
        repo.replace(workspaceId, userId, hash(token))
        events.publishEvent(CalendarFeedChanged(workspaceId, userId, "renewed"))
        return "${mail.webBaseUrl}/api/v1/public/calendar/$token"
    }

    @Transactional(propagation = Propagation.MANDATORY)
    fun delete(
        workspaceId: UUID,
        userId: UUID,
    ) {
        if (repo.delete(userId)) events.publishEvent(CalendarFeedChanged(workspaceId, userId, "deleted"))
    }

    /** Someone who leaves the workspace loses the feed with it, in the same transaction. */
    @EventListener
    fun on(event: MemberRemoved) = delete(event.workspaceId, event.memberUserId)

    /** The feed for [token] as iCal text, or null for an unknown one. Runs its own transaction. */
    fun ics(token: String): String? =
        tx.execute {
            val (workspaceId, userId) = repo.owner(hash(token)) ?: return@execute null
            tenant.enterWorkspace(workspaceId)
            repo.touch(userId)
            val now = OffsetDateTime.now(ZoneOffset.UTC)
            val list =
                orders
                    .list(WorkOrderFilter(from = now.minusDays(30), to = now.plusDays(180), assigneeId = userId, limit = 500))
                    .filter { it.status != WorkOrderStatus.CANCELLED && it.plannedFrom != null }
            val siteById = sites.findAll(list.mapNotNull { it.siteId }).associateBy { it.id }
            val customerById = customers.findAll(list.map { it.customerId })
            Ics.calendar(
                list.map { o ->
                    val site = o.siteId?.let(siteById::get)
                    val customer = customerById[o.customerId]
                    val address =
                        if (site != null) {
                            listOfNotNull(site.street, listOfNotNull(site.postalCode, site.city).joinToString(" ").ifBlank { null })
                        } else {
                            listOfNotNull(
                                customer?.street,
                                listOfNotNull(customer?.postalCode, customer?.city).joinToString(" ").ifBlank { null },
                            )
                        }
                    Ics.Event(
                        uid = "${o.id}@erika",
                        start = o.plannedFrom!!.toInstant(),
                        end = (o.plannedTo ?: o.plannedFrom.plusHours(1)).toInstant(),
                        summary = o.title,
                        location = address.joinToString(", ").ifBlank { null },
                        description = customer?.name?.let { "Kunde: $it" },
                        updated = (o.updatedAt ?: now).toInstant(),
                    )
                },
            )
        }

    private fun hash(token: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.US_ASCII))
}

/** Minimal RFC 5545 writer: UTC times, escaped text, lines folded at 75 octets, CRLF. */
internal object Ics {
    data class Event(
        val uid: String,
        val start: Instant,
        val end: Instant,
        val summary: String,
        val location: String?,
        val description: String?,
        val updated: Instant,
    )

    private val UTC: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)

    fun calendar(events: List<Event>): String {
        val lines =
            mutableListOf(
                "BEGIN:VCALENDAR",
                "VERSION:2.0",
                "PRODID:-//ERIKA//MARA Auftraege//DE",
                "CALSCALE:GREGORIAN",
                "X-WR-CALNAME:MARA Aufträge",
            )
        val stamp = UTC.format(Instant.now())
        for (e in events) {
            lines += "BEGIN:VEVENT"
            lines += "UID:${e.uid}"
            lines += "DTSTAMP:$stamp"
            lines += "LAST-MODIFIED:${UTC.format(e.updated)}"
            lines += "DTSTART:${UTC.format(e.start)}"
            lines += "DTEND:${UTC.format(e.end)}"
            lines += "SUMMARY:${text(e.summary)}"
            e.location?.let { lines += "LOCATION:${text(it)}" }
            e.description?.let { lines += "DESCRIPTION:${text(it)}" }
            lines += "END:VEVENT"
        }
        lines += "END:VCALENDAR"
        return lines.joinToString("") { fold(it) + "\r\n" }
    }

    fun text(value: String): String =
        value
            .replace("\\", "\\\\")
            .replace(";", "\\;")
            .replace(",", "\\,")
            .replace("\r\n", "\\n")
            .replace("\n", "\\n")

    /** Folds a content line into chunks of at most 75 octets, without splitting a UTF-8 character. */
    fun fold(line: String): String {
        val out = StringBuilder()
        var octets = 0
        var first = true
        for (ch in line.codePoints().toArray()) {
            val s = String(Character.toChars(ch))
            val size = s.toByteArray(Charsets.UTF_8).size
            if (octets + size > (if (first) 75 else 74)) {
                out.append("\r\n ")
                octets = 0
                first = false
            }
            out.append(s)
            octets += size
        }
        return out.toString()
    }
}
