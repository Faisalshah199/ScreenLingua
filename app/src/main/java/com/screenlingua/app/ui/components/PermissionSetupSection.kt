package com.screenlingua.app.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.screenlingua.app.R
import com.screenlingua.app.ui.theme.SuccessGreen
import com.screenlingua.app.ui.theme.SuccessGreenContainer
import com.screenlingua.app.ui.theme.WarningAmber
import com.screenlingua.app.ui.theme.WarningAmberContainer
import com.screenlingua.app.util.PermissionStatus

@Composable
fun PermissionSetupSection(
    permissions: PermissionStatus,
    onOpenOverlaySettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenAppInfoSettings: () -> Unit,
    onRequestNotifications: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        SectionHeader(
            title = "Permissions Setup",
            subtitle = if (permissions.allCoreGranted) {
                "All core permissions live and active"
            } else {
                "Tap any item below to complete setup"
            }
        )

        Spacer(modifier = Modifier.height(8.dp))

        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            )
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                PermissionRow(
                    iconRes = R.drawable.ic_ui_layers,
                    iconVector = null,
                    title = "Display over other apps",
                    description = "Required for the slide-out Side Bar and quick controls",
                    granted = permissions.overlayGranted,
                    pillLabel = if (permissions.overlayGranted) "Granted" else "Setup",
                    onClick = onOpenOverlaySettings
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                )
                PermissionRow(
                    iconRes = R.drawable.ic_ui_accessibility,
                    iconVector = null,
                    title = "Accessibility Service",
                    description = when {
                        permissions.accessibilityRunning ->
                            "Live & connected • 100% opaque masks and instant scroll sync ready"
                        permissions.accessibilityNeedsRestart ->
                            "Listed in Android Settings but disconnected after update — toggle off & on once"
                        else ->
                            "Required for 100% solid opaque text replacement and zero-flicker live scrolling"
                    },
                    granted = permissions.accessibilityRunning,
                    pillLabel = when {
                        permissions.accessibilityRunning -> "Active"
                        permissions.accessibilityNeedsRestart -> "Restart"
                        else -> "Setup"
                    },
                    onClick = onOpenAccessibilitySettings
                )

                if (!permissions.accessibilityRunning) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                        shape = RoundedCornerShape(14.dp),
                        color = WarningAmberContainer.copy(alpha = 0.72f)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp)
                        ) {
                            Text(
                                text = if (permissions.accessibilityNeedsRestart) {
                                    "Service disconnected after APK update"
                                } else {
                                    "Android 13–15 sideload tip"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = WarningAmber
                            )
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = if (permissions.accessibilityNeedsRestart) {
                                    "Open Accessibility Settings, switch ScreenLingua OFF and back ON to restore 100% opaque live mode."
                                } else {
                                    "If Accessibility is grayed out (Restricted Setting), tap App Info → ⋮ (top-right) → Allow restricted settings, then enable Accessibility."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = onOpenAppInfoSettings,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("App Info")
                                }
                                OutlinedButton(
                                    onClick = onOpenAccessibilitySettings,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Accessibility")
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                )
                PermissionRow(
                    iconRes = null,
                    iconVector = Icons.Rounded.Notifications,
                    title = "Notifications",
                    description = "Keeps the foreground service alive with quick shade controls",
                    granted = permissions.notificationsGranted,
                    pillLabel = if (permissions.notificationsGranted) "Granted" else "Setup",
                    onClick = onRequestNotifications
                )
            }
        }
    }
}

@Composable
private fun PermissionRow(
    @DrawableRes iconRes: Int?,
    iconVector: ImageVector?,
    title: String,
    description: String,
    granted: Boolean,
    pillLabel: String,
    onClick: () -> Unit
) {
    val iconTint = if (granted) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (iconRes != null) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(24.dp)
            )
        } else if (iconVector != null) {
            Icon(
                imageVector = iconVector,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(24.dp)
            )
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                StatusPill(granted = granted, label = pillLabel)
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.width(6.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = "Open settings",
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun StatusPill(granted: Boolean, label: String) {
    val bg = if (granted) SuccessGreenContainer else WarningAmberContainer
    val fg = if (granted) SuccessGreen else WarningAmber
    val badgeIcon = if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.Warning

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = bg
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Icon(
                imageVector = badgeIcon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(12.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = fg
            )
        }
    }
}

@Composable
fun SectionHeader(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.padding(horizontal = 4.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground
        )
        if (!subtitle.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
