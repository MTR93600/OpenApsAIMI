package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationManager

/**
 * The notifications the tick gives back. This is the tick side: pure functions that make the
 * effect. They show nothing. The shell gives each effect to [AimiTickNotifier].
 *
 * The id of an effect is the name of the [NotificationId]. Its arguments are the text and, when the
 * notification ends by itself, the minutes it stays.
 *
 * In this Kotlin interim the tick builds the text (in the language of the user) and the effect
 * carries it. A later step must move the building of the text to the shell: the effect will then
 * carry the values of the text only (a count, a day, an amount).
 */
internal object AimiTickNotifications {

    /** Show the notification [id] with [text], until the user takes it away. */
    fun notify(id: NotificationId, text: String): AimiTickEffect.Notify = AimiTickEffect.Notify(id.name, listOf(text))

    /** Show the notification [id] with [text] for [validMinutes] minutes. */
    fun notify(id: NotificationId, text: String, validMinutes: Int): AimiTickEffect.Notify =
        AimiTickEffect.Notify(id.name, listOf(text, validMinutes.toString()))

    /** Take every notification [id] away. */
    fun dismiss(id: NotificationId): AimiTickEffect.Dismiss = AimiTickEffect.Dismiss(id.name)
}

/**
 * The shell side of [AimiTickNotifications]: shows and takes away the notifications a tick gave
 * back, with the same calls the tick made before. The tick gets no answer: a notification that
 * cannot be shown never changes a decision.
 *
 * @param onPosted told the id of each notification that was really posted, after the post. A post
 * that throws is not told. The engine uses it for one thing: to know that the safe hold alarm is
 * out, so that an alarm that could not be posted is tried again at the next hold.
 */
internal class AimiTickNotifier(
    private val notificationManager: NotificationManager,
    private val onPosted: (NotificationId) -> Unit,
) {

    /**
     * @throws IllegalArgumentException when the id is no [NotificationId] or the arguments are not
     * the ones of [AimiTickNotifications]. The caller reports it.
     */
    fun notify(effect: AimiTickEffect.Notify) {
        val id = NotificationId.valueOf(effect.id)
        when (effect.args.size) {
            1    -> notificationManager.post(id = id, text = effect.args[0])
            2    -> notificationManager.post(id = id, text = effect.args[0], validMinutes = effect.args[1].toInt())
            else -> throw IllegalArgumentException("the notification ${effect.id} has ${effect.args.size} arguments")
        }
        onPosted(id)
    }

    /** @throws IllegalArgumentException when the id is no [NotificationId]. The caller reports it. */
    fun dismiss(effect: AimiTickEffect.Dismiss) {
        notificationManager.dismiss(NotificationId.valueOf(effect.id))
    }
}
