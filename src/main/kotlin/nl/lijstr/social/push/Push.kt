package nl.lijstr.social.push

import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.platform.LijstrProperties
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.platform.jooq.Tables.PUSH_SUBSCRIPTION
import nl.lijstr.platform.jooq.tables.records.PushSubscriptionRecord
import org.jooq.DSLContext
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.core.task.TaskExecutor
import org.springframework.http.ResponseEntity
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime

/** VAPID keys; either empty = push off. */
@ConfigurationProperties("lijstr.push")
data class PushProperties(
    val vapidPublic: String = "",
    val vapidPrivate: String = "",
)

/** What the service worker shows; [tag] is the bundle key, so the OS replaces instead of stacking. */
data class PushMessage(
    val title: String,
    val body: String,
    val url: String,
    val tag: String?,
)

data class PushKeys(
    @field:NotBlank @field:Size(max = 200) val p256dh: String,
    @field:NotBlank @field:Size(max = 100) val auth: String,
)

data class NewPushSubscription(
    @field:NotBlank @field:Size(max = 1000) val endpoint: String,
    @field:Valid val keys: PushKeys,
)

data class PushEndpoint(
    @field:NotBlank val endpoint: String,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class PushKey(
    /** Absent when push is off. */
    val publicKey: String?,
)

@Service
class Push(
    private val db: DSLContext,
    private val properties: PushProperties,
    private val lijstr: LijstrProperties,
    private val json: JsonMapper,
    @param:Qualifier("applicationTaskExecutor") private val executor: TaskExecutor,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val http =
        RestClient
            .builder()
            .requestFactory(
                JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(TIMEOUT).build()).apply {
                    setReadTimeout(TIMEOUT)
                },
            ).build()

    val enabled: Boolean get() = properties.vapidPublic.isNotBlank() && properties.vapidPrivate.isNotBlank()

    fun publicKey(): String? = properties.vapidPublic.trim().takeIf { enabled }

    fun hasDevice(userId: Long): Boolean =
        enabled && db.fetchExists(PUSH_SUBSCRIPTION, PUSH_SUBSCRIPTION.USER_ID.eq(userId))

    /**
     * One browser. The endpoint is the browser's own, so whoever subscribes with it now owns it:
     * someone else's row for it (shared device, other login) is deleted first, never kept.
     */
    @Transactional
    fun subscribe(
        userId: Long,
        subscription: NewPushSubscription,
    ) {
        if (!enabled) throw ApiException(ErrorCode.BAD_REQUEST, "Push is off", "push_off")
        if (!PushServices.allowed(subscription.endpoint)) {
            throw ApiException(ErrorCode.BAD_REQUEST, "Unknown push service", "push_endpoint")
        }
        db
            .deleteFrom(PUSH_SUBSCRIPTION)
            .where(PUSH_SUBSCRIPTION.ENDPOINT.eq(subscription.endpoint), PUSH_SUBSCRIPTION.USER_ID.ne(userId))
            .returning(PUSH_SUBSCRIPTION.USER_ID)
            .fetch()
            .forEach { log.info("Push subscription moved from user {} to user {}", it.userId, userId) }
        db
            .insertInto(PUSH_SUBSCRIPTION)
            .set(PUSH_SUBSCRIPTION.USER_ID, userId)
            .set(PUSH_SUBSCRIPTION.ENDPOINT, subscription.endpoint)
            .set(PUSH_SUBSCRIPTION.P256DH, subscription.keys.p256dh)
            .set(PUSH_SUBSCRIPTION.AUTH, subscription.keys.auth)
            .onConflict(PUSH_SUBSCRIPTION.ENDPOINT)
            .doUpdate()
            .set(PUSH_SUBSCRIPTION.P256DH, subscription.keys.p256dh)
            .set(PUSH_SUBSCRIPTION.AUTH, subscription.keys.auth)
            .execute()
    }

    fun unsubscribe(
        userId: Long,
        endpoint: String,
    ) {
        db
            .deleteFrom(
                PUSH_SUBSCRIPTION,
            ).where(PUSH_SUBSCRIPTION.USER_ID.eq(userId), PUSH_SUBSCRIPTION.ENDPOINT.eq(endpoint))
            .execute()
    }

    /** Fire and forget, off the request thread. */
    fun send(
        userId: Long,
        message: PushMessage,
    ) {
        if (!enabled) return
        val targets = db.selectFrom(PUSH_SUBSCRIPTION).where(PUSH_SUBSCRIPTION.USER_ID.eq(userId)).fetch()
        if (targets.isEmpty()) return
        val payload = json.writeValueAsBytes(message.copy(url = absolute(message.url)))
        executor.execute { targets.forEach { deliver(it, payload) } }
    }

    private fun deliver(
        target: PushSubscriptionRecord,
        payload: ByteArray,
    ) {
        try {
            val endpoint = URI.create(target.endpoint)
            val body =
                WebPushCrypto.encrypt(
                    payload,
                    EcKeys.decode(target.p256dh),
                    EcKeys.decode(target.auth),
                )
            val status =
                http
                    .post()
                    .uri(endpoint)
                    .header("Authorization", authorization(endpoint))
                    .header("TTL", TTL.seconds.toString())
                    .header("Content-Encoding", "aes128gcm")
                    .header("Content-Type", "application/octet-stream")
                    .body(body)
                    .exchange { _, response -> response.statusCode.value() }
            when (status) {
                GONE, NOT_FOUND -> {
                    db.deleteFrom(PUSH_SUBSCRIPTION).where(PUSH_SUBSCRIPTION.ID.eq(target.id)).execute()
                }

                in OK_RANGE -> {
                    db
                        .update(
                            PUSH_SUBSCRIPTION,
                        ).set(
                            PUSH_SUBSCRIPTION.LAST_OK_AT,
                            OffsetDateTime.now(clock),
                        ).where(PUSH_SUBSCRIPTION.ID.eq(target.id))
                        .execute()
                }

                else -> {
                    log.warn("Push to subscription {} answered {}", target.id, status)
                }
            }
        } catch (e: RestClientException) {
            log.warn("Push to subscription {} failed: {}", target.id, e.message)
        } catch (e: IllegalArgumentException) {
            log.warn("Push subscription {} has unusable keys: {}", target.id, e.message)
        }
    }

    private fun authorization(endpoint: URI): String {
        val expires = OffsetDateTime.now(clock).plus(TOKEN_LIFE).toEpochSecond()
        return WebPushCrypto.vapid(
            "${endpoint.scheme}://${endpoint.authority}",
            lijstr.publicUrl.toString(),
            expires,
            EcKeys.privateKey(EcKeys.decode(properties.vapidPrivate)),
            EcKeys.decode(properties.vapidPublic),
        )
    }

    private fun absolute(url: String) = if (url.startsWith("/")) lijstr.publicUrl.resolve(url).toString() else url

    private companion object {
        val TIMEOUT: Duration = Duration.ofSeconds(10)
        val TTL: Duration = Duration.ofDays(1)
        val TOKEN_LIFE: Duration = Duration.ofHours(12)
        const val NOT_FOUND = 404
        const val GONE = 410
        val OK_RANGE = 200..299
    }
}

/** Only the browsers' own push services: we post to whatever endpoint a client hands us. */
object PushServices {
    private val hosts =
        listOf(
            "fcm.googleapis.com",
            "android.googleapis.com",
            "push.services.mozilla.com",
            "push.apple.com",
            "notify.windows.com",
        )

    fun allowed(endpoint: String): Boolean {
        val uri = runCatching { URI.create(endpoint) }.getOrNull()
        val host = uri?.host?.lowercase() ?: return false
        return uri.scheme == "https" && hosts.any { host == it || host.endsWith(".$it") }
    }
}

@RestController
@Tag(name = "me")
class PushController(
    private val push: Push,
    private val currentUsers: CurrentUsers,
) {
    @GetMapping("/push/key")
    @Operation(
        operationId = "pushKey",
        summary = "The VAPID public key for `pushManager.subscribe`; absent = push is off",
    )
    fun key(): PushKey = PushKey(push.publicKey())

    @PutMapping("/me/push-subscriptions")
    @Operation(operationId = "subscribePush")
    fun subscribe(
        @Valid @RequestBody subscription: NewPushSubscription,
    ): ResponseEntity<Unit> {
        push.subscribe(currentUsers.require().id, subscription)
        return ResponseEntity.noContent().build()
    }

    @DeleteMapping("/me/push-subscriptions")
    @Operation(operationId = "unsubscribePush")
    fun unsubscribe(
        @Valid @RequestBody endpoint: PushEndpoint,
    ): ResponseEntity<Unit> {
        push.unsubscribe(currentUsers.require().id, endpoint.endpoint)
        return ResponseEntity.noContent().build()
    }
}
