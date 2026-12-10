package com.heybox.checkin.work

import com.heybox.checkin.data.AccountRef
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 当前进程内一次执行的可见状态。
 *
 * 界面不再自己跑长流程，只观察这里；真正的执行由 [CheckInService] 承载。
 * 进程被杀时这份状态随进程一起消失，不会留下「永远执行中」的假象。
 * 多个账号串行执行，所以状态里带着当前账号，界面只显示自己账号的进度。
 */
object RunState {

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    private val _account = MutableStateFlow<AccountRef?>(null)
    val account: StateFlow<AccountRef?> = _account

    private val _stage = MutableStateFlow("")
    val stage: StateFlow<String> = _stage

    fun start(ref: AccountRef, stage: String) {
        _account.value = ref
        _stage.value = stage
        _running.value = true
    }

    fun stage(ref: AccountRef, text: String) {
        if (_running.value && _account.value == ref) _stage.value = text
    }

    fun finish(ref: AccountRef) {
        if (_account.value == ref) {
            _running.value = false
            _stage.value = ""
            _account.value = null
        }
    }

    fun isRunning(ref: AccountRef): Boolean = _running.value && _account.value == ref
}
