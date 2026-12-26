package com.screenlingua.app.ui.components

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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.screenlingua.app.BuildConfig
import com.screenlingua.app.ui.theme.SuccessGreen
import com.screenlingua.app.ui.theme.SuccessGreenContainer
import com.screenlingua.app.ui.theme.WarningAmber
import com.screenlingua.app.ui.theme.WarningAmberContainer
import com.screenlingua.app.update.DownloadProgress
import com.screenlingua.app.update.ReleaseInfo
import java.io.File
import java.util.Locale

sealed interface AppUpdateUiState {
    data object Idle : AppUpdateUiState
    data object Checking : AppUpdateUiState
    data class UpToDate(val currentVersion: String) : AppUpdateUiState
    data class Available(val release: ReleaseInfo) : AppUpdateUiState
    data class Downloading(val release: ReleaseInfo, val progress: DownloadProgress) : AppUpdateUiState
    data class ReadyToInstall(
        val release: ReleaseInfo,
        val apkFile: File,
        val needsInstallPermission: Boolean
    ) : AppUpdateUiState
    data class Error(val message: String) : AppUpdateUiState
}

/**
 * Compact top banner surfaced automatically whenever a newer GitHub Release is available
 * so the user can update with a single tap without scrolling.
 */
@Composable
fun UpdateAvailableBanner(
    state: AppUpdateUiState,
    onStartUpdate: (ReleaseInfo) -> Unit,
    onInstallReady: () -> Unit,
    modifier: Modifier = Modifier
) {
    val release = when (state) {
        is AppUpdateUiState.Available -> state.release
        is AppUpdateUiState.Downloading -> state.release
        is AppUpdateUiState.ReadyToInstall -> state.release
        else -> return
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Update Available • v${release.versionName}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = when (state) {
                            is AppUpdateUiState.Downloading ->
                                "Downloading & verifying (${state.progress.percent}%)…"
                            is AppUpdateUiState.ReadyToInstall ->
                                if (state.needsInstallPermission) {
                                    "Allow install permission to finish updating"
                                } else {
                                    "Verified package ready to install"
                                }
                            else -> "New version ready (${formatFileSize(release.apkSizeBytes)})"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f)
                    )
                }

                Spacer(modifier = Modifier.width(10.dp))

                when (state) {
                    is AppUpdateUiState.Available -> {
                        Button(onClick = { onStartUpdate(release) }) {
                            Text("Update")
                        }
                    }

                    is AppUpdateUiState.Downloading -> {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.5.dp
                        )
                    }

                    is AppUpdateUiState.ReadyToInstall -> {
                        Button(onClick = onInstallReady) {
                            Text(if (state.needsInstallPermission) "Allow & Install" else "Install")
                        }
                    }

                    else -> Unit
                }
            }

            if (state is AppUpdateUiState.Downloading) {
                Spacer(modifier = Modifier.height(10.dp))
                LinearProgressIndicator(
                    progress = { state.progress.fraction },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

/**
 * Settings / About card providing one-tap "Check for Updates" and in-app GitHub Releases
 * download, SHA-256 verification, and direct Android Package Installer launch.
 */
@Composable
fun AppUpdateSection(
    updateState: AppUpdateUiState,
    onCheckForUpdates: () -> Unit,
    onDownloadAndInstall: (ReleaseInfo) -> Unit,
    onInstallDownloaded: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        SectionHeader(
            title = "App Updates & About",
            subtitle = "Automatic GitHub Releases updates with in-app verification"
        )

        Spacer(modifier = Modifier.height(8.dp))

        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "ScreenLingua v${BuildConfig.VERSION_NAME}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = when (updateState) {
                                AppUpdateUiState.Idle -> "Build ${BuildConfig.VERSION_CODE} • On-device ML Kit"
                                AppUpdateUiState.Checking -> "Checking GitHub Releases…"
                                is AppUpdateUiState.UpToDate -> "You're on the latest release"
                                is AppUpdateUiState.Available ->
                                    "v${updateState.release.versionName} available (${formatFileSize(updateState.release.apkSizeBytes)})"
                                is AppUpdateUiState.Downloading ->
                                    "Downloading ${formatFileSize(updateState.progress.bytesDownloaded)} / ${formatFileSize(updateState.progress.totalBytes)} (${updateState.progress.percent}%)"
                                is AppUpdateUiState.ReadyToInstall ->
                                    if (updateState.needsInstallPermission) {
                                        "Verified • Grant \"Install unknown apps\" to continue"
                                    } else {
                                        "Verified v${updateState.release.versionName} ready to install"
                                    }
                                is AppUpdateUiState.Error -> updateState.message
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (updateState is AppUpdateUiState.Error) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }

                    Spacer(modifier = Modifier.width(8.dp))
                    UpdateStatusBadge(updateState)
                }

                when (updateState) {
                    is AppUpdateUiState.Available -> {
                        if (updateState.release.releaseNotes.isNotBlank()) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHighest
                            ) {
                                Text(
                                    text = updateState.release.releaseNotes
                                        .lines()
                                        .filterNot { it.contains("SHA-256", ignoreCase = true) }
                                        .joinToString("\n")
                                        .trim()
                                        .take(260),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(10.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { onDownloadAndInstall(updateState.release) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Update App (v${updateState.release.versionName})")
                            }
                        }
                    }

                    is AppUpdateUiState.Downloading -> {
                        Spacer(modifier = Modifier.height(12.dp))
                        LinearProgressIndicator(
                            progress = { updateState.progress.fraction },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    is AppUpdateUiState.ReadyToInstall -> {
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(
                            onClick = onInstallDownloaded,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                if (updateState.needsInstallPermission) {
                                    "Allow Permission & Install v${updateState.release.versionName}"
                                } else {
                                    "Install v${updateState.release.versionName} Now"
                                }
                            )
                        }
                    }

                    else -> {
                        Spacer(modifier = Modifier.height(12.dp))
                        OutlinedButton(
                            onClick = onCheckForUpdates,
                            enabled = updateState !is AppUpdateUiState.Checking,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (updateState is AppUpdateUiState.Checking) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Checking for Updates…")
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Check for Updates")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateStatusBadge(state: AppUpdateUiState) {
    when (state) {
        is AppUpdateUiState.UpToDate -> {
            Surface(shape = RoundedCornerShape(10.dp), color = SuccessGreenContainer) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = SuccessGreen,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = "Latest",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = SuccessGreen
                    )
                }
            }
        }

        is AppUpdateUiState.Available,
        is AppUpdateUiState.ReadyToInstall -> {
            Surface(shape = RoundedCornerShape(10.dp), color = WarningAmberContainer) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Warning,
                        contentDescription = null,
                        tint = WarningAmber,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = "Update",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = WarningAmber
                    )
                }
            }
        }

        else -> Unit
    }
}

private fun formatFileSize(bytes: Long): String {
    if (bytes <= 0L) return "APK"
    val mb = bytes / (1024.0 * 1024.0)
    return String.format(Locale.US, "%.1f MB", mb)
}
