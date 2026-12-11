package com.ivy.settings.update

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.provider.Settings
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

sealed interface UpdateStatus {
    data object Idle : UpdateStatus
    data object Checking : UpdateStatus
    data object UpToDate : UpdateStatus
    data class Available(val release: Release) : UpdateStatus
    data class NeedsPermission(val release: Release) : UpdateStatus
    data class Downloading(val release: Release, val percent: Int) : UpdateStatus
    data object Installing : UpdateStatus

    /** Debug builds only compare and report; they never install. */
    data class DebugNewer(val release: Release) : UpdateStatus
    data class Failed(val reason: String) : UpdateStatus
}

/**
 * Settings "Update app": checks the latest GitHub Release only when tapped,
 * never on app start.
 */
@HiltViewModel
class UpdateViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
) : ViewModel() {
    val status = MutableStateFlow<UpdateStatus>(UpdateStatus.Idle)

    private val isDebug: Boolean
        get() = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 ||
            context.packageName.endsWith(".debug")

    private val currentCode: Long
        get() = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode

    fun check() {
        when (status.value) {
            UpdateStatus.Checking, is UpdateStatus.Downloading -> return
            else -> Unit
        }
        status.value = UpdateStatus.Checking
        viewModelScope.launch {
            status.value = try {
                val release = withContext(Dispatchers.IO) { Updater.latest() }
                when {
                    release == null || !Updater.isNewer(release, currentCode) -> UpdateStatus.UpToDate
                    isDebug -> UpdateStatus.DebugNewer(release)
                    else -> UpdateStatus.Available(release)
                }
            } catch (e: Exception) {
                UpdateStatus.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun later() {
        if (status.value is UpdateStatus.Downloading) return
        status.value = UpdateStatus.Idle
    }

    fun update() {
        val release = when (val s = status.value) {
            is UpdateStatus.Available -> s.release
            is UpdateStatus.NeedsPermission -> s.release
            else -> return
        }
        if (isDebug) return
        if (!context.packageManager.canRequestPackageInstalls()) {
            status.value = UpdateStatus.NeedsPermission(release)
            context.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return
        }
        download(release)
    }

    /** Called when Settings comes back to the front. */
    fun onResume() {
        val s = status.value
        if (s is UpdateStatus.NeedsPermission && context.packageManager.canRequestPackageInstalls()) {
            download(s.release)
        }
    }

    private fun download(release: Release) {
        status.value = UpdateStatus.Downloading(release, 0)
        viewModelScope.launch {
            try {
                val apk = withContext(Dispatchers.IO) {
                    var shown = 0
                    Updater.download(context, release) { percent ->
                        if (percent != shown) {
                            shown = percent
                            status.value = UpdateStatus.Downloading(release, percent)
                        }
                    }
                }
                status.value = UpdateStatus.Installing
                withContext(Dispatchers.IO) { Updater.install(context, apk) }
            } catch (e: Exception) {
                status.value = UpdateStatus.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }
}
