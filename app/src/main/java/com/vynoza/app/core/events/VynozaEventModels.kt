package com.vynoza.app.core.events

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

enum class AppEventTheme(
  val wireValue: String,
  val displayName: String,
) {
  PURPLE_GOLD("purple_gold", "Purple & Gold"),
  EMERALD_GOLD("emerald_gold", "Emerald & Gold"),
  CRIMSON_GOLD("crimson_gold", "Crimson & Gold"),
  ROYAL_BLUE("royal_blue", "Royal Blue"),
  VYNOZA_PURPLE("vynoza_purple", "VYNOZA Purple");

  companion object {
    fun fromWire(raw: String?): AppEventTheme =
      entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: PURPLE_GOLD
  }
}

enum class AppLauncherIconKey(
  val wireValue: String,
  val displayName: String,
  val aliasClassName: String,
) {
  DEFAULT("default", "Default VYNOZA", "com.vynoza.app.MainActivityDefault"),
  NEW_YEAR_2027("new_year_2027", "New Year 2027 (Bundled)", "com.vynoza.app.MainActivityNewYear2027");

  companion object {
    fun fromWire(raw: String?): AppLauncherIconKey =
      entries.firstOrNull { it.wireValue.equals(raw?.trim(), ignoreCase = true) } ?: DEFAULT
  }
}

enum class AppEventStatus(val label: String) {
  ACTIVE("Active"),
  SCHEDULED("Scheduled"),
  DISABLED("Disabled"),
  EXPIRED("Expired"),
  INVALID("Invalid"),
}

data class AppEvent(
  val eventId: String,
  val title: String,
  val greetingMessage: String,
  val bannerUrl: String = "",
  val festiveLogoUrl: String = "",
  val bannerPublicId: String = "",
  val festiveLogoPublicId: String = "",
  val theme: AppEventTheme = AppEventTheme.PURPLE_GOLD,
  val launcherIconKey: AppLauncherIconKey = AppLauncherIconKey.DEFAULT,
  val startAtMs: Long,
  val endAtMs: Long,
  val enabled: Boolean = false,
  val updatedByUid: String = "",
  val createdAtMs: Long = 0L,
  val updatedAtMs: Long = 0L,
) {
  /** Key used for dismissal so if an admin edits an active event, users can see the update once. */
  val dismissalKey: String
    get() = "$eventId:$updatedAtMs"
}

data class EventTemplatePreset(
  val presetId: String,
  val label: String,
  val suggestedEventId: String,
  val title: String,
  val greetingMessage: String,
  val theme: AppEventTheme,
  val launcherIconKey: AppLauncherIconKey,
  val startAtMs: Long,
  val endAtMs: Long,
  val usesBundledNewYearPreview: Boolean = false,
)

object VynozaEventEvaluator {
  const val MAX_TITLE_LENGTH = 80
  const val MAX_GREETING_LENGTH = 240
  const val MAX_URL_LENGTH = 500
  const val MAX_PUBLIC_ID_LENGTH = 240

  private val VALID_ID_REGEX = Regex("^[a-zA-Z0-9_\\-]{1,128}$")
  private val CLOUDINARY_EVENT_URL_REGEX = Regex(
    "^https://res\\.cloudinary\\.com/idkq3e9l/image/upload/([a-zA-Z0-9_\\-.,=/]+/)?vynoza/events/[a-zA-Z0-9_\\-]+(\\.[a-zA-Z0-9]+)?$"
  )
  private val CLOUDINARY_EVENT_PUBLIC_ID_REGEX = Regex("^vynoza/events/[a-zA-Z0-9_\\-]+$")

  fun isValidEventId(eventId: String): Boolean =
    VALID_ID_REGEX.matches(eventId.trim())

  fun isValidEventImageUrl(url: String): Boolean {
    val clean = url.trim()
    if (clean.isEmpty()) return true
    return clean.length <= MAX_URL_LENGTH && CLOUDINARY_EVENT_URL_REGEX.matches(clean)
  }

  fun isValidEventPublicId(publicId: String): Boolean {
    val clean = publicId.trim()
    if (clean.isEmpty()) return true
    return clean.length <= MAX_PUBLIC_ID_LENGTH && CLOUDINARY_EVENT_PUBLIC_ID_REGEX.matches(clean)
  }

  /** Strict validation matching firestore.rules isValidAppEvent constraints. */
  fun validateForSave(event: AppEvent): List<String> {
    val errors = mutableListOf<String>()
    val cleanId = event.eventId.trim()
    val cleanTitle = event.title.trim()
    val cleanGreeting = event.greetingMessage.trim()
    if (!isValidEventId(cleanId)) {
      errors += "Event ID must be 1-128 characters using letters, numbers, '-' or '_'."
    }
    if (cleanTitle.isEmpty() || cleanTitle.length > MAX_TITLE_LENGTH) {
      errors += "Title must be between 1 and $MAX_TITLE_LENGTH characters."
    }
    if (cleanGreeting.isEmpty() || cleanGreeting.length > MAX_GREETING_LENGTH) {
      errors += "Greeting message must be between 1 and $MAX_GREETING_LENGTH characters."
    }
    if (!isValidEventImageUrl(event.bannerUrl)) {
      errors += "Banner URL must be empty or a valid HTTPS Cloudinary image under vynoza/events/."
    }
    if (!isValidEventImageUrl(event.festiveLogoUrl)) {
      errors += "Festive logo URL must be empty or a valid HTTPS Cloudinary image under vynoza/events/."
    }
    if (!isValidEventPublicId(event.bannerPublicId)) {
      errors += "Banner public ID must be empty or under vynoza/events/."
    }
    if (!isValidEventPublicId(event.festiveLogoPublicId)) {
      errors += "Festive logo public ID must be empty or under vynoza/events/."
    }
    if (event.startAtMs <= 0L) {
      errors += "Start date and time must be set."
    }
    if (event.endAtMs <= event.startAtMs) {
      errors += "End date and time must be strictly after the start date and time."
    }
    return errors
  }

  fun isValidEventConfig(event: AppEvent): Boolean = validateForSave(event).isEmpty()

  fun classifyStatus(event: AppEvent, nowMs: Long): AppEventStatus {
    if (!isValidEventConfig(event)) return AppEventStatus.INVALID
    if (!event.enabled) return AppEventStatus.DISABLED
    return when {
      nowMs < event.startAtMs -> AppEventStatus.SCHEDULED
      nowMs >= event.endAtMs -> AppEventStatus.EXPIRED
      else -> AppEventStatus.ACTIVE
    }
  }

  /**
   * Returns the single highest-priority active event at [nowMs], or null if none are active.
   * Uses a half-open window [startAtMs, endAtMs) so branding restores precisely at endAtMs.
   */
  fun resolveActiveEvent(events: List<AppEvent>, nowMs: Long): AppEvent? {
    return events
      .asSequence()
      .filter { classifyStatus(it, nowMs) == AppEventStatus.ACTIVE }
      .sortedWith(
        compareByDescending<AppEvent> { it.updatedAtMs }
          .thenBy { it.endAtMs }
          .thenBy { it.eventId }
      )
      .firstOrNull()
  }

  /**
   * Computes milliseconds until the next startAtMs or endAtMs transition across enabled valid events
   * so active branding and expiration update automatically without restarting the app.
   */
  fun resolveNextBoundaryDelayMs(events: List<AppEvent>, nowMs: Long): Long? {
    val nextTimestamp =
      events
        .asSequence()
        .filter { it.enabled && isValidEventConfig(it) }
        .flatMap { sequenceOf(it.startAtMs, it.endAtMs) }
        .filter { it > nowMs }
        .minOrNull()
        ?: return null
    return (nextTimestamp - nowMs).coerceAtLeast(1_000L)
  }

  /** Generates a safe Firestore document ID slug from an event title. */
  fun slugifyEventId(title: String): String {
    val cleaned =
      title
        .trim()
        .lowercase(Locale.US)
        .replace(Regex("[^a-z0-9]+"), "_")
        .trim('_')
        .take(48)
    return cleaned.ifBlank { "vynoza_event" }
  }

  fun sanitizeCloudinaryAssetUrl(url: String): String? {
    val clean = url.trim()
    if (clean.isEmpty()) return null
    return clean.takeIf { isValidEventImageUrl(it) }
  }

  fun formatEventWindow(startAtMs: Long, endAtMs: Long, timeZone: TimeZone = TimeZone.getDefault()): String {
    val fmt = SimpleDateFormat("MMM d, yyyy HH:mm", Locale.US).apply { this.timeZone = timeZone }
    return "${fmt.format(Date(startAtMs))} – ${fmt.format(Date(endAtMs))}"
  }

  fun formatDateTime(epochMs: Long, timeZone: TimeZone = TimeZone.getDefault()): String {
    if (epochMs <= 0L) return "Not set"
    val fmt = SimpleDateFormat("MMM d, yyyy • HH:mm", Locale.US).apply { this.timeZone = timeZone }
    return fmt.format(Date(epochMs))
  }

  fun builtInPresets(referenceNowMs: Long = System.currentTimeMillis()): List<EventTemplatePreset> {
    val utc = TimeZone.getTimeZone("UTC")
    val nyStart = utcEpochMs(2027, 1, 1, 0, 0, 0, utc)
    val nyEnd = utcEpochMs(2027, 1, 2, 23, 59, 59, utc)
    val eidStart = nextDayStartUtc(referenceNowMs, 30, utc)
    val eidEnd = eidStart + 2L * DAY_MS - 1_000L
    val annivStart = nextDayStartUtc(referenceNowMs, 60, utc)
    val annivEnd = annivStart + DAY_MS - 1_000L
    val christmasStart = utcEpochMs(nextYearForMonthDay(referenceNowMs, 12, 25, utc), 12, 25, 0, 0, 0, utc)
    val christmasEnd = utcEpochMs(nextYearForMonthDay(referenceNowMs, 12, 25, utc), 12, 26, 23, 59, 59, utc)
    val indepStart = nextDayStartUtc(referenceNowMs, 90, utc)
    val indepEnd = indepStart + DAY_MS - 1_000L
    val customStart = nextDayStartUtc(referenceNowMs, 1, utc)
    val customEnd = customStart + DAY_MS - 1_000L

    return listOf(
      EventTemplatePreset(
        presetId = "new_year_2027",
        label = "New Year 2027",
        suggestedEventId = "new_year_2027",
        title = "Happy New Year 2027",
        greetingMessage = "Wishing you a dazzling 2027 filled with creativity, joy, and unforgettable moments on VYNOZA.",
        theme = AppEventTheme.PURPLE_GOLD,
        launcherIconKey = AppLauncherIconKey.NEW_YEAR_2027,
        startAtMs = nyStart,
        endAtMs = nyEnd,
        usesBundledNewYearPreview = true,
      ),
      EventTemplatePreset(
        presetId = "eid",
        label = "Eid Mubarak",
        suggestedEventId = "eid_celebration",
        title = "Eid Mubarak",
        greetingMessage = "Wishing our entire VYNOZA community peace, blessings, and joyful celebrations.",
        theme = AppEventTheme.EMERALD_GOLD,
        launcherIconKey = AppLauncherIconKey.DEFAULT,
        startAtMs = eidStart,
        endAtMs = eidEnd,
      ),
      EventTemplatePreset(
        presetId = "anniversary",
        label = "VYNOZA Anniversary",
        suggestedEventId = "vynoza_anniversary",
        title = "Happy VYNOZA Anniversary",
        greetingMessage = "Celebrating our creators and community who bring VYNOZA to life every day.",
        theme = AppEventTheme.VYNOZA_PURPLE,
        launcherIconKey = AppLauncherIconKey.DEFAULT,
        startAtMs = annivStart,
        endAtMs = annivEnd,
      ),
      EventTemplatePreset(
        presetId = "christmas",
        label = "Christmas",
        suggestedEventId = "christmas_celebration",
        title = "Merry Christmas",
        greetingMessage = "Season's greetings from VYNOZA! Share warm moments and festive clips with the world.",
        theme = AppEventTheme.CRIMSON_GOLD,
        launcherIconKey = AppLauncherIconKey.DEFAULT,
        startAtMs = christmasStart,
        endAtMs = christmasEnd,
      ),
      EventTemplatePreset(
        presetId = "independence_day",
        label = "Independence Day",
        suggestedEventId = "independence_day",
        title = "Happy Independence Day",
        greetingMessage = "Celebrating unity, pride, and creativity across our VYNOZA community.",
        theme = AppEventTheme.ROYAL_BLUE,
        launcherIconKey = AppLauncherIconKey.DEFAULT,
        startAtMs = indepStart,
        endAtMs = indepEnd,
      ),
      EventTemplatePreset(
        presetId = "custom",
        label = "Custom Event",
        suggestedEventId = "",
        title = "",
        greetingMessage = "",
        theme = AppEventTheme.PURPLE_GOLD,
        launcherIconKey = AppLauncherIconKey.DEFAULT,
        startAtMs = customStart,
        endAtMs = customEnd,
      ),
    )
  }

  private const val DAY_MS = 24L * 60L * 60L * 1000L

  private fun utcEpochMs(year: Int, month1Based: Int, day: Int, hour: Int, minute: Int, second: Int, tz: TimeZone): Long {
    val cal = java.util.Calendar.getInstance(tz)
    cal.set(year, month1Based - 1, day, hour, minute, second)
    cal.set(java.util.Calendar.MILLISECOND, 0)
    return cal.timeInMillis
  }

  private fun nextDayStartUtc(nowMs: Long, offsetDays: Int, tz: TimeZone): Long {
    val cal = java.util.Calendar.getInstance(tz)
    cal.timeInMillis = nowMs
    cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
    cal.set(java.util.Calendar.MINUTE, 0)
    cal.set(java.util.Calendar.SECOND, 0)
    cal.set(java.util.Calendar.MILLISECOND, 0)
    cal.add(java.util.Calendar.DAY_OF_YEAR, offsetDays)
    return cal.timeInMillis
  }

  private fun nextYearForMonthDay(nowMs: Long, month1Based: Int, day: Int, tz: TimeZone): Int {
    val cal = java.util.Calendar.getInstance(tz)
    cal.timeInMillis = nowMs
    val currentYear = cal.get(java.util.Calendar.YEAR)
    val candidate = utcEpochMs(currentYear, month1Based, day, 23, 59, 59, tz)
    return if (nowMs <= candidate) currentYear else currentYear + 1
  }
}

/** Deterministic JSON cache codec for offline event fallback in DataStore. */
object AppEventCacheCodec {
  fun encode(events: List<AppEvent>): String {
    val array = JSONArray()
    events.forEach { e ->
      array.put(
        JSONObject().apply {
          put("eventId", e.eventId)
          put("title", e.title)
          put("greetingMessage", e.greetingMessage)
          put("bannerUrl", e.bannerUrl)
          put("festiveLogoUrl", e.festiveLogoUrl)
          put("bannerPublicId", e.bannerPublicId)
          put("festiveLogoPublicId", e.festiveLogoPublicId)
          put("themeKey", e.theme.wireValue)
          put("launcherIconKey", e.launcherIconKey.wireValue)
          put("startAtMs", e.startAtMs)
          put("endAtMs", e.endAtMs)
          put("enabled", e.enabled)
          put("updatedByUid", e.updatedByUid)
          put("createdAtMs", e.createdAtMs)
          put("updatedAtMs", e.updatedAtMs)
        }
      )
    }
    return array.toString()
  }

  fun decode(rawJson: String?): List<AppEvent> {
    if (rawJson.isNullOrBlank()) return emptyList()
    return runCatching {
      val array = JSONArray(rawJson)
      buildList {
        for (i in 0 until array.length()) {
          val obj = array.optJSONObject(i) ?: continue
          val eventId = obj.optString("eventId").trim()
          val title = obj.optString("title").trim()
          val greeting = obj.optString("greetingMessage").trim()
          val startAtMs = obj.optLong("startAtMs", 0L)
          val endAtMs = obj.optLong("endAtMs", 0L)
          if (eventId.isBlank() || title.isBlank() || greeting.isBlank() || startAtMs <= 0L || endAtMs <= startAtMs) {
            continue
          }
          add(
            AppEvent(
              eventId = eventId,
              title = title,
              greetingMessage = greeting,
              bannerUrl = obj.optString("bannerUrl").trim(),
              festiveLogoUrl = obj.optString("festiveLogoUrl").trim(),
              bannerPublicId = obj.optString("bannerPublicId").trim(),
              festiveLogoPublicId = obj.optString("festiveLogoPublicId").trim(),
              theme = AppEventTheme.fromWire(obj.optString("themeKey")),
              launcherIconKey = AppLauncherIconKey.fromWire(obj.optString("launcherIconKey")),
              startAtMs = startAtMs,
              endAtMs = endAtMs,
              enabled = obj.optBoolean("enabled", false),
              updatedByUid = obj.optString("updatedByUid").trim(),
              createdAtMs = obj.optLong("createdAtMs", 0L),
              updatedAtMs = obj.optLong("updatedAtMs", 0L),
            )
          )
        }
      }
    }.getOrDefault(emptyList())
  }
}
