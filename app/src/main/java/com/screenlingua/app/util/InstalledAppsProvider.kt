package com.screenlingua.app.util

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.screenlingua.app.data.model.InstalledAppInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Loads user-launchable installed apps for the App Exclusion List using the launcher
 * intent declared in AndroidManifest `<queries>` (no restricted QUERY_ALL_PACKAGES needed).
 */
object InstalledAppsProvider {

    suspend fun loadLaunchableApps(context: Context): List<InstalledAppInfo> =
        withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }

            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(
                    launcherIntent,
                    PackageManager.ResolveInfoFlags.of(0L)
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(launcherIntent, 0)
            }

            resolved
                .mapNotNull { info ->
                    val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                    if (pkg == context.packageName) return@mapNotNull null
                    val label = runCatching { info.loadLabel(pm).toString().trim() }
                        .getOrDefault(pkg)
                        .ifBlank { pkg }
                    InstalledAppInfo(packageName = pkg, appName = label)
                }
                .distinctBy { it.packageName }
                .sortedBy { it.appName.lowercase() }
        }
}
