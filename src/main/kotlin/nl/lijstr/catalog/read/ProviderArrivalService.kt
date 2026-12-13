package nl.lijstr.catalog.read

import nl.lijstr.catalog.ProviderArrival
import nl.lijstr.catalog.ProviderArrivals
import org.springframework.stereotype.Service
import java.time.OffsetDateTime

@Service
class ProviderArrivalService(
    private val meta: TitleMetaQueries,
) : ProviderArrivals {
    override fun since(
        ids: Collection<Long>,
        since: OffsetDateTime,
    ): Map<Long, ProviderArrival> = meta.providerArrivals(ids, since)
}
