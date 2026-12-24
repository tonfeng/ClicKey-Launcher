package com.clickey.launcher.assistant

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.os.Build

/** 默认数字助理角色的查询与请求 */
object AssistantRole {

    private fun roleManager(context: Context): RoleManager? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.getSystemService(RoleManager::class.java)
        } else {
            null
        }

    fun isAvailable(context: Context): Boolean =
        roleManager(context)?.isRoleAvailable(RoleManager.ROLE_ASSISTANT) == true

    fun isHeld(context: Context): Boolean =
        roleManager(context)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true

    fun requestIntent(context: Context): Intent? =
        roleManager(context)
            ?.takeIf { it.isRoleAvailable(RoleManager.ROLE_ASSISTANT) }
            ?.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT)
}
