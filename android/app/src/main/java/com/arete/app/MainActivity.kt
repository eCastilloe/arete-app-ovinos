package com.arete.app

import android.os.Bundle
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import com.arete.app.alerts.AlertScheduler
import com.arete.app.ui.components.NotificationPermissionRequest
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.arete.app.alerts.WeaningNotificationTarget
import com.arete.app.ui.navigation.AreteNavHost
import com.arete.app.ui.theme.AreteTheme
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChangedBy
import com.arete.app.ui.components.RanchWorkspace

class MainActivity : ComponentActivity() {
    private var pendingWeaning by mutableStateOf<WeaningNotificationTarget?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingWeaning = WeaningNotificationTarget.fromLaunch(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        WeaningNotificationTarget.save(pendingWeaning, outState)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Al recrearse, el Intent es el del primer arranque: el aviso pendiente sale del estado
        // guardado (si aún no se abría), nunca otra vez de los extras ya atendidos.
        pendingWeaning = if (savedInstanceState != null) WeaningNotificationTarget.fromState(savedInstanceState)
            else WeaningNotificationTarget.fromLaunch(intent)
        enableEdgeToEdge()

        val container = (application as AreteApplication).container
        val authRepository = container.authRepository

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                authRepository.isLoggedIn.collectLatest { loggedIn ->
                    if (loggedIn) authRepository.validateSession()
                }
            }
        }

        lifecycleScope.launch {
            var previous: String? = null
            container.activeRanch.context.distinctUntilChangedBy { it?.key }.collectLatest { ranch ->
                if (ranch == null || (previous != null && previous != ranch.key)) container.alertRunner.clear()
                previous = ranch?.key
                if (ranch != null) AlertScheduler.runNow(this@MainActivity)
            }
        }

        setContent {
            AreteTheme {
                val isLoggedIn by authRepository.isLoggedIn.collectAsState(initial = null)
                val ranch by container.activeRanch.context.collectAsState(initial = null)
                RanchWorkspace(isLoggedIn, ranch, container.activeRanch::choose) {
                    AreteNavHost(isLoggedIn = isLoggedIn, weaningTarget = pendingWeaning,
                        activeRanchId = ranch?.ranch?.ranchId, onWeaningTargetConsumed = {
                            pendingWeaning = null
                            WeaningNotificationTarget.clear(intent)
                        })
                }
                // HU-39: con sesión se revisan los avisos; al salir se quitan los del rancho.
                when (isLoggedIn) {
                    true -> NotificationPermissionRequest { granted -> if (granted) AlertScheduler.runNow(this) }
                    false -> LaunchedEffect(Unit) { container.alertRunner.clear() }
                    null -> Unit
                }
            }
        }
    }
}
