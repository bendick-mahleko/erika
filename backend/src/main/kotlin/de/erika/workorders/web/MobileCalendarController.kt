package de.erika.workorders.web

import de.erika.contract.mobile.api.MobileCalendarApi
import de.erika.contract.mobile.model.CalendarFeedUrl
import de.erika.platform.runtime.RuntimeInstance
import de.erika.platform.security.ErikaPrincipal
import de.erika.workorders.CalendarFeeds
import org.springframework.context.annotation.Profile
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController
import java.net.URI

/** The technician's calendar feed (api/mobile.yaml, tag `mobile-calendar`, MARA Release 1.1). */
@RestController
@Profile(RuntimeInstance.PROFILE_API)
internal class MobileCalendarController(
    private val feeds: CalendarFeeds,
) : MobileCalendarApi {
    override fun renewMobileCalendarFeed(): ResponseEntity<CalendarFeedUrl> {
        val p = ErikaPrincipal.current()
        return ResponseEntity.ok(CalendarFeedUrl(URI.create(feeds.renew(p.workspaceId, p.userId))))
    }

    override fun deleteMobileCalendarFeed(): ResponseEntity<Unit> {
        val p = ErikaPrincipal.current()
        feeds.delete(p.workspaceId, p.userId)
        return ResponseEntity.noContent().build()
    }
}
