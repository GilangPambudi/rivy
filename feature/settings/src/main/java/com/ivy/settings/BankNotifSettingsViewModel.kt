package com.ivy.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ivy.data.repository.AccountRepository
import com.ivy.legacy.banknotif.BankApp
import com.ivy.legacy.banknotif.BankNotifStyle
import com.ivy.legacy.banknotif.BankNotifs
import com.ivy.legacy.utils.ioThread
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

sealed interface BankModal {
    data object None : BankModal
    data object Style : BankModal
    data object Apps : BankModal
    data object PickApp : BankModal
    data class PickAccount(val pkg: String) : BankModal
}

@HiltViewModel
class BankNotifSettingsViewModel @Inject constructor(
    private val bankNotifs: BankNotifs,
    private val accountRepository: AccountRepository,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    val state = bankNotifs.state
    val modal = MutableStateFlow<BankModal>(BankModal.None)
    val accounts = MutableStateFlow<List<Pair<UUID, String>>>(emptyList())
    val installed = MutableStateFlow<List<Pair<String, String>>>(emptyList())

    fun refresh() {
        bankNotifs.refreshAccess()
        viewModelScope.launch {
            accounts.value = ioThread {
                accountRepository.findAll().map { it.id.value to it.name.value }
            }
        }
    }

    fun setEnabled(enabled: Boolean) {
        bankNotifs.setEnabled(enabled)
        if (enabled && !bankNotifs.hasAccess()) openAccess()
    }

    fun openAccess() {
        context.startActivity(bankNotifs.accessIntent())
    }

    fun setGmail(gmail: Boolean) {
        bankNotifs.setGmail(gmail)
    }

    fun open(target: BankModal) {
        modal.value = target
        if (target == BankModal.PickApp && installed.value.isEmpty()) {
            viewModelScope.launch {
                installed.value = ioThread { bankNotifs.installedApps() }
            }
        }
    }

    fun setStyle(style: BankNotifStyle) {
        bankNotifs.setStyle(style)
        modal.value = BankModal.None
    }

    fun pickApp(pkg: String, name: String) {
        if (state.value.apps.none { it.pkg == pkg }) {
            bankNotifs.setApp(BankApp(pkg = pkg, name = name, accountId = null))
        }
        modal.value = BankModal.PickAccount(pkg)
    }

    fun pickAccount(pkg: String, accountId: UUID?) {
        state.value.apps.find { it.pkg == pkg }?.let {
            bankNotifs.setApp(it.copy(accountId = accountId))
        }
        modal.value = BankModal.Apps
    }

    fun removeApp(pkg: String) {
        bankNotifs.removeApp(pkg)
        modal.value = BankModal.Apps
    }
}
