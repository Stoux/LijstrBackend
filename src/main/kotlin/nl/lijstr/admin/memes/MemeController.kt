package nl.lijstr.admin.memes

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.Size
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.Permission
import nl.lijstr.platform.audit.AuditLog
import nl.lijstr.platform.audit.AuditTarget
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.MEME_IMAGE
import nl.lijstr.platform.jooq.Tables.MEME_QUOTE
import org.jooq.DSLContext
import org.springframework.http.HttpStatus
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

data class Quote(
    val id: Long,
    val quote: String,
)

data class QuoteRequest(
    @field:NotBlank @field:Size(max = TEXT_MAX) val quote: String,
)

data class Meme(
    val id: Long,
    val src: String,
    val subtitle: String?,
    val width: Int,
    val height: Int,
)

data class MemeRequest(
    @field:NotBlank @field:Size(max = TEXT_MAX) val src: String,
    @field:Size(max = TEXT_MAX) val subtitle: String? = null,
    @field:Positive val width: Int,
    @field:Positive val height: Int,
)

private const val TEXT_MAX = 1_000

/**
 * MemeQuotes and meme images (admin "Quotes"). The tables are social's; social has no code for
 * them yet, so the admin edits them here. Every change goes to the audit log (`quote.*`, `meme.*`).
 */
@RestController
@Tag(name = "admin")
class MemeController(
    private val currentUsers: CurrentUsers,
    private val db: DSLContext,
    private val audit: AuditLog,
) {
    @GetMapping("/admin/quotes")
    @Operation(operationId = "adminQuotes")
    fun quotes(): List<Quote> {
        admin()
        return db.selectFrom(MEME_QUOTE).orderBy(MEME_QUOTE.ID).fetch { Quote(it.id!!, it.quote!!) }
    }

    @PostMapping("/admin/quotes")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "adminAddQuote")
    @Transactional
    fun addQuote(
        @Valid @RequestBody body: QuoteRequest,
    ): Quote {
        val actor = admin()
        val id =
            db
                .insertInto(MEME_QUOTE)
                .set(MEME_QUOTE.QUOTE, body.quote.trim())
                .returning(MEME_QUOTE.ID)
                .fetchSingle()
                .id!!
        return Quote(id, body.quote.trim()).also { record(actor, "quote.add", id, null, it) }
    }

    @PutMapping("/admin/quotes/{id}")
    @Operation(operationId = "adminEditQuote")
    @Transactional
    fun editQuote(
        @PathVariable id: Long,
        @Valid @RequestBody body: QuoteRequest,
    ): Quote {
        val actor = admin()
        val before = quote(id)
        db
            .update(MEME_QUOTE)
            .set(MEME_QUOTE.QUOTE, body.quote.trim())
            .where(MEME_QUOTE.ID.eq(id))
            .execute()
        return Quote(id, body.quote.trim()).also { record(actor, "quote.edit", id, before, it) }
    }

    @DeleteMapping("/admin/quotes/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "adminDeleteQuote")
    @Transactional
    fun deleteQuote(
        @PathVariable id: Long,
    ) {
        val actor = admin()
        val before = quote(id)
        db.deleteFrom(MEME_QUOTE).where(MEME_QUOTE.ID.eq(id)).execute()
        record(actor, "quote.delete", id, before, null)
    }

    @GetMapping("/admin/memes")
    @Operation(operationId = "adminMemes")
    fun memes(): List<Meme> {
        admin()
        return db.selectFrom(MEME_IMAGE).orderBy(MEME_IMAGE.ID).fetch {
            Meme(it.id!!, it.imgSrc!!, it.imgSubtitle, it.imgWidth!!, it.imgHeight!!)
        }
    }

    @PostMapping("/admin/memes")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "adminAddMeme")
    @Transactional
    fun addMeme(
        @Valid @RequestBody body: MemeRequest,
    ): Meme {
        val actor = admin()
        val id =
            db
                .insertInto(MEME_IMAGE)
                .set(MEME_IMAGE.IMG_SRC, body.src.trim())
                .set(MEME_IMAGE.IMG_SUBTITLE, body.subtitle)
                .set(MEME_IMAGE.IMG_WIDTH, body.width)
                .set(MEME_IMAGE.IMG_HEIGHT, body.height)
                .returning(MEME_IMAGE.ID)
                .fetchSingle()
                .id!!
        return Meme(id, body.src.trim(), body.subtitle, body.width, body.height).also {
            record(actor, "meme.add", id, null, it)
        }
    }

    @PutMapping("/admin/memes/{id}")
    @Operation(operationId = "adminEditMeme")
    @Transactional
    fun editMeme(
        @PathVariable id: Long,
        @Valid @RequestBody body: MemeRequest,
    ): Meme {
        val actor = admin()
        val before = meme(id)
        db
            .update(MEME_IMAGE)
            .set(MEME_IMAGE.IMG_SRC, body.src.trim())
            .set(MEME_IMAGE.IMG_SUBTITLE, body.subtitle)
            .set(MEME_IMAGE.IMG_WIDTH, body.width)
            .set(MEME_IMAGE.IMG_HEIGHT, body.height)
            .where(MEME_IMAGE.ID.eq(id))
            .execute()
        return Meme(id, body.src.trim(), body.subtitle, body.width, body.height).also {
            record(actor, "meme.edit", id, before, it)
        }
    }

    @DeleteMapping("/admin/memes/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "adminDeleteMeme")
    @Transactional
    fun deleteMeme(
        @PathVariable id: Long,
    ) {
        val actor = admin()
        val before = meme(id)
        db.deleteFrom(MEME_IMAGE).where(MEME_IMAGE.ID.eq(id)).execute()
        record(actor, "meme.delete", id, before, null)
    }

    private fun admin(): Long = currentUsers.requirePermission(Permission.ADMIN).id

    private fun quote(id: Long): Quote =
        db.selectFrom(MEME_QUOTE).where(MEME_QUOTE.ID.eq(id)).fetchOne { Quote(it.id!!, it.quote!!) }
            ?: throw ApiException(ErrorCode.NOT_FOUND)

    private fun meme(id: Long): Meme =
        db.selectFrom(MEME_IMAGE).where(MEME_IMAGE.ID.eq(id)).fetchOne {
            Meme(it.id!!, it.imgSrc!!, it.imgSubtitle, it.imgWidth!!, it.imgHeight!!)
        } ?: throw ApiException(ErrorCode.NOT_FOUND)

    private fun record(
        actor: Long,
        action: String,
        id: Long,
        before: Any?,
        after: Any?,
    ) {
        val kind = action.substringBefore('.')
        audit.record(actor, action, AuditTarget(kind, id), before?.let(::fields), after?.let(::fields))
    }

    private fun fields(value: Any): Map<String, Any?> =
        when (value) {
            is Quote -> {
                mapOf("quote" to value.quote)
            }

            is Meme -> {
                mapOf(
                    "src" to value.src,
                    "subtitle" to value.subtitle,
                    "width" to value.width,
                    "height" to value.height,
                )
            }

            else -> {
                emptyMap()
            }
        }
}
