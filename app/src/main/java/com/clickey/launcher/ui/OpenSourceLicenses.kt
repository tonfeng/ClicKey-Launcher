package com.clickey.launcher.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.clickey.launcher.R

/**
 * 应用内「开源许可」说明：本应用自身代码以 MIT 发布，第三方 SDK 与二进制遵循各自许可。
 * 上架时这份文本就是商店与合规要求里要展示的声明。
 */
@Composable
fun OpenSourceLicensesDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ui_open_source_licenses)) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(LICENSE_TEXT, fontSize = 12.sp, lineHeight = 17.sp)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.ui_close)) }
        }
    )
}

private val LICENSE_TEXT = """
ClicKey Launcher
Copyright (c) 2026 ClicKey

本应用的源代码以 MIT 许可发布：

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.


第三方组件（不在上方的 MIT 许可范围内，遵循各自许可）

· 高德定位 SDK（com.amap.api:location）
当本应用关联使用「高德定位插件」时，会使用到高德定位 SDK。该 SDK 由高德（北京高德图强科技有限公司）提供，受《高德开放平台服务协议》约束，相关权利归高德所有，不在上方的 MIT 许可范围内。

· Node.js 运行时（app/src/main/jniLibs 下的 libnode_exec.so、libicudata 等）
由 Node.js 项目提供，遵循其 MIT 许可与 ICU 许可。

· AndroidX / Jetpack Compose / Kotlin 协程 / OkHttp / kotlinx.serialization / Bouncy Castle
分别遵循 Apache License 2.0、MIT 或 Bouncy Castle License。

以上组件的完整许可文本可在各自官方仓库查阅。
""".trimIndent()
