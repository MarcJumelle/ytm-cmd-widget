package com.ytm.cmdwidget

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.glance.appwidget.updateAll
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private var hasListenerPermission by mutableStateOf(false)
    private var statusMessage by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        refreshPermissionState()

        setContent {
            SetupScreen(
                hasListenerPermission = hasListenerPermission,
                statusMessage = statusMessage,
                onOpenPermissions = {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                },
                onForceSync = {
                    if (!hasListenerPermission) {
                        statusMessage = "Active d'abord l'accès aux notifications."
                        return@SetupScreen
                    }
                    statusMessage = "Synchronisation en cours..."
                    lifecycleScope.launch {
                        val style = withContext(Dispatchers.IO) {
                            MusicListenerService.syncWithActiveMediaSessionSuspend(this@MainActivity)
                            MusicRepository.getActiveStyle(this@MainActivity)
                        }
                        SuggestionsWorker.enqueue(this@MainActivity, style = style, forceNetwork = false)
                        YtmGlanceWidget().updateAll(this@MainActivity)
                        statusMessage = "Widget synchronisé ($style)."
                    }
                }
            )
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionState()
    }

    private fun refreshPermissionState() {
        hasListenerPermission = NotificationManagerCompat
            .getEnabledListenerPackages(this)
            .contains(packageName)
    }
}

@Composable
fun SetupScreen(
    hasListenerPermission: Boolean,
    statusMessage: String?,
    onOpenPermissions: () -> Unit,
    onForceSync: () -> Unit
) {
    val cmdGreen = Color(0xFF38B05A)
    val muted = Color(0xFF8A8A8A)
    val statusColor = if (hasListenerPermission) cmdGreen else Color(0xFFE06C75)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.Start
    ) {
        Text(
            text = "> YTM_CMD // V2.0",
            color = cmdGreen,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace
        )
        Spacer(modifier = Modifier.height(12.dp))

        Box(
            modifier = Modifier
                .background(Color(0xFF141414), RoundedCornerShape(8.dp))
                .border(1.dp, statusColor, RoundedCornerShape(8.dp))
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Text(
                text = if (hasListenerPermission) "● ACCÈS NOTIFICATIONS : ACTIF" else "● ACCÈS NOTIFICATIONS : INACTIF",
                color = statusColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
        }

        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "1. Autorise l'accès aux notifications pour capter YouTube Music en direct.\n2. Place « YTM CMD Widget » sur l'écran d'accueil.\n3. Redimensionne en 4×2 (compact) ou 4×3 (complet avec pochettes).",
            color = Color(0xFFCCCCCC),
            fontSize = 14.sp,
            fontFamily = FontFamily.Monospace,
            lineHeight = 21.sp
        )
        Spacer(modifier = Modifier.height(24.dp))
        Button(
            onClick = onOpenPermissions,
            colors = ButtonDefaults.buttonColors(containerColor = cmdGreen),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = if (hasListenerPermission) "GÉRER ACCÈS NOTIFICATIONS" else "AUTORISER ACCÈS NOTIFICATIONS",
                color = Color.Black,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
        Button(
            onClick = onForceSync,
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1A1A1A)),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "SYNCHRONISER LE WIDGET",
                color = cmdGreen,
                fontFamily = FontFamily.Monospace
            )
        }

        if (!statusMessage.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = "> $statusMessage",
                color = muted,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}
