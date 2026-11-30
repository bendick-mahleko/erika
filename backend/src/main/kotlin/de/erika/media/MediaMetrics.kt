package de.erika.media

import de.erika.platform.runtime.RuntimeInstance
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.context.annotation.Profile
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.util.concurrent.atomic.AtomicLong

/**
 * MARA Stage 11: `erika_mara_photos_pending_files`, photos whose record arrived more than two days
 * ago but whose file the phone never sent (alert ErikaMaraPhotoFilesMissing). A count over all
 * workspaces through `mara_pending_photo_files` (V21); no IDs. Published by the API, like the
 * job queue gauges.
 */
@Component
@Profile(RuntimeInstance.PROFILE_API)
internal class MediaMetrics(
    private val jdbc: JdbcClient,
    meters: MeterRegistry,
) {
    private val pending = meters.gauge("erika.mara.photos.pending.files", AtomicLong(0))!!

    @Scheduled(fixedDelayString = "\${erika.media.metrics-interval:5m}", initialDelayString = "\${erika.jobs.metrics-interval:30s}")
    fun refresh() {
        pending.set(
            jdbc
                .sql("SELECT mara_pending_photo_files(interval '48 hours')")
                .query(Long::class.java)
                .single(),
        )
    }
}
