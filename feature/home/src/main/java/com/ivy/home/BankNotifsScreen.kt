package com.ivy.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ivy.data.db.dao.read.SettingsDao
import com.ivy.design.l0_system.UI
import com.ivy.design.l0_system.style
import com.ivy.legacy.banknotif.BankNotifs
import com.ivy.legacy.utils.ioThread
import com.ivy.navigation.Navigation
import com.ivy.navigation.screenScopedViewModel
import com.ivy.ui.R
import com.ivy.wallet.ui.theme.components.IvyToolbar
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import javax.inject.Inject

@HiltViewModel
class BankNotifsViewModel @Inject constructor(
    private val bankNotifs: BankNotifs,
    private val nav: Navigation,
    private val settingsDao: SettingsDao,
) : ViewModel() {
    val state = bankNotifs.state
    val currency = MutableStateFlow("")

    init {
        viewModelScope.launch {
            currency.value = ioThread { settingsDao.findFirst().currency }
        }
    }

    fun add(id: String) {
        viewModelScope.launch {
            ioThread { bankNotifs.editScreen(id) }?.let(nav::navigateTo)
        }
    }

    fun skip(id: String) {
        bankNotifs.skip(id)
    }

    fun skipAll() {
        bankNotifs.skipAll()
    }

    fun back() {
        nav.back()
    }
}

@Composable
fun BoxWithConstraintsScope.BankNotifsScreen() {
    val viewModel: BankNotifsViewModel = screenScopedViewModel()
    val state by viewModel.state.collectAsState()
    val currency by viewModel.currency.collectAsState()
    val detected = state.visibleItems
    val today = LocalDate.now()

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        item {
            IvyToolbar(onBack = viewModel::back) {
                Spacer(Modifier.weight(1f))
                if (detected.isNotEmpty()) {
                    Text(
                        modifier = Modifier
                            .clickable(onClick = viewModel::skipAll)
                            .padding(8.dp),
                        text = stringResource(R.string.skip_all),
                        style = UI.typo.b2.style(color = UI.colors.primary, fontWeight = FontWeight.Bold),
                    )
                }
                Spacer(Modifier.width(16.dp))
            }

            Text(
                modifier = Modifier.padding(start = 32.dp),
                text = stringResource(R.string.bank_notif_detected),
                style = UI.typo.h2.style(fontWeight = FontWeight.Black),
            )

            if (detected.isEmpty()) {
                Spacer(Modifier.height(24.dp))
                Text(
                    modifier = Modifier.padding(horizontal = 32.dp),
                    text = stringResource(R.string.bank_notif_empty),
                    style = UI.typo.b2.style(color = UI.colors.gray, fontWeight = FontWeight.SemiBold),
                )
            }
        }

        detected.groupBy { it.day() }.forEach { (day, dayItems) ->
            item(key = "day_$day") {
                Spacer(Modifier.height(20.dp))
                Text(
                    modifier = Modifier.padding(horizontal = 32.dp),
                    text = when (day) {
                        today -> stringResource(R.string.today)
                        today.minusDays(1) -> stringResource(R.string.yesterday)
                        else -> DateTimeFormatter.ofPattern("d MMMM yyyy").format(day)
                    },
                    style = UI.typo.c.style(color = UI.colors.gray, fontWeight = FontWeight.Bold),
                )
            }
            items(dayItems, key = { it.id }) { item ->
                BankNotifCard(
                    item = item,
                    currency = currency,
                    onAdd = { viewModel.add(item.id) },
                    onSkip = { viewModel.skip(item.id) },
                )
            }
        }

        item {
            Spacer(Modifier.height(96.dp))
        }
    }
}
