package de.erika.workorders

import de.erika.platform.audit.AuditableEvent
import de.erika.platform.jobs.JobContext
import de.erika.platform.jobs.JobHandler
import de.erika.platform.jobs.JobQueue
import de.erika.platform.runtime.RuntimeInstance
import de.erika.platform.tenancy.TenantContext
import de.erika.platform.web.ErikaException
import de.erika.platform.web.Etags
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Profile
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

/** How often a service job recurs (M-OF-07). */
enum class ServiceInterval(
    val months: Long,
) {
    MONTHLY(1),
    QUARTERLY(3),
    HALF_YEARLY(6),
    YEARLY(12),
}

/** A recurring service job: the template of the work orders it creates. */
data class RecurringWorkOrder(
    val id: UUID,
    val name: String,
    val customerId: UUID,
    val siteId: UUID?,
    val title: String,
    val description: String?,
    val checklistTemplateId: UUID?,
    val assigneeIds: List<UUID>,
    val interval: ServiceInterval,
    val nextDue: LocalDate,
    val leadDays: Int,
    val active: Boolean,
    val lastDue: LocalDate? = null,
    val lastWorkOrderId: UUID? = null,
    val createdBy: UUID? = null,
    val version: Int = 0,
) {
    /** The day the worker creates the next work order. */
    val nextCreation: LocalDate get() = nextDue.minusDays(leadDays.toLong())
}

data class RecurringWorkOrderChanged(
    override val workspaceId: UUID,
    override val actorId: UUID?,
    val recurringId: UUID,
    val change: String,
) : AuditableEvent {
    override val action = "workorders.recurring.$change"
    override val details get() = mapOf("recurringId" to recurringId.toString())
}

@Repository
internal class RecurringWorkOrderRepository(
    private val jdbc: JdbcClient,
) {
    fun list(): List<RecurringWorkOrder> =
        jdbc
            .sql("SELECT * FROM recurring_work_order WHERE workspace_id = current_workspace_id() ORDER BY active DESC, next_due, name")
            .query(::map)
            .list()

    fun find(id: UUID): RecurringWorkOrder? =
        jdbc
            .sql("SELECT * FROM recurring_work_order WHERE id = :id AND workspace_id = current_workspace_id()")
            .param("id", id)
            .query(::map)
            .optional()
            .orElse(null)

    /** Active jobs whose work order is due to be created on or before [day], locked for the run. */
    fun dueForUpdate(day: LocalDate): List<RecurringWorkOrder> =
        jdbc
            .sql(
                """
                SELECT * FROM recurring_work_order
                 WHERE workspace_id = current_workspace_id() AND active AND next_due - lead_days <= :day
                 ORDER BY next_due FOR UPDATE SKIP LOCKED
                """.trimIndent(),
            ).param("day", day)
            .query(::map)
            .list()

    fun insert(
        workspaceId: UUID,
        r: RecurringWorkOrder,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO recurring_work_order (id, workspace_id, name, customer_id, site_id, title, description,
                    checklist_template_id, assignee_ids, interval, next_due, lead_days, active, created_by)
                VALUES (:id, :ws, :name, :customer, :site, :title, :description, :template, :assignees, :interval, :next, :lead,
                    :active, :by)
                """.trimIndent(),
            ).param("id", r.id)
            .param("ws", workspaceId)
            .params(fields(r))
            .param("by", r.createdBy)
            .update()
    }

    fun update(
        r: RecurringWorkOrder,
        expectedVersion: Int,
    ): Boolean =
        jdbc
            .sql(
                """
                UPDATE recurring_work_order SET name = :name, customer_id = :customer, site_id = :site, title = :title,
                    description = :description, checklist_template_id = :template, assignee_ids = :assignees,
                    interval = :interval, next_due = :next, lead_days = :lead, active = :active,
                    version = version + 1, updated_at = now()
                 WHERE id = :id AND workspace_id = current_workspace_id() AND version = :expected
                """.trimIndent(),
            ).param("id", r.id)
            .params(fields(r))
            .param("expected", expectedVersion)
            .update() == 1

    fun recordRun(
        id: UUID,
        due: LocalDate,
        next: LocalDate,
        workOrderId: UUID,
    ) {
        jdbc
            .sql(
                """
                UPDATE recurring_work_order SET last_due = :due, next_due = :next, last_work_order_id = :order, updated_at = now()
                 WHERE id = :id AND workspace_id = current_workspace_id()
                """.trimIndent(),
            ).param("due", due)
            .param("next", next)
            .param("order", workOrderId)
            .param("id", id)
            .update()
    }

    fun pause(id: UUID) {
        jdbc
            .sql(
                "UPDATE recurring_work_order SET active = false, updated_at = now() WHERE id = :id AND workspace_id = current_workspace_id()",
            ).param("id", id)
            .update()
    }

    fun delete(id: UUID): Boolean =
        jdbc
            .sql("DELETE FROM recurring_work_order WHERE id = :id AND workspace_id = current_workspace_id()")
            .param("id", id)
            .update() == 1

    private fun fields(r: RecurringWorkOrder): Map<String, Any?> =
        mapOf(
            "name" to r.name,
            "customer" to r.customerId,
            "site" to r.siteId,
            "title" to r.title,
            "description" to r.description,
            "template" to r.checklistTemplateId,
            "assignees" to r.assigneeIds.toTypedArray(),
            "interval" to r.interval.name,
            "next" to r.nextDue,
            "lead" to r.leadDays,
            "active" to r.active,
        )

    private fun map(
        rs: ResultSet,
        @Suppress("UNUSED_PARAMETER") row: Int,
    ) = RecurringWorkOrder(
        id = rs.getObject("id", UUID::class.java),
        name = rs.getString("name"),
        customerId = rs.getObject("customer_id", UUID::class.java),
        siteId = rs.getObject("site_id", UUID::class.java),
        title = rs.getString("title"),
        description = rs.getString("description"),
        checklistTemplateId = rs.getObject("checklist_template_id", UUID::class.java),
        assigneeIds = (rs.getArray("assignee_ids").array as Array<*>).map { it as UUID },
        interval = ServiceInterval.valueOf(rs.getString("interval")),
        nextDue = rs.getObject("next_due", LocalDate::class.java),
        leadDays = rs.getInt("lead_days"),
        active = rs.getBoolean("active"),
        lastDue = rs.getObject("last_due", LocalDate::class.java),
        lastWorkOrderId = rs.getObject("last_work_order_id", UUID::class.java),
        createdBy = rs.getObject("created_by", UUID::class.java),
        version = rs.getInt("version"),
    )
}

/**
 * Recurring service jobs (M-OF-07): each creates its work order `leadDays` before the due date,
 * unplanned (the office plans it in the calendar), with the checklist and people of the template.
 */
@Service
class RecurringWorkOrders internal constructor(
    private val repo: RecurringWorkOrderRepository,
    private val orders: WorkOrders,
    private val events: ApplicationEventPublisher,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Transactional(propagation = Propagation.MANDATORY)
    fun list(): List<RecurringWorkOrder> = repo.list()

    @Transactional(propagation = Propagation.MANDATORY)
    fun find(id: UUID): RecurringWorkOrder = repo.find(id) ?: throw notFound()

    @Transactional(propagation = Propagation.MANDATORY)
    fun create(
        workspaceId: UUID,
        actorId: UUID,
        r: RecurringWorkOrder,
    ): UUID {
        orders.validate(r.asChange())
        repo.insert(workspaceId, r.copy(createdBy = actorId))
        events.publishEvent(RecurringWorkOrderChanged(workspaceId, actorId, r.id, "created"))
        return r.id
    }

    @Transactional(propagation = Propagation.MANDATORY)
    fun update(
        workspaceId: UUID,
        actorId: UUID,
        r: RecurringWorkOrder,
        expectedVersion: Int,
    ): RecurringWorkOrder {
        repo.find(r.id) ?: throw notFound()
        orders.validate(r.asChange())
        if (!repo.update(r, expectedVersion)) throw Etags.conflict()
        events.publishEvent(RecurringWorkOrderChanged(workspaceId, actorId, r.id, if (r.active) "changed" else "paused"))
        return repo.find(r.id)!!
    }

    @Transactional(propagation = Propagation.MANDATORY)
    fun delete(
        workspaceId: UUID,
        actorId: UUID,
        id: UUID,
    ) {
        if (!repo.delete(id)) throw notFound()
        events.publishEvent(RecurringWorkOrderChanged(workspaceId, actorId, id, "deleted"))
    }

    /**
     * Creates the work orders due to be created on or before [today] in the current workspace
     * (catching up missed runs, at most [MAX_CATCH_UP] per job). A job whose customer, site or
     * people no longer fit is paused instead, so the office sees it. Returns the work orders created.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    fun runDue(
        workspaceId: UUID,
        today: LocalDate,
    ): List<UUID> =
        repo.dueForUpdate(today).flatMap { job ->
            var due = job.nextDue
            val created = mutableListOf<UUID>()
            while (!due.minusDays(job.leadDays.toLong()).isAfter(today) && created.size < MAX_CATCH_UP) {
                val id = UUID.randomUUID()
                val change = job.asChange(due)
                try {
                    orders.validate(change)
                } catch (e: ErikaException) {
                    log.warn("Recurring service job {} paused: {}", job.id, e.code)
                    repo.pause(job.id)
                    events.publishEvent(RecurringWorkOrderChanged(workspaceId, null, job.id, "paused"))
                    return@flatMap created
                }
                orders.create(workspaceId, job.createdBy ?: SYSTEM, id, change)
                val next = due.plusMonths(job.interval.months)
                repo.recordRun(job.id, due, next, id)
                events.publishEvent(RecurringWorkOrderChanged(workspaceId, null, job.id, "work_order_created"))
                created += id
                due = next
            }
            created
        }

    private fun RecurringWorkOrder.asChange(due: LocalDate? = null) =
        WorkOrderChange(
            customerId = customerId,
            siteId = siteId,
            title = title,
            description =
                listOfNotNull(
                    description?.takeIf { it.isNotBlank() },
                    due?.let { "Fällig am ${DATE.format(it)} ($name)" },
                ).joinToString("\n\n").ifBlank { null },
            plannedFrom = null,
            plannedTo = null,
            assigneeIds = assigneeIds,
            checklistTemplateId = checklistTemplateId,
            status = null,
        )

    private fun notFound() = WorkOrderErrors.notFound("RECURRING_WORK_ORDER")

    private companion object {
        const val MAX_CATCH_UP = 12
        val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")

        /** Actor of work orders made for a job without a creator (the creator left). */
        val SYSTEM: UUID = UUID(0, 0)
    }
}

/** Worker: creates the due work orders in every workspace (daily, idempotent). */
@Component
internal class RecurringWorkOrdersJobHandler(
    private val jdbc: JdbcClient,
    private val tenant: TenantContext,
    private val recurring: RecurringWorkOrders,
    private val clock: Clock = Clock.system(ZoneId.of("Europe/Berlin")),
) : JobHandler<RecurringWorkOrdersJobHandler.Payload> {
    private val log = LoggerFactory.getLogger(javaClass)

    data class Payload(
        val day: LocalDate? = null,
    )

    override val type = TYPE
    override val payloadType = Payload::class.java

    override fun handle(
        payload: Payload,
        context: JobContext,
    ) {
        val today = payload.day ?: LocalDate.now(clock)
        val workspaces = jdbc.sql("SELECT * FROM all_workspace_ids()").query { rs, _ -> rs.getObject(1, UUID::class.java) }.list()
        var count = 0
        workspaces.forEach { ws ->
            tenant.enterWorkspace(ws)
            count += recurring.runDue(ws, today).size
        }
        if (count > 0) log.info("Recurring service jobs: {} work orders created for {}", count, today)
    }

    companion object {
        const val TYPE = "workorders.recurring-work-orders"
    }
}

@Component
@Profile(RuntimeInstance.PROFILE_WORKER)
internal class RecurringWorkOrdersScheduler(
    private val jobs: JobQueue,
) {
    @Scheduled(cron = "\${erika.workorders.recurring-cron:0 45 5 * * *}", zone = "Europe/Berlin")
    @Transactional
    fun daily() {
        jobs.enqueue(RecurringWorkOrdersJobHandler.TYPE, RecurringWorkOrdersJobHandler.Payload(), maxAttempts = 3)
    }
}
