package com.clickey.launcher.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.clickey.launcher.R
import com.clickey.launcher.cli.QuickEventParser
import com.clickey.launcher.data.CalEvent
import com.clickey.launcher.data.SystemDataSource
import java.util.Calendar

@Composable
fun CalendarScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val system = remember { SystemDataSource(context) }
    var events by remember { mutableStateOf<List<CalEvent>>(emptyList()) }
    var hasReadPerm by remember { mutableStateOf(system.hasPermission(Manifest.permission.READ_CALENDAR)) }
    var hasWritePerm by remember { mutableStateOf(system.hasPermission(Manifest.permission.WRITE_CALENDAR)) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var quickInput by rememberSaveable { mutableStateOf("") }
    var statusText by remember { mutableStateOf("") }
    var pendingDeleteId by remember { mutableStateOf<Long?>(null) }
    val addedPrefix = stringResource(R.string.ui_calendar_added_prefix)

    val readPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasReadPerm = it
        hasWritePerm = system.hasPermission(Manifest.permission.WRITE_CALENDAR)
    }
    val writePermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasWritePerm = it
        val deleteId = pendingDeleteId
        pendingDeleteId = null
        if (it && deleteId != null) {
            statusText = if (system.deleteCalendarEvent(deleteId)) {
                context.getString(R.string.ui_calendar_deleted, deleteId)
            } else {
                context.getString(R.string.ui_calendar_delete_failed)
            }
            refreshTick++
        }
    }

    LaunchedEffect(hasReadPerm, refreshTick) {
        if (hasReadPerm) events = system.upcomingEvents(days = 7, limit = 60)
    }

    fun submitQuickAdd() {
        val raw = quickInput.trim()
        if (raw.isEmpty()) return
        if (!hasWritePerm) {
            statusText = context.getString(R.string.ui_calendar_need_write_perm)
            writePermLauncher.launch(Manifest.permission.WRITE_CALENDAR)
            return
        }
        val parsed = QuickEventParser.parse(raw)
        if (parsed == null) {
            statusText = context.getString(R.string.ui_calendar_parse_failed)
            return
        }
        if (system.addCalendarEvent(parsed.title, parsed.start, parsed.durationMinutes) != null) {
            statusText = context.getString(
                R.string.ui_calendar_added,
                parsed.title,
                QuickEventParser.formatClock(parsed.start)
            )
            quickInput = ""
            refreshTick++
            keyboard?.hide()
        } else {
            statusText = context.getString(R.string.ui_calendar_write_failed)
        }
    }

    val grouped = remember(events) {
        events.groupBy { ev ->
            Calendar.getInstance().apply {
                timeInMillis = ev.start
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        }.toSortedMap()
    }

    ModuleScaffold(
        title = stringResource(R.string.ui_calendar_title),
        onBack = onBack,
        trailing = {
            Text(
                text = stringResource(R.string.ui_system_calendar),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .clickable {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_MAIN)
                                    .setData(Uri.parse("content://com.android.calendar/time/"))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
                    .padding(6.dp)
            )
        }
    ) {
        if (!hasReadPerm) {
            PermissionPrompt(
                stringResource(R.string.ui_calendar_need_read_perm),
                stringResource(R.string.ui_grant)
            ) {
                readPermLauncher.launch(Manifest.permission.READ_CALENDAR)
            }
            return@ModuleScaffold
        }

        Column(modifier = Modifier.fillMaxSize()) {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MinimalInput(
                            value = quickInput,
                            onChange = { quickInput = it; statusText = "" },
                            placeholder = stringResource(R.string.ui_calendar_quick_placeholder),
                            modifier = Modifier.weight(1f),
                            onSubmit = { submitQuickAdd() }
                        )
                        Spacer(Modifier.width(8.dp))
                        MinimalButton(stringResource(R.string.ui_add), onClick = { submitQuickAdd() })
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = if (statusText.isNotBlank()) statusText
                        else stringResource(R.string.ui_calendar_format_hint),
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        color = if (statusText.startsWith(addedPrefix)) MaterialTheme.colorScheme.onBackground
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            if (events.isEmpty()) {
                EmptyHint(stringResource(R.string.ui_calendar_empty))
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    grouped.forEach { (_, dayEvents) ->
                        item(key = "header_${dayEvents.first().start}") {
                            Text(
                                text = "${QuickEventParser.formatDayHeader(dayEvents.first().start)} (${dayEvents.size})",
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 6.dp, bottom = 4.dp)
                            )
                        }
                        items(dayEvents, key = { it.id }) { ev ->
                            AgendaRow(
                                event = ev,
                                onOpen = { system.openCalendarEvent(ev.id) },
                                onDelete = {
                                    if (!hasWritePerm) {
                                        pendingDeleteId = ev.id
                                        writePermLauncher.launch(Manifest.permission.WRITE_CALENDAR)
                                    } else {
                                        statusText = if (system.deleteCalendarEvent(ev.id)) {
                                            context.getString(R.string.ui_calendar_deleted, ev.id)
                                        } else {
                                            context.getString(R.string.ui_calendar_delete_failed)
                                        }
                                        refreshTick++
                                    }
                                }
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outline, thickness = 0.5.dp)
                        }
                    }
                    item(key = "bottom_space") { Spacer(Modifier.height(16.dp)) }
                }
            }
        }
    }
}

@Composable
private fun AgendaRow(
    event: CalEvent,
    onOpen: () -> Unit,
    onDelete: () -> Unit
) {
    val untitledEventLabel = stringResource(R.string.ui_calendar_untitled)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.width(74.dp)) {
            Text(
                text = QuickEventParser.formatClock(event.start),
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = stringResource(R.string.ui_calendar_to, QuickEventParser.formatClock(event.end)),
                fontFamily = FontFamily.Monospace,
                fontSize = 10.5.sp,
                lineHeight = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Column(modifier = Modifier.weight(1f).clickable(onClick = onOpen)) {
            Text(
                text = event.title.ifBlank { untitledEventLabel },
                fontSize = 13.5.sp,
                lineHeight = 17.sp,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "#${event.id}",
                fontSize = 10.sp,
                lineHeight = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(6.dp))
        Text(
            text = stringResource(R.string.ui_open),
            fontSize = 11.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.clickable(onClick = onOpen).padding(horizontal = 6.dp, vertical = 4.dp)
        )
        Text(
            text = stringResource(R.string.ui_delete),
            fontSize = 11.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.clickable(onClick = onDelete).padding(start = 4.dp, end = 2.dp, top = 4.dp, bottom = 4.dp)
        )
    }
}
