package nl.lijstr.social.quotes

import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import nl.lijstr.platform.jooq.Tables.MEME_IMAGE
import nl.lijstr.platform.jooq.Tables.MEME_QUOTE
import org.jooq.DSLContext
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

data class DayQuote(
    val id: Long,
    val quote: String,
)

data class DayMeme(
    val id: Long,
    val src: String,
    val subtitle: String?,
    val width: Int,
    val height: Int,
)

/** Today's pick from each pool; either is absent while its pool is empty. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class QuotesToday(
    val date: LocalDate,
    val quote: DayQuote?,
    val meme: DayMeme?,
)

/** The MemeQuote and meme image pools (edited in admin), one of each a day, the same for everyone. */
@RestController
@Tag(name = "social")
class QuoteOfTheDay(
    private val db: DSLContext,
    private val clock: Clock,
) {
    @GetMapping("/quotes/today")
    @Operation(operationId = "quotesToday", summary = "Today's quote and meme image; changes at midnight (Amsterdam)")
    fun today(): QuotesToday {
        val day = LocalDate.now(clock.withZone(AMSTERDAM))
        val quote =
            pick(day, db.fetchCount(MEME_QUOTE))?.let {
                db
                    .selectFrom(MEME_QUOTE)
                    .orderBy(MEME_QUOTE.ID)
                    .offset(it)
                    .limit(1)
                    .fetchOne { r -> DayQuote(r.id, r.quote) }
            }
        val meme =
            pick(day, db.fetchCount(MEME_IMAGE))?.let {
                db
                    .selectFrom(MEME_IMAGE)
                    .orderBy(MEME_IMAGE.ID)
                    .offset(it)
                    .limit(1)
                    .fetchOne { r -> DayMeme(r.id, r.imgSrc, r.imgSubtitle, r.imgWidth, r.imgHeight) }
            }
        return QuotesToday(day, quote, meme)
    }

    // Walks the pool in id order, one a day; pools of different sizes keep the pairs changing.
    private fun pick(
        day: LocalDate,
        size: Int,
    ): Int? = if (size == 0) null else Math.floorMod(day.toEpochDay(), size.toLong()).toInt()

    private companion object {
        val AMSTERDAM: ZoneId = ZoneId.of("Europe/Amsterdam")
    }
}
