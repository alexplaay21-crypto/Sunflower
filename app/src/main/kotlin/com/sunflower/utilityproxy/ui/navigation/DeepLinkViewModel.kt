package com.sunflower.utilityproxy.ui.navigation

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sunflower.utilityproxy.R
import com.sunflower.utilityproxy.data.AppLogger
import com.sunflower.utilityproxy.data.SubscriptionRepository
import com.sunflower.utilityproxy.parsing.ParseResult
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.launch

@HiltViewModel
class DeepLinkViewModel @Inject constructor(
    private val repository: SubscriptionRepository,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    fun importServerLink(uri: String) {
        viewModelScope.launch {
            when (val result = repository.importSingleServerUri(uri)) {
                is ParseResult.Success -> AppLogger.log("DeepLink", context.getString(R.string.log_deeplink_imported))
                is ParseResult.Failure -> AppLogger.log("DeepLink", context.getString(R.string.log_deeplink_import_failed, result.reason))
            }
        }
    }
}
