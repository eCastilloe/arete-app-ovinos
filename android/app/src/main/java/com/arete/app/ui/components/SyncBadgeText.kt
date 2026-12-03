package com.arete.app.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import com.arete.app.data.model.SyncBadge
import com.arete.app.data.model.SyncState
import com.arete.app.ui.theme.Agave
import com.arete.app.ui.theme.AlertText
import com.arete.app.ui.theme.InkSecondary

/**
 * HU-43: estado de sincronización de un registro, con icono y texto (no solo color) para que se
 * entienda también con mala luz o sin distinguir colores (RNF-04).
 */
@Composable
fun SyncBadgeText(badge: SyncBadge, modifier: Modifier = Modifier, detailed: Boolean = false) {
    val (icon, color) = when (badge.state) {
        SyncState.PENDING -> "⏳" to InkSecondary
        SyncState.SYNCED -> "✓" to Agave
        SyncState.REJECTED -> "⚠" to AlertText
    }
    val text = if (!detailed) badge.label else when (badge.state) {
        SyncState.PENDING -> "${badge.label}: se guardó en el celular y se enviará solo cuando haya señal."
        SyncState.SYNCED -> "${badge.label}: el cambio ya está en el servidor."
        SyncState.REJECTED -> "${badge.label}. Lo capturado se conserva en este celular."
    }
    Text("$icon $text", modifier = modifier, color = color, style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.SemiBold)
}
