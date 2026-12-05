package com.focusmax.app

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.provider.Settings

/**
 * Toda la lógica de FOCUS MAX. Sin servicios ni hilos: solo llamadas
 * puntuales a las API oficiales al activar y desactivar.
 */
class FocusController(context: Context) {

    private val appContext: Context = context.applicationContext
    private val nm: NotificationManager =
        appContext.getSystemService(NotificationManager::class.java)
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    val hasPolicyAccess: Boolean
        get() = nm.isNotificationPolicyAccessGranted

    val canWriteSettings: Boolean
        get() = Settings.System.canWrite(appContext)

    val isActive: Boolean
        get() = prefs.getBoolean(KEY_ACTIVE, false)

    val selectedPackage: String?
        get() = prefs.getString(KEY_APP_PACKAGE, null)

    val selectedLabel: String?
        get() = prefs.getString(KEY_APP_LABEL, null)

    var screenPermissionAsked: Boolean
        get() = prefs.getBoolean(KEY_SCREEN_ASKED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_SCREEN_ASKED, value).apply()
        }

    fun selectApp(packageName: String, label: String) {
        prefs.edit()
            .putString(KEY_APP_PACKAGE, packageName)
            .putString(KEY_APP_LABEL, label)
            .apply()
    }

    fun clearApp() {
        prefs.edit().remove(KEY_APP_PACKAGE).remove(KEY_APP_LABEL).apply()
    }

    /** Activa el modo. Devuelve false si no pudo aplicarse (y deja todo restaurado). */
    fun activate(): Boolean {
        if (!hasPolicyAccess) return false
        if (isActive) return true

        val policy = nm.notificationPolicy
        val resolver = appContext.contentResolver

        // Solo se amplía el tiempo de pantalla si hay permiso y el actual es menor.
        var timeoutToRestore = TIMEOUT_UNCHANGED
        if (canWriteSettings) {
            val current = Settings.System.getInt(
                resolver, Settings.System.SCREEN_OFF_TIMEOUT, 60_000
            )
            if (current in 0 until FOCUS_SCREEN_TIMEOUT_MS) timeoutToRestore = current
        }

        // Se guarda el estado original ANTES de modificar nada.
        prefs.edit()
            .putInt(KEY_PREV_FILTER, nm.currentInterruptionFilter)
            .putInt(KEY_PREV_CATEGORIES, policy.priorityCategories)
            .putInt(KEY_PREV_CALLS, policy.priorityCallSenders)
            .putInt(KEY_PREV_MESSAGES, policy.priorityMessageSenders)
            .putInt(KEY_PREV_EFFECTS, policy.suppressedVisualEffects)
            .putInt(KEY_PREV_CONVERSATIONS, conversationSenders(policy))
            .putInt(KEY_PREV_TIMEOUT, timeoutToRestore)
            .putBoolean(KEY_ACTIVE, true)
            .commit()

        return try {
            nm.setNotificationPolicy(focusPolicy())
            nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
            if (timeoutToRestore != TIMEOUT_UNCHANGED) {
                Settings.System.putInt(
                    resolver, Settings.System.SCREEN_OFF_TIMEOUT, FOCUS_SCREEN_TIMEOUT_MS
                )
            }
            true
        } catch (e: SecurityException) {
            deactivate()
            false
        }
    }

    /**
     * Restaura lo que FOCUS MAX modificó. Devuelve false si algo no pudo
     * restaurarse automáticamente (por ejemplo, si se revocó un permiso).
     */
    fun deactivate(restoreFilter: Boolean = true): Boolean {
        var complete = true

        if (hasPolicyAccess) {
            try {
                if (prefs.contains(KEY_PREV_CATEGORIES)) {
                    nm.setNotificationPolicy(
                        buildPolicy(
                            prefs.getInt(KEY_PREV_CATEGORIES, 0),
                            prefs.getInt(KEY_PREV_CALLS, 0),
                            prefs.getInt(KEY_PREV_MESSAGES, 0),
                            prefs.getInt(KEY_PREV_EFFECTS, 0),
                            prefs.getInt(KEY_PREV_CONVERSATIONS, 0)
                        )
                    )
                }
                if (restoreFilter) {
                    val saved = prefs.getInt(
                        KEY_PREV_FILTER, NotificationManager.INTERRUPTION_FILTER_ALL
                    )
                    nm.setInterruptionFilter(
                        if (saved == NotificationManager.INTERRUPTION_FILTER_UNKNOWN)
                            NotificationManager.INTERRUPTION_FILTER_ALL
                        else saved
                    )
                }
            } catch (e: SecurityException) {
                complete = false
            }
        } else {
            complete = false
        }

        val previousTimeout = prefs.getInt(KEY_PREV_TIMEOUT, TIMEOUT_UNCHANGED)
        if (previousTimeout != TIMEOUT_UNCHANGED) {
            if (canWriteSettings) {
                try {
                    Settings.System.putInt(
                        appContext.contentResolver,
                        Settings.System.SCREEN_OFF_TIMEOUT,
                        previousTimeout
                    )
                } catch (e: SecurityException) {
                    complete = false
                }
            } else {
                complete = false
            }
        }

        val editor = prefs.edit().putBoolean(KEY_ACTIVE, false)
        SAVED_KEYS.forEach { editor.remove(it) }
        editor.commit()
        return complete
    }

    /**
     * Si el estado guardado dice "activo" pero No molestar ya no es el nuestro
     * (el usuario lo cambió o se revocó el permiso), se limpia sin pisar
     * lo que el usuario puso. Devuelve true si hubo que limpiar.
     */
    fun reconcile(): Boolean {
        if (!isActive) return false
        val filter = nm.currentInterruptionFilter
        val stillOurs = hasPolicyAccess && (
            filter == NotificationManager.INTERRUPTION_FILTER_PRIORITY ||
                filter == NotificationManager.INTERRUPTION_FILTER_UNKNOWN
            )
        if (stillOurs) return false
        deactivate(restoreFilter = false)
        return true
    }

    private fun focusPolicy(): NotificationManager.Policy {
        val conversations =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                NotificationManager.Policy.CONVERSATION_SENDERS_NONE
            else 0
        return buildPolicy(
            categories = NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS or
                NotificationManager.Policy.PRIORITY_CATEGORY_MEDIA or
                NotificationManager.Policy.PRIORITY_CATEGORY_CALLS or
                NotificationManager.Policy.PRIORITY_CATEGORY_REPEAT_CALLERS,
            calls = NotificationManager.Policy.PRIORITY_SENDERS_STARRED,
            messages = NotificationManager.Policy.PRIORITY_SENDERS_STARRED,
            effects = NotificationManager.Policy.SUPPRESSED_EFFECT_PEEK,
            conversations = conversations
        )
    }

    private fun buildPolicy(
        categories: Int,
        calls: Int,
        messages: Int,
        effects: Int,
        conversations: Int
    ): NotificationManager.Policy =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            NotificationManager.Policy(categories, calls, messages, effects, conversations)
        } else {
            NotificationManager.Policy(categories, calls, messages, effects)
        }

    private fun conversationSenders(p: NotificationManager.Policy): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) p.priorityConversationSenders else 0

    private companion object {
        const val PREFS = "focusmax_state"
        const val KEY_ACTIVE = "active"
        const val KEY_APP_PACKAGE = "app_package"
        const val KEY_APP_LABEL = "app_label"
        const val KEY_SCREEN_ASKED = "screen_permission_asked"
        const val KEY_PREV_FILTER = "prev_filter"
        const val KEY_PREV_CATEGORIES = "prev_categories"
        const val KEY_PREV_CALLS = "prev_calls"
        const val KEY_PREV_MESSAGES = "prev_messages"
        const val KEY_PREV_EFFECTS = "prev_effects"
        const val KEY_PREV_CONVERSATIONS = "prev_conversations"
        const val KEY_PREV_TIMEOUT = "prev_timeout"

        const val TIMEOUT_UNCHANGED = -2
        const val FOCUS_SCREEN_TIMEOUT_MS = 30 * 60 * 1000

        val SAVED_KEYS = arrayOf(
            KEY_PREV_FILTER, KEY_PREV_CATEGORIES, KEY_PREV_CALLS, KEY_PREV_MESSAGES,
            KEY_PREV_EFFECTS, KEY_PREV_CONVERSATIONS, KEY_PREV_TIMEOUT
        )
    }
}
