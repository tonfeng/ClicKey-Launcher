package com.clickey.launcher

import com.clickey.launcher.data.CalEvent
import com.clickey.launcher.data.TodoEntity
import com.clickey.launcher.service.ActiveNotification
import com.clickey.launcher.ui.DrawerItem
import com.clickey.launcher.ui.buildCollapsedDrawerSummary
import com.clickey.launcher.ui.buildDrawerItems
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DrawerItemsTest {
    private val notif = ActiveNotification(
        key = "k1", packageName = "com.tencent.mm", appLabel = "微信",
        title = "张三", text = "在吗", postTime = 1000L, canReply = true
    )
    private val event = CalEvent(1L, "周会", 2000L, 3000L, 1L)
    private val todo = TodoEntity(id = 7L, text = "写周报", done = false)

    @Test
    fun `notifications take top priority over timer events and todos`() {
        val (main, secondary) = buildDrawerItems(listOf(notif), true, 60L, "茶", listOf(event), listOf(todo))
        assertTrue(main is DrawerItem.Notif)
        assertEquals(listOf(DrawerItem.Event(event), DrawerItem.Todo(todo)), secondary)
    }

    @Test
    fun `timer is main when no notifications and not duplicated in compact rows`() {
        val (main, secondary) = buildDrawerItems(emptyList(), true, 60L, "茶", listOf(event), listOf(todo))
        assertEquals(DrawerItem.Timer(60L, "茶"), main)
        assertEquals(listOf(DrawerItem.Event(event), DrawerItem.Todo(todo)), secondary)
    }

    @Test
    fun `calendar then todo fallback and done todos are ignored`() {
        val doneTodo = todo.copy(id = 8L, done = true)
        val (main1, sec1) = buildDrawerItems(emptyList(), false, 0L, "", listOf(event), listOf(todo, doneTodo))
        assertEquals(DrawerItem.Event(event), main1)
        assertEquals(listOf(DrawerItem.Todo(todo)), sec1)

        val (main2, sec2) = buildDrawerItems(emptyList(), false, 0L, "", emptyList(), listOf(todo, doneTodo))
        assertEquals(DrawerItem.Todo(todo), main2)
        assertTrue(sec2.isEmpty())
    }

    @Test
    fun `all empty yields null main item`() {
        val (main, secondary) = buildDrawerItems(emptyList(), false, 0L, "", emptyList(), emptyList())
        assertNull(main)
        assertTrue(secondary.isEmpty())
    }

    @Test
    fun `same app notifications shown in main card are excluded from collapsed rows`() {
        val trae1 = ActiveNotification(
            key = "t1", packageName = "cn.trae.app", appLabel = "TRAE",
            title = "会话A", text = "第一条", postTime = 5000L, canReply = false
        )
        val trae2 = trae1.copy(key = "t2", text = "第二条", postTime = 4000L)
        val trae3 = trae1.copy(key = "t3", text = "第三条", postTime = 3000L)

        val (main1, sec1) = buildDrawerItems(listOf(trae1, trae2, trae3), false, 0L, "", listOf(event), listOf(todo))
        assertEquals("cn.trae.app", (main1 as DrawerItem.Notif).notif.packageName)
        assertTrue(sec1.filterIsInstance<DrawerItem.Notif>().isEmpty())
        val (rows1, _) = buildCollapsedDrawerSummary(sec1)
        assertTrue(rows1.none { it is DrawerItem.Notif && it.notif.packageName == "cn.trae.app" })

        val (main2, sec2) = buildDrawerItems(listOf(trae1, trae2, notif), false, 0L, "", listOf(event), listOf(todo))
        assertEquals("cn.trae.app", (main2 as DrawerItem.Notif).notif.packageName)
        val notifs2 = sec2.filterIsInstance<DrawerItem.Notif>()
        assertEquals(1, notifs2.size)
        assertEquals("com.tencent.mm", notifs2.first().notif.packageName)
    }

    @Test
    fun `main card stays single conversation while group count is preserved`() {
        val t1 = ActiveNotification(
            key = "t1", packageName = "cn.trae.app", appLabel = "TRAE",
            title = "TRAE", text = "第一条", postTime = 1000L, canReply = false
        )
        val t2 = t1.copy(key = "t2", text = "第二条", postTime = 2000L)
        val t3 = t1.copy(key = "t3", text = "第三条", postTime = 3000L)
        val (main, secondary) = buildDrawerItems(listOf(t3, t2, t1), false, 0L, "", emptyList(), emptyList())
        val item = main as DrawerItem.Notif
        assertEquals("t3", item.notif.key)
        assertEquals("第三条", item.notif.text)
        assertTrue(item.notif.messages.isEmpty())
        assertEquals(3, item.groupTotalCount)
        assertEquals(3, item.groupSize)
        assertTrue(secondary.isEmpty())
    }

    @Test
    fun `collapsed summary keeps priority order and puts event in second row`() {
        val notif2 = DrawerItem.Notif(notif.copy(key = "k2"), 1, 1)
        val notif3 = DrawerItem.Notif(notif.copy(key = "k3"), 1, 1)
        val event2 = DrawerItem.Event(event.copy(id = 2L, title = "评审"))
        val todo1 = DrawerItem.Todo(todo.copy(id = 1L))
        val todo2 = DrawerItem.Todo(todo.copy(id = 2L))

        val (rows1, footer1) = buildCollapsedDrawerSummary(listOf(notif2, event2, todo1, todo2))
        assertEquals(listOf(notif2, event2), rows1)
        assertEquals("还有 2 条待办 · 上滑展开", footer1)

        val (rows2, footer2) = buildCollapsedDrawerSummary(listOf(notif2, notif3, event2, todo1, todo2))
        assertEquals(listOf(notif2, event2), rows2)
        assertEquals("还有 1 项和 2 条待办 · 上滑展开", footer2)

        val (rows3, footer3) = buildCollapsedDrawerSummary(listOf(event2, todo1))
        assertEquals(listOf(event2, todo1), rows3)
        assertEquals("共 3 项 · 上滑展开", footer3)

        val (rows4, footer4) = buildCollapsedDrawerSummary(listOf(todo1, todo2, DrawerItem.Todo(todo.copy(id = 3L))))
        assertEquals(listOf(todo1, todo2), rows4)
        assertEquals("还有 1 条待办 · 上滑展开", footer4)
    }
}
