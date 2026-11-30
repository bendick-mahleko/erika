package de.erika.workorders

import de.erika.platform.jobs.JobQueue
import de.erika.support.ApiIntegrationTest
import de.erika.support.TestClient
import de.erika.support.TestDatabase
import de.erika.support.WorkerContext
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * MARA Release 1.1 (M-OF-07): recurring service jobs create their work orders ahead of the due
 * date, unplanned, with checklist and people; a missed day is caught up, a due date never twice;
 * a job that no longer fits is paused.
 */
class RecurringWorkOrdersIT : ApiIntegrationTest() {
    @Autowired lateinit var jobs: JobQueue

    @Autowired lateinit var tx: TransactionTemplate

    private val today = LocalDate.now(ZoneId.of("Europe/Berlin"))

    private fun key() = "Idempotency-Key" to UUID.randomUUID().toString()

    private fun run(day: LocalDate) {
        tx.execute { jobs.enqueue(RecurringWorkOrdersJobHandler.TYPE, RecurringWorkOrdersJobHandler.Payload(day), maxAttempts = 1) }
        WorkerContext.drain()
    }

    private fun ordersTitled(
        client: TestClient,
        title: String,
    ) = client
        .get("/api/v1/work-orders?limit=500")
        .tree
        .path("items")
        .values()
        .filter { it.path("title").asString() == title }

    private fun customer(client: TestClient) =
        client
            .post("/api/v1/customers", mapOf("name" to "Familie Brandt", "countryCode" to "DE", "vatTreatment" to "DOMESTIC"), key())
            .tree
            .path("id")
            .asString()

    @Test
    fun `a yearly maintenance creates its work order three weeks ahead, once, and catches up missed days`() {
        val owner = client()
        val user = accounts.enrolled("recurring-wo", owner)
        val customer = customer(owner)
        val template =
            owner
                .post(
                    "/api/v1/checklist-templates",
                    mapOf(
                        "name" to "Wartung",
                        "items" to listOf(mapOf("key" to "abgas", "label" to "Abgas", "kind" to "YES_NO", "required" to true)),
                    ),
                    key(),
                ).tree
                .path("id")
                .asString()
        val due = today.plusDays(30)
        val body =
            mapOf(
                "name" to "Jährliche Heizungswartung",
                "customerId" to customer,
                "title" to "Wartung Gasheizung",
                "description" to "Brenner reinigen, Abgas messen.",
                "checklistTemplateId" to template,
                "assigneeIds" to listOf(user.userId.toString()),
                "interval" to "YEARLY",
                "nextDue" to due.toString(),
                "leadDays" to 21,
            )
        assertEquals(400, owner.post("/api/v1/recurring-work-orders", body + ("customerId" to UUID.randomUUID().toString()), key()).status)
        val created = owner.post("/api/v1/recurring-work-orders", body, key())
        assertEquals(201, created.status, created.toString())
        val id = created.tree.path("id").asString()
        assertEquals(due.minusDays(21).toString(), created.tree.path("nextCreation").asString())

        // Too early: nothing.
        run(today)
        assertTrue(ordersTitled(owner, "Wartung Gasheizung").isEmpty())

        // Nine days later the work order exists: unplanned, with checklist, person and due date.
        run(today.plusDays(9))
        val order = ordersTitled(owner, "Wartung Gasheizung").single()
        assertTrue(order.path("plannedFrom").isMissingNode || order.path("plannedFrom").isNull)
        assertEquals(template, order.path("checklistTemplateId").asString())
        assertEquals(listOf(user.userId.toString()), order.path("assigneeIds").values().map { it.asString() })
        assertTrue(order.path("description").asString().contains("Fällig am"), order.toString())
        val after = owner.get("/api/v1/recurring-work-orders/$id").tree
        assertEquals(due.plusYears(1).toString(), after.path("nextDue").asString())
        assertEquals(order.path("id").asString(), after.path("lastWorkOrderId").asString())

        // The same day again, and the next day: no second work order.
        run(today.plusDays(9))
        run(today.plusDays(10))
        assertEquals(1, ordersTitled(owner, "Wartung Gasheizung").size)
        assertTrue("workorders.recurring.work_order_created" in audit(user.workspaceId))
    }

    @Test
    fun `missed months are caught up, a paused job creates nothing, a job whose customer is gone pauses itself`() {
        val owner = client()
        val user = accounts.enrolled("recurring-wo2", owner)
        val customer = customer(owner)
        val body =
            mapOf(
                "name" to "Monatliche Kontrolle",
                "customerId" to customer,
                "title" to "Kontrolle Druckerhöhung",
                "assigneeIds" to emptyList<String>(),
                "interval" to "MONTHLY",
                "nextDue" to today.minusMonths(2).toString(),
                "leadDays" to 0,
            )
        val id =
            owner
                .post("/api/v1/recurring-work-orders", body, key())
                .tree
                .path("id")
                .asString()
        run(today)
        assertEquals(3, ordersTitled(owner, "Kontrolle Druckerhöhung").size, "two missed months and this one")

        val etag = owner.get("/api/v1/recurring-work-orders/$id").header("ETag")!!
        val paused =
            owner.put(
                "/api/v1/recurring-work-orders/$id",
                body + ("active" to false) + ("nextDue" to today.toString()),
                "If-Match" to etag,
            )
        assertEquals(200, paused.status, paused.toString())
        run(today.plusMonths(2))
        assertEquals(3, ordersTitled(owner, "Kontrolle Druckerhöhung").size)

        // Customer gone (archived and the site rules no longer fit): the job pauses instead of failing every day.
        val etag2 = owner.get("/api/v1/recurring-work-orders/$id").header("ETag")!!
        owner.put("/api/v1/recurring-work-orders/$id", body + ("active" to true) + ("nextDue" to today.toString()), "If-Match" to etag2)
        TestDatabase.update("UPDATE recurring_work_order SET customer_id = gen_random_uuid() WHERE id = ?::uuid", id)
        run(today)
        assertEquals(
            false,
            owner
                .get("/api/v1/recurring-work-orders/$id")
                .tree
                .path("active")
                .asBoolean(),
        )
        assertTrue("workorders.recurring.paused" in audit(user.workspaceId))

        val (_, advisor) = accounts.invited(owner, "ADVISOR", "recurring-advisor")
        assertEquals(200, advisor.get("/api/v1/recurring-work-orders").status)
        assertEquals(403, advisor.post("/api/v1/recurring-work-orders", body, key()).status)
        assertEquals(204, owner.send("DELETE", "/api/v1/recurring-work-orders/$id", null).status)
        assertEquals(404, owner.get("/api/v1/recurring-work-orders/$id").status)
    }

    private fun audit(workspaceId: UUID): List<String> =
        TestDatabase.strings("SELECT action FROM audit_log WHERE workspace_id = ?", workspaceId)
}
