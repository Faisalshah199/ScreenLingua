package com.screenlingua.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.screenlingua.app.R
import com.screenlingua.app.data.model.ControlStyle
import com.screenlingua.app.data.model.SupportedLanguages
import com.screenlingua.app.service.TranslatorRuntimeStatus

@Composable
fun MasterControlCard(
    serviceEnabled: Boolean,
    controlStyle: ControlStyle,
    runtimeStatus: TranslatorRuntimeStatus,
    targetLanguageCode: String,
    onToggleService: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val isActive = runtimeStatus.isServiceRunning
    val containerColor = if (isActive) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val contentColor = if (isActive) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    val triggerName = if (controlStyle == ControlStyle.SIDE_EDGE_BAR) "side edge bar" else "floating bubble"
    val statusText = when {
        !isActive -> "Off • Switch on to dock the $triggerName"
        runtimeStatus.isPaused -> "Paused • Tap $triggerName to resume"
        runtimeStatus.isLiveOcrActive ->
            "Live Comics/OCR (${runtimeStatus.lastTranslatedCount} blocks) → ${SupportedLanguages.displayNameFor(targetLanguageCode)}"
        runtimeStatus.isLiveModeActive ->
            "Live Translating (${runtimeStatus.lastTranslatedCount} blocks) → ${SupportedLanguages.displayNameFor(targetLanguageCode)}"
        runtimeStatus.isOverlayActive ->
            "Translated (${runtimeStatus.lastTranslatedCount} blocks) → ${SupportedLanguages.displayNameFor(targetLanguageCode)}"
        else -> "Active ($triggerName) • Target: ${SupportedLanguages.displayNameFor(targetLanguageCode)}"
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    Color(0xFF1D4ED8),
                                    Color(0xFF0F766E)
                                )
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_bubble_translate),
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(26.dp)
                    )
                }

                Spacer(modifier = Modifier.width(14.dp))

                Column {
                    Text(
                        text = if (controlStyle == ControlStyle.SIDE_EDGE_BAR) {
                            "Side Bar Translator"
                        } else {
                            "Floating Translator"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = contentColor
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = contentColor.copy(alpha = 0.82f)
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Switch(
                checked = isActive || serviceEnabled,
                onCheckedChange = onToggleService
            )
        }
    }
}
