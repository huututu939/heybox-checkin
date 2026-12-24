package com.heybox.checkin.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 月报/对账页共用的整年历史读取。
 *
 * 记录页、月报页、对账页都需要全部账号的历史；缓存命中时先显示缓存，
 * 后台解析完再替换，页面不会先闪一下空数据。
 */
@Composable
internal fun rememberAccountHistories(
    accounts: List<AccountEntry>,
    dayStamp: Int,
    refreshTick: Int,
    previewHistory: Map<Platform, List<RunRecord>>? = null,
): State<Map<AccountRef, List<RunRecord>>> {
    val context = androidx.compose.ui.platform.LocalContext.current
    return produceState(
        initialValue = accounts.associate { entry ->
            entry.ref to if (previewHistory != null) {
                previewHistory[entry.platform].orEmpty()
            } else {
                AccountRegistry.cachedHistory(context, entry.ref).orEmpty()
            }
        },
        accounts,
        dayStamp,
        refreshTick,
        previewHistory,
    ) {
        if (previewHistory == null) {
            value = withContext(Dispatchers.IO) {
                accounts.associate { entry -> entry.ref to AccountRegistry.history(context, entry.ref) }
            }
        }
    }
}
