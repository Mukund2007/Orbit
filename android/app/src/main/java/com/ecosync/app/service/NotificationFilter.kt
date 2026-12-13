package com.ecosync.app.service

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.Build
import android.os.UserManager

/**
 * Pure, JVM-testable filtering rules for per-app phone-side notification filtering.
 * Calls (`isCall == true`) are never blocked by this filter.
 */
object NotificationFilterPolicy {
    private val SENSITIVE_EXACT_PACKAGES = setOf(
        "com.google.android.gm",
        "com.microsoft.office.outlook",
        "com.samsung.android.email.provider",
        "com.yahoo.mobile.client.android.mail",
        "me.proton.android.mail",
        "com.readdle.spark",
        "com.google.android.apps.authenticator2",
        "com.authy.authy",
        "com.azure.authenticator",
        "org.fedorahosted.freeotp",
        "com.duosecurity.duomobile",
        "com.phonepe.app",
        "com.google.android.apps.nbu.paisa.user",
        "net.one97.paytm",
        "in.org.npci.upiapp",
        "com.sbi.lotusintouch",
        "com.sbi.SBIFreedomPlus",
        "com.csam.icici.bank.imobile",
        "com.axis.mobile",
        "com.snapwork.hdfc",
        "com.msf.kbank.mobile",
        "com.dreamplug.androidapp",
    )

    private val SENSITIVE_PACKAGE_TOKENS = listOf(
        "bank",
        "authenticator",
        "totp",
        "paytm",
        "phonepe",
        "yono",
        "hdfc",
        "icici",
        "kotak",
        "protonmail",
        ".upi",
    )

    private val SAFE_DIALER_OR_CHAT_PACKAGES = setOf(
        "com.ecosync.app",
        "com.samsung.android.dialer",
        "com.samsung.android.incallui",
        "com.google.android.dialer",
        "com.android.dialer",
        "com.android.server.telecom",
        "com.android.phone",
        "com.whatsapp",
        "com.whatsapp.w4b",
        "org.telegram.messenger",
        "com.samsung.android.messaging",
        "com.google.android.apps.messaging",
    )

    fun isSensitiveDefaultPackage(packageName: String, appLabel: String = ""): Boolean {
        val pkg = packageName.lowercase().trim()
        if (pkg.isEmpty() || SAFE_DIALER_OR_CHAT_PACKAGES.contains(pkg)) return false
        if (SENSITIVE_EXACT_PACKAGES.contains(pkg)) return true
        if (SENSITIVE_PACKAGE_TOKENS.any { token -> pkg.contains(token) }) return true

        val label = appLabel.lowercase().trim()
        if (label.isNotEmpty() && (label.contains("bank") || label.contains("authenticator"))) {
            return true
        }
        return false
    }

    fun shouldBlockNotification(
        packageName: String,
        isCall: Boolean,
        mutedPackages: Set<String>,
    ): Boolean {
        if (isCall) return false
        return mutedPackages.contains(packageName)
    }

    fun computeDefaultMutedSet(apps: List<Pair<String, String>>): Set<String> {
        return apps.asSequence()
            .filter { (pkg, label) -> isSensitiveDefaultPackage(pkg, label) }
            .map { (pkg, _) -> pkg }
            .toSet()
    }
}

data class FilterableInstalledApp(
    val packageName: String,
    val appName: String,
    val isWorkProfile: Boolean = false,
)

class NotificationFilterStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()

    @Volatile
    private var mutedCache: Set<String> = prefs.getStringSet(KEY_MUTED, emptySet())?.toSet() ?: emptySet()

    fun mutedSnapshot(): Set<String> = mutedCache

    fun isPackageMuted(packageName: String, isCall: Boolean): Boolean {
        return NotificationFilterPolicy.shouldBlockNotification(packageName, isCall, mutedCache)
    }

    fun setMuted(packageName: String, muted: Boolean) {
        synchronized(lock) {
            val nextMuted = mutedCache.toMutableSet()
            if (muted) {
                nextMuted.add(packageName)
            } else {
                nextMuted.remove(packageName)
            }
            val nextSeen = (prefs.getStringSet(KEY_SEEN, emptySet()) ?: emptySet()).toMutableSet().apply {
                add(packageName)
            }
            mutedCache = nextMuted.toSet()
            prefs.edit()
                .putBoolean(KEY_INITIALIZED, true)
                .putStringSet(KEY_MUTED, mutedCache)
                .putStringSet(KEY_SEEN, nextSeen)
                .apply()
        }
    }

    fun allowAll(installedPackages: List<String>) {
        synchronized(lock) {
            val nextSeen = (prefs.getStringSet(KEY_SEEN, emptySet()) ?: emptySet()).toMutableSet().apply {
                addAll(installedPackages)
            }
            mutedCache = emptySet()
            prefs.edit()
                .putBoolean(KEY_INITIALIZED, true)
                .putStringSet(KEY_MUTED, emptySet())
                .putStringSet(KEY_SEEN, nextSeen)
                .apply()
        }
    }

    fun resetToPrivacyDefaults(apps: List<Pair<String, String>>) {
        synchronized(lock) {
            val nextMuted = NotificationFilterPolicy.computeDefaultMutedSet(apps)
            val nextSeen = apps.mapTo(HashSet()) { it.first }
            mutedCache = nextMuted
            prefs.edit()
                .putBoolean(KEY_INITIALIZED, true)
                .putStringSet(KEY_MUTED, nextMuted)
                .putStringSet(KEY_SEEN, nextSeen)
                .apply()
        }
    }

    /**
     * Ensures banking/OTP/mail apps discovered for the first time default to muted without
     * overwriting any app the user has already seen or configured.
     */
    fun syncInstalledApps(apps: List<Pair<String, String>>): Set<String> {
        synchronized(lock) {
            val initialized = prefs.getBoolean(KEY_INITIALIZED, false)
            val seen = (prefs.getStringSet(KEY_SEEN, emptySet()) ?: emptySet()).toMutableSet()
            val nextMuted = mutedCache.toMutableSet()
            var changed = !initialized

            for ((pkg, label) in apps) {
                if (seen.add(pkg)) {
                    changed = true
                    if (NotificationFilterPolicy.isSensitiveDefaultPackage(pkg, label)) {
                        nextMuted.add(pkg)
                    }
                }
            }

            if (changed) {
                mutedCache = nextMuted.toSet()
                prefs.edit()
                    .putBoolean(KEY_INITIALIZED, true)
                    .putStringSet(KEY_MUTED, mutedCache)
                    .putStringSet(KEY_SEEN, seen)
                    .apply()
            }
            return mutedCache
        }
    }

    companion object {
        private const val PREFS_NAME = "ecosync_prefs"
        private const val KEY_INITIALIZED = "notif_filter_initialized"
        private const val KEY_MUTED = "notif_filter_muted_packages"
        private const val KEY_SEEN = "notif_filter_seen_packages"

        fun loadInstalledApps(context: Context): List<FilterableInstalledApp> {
            val pm = context.packageManager
            val byPkg = LinkedHashMap<String, FilterableInstalledApp>()

            val launcherApps = context.getSystemService(LauncherApps::class.java)
            val userManager = context.getSystemService(UserManager::class.java)
            val profiles = runCatching { userManager?.userProfiles }.getOrNull().orEmpty()
            val primaryHandle = android.os.Process.myUserHandle()

            if (launcherApps != null && profiles.isNotEmpty()) {
                for (profile in profiles) {
                    val isWork = profile != primaryHandle
                    val activities = runCatching { launcherApps.getActivityList(null, profile) }.getOrNull().orEmpty()
                    for (info in activities) {
                        val pkg = info.applicationInfo.packageName ?: continue
                        if (pkg == context.packageName) continue
                        val label = info.label?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: pkg
                        byPkg.putIfAbsent(pkg, FilterableInstalledApp(pkg, label, isWork))
                    }
                }
            }

            if (byPkg.isEmpty()) {
                val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                }
                val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    pm.queryIntentActivities(mainIntent, 0)
                }
                for (ri in resolved) {
                    val pkg = ri.activityInfo?.packageName ?: continue
                    if (pkg == context.packageName) continue
                    val label = ri.loadLabel(pm)?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: pkg
                    byPkg.putIfAbsent(pkg, FilterableInstalledApp(pkg, label, false))
                }
            }

            return byPkg.values.sortedBy { it.appName.lowercase() }
        }
    }
}
