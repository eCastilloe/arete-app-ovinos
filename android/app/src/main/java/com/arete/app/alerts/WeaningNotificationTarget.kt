package com.arete.app.alerts

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import com.arete.app.MainActivity
import java.util.UUID

/** Un aviso identifica la cría y su rancho; nunca cambia el rancho ni concede permisos. */
data class WeaningNotificationTarget(val ranchId: String, val animalId: String) {
    fun belongsTo(activeRanchId: String?) = ranchId == activeRanchId

    companion object {
        internal const val EXTRA_RANCH = "weaning_ranch_id"
        internal const val EXTRA_ANIMAL = "weaning_animal_id"

        fun fromIntent(intent: Intent?): WeaningNotificationTarget? = fromIds(
            intent?.getStringExtra(EXTRA_RANCH), intent?.getStringExtra(EXTRA_ANIMAL))

        /**
         * Solo un toque real a la notificación abre el destete. Al reabrir desde Recientes Android
         * entrega otra vez el Intent original (con los extras), y ese aviso ya se atendió.
         */
        fun fromLaunch(intent: Intent?): WeaningNotificationTarget? =
            if (intent == null || (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) null
            else fromIntent(intent)

        /** Un aviso que aún no se abre sobrevive a la recreación de la actividad (giro, proceso). */
        fun fromState(state: Bundle?): WeaningNotificationTarget? =
            fromIds(state?.getString(EXTRA_RANCH), state?.getString(EXTRA_ANIMAL))

        fun save(target: WeaningNotificationTarget?, state: Bundle) {
            target ?: return
            state.putString(EXTRA_RANCH, target.ranchId)
            state.putString(EXTRA_ANIMAL, target.animalId)
        }

        internal fun fromIds(ranchId: String?, animalId: String?): WeaningNotificationTarget? {
            fun valid(value: String?) = value != null && runCatching {
                UUID.fromString(value).toString().equals(value, ignoreCase = true)
            }.getOrDefault(false)
            return if (valid(ranchId) && valid(animalId)) WeaningNotificationTarget(ranchId!!, animalId!!) else null
        }

        fun clear(intent: Intent) {
            intent.removeExtra(EXTRA_RANCH)
            intent.removeExtra(EXTRA_ANIMAL)
        }
    }
}

/** También se prueba sin publicar una notificación: es el Intent real del PendingIntent. */
internal fun alertOpenIntent(context: Context, alert: Alert): Intent =
    Intent(context, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .apply {
            if (alert.type == AlertType.WEANING_DUE) {
                WeaningNotificationTarget.fromIds(alert.ranchId, alert.animalId)?.let { target ->
                    data = Uri.Builder().scheme("arete").authority("destete")
                        .appendPath(target.ranchId).appendPath(target.animalId).build()
                    putExtra(WeaningNotificationTarget.EXTRA_RANCH, target.ranchId)
                    putExtra(WeaningNotificationTarget.EXTRA_ANIMAL, target.animalId)
                }
            }
        }
