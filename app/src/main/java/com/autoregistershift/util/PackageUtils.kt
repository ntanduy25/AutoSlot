package com.autoregistershift.util

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import com.autoregistershift.service.AutoRegisterAccessibilityService

object PackageUtils {
    fun isAccessibilityEnabled(context: Context): Boolean {
        val expected = ComponentName(context, AutoRegisterAccessibilityService::class.java)
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        return Settings.Secure.getInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1 &&
            enabled.split(':').any { ComponentName.unflattenFromString(it) == expected }
    }

    fun canLaunch(context: Context, packageName: String): Boolean {
        if (packageName.isBlank()) return false
        return runCatching {
            context.packageManager.getLaunchIntentForPackage(packageName) != null
        }.getOrDefault(false)
    }
}
