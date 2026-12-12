package nl.lijstr.social.settings

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.UserSettings
import nl.lijstr.platform.error.ApiException
import nl.lijstr.platform.error.ErrorCode
import nl.lijstr.social.calculation.Channels
import nl.lijstr.social.calculation.DigestInterval
import nl.lijstr.social.calculation.NotifyMatrix
import nl.lijstr.social.calculation.SpoilerMatrix
import nl.lijstr.social.calculation.SpoilerPreset
import nl.lijstr.social.calculation.SpoilerPresets
import nl.lijstr.social.calculation.Trigger
import nl.lijstr.social.inbox.Notifier
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.json.JsonMapper

data class DigestSetting(
    /** weekly, fortnightly, monthly, off */
    val interval: String,
    /** Weekly / fortnightly: ISO day of week 1-7; monthly: day of month 1-28; null = Monday / the 1st. */
    val day: Int?,
)

data class NotificationSettings(
    /** Every trigger with its channels. */
    val matrix: Map<String, Channels>,
    val digest: DigestSetting,
)

data class SpoilerSettings(
    /** strict, normal, none, custom */
    val preset: String,
    val matrix: SpoilerMatrix,
)

data class SpoilerUpdate(
    val preset: String? = null,
    /** Given = your own table (a preset again when it matches one). */
    val matrix: SpoilerMatrix? = null,
)

@RestController
@Tag(name = "me")
class SocialSettingsController(
    private val settings: UserSettings,
    private val notifier: Notifier,
    private val json: JsonMapper,
    private val currentUsers: CurrentUsers,
) {
    @GetMapping("/me/notifications")
    @Operation(operationId = "myNotifications")
    fun notifications(): NotificationSettings = notifications(currentUsers.require().id)

    @PutMapping("/me/notifications")
    @Operation(
        operationId = "updateMyNotifications",
        summary = "The matrix (only differences from the defaults are kept) and digest",
    )
    fun updateNotifications(
        @RequestBody update: NotificationSettings,
    ): NotificationSettings {
        val userId = currentUsers.require().id
        if (update.matrix.keys.any { Trigger.of(it) == null }) bad("invalid_trigger", "Unknown trigger")
        val interval =
            DigestInterval.entries.firstOrNull { it.code == update.digest.interval }
                ?: bad("invalid_interval", "Unknown interval")
        val max = if (interval == DigestInterval.MONTHLY) MONTH_DAY_MAX else WEEK_DAY_MAX
        if (update.digest.day != null && update.digest.day !in 1..max) bad("invalid_day", "Day 1-$max")
        val overrides = NotifyMatrix.overrides(update.matrix).takeIf { it.isNotEmpty() }
        settings.saveNotifications(userId, overrides?.let(json::writeValueAsString), interval.code, update.digest.day)
        return notifications(userId)
    }

    @GetMapping("/me/spoilers")
    @Operation(operationId = "mySpoilers")
    fun spoilers(): SpoilerSettings = spoilers(currentUsers.require().id)

    @PutMapping("/me/spoilers")
    @Operation(operationId = "updateMySpoilers", summary = "A preset, or a matrix of your own")
    fun updateSpoilers(
        @RequestBody update: SpoilerUpdate,
    ): SpoilerSettings {
        val userId = currentUsers.require().id
        val preset =
            update.matrix?.let(SpoilerPresets::presetOf)
                ?: update.preset?.let { code -> SpoilerPreset.entries.firstOrNull { it.code == code } }
                ?: bad("invalid_preset", "Preset or matrix")
        if (preset == SpoilerPreset.CUSTOM && update.matrix == null) bad("invalid_preset", "Custom needs a matrix")
        val custom = update.matrix?.takeIf { preset == SpoilerPreset.CUSTOM }
        settings.saveSpoilers(userId, preset.code, custom?.let(json::writeValueAsString))
        return spoilers(userId)
    }

    private fun notifications(userId: Long): NotificationSettings {
        val stored = settings.social(userId)
        val matrix = NotifyMatrix.resolve(notifier.matrix(userId)).mapKeys { it.key.code }
        return NotificationSettings(matrix, DigestSetting(stored.digestInterval, stored.digestDay))
    }

    private fun spoilers(userId: Long): SpoilerSettings {
        val stored = settings.social(userId)
        val preset = SpoilerPreset.of(stored.spoilerPreset)
        val custom = stored.spoilerMatrix?.let { json.readValue(it, SpoilerMatrix::class.java) }
        return SpoilerSettings(preset.code, SpoilerPresets.matrix(preset, custom))
    }

    private fun bad(
        reason: String,
        message: String,
    ): Nothing = throw ApiException(ErrorCode.BAD_REQUEST, message, reason)

    private companion object {
        const val WEEK_DAY_MAX = 7
        const val MONTH_DAY_MAX = 28
    }
}
