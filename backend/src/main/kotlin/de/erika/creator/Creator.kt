package de.erika.creator

import de.erika.documents.DocumentStatus
import de.erika.documents.Documents
import de.erika.identity.WorkspaceProfile
import de.erika.identity.WorkspaceProfiles
import de.erika.invoicecore.model.Invoice
import de.erika.invoicecore.write.InvoiceWriter
import de.erika.invoicecore.write.OutputFormat
import de.erika.invoicecore.write.PdfLayout
import de.erika.platform.jobs.JobQueue
import de.erika.platform.web.ErikaException
import de.erika.platform.web.Etags
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** A draft with what the API shows about it. */
internal data class InvoiceDetails(
    val draft: DraftRow,
    val problems: List<Problem>,
    /** Computed amounts (EN 16931 rounding); null while the draft has no lines. */
    val preview: Invoice?,
    val issued: IssuedRow?,
    val status: DocumentStatus?,
    val original: IssuedRow?,
    val corrections: List<IssuedRow>,
    val deliveries: List<DeliveryRow>,
)

/**
 * The invoice creator (CR-01 … CR-07): drafts, issuing, credit notes and sending. Runs in the
 * request's tenant transaction. Issuing and sending happen in the worker
 * ([IssueInvoiceJobHandler], [SendInvoiceJobHandler]): the API never generates or validates
 * files (ADR 0025, Software Design §7).
 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
class Creator internal constructor(
    private val settingsRepo: InvoiceSettingsRepository,
    private val sequences: NumberSequences,
    private val drafts: DraftRepository,
    private val issuedRepo: IssuedRepository,
    private val deliveries: DeliveryRepository,
    private val profiles: WorkspaceProfiles,
    private val documents: Documents,
    private val jobs: JobQueue,
    private val events: ApplicationEventPublisher,
    private val reminders: ReminderRepository,
    private val deductions: DeductionRepository,
    private val clock: Clock = Clock.system(BERLIN),
) {
    // --- settings ---------------------------------------------------------------------

    fun settings(workspaceId: UUID): InvoiceSettings = settingsRepo.find(workspaceId)

    fun seller(workspaceId: UUID): WorkspaceProfile = profiles.of(workspaceId)

    /** Settings every invoice needs that are still missing (format-independent). */
    fun missing(
        settings: InvoiceSettings,
        seller: WorkspaceProfile,
    ): List<String> = settings.problems(seller, xrechnung = false).map { it.field.removePrefix("settings.") }

    fun nextNumber(
        workspaceId: UUID,
        settings: InvoiceSettings,
    ): String = sequences.peek(workspaceId, settings.patternFor(InvoiceKind.INVOICE), today())

    internal fun updateSettings(
        workspaceId: UUID,
        actorId: UUID,
        expectedVersion: Int,
        new: InvoiceSettings,
    ): InvoiceSettings {
        listOf("numberPattern" to new.numberPattern, "creditNotePattern" to new.creditNotePattern).forEach { (field, pattern) ->
            if (NumberPattern.parse(pattern) == null) {
                throw ErikaException(
                    "NUMBER_PATTERN_INVALID",
                    HttpStatus.BAD_REQUEST,
                    "The number pattern ($field) needs exactly one counter like {NNNN}; allowed are letters, digits, - _ / . and {YYYY} {YY} {MM}.",
                ).withProperty("field", field)
            }
        }
        val before = settingsRepo.find(workspaceId)
        val saved = settingsRepo.save(workspaceId, expectedVersion, new) ?: throw Etags.conflict()
        val changed = changedFields(before, saved)
        if (changed.isNotEmpty()) events.publishEvent(InvoiceSettingsChanged(workspaceId, actorId, changed))
        return saved
    }

    fun logo(workspaceId: UUID): Pair<ByteArray, String>? = settingsRepo.logo(workspaceId)

    /**
     * Sets (or with null removes) the logo for the ZUGFeRD PDF (CR-08). Only PNG and JPEG up to
     * [PdfLayout.MAX_LOGO_BYTES]; the type is taken from the file's bytes, not its name.
     */
    internal fun setLogo(
        workspaceId: UUID,
        actorId: UUID,
        bytes: ByteArray?,
    ) {
        val type =
            bytes?.let {
                if (it.size > PdfLayout.MAX_LOGO_BYTES) {
                    throw ErikaException("LOGO_TOO_LARGE", HttpStatus.PAYLOAD_TOO_LARGE, "The logo may be at most 512 KB.")
                }
                PdfLayout.imageType(it)
                    ?: throw ErikaException(
                        "LOGO_TYPE_UNSUPPORTED",
                        HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                        "The logo must be a PNG or JPEG image.",
                    )
            }
        settingsRepo.setLogo(workspaceId, bytes, type)
        events.publishEvent(InvoiceSettingsChanged(workspaceId, actorId, listOf(if (bytes == null) "logoRemoved" else "logo")))
    }

    private fun changedFields(
        a: InvoiceSettings,
        b: InvoiceSettings,
    ) = buildList {
        if (a.contactName != b.contactName || a.contactPhone != b.contactPhone || a.contactEmail != b.contactEmail) add("contact")
        if (a.legalRegistration != b.legalRegistration) add("legalRegistration")
        if (a.iban != b.iban || a.bic != b.bic || a.accountHolder != b.accountHolder) add("bankAccount")
        if (a.kleinunternehmer != b.kleinunternehmer) add("kleinunternehmer")
        if (a.numberPattern != b.numberPattern || a.creditNotePattern != b.creditNotePattern) add("numberPattern")
        if (a.defaultFormat != b.defaultFormat) add("defaultFormat")
        if (a.paymentTermsDays != b.paymentTermsDays) add("paymentTermsDays")
        if (a.accentColor != b.accentColor) add("accentColor")
    }

    // --- drafts -----------------------------------------------------------------------

    internal fun createDraft(
        workspaceId: UUID,
        actorId: UUID,
        content: DraftContent,
    ): UUID {
        val settings = settingsRepo.find(workspaceId)
        val id = UUID.randomUUID()
        drafts.insert(id, workspaceId, InvoiceKind.INVOICE, null, content.copy(format = content.format ?: settings.defaultFormat), actorId)
        events.publishEvent(InvoiceDraftCreated(workspaceId, actorId, id, InvoiceKind.INVOICE, null))
        return id
    }

    internal fun details(id: UUID): InvoiceDetails? {
        val draft = drafts.find(id) ?: return null
        val issued = issuedRepo.find(id)
        val settings = settingsRepo.find(draft.workspaceId)
        val seller = profiles.of(draft.workspaceId)
        val original = draft.originalInvoiceId?.let(issuedRepo::find)
        val problems =
            if (draft.state ==
                DraftState.DRAFT
            ) {
                DraftChecks.problems(draft.kind, draft.content, settings, seller)
            } else {
                emptyList()
            }
        val preview =
            if (draft.content.lines.isEmpty()) {
                null
            } else {
                InvoiceWriter.prepare(
                    InvoiceAssembler.build(
                        draft.issueKind,
                        draft.content,
                        settings,
                        seller,
                        issued?.number,
                        issued?.issueDate ?: draft.content.issueDate ?: today(),
                        original?.let { OriginalReference(it.number, it.issueDate) },
                        // M-IV-08: the preview shows what a final invoice deducts (checked again when issuing).
                        deductions =
                            if (draft.issueKind == InvoiceKind.FINAL) {
                                draft.content.deductedInvoiceIds
                                    .mapNotNull {
                                        issuedRepo.find(
                                            it,
                                        )
                                    }.filter { it.kind == InvoiceKind.PARTIAL }
                                    .map {
                                        InvoiceAssembler.Deduction(it.number, it.issueDate, it.net, it.tax, it.gross)
                                    }
                            } else {
                                emptyList()
                            },
                    ),
                    draft.content.format ?: settings.defaultFormat,
                )
            }
        return InvoiceDetails(
            draft = draft,
            problems = problems,
            preview = preview,
            issued = issued,
            status = issued?.let { documents.statuses(listOf(it.documentId))[it.documentId] },
            original = original,
            corrections = if (issued != null) issuedRepo.correctionsOf(id) else emptyList(),
            deliveries = if (issued != null) deliveries.ofInvoice(id) else emptyList(),
        )
    }

    internal fun updateDraft(
        id: UUID,
        ifMatch: String?,
        content: DraftContent,
    ): DraftRow {
        val draft = drafts.find(id) ?: throw notFound()
        val expectedVersion = Etags.required(ifMatch)
        if (draft.state != DraftState.DRAFT) throw notEditable()
        // Attachments, source and the private-customer flags aren't edited in the invoice editor.
        val kept =
            content.copy(
                format = content.format ?: draft.content.format,
                attachments = draft.content.attachments,
                source = draft.content.source,
                privateCustomer = draft.content.privateCustomer,
                propertyRelated = draft.content.propertyRelated,
            )
        return drafts.updateContent(id, expectedVersion, kept) ?: throw Etags.conflict()
    }

    internal fun deleteDraft(
        workspaceId: UUID,
        actorId: UUID,
        id: UUID,
    ) {
        val draft = drafts.find(id) ?: throw notFound()
        if (draft.state != DraftState.DRAFT || !drafts.delete(id)) throw notEditable()
        events.publishEvent(InvoiceDraftDiscarded(workspaceId, actorId, id))
    }

    internal fun list(
        state: DraftState?,
        limit: Int,
        after: Pair<java.time.OffsetDateTime, UUID>?,
    ): Pair<List<ListedInvoice>, Map<UUID, DocumentStatus>> {
        val page = drafts.list(state, limit, after)
        return page to documents.statuses(page.mapNotNull { it.issued?.documentId })
    }

    // --- issuing ----------------------------------------------------------------------

    /**
     * Freezes a complete draft and queues issuing (Flow C). Refused with 422 and the problems
     * while mandatory content is missing (CR-01). Calling it again is harmless.
     */
    internal fun requestIssue(
        workspaceId: UUID,
        actorId: UUID?,
        id: UUID,
    ) {
        val draft = drafts.find(id) ?: throw notFound()
        if (draft.state != DraftState.DRAFT) return
        val problems = DraftChecks.problems(draft.kind, draft.content, settingsRepo.find(workspaceId), profiles.of(workspaceId))
        if (problems.isNotEmpty()) throw incomplete(problems)
        if (!drafts.markIssuing(id)) return
        jobs.enqueue(
            IssueInvoiceJobHandler.TYPE,
            IssueInvoiceJobHandler.Payload(id, actorId),
            workspaceId = workspaceId,
            maxAttempts = IssueInvoiceJobHandler.MAX_ATTEMPTS,
        )
        events.publishEvent(InvoiceIssueRequested(workspaceId, actorId, id))
    }

    /** CR-06: a draft that references an issued invoice, prefilled with its content. */
    internal fun createCorrection(
        workspaceId: UUID,
        actorId: UUID,
        originalId: UUID,
        kind: InvoiceKind,
    ): UUID {
        require(kind != InvoiceKind.INVOICE)
        val original = issuedRepo.find(originalId) ?: throw notFound()
        if (original.kind == InvoiceKind.CREDIT_NOTE || original.kind == InvoiceKind.CANCELLATION) {
            throw ErikaException("CORRECTION_NOT_POSSIBLE", HttpStatus.CONFLICT, "A credit note or cancellation can't itself be corrected.")
        }
        if (kind.cancelsOriginal && documents.statuses(listOf(original.documentId))[original.documentId] == DocumentStatus.CANCELLED) {
            throw ErikaException("ALREADY_CANCELLED", HttpStatus.CONFLICT, "This invoice has already been cancelled or corrected.")
        }
        val source = drafts.find(originalId)!!.content
        val note =
            when (kind) {
                InvoiceKind.CANCELLATION -> "Stornierung der Rechnung ${original.number} vom ${original.issueDate.format(GERMAN_DATE)}."
                InvoiceKind.CREDIT_NOTE -> "Gutschrift zur Rechnung ${original.number} vom ${original.issueDate.format(GERMAN_DATE)}."
                else -> "Diese Rechnung ersetzt die Rechnung ${original.number} vom ${original.issueDate.format(GERMAN_DATE)}."
            }
        val content = source.copy(issueDate = null, dueDate = null, paymentTerms = null, note = note)
        val id = UUID.randomUUID()
        drafts.insert(id, workspaceId, kind, originalId, content, actorId)
        events.publishEvent(InvoiceDraftCreated(workspaceId, actorId, id, kind, originalId))
        return id
    }

    // --- overdue invoices and reminders (MARA M-IV-06) ------------------------------

    /** Issued invoices past their due date that aren't paid or cancelled, oldest due first. */
    internal fun overdue(): List<OverdueInvoice> {
        val today = today()
        val candidates = issuedRepo.dueBefore(today)
        val statuses = documents.statuses(candidates.map { it.documentId })
        val due = candidates.filter { isOverdue(it, statuses[it.documentId], today) }
        val sent = reminders.ofInvoices(due.map { it.id })
        return due.map {
            OverdueInvoice(
                it,
                statuses[it.documentId],
                sent[it.id].orEmpty(),
                java.time.temporal.ChronoUnit.DAYS
                    .between(it.dueDate, today),
            )
        }
    }

    /**
     * Emails a payment reminder with the invoice attached (an `invoice_delivery` with reminder
     * text): level 1 is a Zahlungserinnerung, then Mahnung; at most three. Only for overdue invoices.
     */
    internal fun remind(
        workspaceId: UUID,
        actorId: UUID,
        invoiceId: UUID,
        to: String?,
    ): UUID {
        val issued = issuedRepo.find(invoiceId) ?: throw notFound()
        val status = documents.statuses(listOf(issued.documentId))[issued.documentId]
        if (!isOverdue(issued, status, today())) {
            throw ErikaException("INVOICE_NOT_OVERDUE", HttpStatus.CONFLICT, "Only overdue invoices get a reminder.")
        }
        val level = (reminders.ofInvoices(listOf(invoiceId))[invoiceId]?.maxOfOrNull { it.level } ?: 0) + 1
        if (level > MAX_REMINDERS) throw ErikaException("REMINDERS_EXHAUSTED", HttpStatus.CONFLICT, "Three reminders were sent already.")
        val recipient =
            to?.trim()?.takeIf { it.isNotEmpty() } ?: issued.buyerEmail
                ?: throw ErikaException("RECIPIENT_REQUIRED", HttpStatus.BAD_REQUEST, "The invoice has no email address; give one.")
        val seller = profiles.of(workspaceId).name
        val due = issued.dueDate!!.format(GERMAN_DATE)
        val (subject, text) =
            if (level == 1) {
                "Zahlungserinnerung zur Rechnung ${issued.number}" to
                    "Guten Tag,\n\nsicher ist es Ihrer Aufmerksamkeit entgangen: Unsere Rechnung ${issued.number} vom " +
                    "${issued.issueDate.format(GERMAN_DATE)} über ${money(issued.gross)} war am $due fällig. Wir bitten Sie, den Betrag " +
                    "in den nächsten Tagen zu überweisen. Die Rechnung finden Sie noch einmal im Anhang.\n\n" +
                    "Sollten Sie inzwischen gezahlt haben, betrachten Sie diese Nachricht bitte als gegenstandslos.\n\nMit freundlichen Grüßen\n$seller"
            } else {
                "${level - 1}. Mahnung zur Rechnung ${issued.number}" to
                    "Guten Tag,\n\nunsere Rechnung ${issued.number} vom ${issued.issueDate.format(GERMAN_DATE)} über " +
                    "${money(issued.gross)} ist seit dem $due fällig und trotz Erinnerung noch nicht bezahlt. Bitte überweisen Sie " +
                    "den Betrag innerhalb von 7 Tagen. Die Rechnung finden Sie im Anhang.\n\nMit freundlichen Grüßen\n$seller"
            }
        val deliveryId = requestSend(workspaceId, actorId, invoiceId, recipient, subject, text)
        reminders.insert(workspaceId, invoiceId, level, recipient, deliveryId, actorId)
        events.publishEvent(InvoiceReminderSent(workspaceId, actorId, invoiceId, level))
        return deliveryId
    }

    /** Issued partial invoices of [customerId] no final invoice deducted yet (M-IV-08). */
    internal fun openPartials(customerId: UUID): List<IssuedRow> = deductions.open(customerId).mapNotNull { issuedRepo.find(it) }

    /** The highest reminder level sent for an invoice (0: none). */
    internal fun reminderLevel(invoiceId: UUID): Int = reminders.ofInvoices(listOf(invoiceId))[invoiceId]?.maxOfOrNull { it.level } ?: 0

    private fun money(v: java.math.BigDecimal) =
        java.text.NumberFormat
            .getCurrencyInstance(java.util.Locale.GERMANY)
            .format(v)

    // --- sending ----------------------------------------------------------------------

    /** CR-07: queues the email with the invoice file attached. */
    internal fun requestSend(
        workspaceId: UUID,
        actorId: UUID?,
        invoiceId: UUID,
        to: String,
        subject: String?,
        message: String?,
    ): UUID {
        val issued =
            issuedRepo.find(invoiceId)
                ?: if (drafts.find(invoiceId) != null) throw notIssued() else throw notFound()
        val recipient = to.trim()
        if (!RECIPIENT.matches(recipient)) {
            throw ErikaException("RECIPIENT_INVALID", HttpStatus.BAD_REQUEST, "The recipient is not a valid email address.")
        }
        val id = UUID.randomUUID()
        deliveries.insert(
            id = id,
            workspaceId = workspaceId,
            invoiceId = invoiceId,
            recipient = recipient,
            subject = subject?.trim()?.takeIf { it.isNotEmpty() } ?: defaultSubject(issued),
            message = message?.trim()?.takeIf { it.isNotEmpty() },
            messageId = "<$id@${messageIdDomain()}>",
            requestedBy = actorId,
        )
        jobs.enqueue(
            SendInvoiceJobHandler.TYPE,
            SendInvoiceJobHandler.Payload(id),
            workspaceId = workspaceId,
            maxAttempts = SendInvoiceJobHandler.MAX_ATTEMPTS,
        )
        events.publishEvent(InvoiceSendRequested(workspaceId, actorId, invoiceId, id))
        return id
    }

    internal fun delivery(
        invoiceId: UUID,
        deliveryId: UUID,
    ): DeliveryRow? = deliveries.find(deliveryId)?.takeIf { it.invoiceId == invoiceId }

    internal fun issued(id: UUID): IssuedRow? = issuedRepo.find(id)

    private fun defaultSubject(issued: IssuedRow) =
        when (issued.kind) {
            InvoiceKind.CREDIT_NOTE, InvoiceKind.CANCELLATION -> "Gutschrift ${issued.number}"
            InvoiceKind.CORRECTION -> "Rechnungskorrektur ${issued.number}"
            InvoiceKind.INVOICE -> "Rechnung ${issued.number}"
            InvoiceKind.PARTIAL -> "Abschlagsrechnung ${issued.number}"
            InvoiceKind.FINAL -> "Schlussrechnung ${issued.number}"
        }

    private fun messageIdDomain() = "erika.invoice"

    private fun today(): LocalDate = LocalDate.now(clock)

    companion object {
        val BERLIN: ZoneId = ZoneId.of("Europe/Berlin")
        private const val MAX_REMINDERS = 3

        /** An invoice (not a credit note) past its due date that is neither paid, booked nor cancelled. */
        internal fun isOverdue(
            issued: IssuedRow,
            status: DocumentStatus?,
            today: LocalDate,
        ): Boolean =
            !issued.kind.usesCreditNotePattern && issued.dueDate != null && issued.dueDate.isBefore(today) &&
                status !in setOf(DocumentStatus.PAID, DocumentStatus.CANCELLED, DocumentStatus.BOOKED)

        private val GERMAN_DATE =
            java.time.format.DateTimeFormatter
                .ofPattern("dd.MM.yyyy")
        private val RECIPIENT = Regex("^[^@\\s,;<>]+@[^@\\s,;<>]+\\.[^@\\s,;<>]+$")

        fun notFound() = ErikaException("INVOICE_NOT_FOUND", HttpStatus.NOT_FOUND, "Invoice not found.")

        fun notEditable() =
            ErikaException(
                "INVOICE_NOT_EDITABLE",
                HttpStatus.CONFLICT,
                "Only drafts can be changed. Correct an issued invoice with a credit note or cancellation.",
            )

        fun notIssued() = ErikaException("INVOICE_NOT_ISSUED", HttpStatus.CONFLICT, "Issue the invoice before sending it.")

        fun incomplete(problems: List<Problem>) =
            ErikaException(
                "DRAFT_INCOMPLETE",
                HttpStatus.UNPROCESSABLE_CONTENT,
                "The invoice can't be issued yet: mandatory content is missing or wrong.",
            ).withProperty("problems", problems.map { mapOf("field" to it.field, "code" to it.code) })

        /** Format of the draft as stored, defaulting like the API does. */
        fun formatOf(
            content: DraftContent,
            settings: InvoiceSettings,
        ): OutputFormat = content.format ?: settings.defaultFormat
    }
}

/** Adds a property to the problem details of this exception. */
fun ErikaException.withProperty(
    name: String,
    value: Any,
): ErikaException = apply { body.setProperty(name, value) }
