package com.arete.app.alerts

import android.app.PendingIntent
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import android.content.Intent
import org.junit.Assert.*
import org.junit.Test

/** Comprueba el mismo Intent que recibe el PendingIntent de la notificación real (CA-11.4). */
class WeaningNotificationIntentTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val ranch = "00000000-0000-4000-8000-000000000001"
    private val lamb = "00000000-0000-4000-8000-000000000035"
    private fun alert(id: String = lamb) = Alert(AlertType.WEANING_DUE, id, id, "QA-35",
        "Destete pendiente: QA-35", "Confirmar destete", ranch)

    @Test fun notificationCarriesLambAndRanchForColdAndWarmActivity() {
        val intent = alertOpenIntent(context, alert())
        assertEquals(WeaningNotificationTarget(ranch, lamb), WeaningNotificationTarget.fromIntent(intent))
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP != 0)
        assertEquals("com.arete.app.MainActivity", intent.component?.className)
        WeaningNotificationTarget.clear(intent)
        assertNull(WeaningNotificationTarget.fromIntent(intent))
    }

    @Test fun reopeningFromRecentsOrRecreatingDoesNotReopenAnAttendedWeaning() {
        val intent = alertOpenIntent(context, alert())
        assertEquals(WeaningNotificationTarget(ranch, lamb), WeaningNotificationTarget.fromLaunch(intent))
        // Recientes entrega el Intent original, con sus extras, marcado como de historial.
        intent.addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        assertNull(WeaningNotificationTarget.fromLaunch(intent))
        // Un aviso que todavía no se abría sobrevive a la recreación por el estado guardado.
        val state = android.os.Bundle()
        WeaningNotificationTarget.save(WeaningNotificationTarget(ranch, lamb), state)
        assertEquals(WeaningNotificationTarget(ranch, lamb), WeaningNotificationTarget.fromState(state))
        val consumed = android.os.Bundle()
        WeaningNotificationTarget.save(null, consumed)
        assertNull(WeaningNotificationTarget.fromState(consumed))
    }

    @Test fun twoLambsNeverOverwriteEachOthersPendingIntent() {
        val other = "00000000-0000-4000-8000-000000000036"
        // Incluso un requestCode idéntico conserva dos PendingIntent distintos gracias a data.
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val first = PendingIntent.getActivity(context, 35, alertOpenIntent(context, alert()), flags)
        val second = PendingIntent.getActivity(context, 35, alertOpenIntent(context, alert(other)), flags)
        try { assertNotEquals(first, second) } finally { first.cancel(); second.cancel() }
    }

    @Test fun birthNotificationsDoNotOpenAWeaningForm() {
        val intent = alertOpenIntent(context, alert().copy(type = AlertType.BIRTH_WINDOW_STARTED))
        assertNull(WeaningNotificationTarget.fromIntent(intent))
    }
}
