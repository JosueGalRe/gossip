package io.github.josuegalre.mando.features.notifications

import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.os.Build
import android.service.notification.NotificationListenerService
import android.text.Spanned
import android.text.style.URLSpan
import android.util.Base64
import androidx.core.app.NotificationCompat
import io.github.josuegalre.mando.util.Log
import java.io.ByteArrayOutputStream

private const val TAG = "NotificationRich"
private const val AVATAR_PX = 96
private const val PICTURE_MAX_PX = 480
private const val MAX_ACTIONS = NotificationPostedPayload.MAX_ACTIONS
private const val MAX_SMART_REPLIES = NotificationPostedPayload.MAX_SMART_REPLIES

/**
 * The parts of a notification beyond its text that the Mac shows: the sender's photo, an attached image, the app's own
 * buttons, suggested replies and the live state of an ongoing notification. Each part is best effort: an image the
 * listener may not read (another app's content URI) is skipped, never an error.
 */
object NotificationRichContent {

    data class Chat(val id: String?, val title: String?, val messages: List<NotificationMessage>, val route: String?)

    @Suppress("DEPRECATION")
    fun chat(notification: Notification, app: String, tag: String?): Chat? = runCatching {
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        if (style == null && notification.category != Notification.CATEGORY_MESSAGE) return null
        val extras = notification.extras
        // AndroidX can restore only the display name from a framework notification.
        val user = extras.getParcelable<android.app.Person>(Notification.EXTRA_MESSAGING_PERSON)
        val userKey = (user?.key ?: style?.user?.key)?.takeIf { it.isNotBlank() }
        val userUri = (user?.uri ?: style?.user?.uri)?.takeIf { it.isNotBlank() }
        val userName = (user?.name ?: style?.user?.name)?.toString()?.takeIf { it.isNotBlank() }
        val messages = style?.messages.orEmpty().takeLast(20).mapNotNull { message ->
            val text = message.text?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            if (OneTimeCode.detect("", text) != null) return@mapNotNull null
            val sender = message.person
            val outgoing = when {
                sender == null -> true
                userKey != null && !sender.key.isNullOrBlank() -> sender.key == userKey
                userUri != null && !sender.uri.isNullOrBlank() -> sender.uri == userUri
                else -> userName != null && sender.name?.toString() == userName
            }
            NotificationMessage(message.timestamp, sender?.name?.toString()?.take(128), text.take(2000), outgoing)
        }
        val shortcut = notification.shortcutId?.takeIf { it.isNotBlank() && it.length <= 256 }
        fun field(key: String) = extras.get(key)?.toString()?.takeIf { it.length in 1..64 }
        val route = when (app) {
            "com.Slack" -> route(app, field("team_id") ?: field("teamId"), field("channel_id") ?: field("channelId"), shortcut, tag)
            "com.discord" -> route(app, field("guild_id") ?: field("guildId"), field("channel_id") ?: field("channelId"), shortcut, tag)
            "org.telegram.messenger", "org.telegram.messenger.web" -> {
                if (style == null || style.isGroupConversation || style.conversationTitle != null) null
                else {
                    val people = extras.getParcelableArrayList<android.app.Person>(Notification.EXTRA_PEOPLE_LIST)
                    val uri = (people.orEmpty().mapNotNull { it.uri } + extras.getStringArray(Notification.EXTRA_PEOPLE).orEmpty())
                        .distinct().singleOrNull()
                    uri?.takeIf { it.matches(Regex("tel:\\+[1-9][0-9]{6,14}")) }?.removePrefix("tel:")
                }
            }
            else -> null
        }
        val title = style?.conversationTitle?.toString()?.takeIf { it.isNotBlank() }
            ?: if (style?.isGroupConversation == false && messages.lastOrNull()?.outgoing == true) {
                messages.lastOrNull { !it.outgoing }?.sender
            } else null
        Chat(shortcut ?: route, title?.take(160), messages, route)
    }.getOrNull()

    // Never derive the destination from a message's text, sender name or embedded links.
    fun route(app: String, scope: String?, channel: String?, shortcut: String?, tag: String?): String? {
        val pattern = when (app) {
            "com.Slack" -> Regex("(T[A-Z0-9]{8,16})[:/_-]([CDG][A-Z0-9]{8,16})")
            "com.discord" -> Regex("(@me|[1-9][0-9]{15,19})[:/_-]([1-9][0-9]{15,19})")
            else -> return null
        }
        return listOfNotNull("$scope/$channel", shortcut, tag).mapNotNull { pattern.matchEntire(it) }
            .map { "${it.groupValues[1]}/${it.groupValues[2]}" }.distinct().singleOrNull()
    }

    /** The last message's sender photo (MessagingStyle), else the large icon most apps set to the contact's photo. */
    fun avatarBase64(context: Context, notification: Notification): String? {
        val style = runCatching { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification) }.getOrNull()
        val personIcon = style?.messages?.lastOrNull()?.person?.icon?.let { icon ->
            runCatching { icon.loadDrawable(context) }.getOrNull()
        }
        val drawable = personIcon ?: notification.getLargeIcon()?.let { load(context, it) } ?: return null
        Log.d(TAG, "avatar from ${if (personIcon != null) "person" else "large icon"}")
        return encode(scaledSquare(drawable, AVATAR_PX), Bitmap.CompressFormat.PNG, 100)
    }

    /** BigPicture's image, else the last message's image when its URI is readable. Downscaled to [PICTURE_MAX_PX]. */
    fun pictureBase64(context: Context, notification: Notification): String? {
        val extras = notification.extras
        @Suppress("DEPRECATION") // the typed overload is API 33+, and this runs from 29
        val bitmap = extras.getParcelable<Bitmap>(Notification.EXTRA_PICTURE)
            ?: (if (Build.VERSION.SDK_INT >= 31) @Suppress("DEPRECATION") extras.getParcelable<Icon>(Notification.EXTRA_PICTURE_ICON) else null)
                ?.let { load(context, it)?.let(::toBitmap) }
            ?: messageImage(context, notification)
            ?: return null
        return encode(scaledToFit(bitmap, PICTURE_MAX_PX), Bitmap.CompressFormat.JPEG, 70)
            ?.takeIf { it.length <= NotificationPostedPayload.MAX_PICTURE_BASE64_CHARS }
    }

    private fun messageImage(context: Context, notification: Notification): Bitmap? {
        val style = runCatching { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification) }.getOrNull()
        val message = style?.messages?.lastOrNull() ?: return null
        val uri = message.dataUri ?: return null
        if (message.dataMimeType?.startsWith("image/") != true) return null
        return try {
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
        } catch (e: Exception) {
            Log.d(TAG, "message image not readable: ${e.javaClass.simpleName}") // usually granted to System UI only
            null
        }
    }

    /** The app's buttons that need no typed input; the reply action has its own path. */
    fun actions(notification: Notification): List<NotificationActionInfo>? =
        notification.actions?.withIndex()
            ?.filter { (_, action) -> action.remoteInputs.isNullOrEmpty() && !action.title.isNullOrBlank() }
            ?.take(MAX_ACTIONS)
            ?.map { (index, action) -> NotificationActionInfo(index, action.title.toString().take(40)) }
            ?.takeIf { it.isNotEmpty() }

    /** The web links in the notification's text, at most [NotificationPostedPayload.MAX_LINKS]: the app's own links first,
     *  in reading order (an email's "view it on GitHub" carries its address only in a span), then addresses written out. */
    fun links(notification: Notification): List<String>? {
        val texts = listOfNotNull(
            notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT),
            notification.extras.getCharSequence(Notification.EXTRA_TEXT)
        )
        val spanned = texts.flatMap { text ->
            (text as? Spanned)?.let { s -> s.getSpans(0, s.length, URLSpan::class.java).sortedBy(s::getSpanStart).map { it.url } }
                .orEmpty()
        }
        return webLinks(spanned + texts.flatMap { linksInText(it.toString()) })
    }

    private val urlPattern = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)

    /** Addresses written out in [text], without the punctuation that ends the sentence around them. */
    fun linksInText(text: String): List<String> = urlPattern.findAll(text).map { match ->
        var url = match.value.trimEnd('.', ',', ';', ':', '!', '?')
        // A closing parenthesis belongs to the address only when it opened one (Wikipedia's "Foo_(bar)").
        while (url.endsWith(")") && url.count { it == '(' } < url.count { it == ')' }) url = url.dropLast(1).trimEnd('.', ',', ';', ':', '!', '?')
        url
    }.toList()

    /** `http` and `https` only, each once and short enough to open, at most [NotificationPostedPayload.MAX_LINKS]. */
    fun webLinks(candidates: List<String>): List<String>? = candidates
        .filter { it.length <= 2048 && (it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)) }
        .distinct()
        .take(NotificationPostedPayload.MAX_LINKS)
        .takeIf { it.isNotEmpty() }

    /** The app's own canned replies (`RemoteInput.choices`), then the system's smart replies for this notification. */
    fun smartReplies(notification: Notification, ranking: NotificationListenerService.Ranking?, replyAction: Notification.Action?): List<String>? {
        val choices = replyAction?.remoteInputs?.flatMap { it.choices?.toList().orEmpty() }.orEmpty()
        val suggested = ranking?.smartReplies.orEmpty()
        return (choices + suggested).map { it.toString().trim().take(60) }.filter { it.isNotEmpty() }.distinct()
            .take(MAX_SMART_REPLIES).takeIf { it.isNotEmpty() }
    }

    private val liveCategories = setOf(
        Notification.CATEGORY_CALL, Notification.CATEGORY_NAVIGATION, Notification.CATEGORY_STOPWATCH,
        Notification.CATEGORY_ALARM, Notification.CATEGORY_PROGRESS
    )

    /** Whether a notification is worth following live, from its plain facts (kept free of Android objects for tests):
     *  promoted, showing progress or a chronometer, or a call/navigation/stopwatch/alarm. Plain persistent ones
     *  ("VPN on", "Shizuku running") are none of these, so they stay out. */
    fun qualifies(promoted: Boolean, category: String?, progressMax: Int, indeterminate: Boolean, chronometer: Boolean): Boolean =
        promoted || progressMax > 0 || indeterminate || chronometer || category in liveCategories

    /** `live.kind` for a qualifying notification: the three kinds every receiver draws, else `ongoing`. */
    fun liveKind(category: String?, progressMax: Int, indeterminate: Boolean, chronometer: Boolean): String = when {
        category == Notification.CATEGORY_CALL -> "call"
        progressMax > 0 || indeterminate -> "progress"
        chronometer -> "timer"
        else -> "ongoing"
    }

    /** The live state of an ongoing (or progress) notification, or `null` when it is not one to follow. */
    fun live(notification: Notification): NotificationLive? {
        val extras = notification.extras
        val promoted = Build.VERSION.SDK_INT >= 36 && notification.flags and Notification.FLAG_PROMOTED_ONGOING != 0
        val progressMax = extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0)
        val indeterminate = extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false)
        val chronometer = extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)
        val ongoing = notification.flags and Notification.FLAG_ONGOING_EVENT != 0
        if (!ongoing && progressMax <= 0) return null
        if (!qualifies(promoted, notification.category, progressMax, indeterminate, chronometer)) return null
        return NotificationLive(
            kind = liveKind(notification.category, progressMax, indeterminate, chronometer),
            progress = extras.getInt(Notification.EXTRA_PROGRESS, 0).takeIf { progressMax > 0 },
            max = progressMax.takeIf { it > 0 },
            indeterminate = indeterminate.takeIf { it },
            chronometerBase = notification.`when`.takeIf { chronometer && it > 0 },
            category = notification.category,
            countDown = extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN, false).takeIf { it },
            promoted = promoted.takeIf { it }
        )
    }

    private fun load(context: Context, icon: Icon): Drawable? = try {
        icon.loadDrawable(context)
    } catch (e: Exception) {
        Log.d(TAG, "icon not readable: ${e.javaClass.simpleName}")
        null
    }

    private fun toBitmap(drawable: Drawable): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) return drawable.bitmap
        val width = drawable.intrinsicWidth.takeIf { it > 0 } ?: PICTURE_MAX_PX
        val height = drawable.intrinsicHeight.takeIf { it > 0 } ?: PICTURE_MAX_PX
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        drawable.setBounds(0, 0, width, height)
        drawable.draw(canvas)
        return bitmap
    }

    private fun scaledSquare(drawable: Drawable, size: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(canvas)
        return bitmap
    }

    private fun scaledToFit(bitmap: Bitmap, maxPx: Int): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= maxPx) return bitmap
        val scale = maxPx.toFloat() / longest
        return Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1),
            (bitmap.height * scale).toInt().coerceAtLeast(1), true)
    }

    private fun encode(bitmap: Bitmap, format: Bitmap.CompressFormat, quality: Int): String? = try {
        val stream = ByteArrayOutputStream()
        bitmap.compress(format, quality, stream)
        Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP)
    } catch (e: Exception) {
        null
    }
}
