package uk.co.aaronburt.satellite.app.service

import android.app.Notification

/**
 * Finds the "Reply" button a chat app puts on its message notifications.
 *
 * Chat apps (Google Messages, WhatsApp, Signal, ...) attach an action with a free-form text input to a
 * message notification, so the user can answer from the shade. That action is the only door Android gives
 * another app into a conversation, so this looks for exactly that and nothing else: an action that can be
 * fired ([Notification.Action.actionIntent]) and takes typed text.
 */
internal object ReplyAction {

    /**
     * The reply action of [notification], or `null` if it has none. An action the app marks as a reply
     * (`SEMANTIC_ACTION_REPLY`) wins over any other action that merely takes text.
     */
    fun find(notification: Notification): Notification.Action? {
        val candidates = notification.actions.orEmpty().filter { action ->
            action.actionIntent != null && action.remoteInputs.orEmpty().any { it.allowFreeFormInput }
        }
        return candidates.firstOrNull { it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY }
            ?: candidates.firstOrNull()
    }
}
