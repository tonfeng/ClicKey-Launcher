package com.clickey.launcher

import com.clickey.launcher.data.InputKeyboardMode
import com.clickey.launcher.data.isKeyboardSpaceInsufficient
import com.clickey.launcher.data.keyboardRowHeightForTotalDp
import com.clickey.launcher.data.keyboardTotalHeightDp
import com.clickey.launcher.data.resolveInputKeyboardMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsLogicTest {
    @Test
    fun `keyboard total height sums four rows spacing and chin`() {
        assertEquals(186, keyboardTotalHeightDp(42, 0))
        assertEquals(236, keyboardTotalHeightDp(42, 50))
        assertEquals(138, keyboardTotalHeightDp(10, -5))
    }

    @Test
    fun `keyboard total height converts back to row height within bounds`() {
        assertEquals(42, keyboardRowHeightForTotalDp(210, 24))
        assertEquals(248, keyboardTotalHeightDp(keyboardRowHeightForTotalDp(250, 30), 30))
        assertEquals(30, keyboardRowHeightForTotalDp(80, 24))
        assertEquals(72, keyboardRowHeightForTotalDp(500, 24))
    }

    @Test
    fun `keyboard space check respects two thirds of screen height`() {
        // Portrait 780dp height: 72*4 + 18 + 0 = 306dp <= 520dp
        assertFalse(isKeyboardSpaceInsufficient(780, 72, 0))
        // Landscape 360dp height: 42*4 + 18 + 50 = 236dp <= 240dp
        assertFalse(isKeyboardSpaceInsufficient(360, 42, 50))
        // Landscape 360dp height: 48*4 + 18 + 50 = 260dp > 240dp
        assertTrue(isKeyboardSpaceInsufficient(360, 48, 50))
        // Short split-screen 240dp height: 30*4 + 18 + 0 = 138dp > 160dp? No, 138 <= 160
        assertFalse(isKeyboardSpaceInsufficient(240, 30, 0))
        // Short split-screen 220dp height: 30*4 + 18 + 0 = 138dp > 146.7dp? No, 138 <= 146.7
        assertFalse(isKeyboardSpaceInsufficient(220, 30, 0))
        // Short split-screen 200dp height: 30*4 + 18 + 0 = 138dp > 133.3dp
        assertTrue(isKeyboardSpaceInsufficient(200, 30, 0))
        // Unmeasured / unknown height
        assertFalse(isKeyboardSpaceInsufficient(0, 72, 140))
    }

    @Test
    fun `input keyboard mode falls back to system ime when embedded keyboard is off`() {
        // 设置中关闭内置键盘 -> 使用系统输入法
        assertEquals(
            InputKeyboardMode.SYSTEM,
            resolveInputKeyboardMode(
                embeddedKeyboardSetting = false,
                hasHardKeyboard = false,
                screenHeightDp = 780,
                rowHeightDp = 42,
                chinDp = 0
            )
        )
        // 存在实体键盘时内置键盘不展示 -> 使用系统输入法
        assertEquals(
            InputKeyboardMode.SYSTEM,
            resolveInputKeyboardMode(
                embeddedKeyboardSetting = true,
                hasHardKeyboard = true,
                screenHeightDp = 780,
                rowHeightDp = 42,
                chinDp = 0
            )
        )
        // 屏幕空间不足时回退系统输入法
        assertEquals(
            InputKeyboardMode.SYSTEM,
            resolveInputKeyboardMode(
                embeddedKeyboardSetting = true,
                hasHardKeyboard = false,
                screenHeightDp = 200,
                rowHeightDp = 30,
                chinDp = 0
            )
        )
        // 正常情况使用内置键盘
        assertEquals(
            InputKeyboardMode.EMBEDDED,
            resolveInputKeyboardMode(
                embeddedKeyboardSetting = true,
                hasHardKeyboard = false,
                screenHeightDp = 780,
                rowHeightDp = 42,
                chinDp = 0
            )
        )
    }
}
