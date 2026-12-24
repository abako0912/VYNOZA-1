package com.vynoza.app.data.events

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.vynoza.app.core.events.AppLauncherIconKey

interface LauncherIconSwitcher {
  fun currentIconKey(): AppLauncherIconKey
  fun applyIcon(targetKey: AppLauncherIconKey): Boolean
}

/**
 * Switches safely between predefined, bundled activity-alias launcher icons via PackageManager.
 *
 * Important platform constraint: Android launcher icons cannot be replaced directly with arbitrary
 * remote image URLs; only aliases compiled into the installed APK can be toggled at runtime.
 */
class AppLauncherIconManager(
  private val context: Context,
) : LauncherIconSwitcher {

  private val appContext = context.applicationContext
  private val packageManager: PackageManager get() = appContext.packageManager
  private val packageName: String get() = appContext.packageName

  override fun currentIconKey(): AppLauncherIconKey {
    return runCatching {
      AppLauncherIconKey.entries.firstOrNull { key ->
        val component = ComponentName(packageName, key.aliasClassName)
        val state = packageManager.getComponentEnabledSetting(component)
        when (state) {
          PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
          PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> key == AppLauncherIconKey.DEFAULT
          else -> false
        }
      } ?: AppLauncherIconKey.DEFAULT
    }.getOrDefault(AppLauncherIconKey.DEFAULT)
  }

  /**
   * Enables [targetKey] BEFORE disabling any other alias so the app always keeps a valid launcher
   * entry. Returns true if a change was applied or already active, false if blocked by the OS.
   */
  override fun applyIcon(targetKey: AppLauncherIconKey): Boolean {
    return runCatching {
      val targetComponent = ComponentName(packageName, targetKey.aliasClassName)
      val targetState = packageManager.getComponentEnabledSetting(targetComponent)
      val targetAlreadyEnabled =
        targetState == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
          (targetState == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && targetKey == AppLauncherIconKey.DEFAULT)

      val otherEnabledAliases =
        AppLauncherIconKey.entries.filter { it != targetKey }.filter { key ->
          val component = ComponentName(packageName, key.aliasClassName)
          val state = packageManager.getComponentEnabledSetting(component)
          state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
            (state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && key == AppLauncherIconKey.DEFAULT)
        }

      if (targetAlreadyEnabled && otherEnabledAliases.isEmpty()) {
        return@runCatching true
      }

      if (!targetAlreadyEnabled) {
        packageManager.setComponentEnabledSetting(
          targetComponent,
          PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
          PackageManager.DONT_KILL_APP,
        )
      }

      otherEnabledAliases.forEach { key ->
        val component = ComponentName(packageName, key.aliasClassName)
        packageManager.setComponentEnabledSetting(
          component,
          PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
          PackageManager.DONT_KILL_APP,
        )
      }
      true
    }.onFailure { err ->
      Log.w(TAG, "Unable to switch launcher icon alias to ${targetKey.wireValue}", err)
    }.getOrDefault(false)
  }

  private companion object {
    const val TAG = "VynozaLauncherIcon"
  }
}
