package com.clickey.launcher.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CallLog
import android.provider.CalendarContract
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class SmsItem(
    val id: Long,
    val address: String,
    val body: String,
    val date: Long,
    val read: Boolean,
    val type: Int = Telephony.Sms.MESSAGE_TYPE_INBOX
)
data class CallItem(val number: String, val name: String?, val type: Int, val date: Long, val duration: Long)
data class CalEvent(val id: Long, val title: String, val start: Long, val end: Long, val calendarId: Long)

class SystemDataSource(private val context: Context) {
    private val timeFmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())

    fun hasPermission(vararg perms: String): Boolean =
        perms.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    fun unreadSmsCount(): Int {
        if (!hasPermission(Manifest.permission.READ_SMS)) return 0
        return runCatching {
            context.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                arrayOf("COUNT(*)"),
                "read = 0",
                null,
                null
            )?.use { c -> if (c.moveToFirst()) c.getInt(0) else 0 } ?: 0
        }.getOrDefault(0)
    }

    fun recentSms(limit: Int = 20): List<SmsItem> {
        if (!hasPermission(Manifest.permission.READ_SMS)) return emptyList()
        return runCatching {
            val list = mutableListOf<SmsItem>()
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf("_id", "address", "body", "date", "read", "type"),
                null, null, "date DESC LIMIT $limit"
            )?.use { c ->
                while (c.moveToNext()) {
                    list.add(
                        SmsItem(
                            id = c.getLong(0),
                            address = c.getString(1).orEmpty(),
                            body = c.getString(2).orEmpty(),
                            date = c.getLong(3),
                            read = c.getInt(4) == 1,
                            type = c.getInt(5)
                        )
                    )
                }
            }
            list
        }.getOrDefault(emptyList())
    }

    fun sendSms(number: String, message: String) {
        val sms = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            context.getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }
        val parts = sms.divideMessage(message)
        sms.sendMultipartTextMessage(number, null, parts, null, null)
    }

    fun recentCalls(limit: Int = 20): List<CallItem> {
        if (!hasPermission(Manifest.permission.READ_CALL_LOG)) return emptyList()
        return runCatching {
            val list = mutableListOf<CallItem>()
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION),
                null, null, "date DESC LIMIT $limit"
            )?.use { c ->
                while (c.moveToNext()) {
                    list.add(
                        CallItem(
                            number = c.getString(0).orEmpty(),
                            name = c.getString(1),
                            type = c.getInt(2),
                            date = c.getLong(3),
                            duration = c.getLong(4)
                        )
                    )
                }
            }
            list
        }.getOrDefault(emptyList())
    }

    fun loadContacts(): List<ContactInfo> {
        if (!hasPermission(Manifest.permission.READ_CONTACTS)) return emptyList()
        return runCatching {
            val list = mutableListOf<ContactInfo>()
            context.contentResolver.query(
                android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    android.provider.ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                    android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                null, null, null
            )?.use { c ->
                while (c.moveToNext() && list.size < 3000) {
                    val name = c.getString(1).orEmpty()
                    val num = c.getString(2).orEmpty()
                    if (name.isNotBlank() && num.isNotBlank()) {
                        list.add(ContactInfo(c.getLong(0), name, num))
                    }
                }
            }
            list
        }.getOrDefault(emptyList())
    }

    fun placeCall(number: String): Boolean {
        val direct = hasPermission(Manifest.permission.CALL_PHONE)
        val action = if (direct) Intent.ACTION_CALL else Intent.ACTION_DIAL
        val intent = Intent(action, Uri.parse("tel:${Uri.encode(number)}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent); true }.getOrDefault(false)
    }

    /** 新增联系人（姓名+电话）。返回是否成功。需要 WRITE_CONTACTS 权限。 */
    fun addContact(name: String, number: String): Boolean {
        if (!hasPermission(Manifest.permission.WRITE_CONTACTS)) return false
        return runCatching {
            val raw = android.content.ContentValues().apply {
                put(android.provider.ContactsContract.RawContacts.ACCOUNT_TYPE, null as String?)
                put(android.provider.ContactsContract.RawContacts.ACCOUNT_NAME, null as String?)
            }
            val rawUri = context.contentResolver.insert(android.provider.ContactsContract.RawContacts.CONTENT_URI, raw)
                ?: return@runCatching false
            val rawId = android.content.ContentUris.parseId(rawUri)
            val nameValues = android.content.ContentValues().apply {
                put(android.provider.ContactsContract.Data.RAW_CONTACT_ID, rawId)
                put(android.provider.ContactsContract.Data.MIMETYPE,
                    android.provider.ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                put(android.provider.ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name)
            }
            context.contentResolver.insert(android.provider.ContactsContract.Data.CONTENT_URI, nameValues)
            val phoneValues = android.content.ContentValues().apply {
                put(android.provider.ContactsContract.Data.RAW_CONTACT_ID, rawId)
                put(android.provider.ContactsContract.Data.MIMETYPE,
                    android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                put(android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER, number)
                put(android.provider.ContactsContract.CommonDataKinds.Phone.TYPE,
                    android.provider.ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
            }
            context.contentResolver.insert(android.provider.ContactsContract.Data.CONTENT_URI, phoneValues)
            true
        }.getOrDefault(false)
    }

    /** 把号码追加到已有联系人（按 contactId 找到对应的 RawContactId）。返回是否成功。 */
    fun addPhoneToContact(contactId: Long, number: String): Boolean {
        if (!hasPermission(Manifest.permission.WRITE_CONTACTS)) return false
        return runCatching {
            // 从 Data 表反查该 contactId 下任意一行的 RAW_CONTACT_ID
            val rawId = context.contentResolver.query(
                android.provider.ContactsContract.Data.CONTENT_URI,
                arrayOf(android.provider.ContactsContract.Data.RAW_CONTACT_ID),
                "${android.provider.ContactsContract.Data.CONTACT_ID} = ?",
                arrayOf(contactId.toString()),
                null
            )?.use { c -> if (c.moveToFirst()) c.getLong(0) else -1L } ?: -1L
            if (rawId < 0) {
                android.util.Log.w("SystemDataSource", "addPhoneToContact: 找不到 contactId=$contactId 对应的 Data 行")
                return@runCatching false
            }
            val values = android.content.ContentValues().apply {
                put(android.provider.ContactsContract.Data.RAW_CONTACT_ID, rawId)
                put(android.provider.ContactsContract.Data.MIMETYPE,
                    android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                put(android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER, number)
                put(android.provider.ContactsContract.CommonDataKinds.Phone.TYPE,
                    android.provider.ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
            }
            val uri = context.contentResolver.insert(android.provider.ContactsContract.Data.CONTENT_URI, values)
            if (uri == null) {
                android.util.Log.w("SystemDataSource", "addPhoneToContact: insert Data 返回 null, rawId=$rawId")
                return@runCatching false
            }
            true
        }.getOrElse {
            android.util.Log.e("SystemDataSource", "addPhoneToContact 直接写入失败 contactId=$contactId, 改用系统编辑页", it)
            false
        }
    }

    /** 跳系统联系人编辑页（向已有联系人追加号码），由系统完成写入。 */
    fun openEditContactToAddPhone(contactId: Long, number: String) {
        val uri = android.provider.ContactsContract.Contacts.CONTENT_URI.buildUpon()
            .appendPath(contactId.toString())
            .build()
        val intent = Intent(Intent.ACTION_EDIT, uri).apply {
            putExtra(android.provider.ContactsContract.Intents.Insert.PHONE, number)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    fun openDialer(number: String = "") {
        val uri = if (number.isNotBlank()) Uri.parse("tel:${Uri.encode(number)}") else null
        val intent = Intent(Intent.ACTION_DIAL, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    fun upcomingEvents(days: Int = 1, limit: Int = 10): List<CalEvent> {
        if (!hasPermission(Manifest.permission.READ_CALENDAR)) return emptyList()
        val now = System.currentTimeMillis()
        val end = Calendar.getInstance().apply {
            timeInMillis = now
            add(Calendar.DAY_OF_YEAR, days)
            set(Calendar.HOUR_OF_DAY, 23)
            set(Calendar.MINUTE, 59)
        }.timeInMillis
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            .appendPath(now.toString())
            .appendPath(end.toString())
            .build()
        return runCatching {
            val list = mutableListOf<CalEvent>()
            context.contentResolver.query(
                uri,
                arrayOf(CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE,
                    CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
                    CalendarContract.Instances.CALENDAR_ID),
                null, null, "begin ASC LIMIT $limit"
            )?.use { c ->
                while (c.moveToNext()) {
                    list.add(CalEvent(c.getLong(0), c.getString(1).orEmpty(), c.getLong(2), c.getLong(3), c.getLong(4)))
                }
            }
            list
        }.getOrDefault(emptyList())
    }

    fun addCalendarEvent(title: String, start: Long, durationMinutes: Int = 60, end: Long? = null): Long? {
        if (!hasPermission(Manifest.permission.WRITE_CALENDAR)) return null
        val calId = runCatching {
            context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                arrayOf(CalendarContract.Calendars._ID),
                "visible = 1",
                null, null
            )?.use { c -> if (c.moveToFirst()) c.getLong(0) else -1L } ?: -1L
        }.getOrDefault(-1L)
        if (calId < 0) return null
        val actualEnd = end ?: (start + durationMinutes * 60_000L)
        val values = android.content.ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calId)
            put(CalendarContract.Events.TITLE, title)
            put(CalendarContract.Events.DTSTART, start)
            put(CalendarContract.Events.DTEND, actualEnd)
            put(CalendarContract.Events.EVENT_TIMEZONE, java.util.TimeZone.getDefault().id)
        }
        return runCatching {
            context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)?.lastPathSegment?.toLongOrNull()
        }.getOrNull()
    }

    fun deleteCalendarEvent(eventId: Long): Boolean {
        if (!hasPermission(Manifest.permission.WRITE_CALENDAR)) return false
        val uri = android.content.ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        return runCatching { context.contentResolver.delete(uri, null, null) > 0 }.getOrDefault(false)
    }

    /** 更新日程：title/start/end 传 null 表示不改。返回更新后的实际字段摘要，失败返回 null。 */
    fun updateCalendarEvent(
        eventId: Long,
        title: String? = null,
        start: Long? = null,
        end: Long? = null
    ): Boolean {
        if (!hasPermission(Manifest.permission.WRITE_CALENDAR)) return false
        // 若只改了时间，先读旧 duration 保证 end 不丢
        val existingEnd = if (end == null && start != null) {
            runCatching {
                context.contentResolver.query(
                    CalendarContract.Events.CONTENT_URI,
                    arrayOf(
                        CalendarContract.Events.DTSTART,
                        CalendarContract.Events.DTEND
                    ),
                    "${CalendarContract.Events._ID} = ?",
                    arrayOf(eventId.toString()),
                    null
                )?.use { c ->
                    if (c.moveToFirst()) {
                        val oldStart = c.getLong(0)
                        val oldEnd = c.getLong(1)
                        start + (oldEnd - oldStart)
                    } else null
                }
            }.getOrNull()
        } else null
        val values = android.content.ContentValues().apply {
            if (!title.isNullOrBlank()) put(CalendarContract.Events.TITLE, title.take(200))
            if (start != null) put(CalendarContract.Events.DTSTART, start)
            val actualEnd = end ?: existingEnd
            if (actualEnd != null) put(CalendarContract.Events.DTEND, actualEnd)
            if (size() == 0) return false
        }
        val uri = android.content.ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        return runCatching { context.contentResolver.update(uri, values, null, null) > 0 }.getOrDefault(false)
    }

    fun openCalendarEvent(eventId: Long) {
        val uri = android.content.ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    fun openSmsApp() {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    fun formatTime(ts: Long): String = timeFmt.format(Date(ts))

    fun parseDateTime(input: String): Long? {
        val text = input.trim()
        // 纯数字毫秒时间戳
        text.toLongOrNull()?.let { return it }
        val formats = listOf(
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd HH:mm",
            "yyyy/MM/dd HH:mm:ss",
            "yyyy/MM/dd HH:mm",
            "MM-dd HH:mm",
            "yyyy-MM-dd",
            "HH:mm"
        )
        for (f in formats) {
            runCatching {
                val sdf = SimpleDateFormat(f, Locale.getDefault())
                sdf.isLenient = false
                val parsed = sdf.parse(text) ?: return@runCatching
                val cal = Calendar.getInstance()
                cal.time = parsed
                if (f == "HH:mm") {
                    val now = Calendar.getInstance()
                    cal.set(now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH))
                    if (cal.timeInMillis < now.timeInMillis - 60_000) cal.add(Calendar.DAY_OF_YEAR, 1)
                }
                if (f == "MM-dd HH:mm") {
                    val now = Calendar.getInstance()
                    cal.set(Calendar.YEAR, now.get(Calendar.YEAR))
                }
                return cal.timeInMillis
            }
        }
        return null
    }
}
