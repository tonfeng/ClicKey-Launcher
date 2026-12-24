package com.clickey.launcher

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

object Func1State {
    private val _pressed = MutableStateFlow(false)
    val pressed: StateFlow<Boolean> = _pressed

    // 锁图标在屏幕上的实际中心坐标（px），由 CliBottomBar 的 onGloballyPositioned 写入
    private val _lockCenterPx = MutableStateFlow<Pair<Int, Int>?>(null)
    val lockCenterPx: StateFlow<Pair<Int, Int>?> = _lockCenterPx

    fun setPressed(pressed: Boolean) {
        _pressed.value = pressed
    }

    fun setLockCenter(x: Int, y: Int) {
        _lockCenterPx.value = Pair(x, y)
    }
}
