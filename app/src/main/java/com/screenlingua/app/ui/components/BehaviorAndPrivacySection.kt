package com.screenlingua.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.screenlingua.app.R
import com.screenlingua.app.data.model.CaptureEngineMode
import com.screenlingua.app.data.model.OcrScript

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BehaviorAndPrivacySection(
    liveScrollTranslation: Boolean,
    captureEngineMode: CaptureEngineMode,
    bilingualMode: Boolean,
    skipNavigationChrome: Boolean,
    autoTranslateAppCount: Int,
    ocrFallbackEnabled: Boolean,
    isMediaProjectionReady: Boolean,
    ocrScript: OcrScript,
    excludedAppCount: Int,
    cacheEntryCount: Int,
    onToggleLiveScroll: (Boolean) -> Unit,
    onSelectCaptureEngineMode: (CaptureEngineMode) -> Unit,
    onToggleBilingualMode: (Boolean) -> Unit,
    onToggleSkipNavChrome: (Boolean) -> Unit,
    onOpenAutoTranslateApps: () -> Unit,
    onToggleOcrFallback: (Boolean) -> Unit,
    onRequestMediaProjection: () -> Unit,
    onSelectOcrScript: (OcrScript) -> Unit,
    onOpenExclusionList: () -> Unit,
    onClearCache: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        SectionHeader(
            title = "Live Translation & Smart Controls",
            subtitle = "Chrome-style live scrolling for both text feeds and comics/images"
        )

        Spacer(modifier = Modifier.height(8.dp))

        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            )
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Live doom-scroll translation
                ToggleSettingRow(
                    iconRes = R.drawable.ic_ui_auto_awesome,
                    iconTint = MaterialTheme.colorScheme.primary,
                    title = "Live doom-scroll translation",
                    subtitle = "Tracks scrolling in real time across feeds, comics, and images and auto-updates when you pause",
                    checked = liveScrollTranslation,
                    onCheckedChange = onToggleLiveScroll
                )

                SectionDivider()

                // Capture Engine selector: Smart Auto vs Live Comics/OCR
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    Text(
                        text = "Capture Engine",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Use Smart Auto for normal apps, or Comics / OCR for image speech bubbles, memes, games, and Facebook Lite",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    val modes = CaptureEngineMode.entries
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        modes.forEachIndexed { index, mode ->
                            SegmentedButton(
                                shape = SegmentedButtonDefaults.itemShape(
                                    index = index,
                                    count = modes.size
                                ),
                                selected = captureEngineMode == mode,
                                onClick = { onSelectCaptureEngineMode(mode) },
                                label = { Text(mode.shortLabel) }
                            )
                        }
                    }
                }

                SectionDivider()

                // Bilingual compare mode
                ToggleSettingRow(
                    iconRes = R.drawable.ic_bubble_translate,
                    iconTint = MaterialTheme.colorScheme.secondary,
                    title = "Bilingual compare mode",
                    subtitle = "Shows a subtle original-text line above each translation",
                    checked = bilingualMode,
                    onCheckedChange = onToggleBilingualMode
                )

                SectionDivider()

                // Skip app headers / logos / bottom nav
                ToggleSettingRow(
                    iconRes = R.drawable.ic_ui_layers,
                    iconTint = MaterialTheme.colorScheme.onSurfaceVariant,
                    title = "Keep app headers & logos clean",
                    subtitle = "Skips top toolbars, logos, and bottom navigation tabs while translating feeds & OCR",
                    checked = skipNavigationChrome,
                    onCheckedChange = onToggleSkipNavChrome
                )

                SectionDivider()

                // Always-translate apps (like Chrome's "Always translate this site")
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenAutoTranslateApps)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_ui_language),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Always-Translate Apps",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = when (autoTranslateAppCount) {
                                0 -> "Auto-start Live Translation whenever you open selected apps"
                                1 -> "1 app set to auto-translate on open"
                                else -> "$autoTranslateAppCount apps set to auto-translate on open"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = "Manage always-translate apps",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                SectionDivider()

                // MediaProjection + ML Kit OCR Fallback
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_ui_scanner),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "OCR fallback (Games & Images)",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Uses MediaProjection + ML Kit OCR when apps hide text nodes",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = ocrFallbackEnabled,
                            onCheckedChange = onToggleOcrFallback
                        )
                    }

                    if (ocrFallbackEnabled) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = if (isMediaProjectionReady) {
                                    "Screen capture session active"
                                } else {
                                    "Grant capture access for games/images"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            OutlinedButton(onClick = onRequestMediaProjection) {
                                Text(if (isMediaProjectionReady) "Reconnect" else "Grant Capture")
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "OCR Script",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OcrScript.entries.forEach { script ->
                                FilterChip(
                                    selected = ocrScript == script,
                                    onClick = { onSelectOcrScript(script) },
                                    label = { Text(script.label) }
                                )
                            }
                        }
                    }
                }

                SectionDivider()

                // App Exclusion List
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenExclusionList)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_ui_block),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Excluded Apps",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = when (excludedAppCount) {
                                0 -> "Hide bubble automatically in banking or sensitive apps"
                                1 -> "1 app excluded from floating translation"
                                else -> "$excludedAppCount apps excluded from floating translation"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = "Manage excluded apps",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                SectionDivider()

                // LRU Translation Cache status & clear
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_ui_cleaning),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "In-Memory Translation Cache",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "$cacheEntryCount cached phrases (LRU up to 3,000)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(
                        onClick = onClearCache,
                        enabled = cacheEntryCount > 0
                    ) {
                        Text("Clear")
                    }
                }
            }
        }
    }
}

@Composable
private fun ToggleSettingRow(
    iconRes: Int,
    iconTint: androidx.compose.ui.graphics.Color,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(22.dp)
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}

@Composable
private fun SectionDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    )
}
