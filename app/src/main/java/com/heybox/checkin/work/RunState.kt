package com.heybox.checkin.work

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 当前进程内一次执行的可见状态。
 *
 * 界面不再自己跑长流程，只观察这里；真正的执行由 [CheckInService] 承载。
 * 进程被杀时这份状态随进程一起消失，不会留下「永远执行中」的假象。
 * 两个账号串行执行，所以状态里带着当前槽位，界面只显示自己账号的进度。
 */
object RunState {

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    private val _slot = MutableStateFlow<Int?>(null)
    val slot: StateFlow<Int?> = _slot

    private val _stage = MutableStateFlow("")
    val stage: StateFlow<String> = _stage

    fun start(slot: Int, stage: String) {
        _slot.value = slot
        _stage.value = stage
        _running.value = true
    }

    fun stage(slot: Int, text: String) {
        if (_running.value && _slot.value == slot) _stage.value = text
    }

    fun finish(slot: Int) {
        if (_slot.value == slot) {
            _running.value = false
            _stage.value = ""
            _slot.value = null
        }
    }

    fun isRunning(slot: Int): Boolean = _running.value && _slot.value == slot
}