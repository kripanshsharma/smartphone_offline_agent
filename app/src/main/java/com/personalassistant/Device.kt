package com.personalassistant

import android.app.*
import android.content.*
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.ByteArrayOutputStream
import java.io.File

val captureUri: Uri = Uri.parse("content://com.personalassistant.capture/photo.jpg")

class CaptureProvider : ContentProvider() {
    override fun onCreate() = true
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        require(uri == captureUri)
        return ParcelFileDescriptor.open(File(context!!.cacheDir, "capture.jpg"), ParcelFileDescriptor.parseMode(mode))
    }
    override fun getType(uri: Uri) = "image/jpeg"
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    override fun query(uri: Uri, columns: Array<out String>?, selection: String?, args: Array<out String>?, order: String?) = null
}

fun Context.loadImage(uri: Uri, side: Int): ByteArray {
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, info, _ ->
        val size = info.size
        val scale = minOf(1.0, side.toDouble() / maxOf(size.width, size.height))
        decoder.setTargetSize(maxOf(1, (size.width * scale).toInt()), maxOf(1, (size.height * scale).toInt()))
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
    return ByteArrayOutputStream().use {
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it))
        bitmap.recycle()
        it.toByteArray()
    }
}

data class Entry(val id: Int, val body: String, val due: Long?, val image: ByteArray?)

class Library(context: Context) : SQLiteOpenHelper(context, "library.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE entries(id INTEGER PRIMARY KEY AUTOINCREMENT, body TEXT NOT NULL, due INTEGER, photo BLOB)")
    }
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = error("Unsupported database revision")

    fun add(body: String, due: Long? = null, photo: ByteArray? = null): Int =
        writableDatabase.insertOrThrow("entries", null, ContentValues().apply {
            put("body", body)
            put("due", due)
            put("photo", photo)
        }).toInt()

    fun remove(id: Int) = writableDatabase.delete("entries", "id=?", arrayOf(id.toString()))

    fun search(query: String = "", pending: Boolean = false): List<Entry> {
        val result = mutableListOf<Entry>()
        val sql = if (pending) "SELECT id,body,due,NULL FROM entries WHERE due IS NOT NULL"
            else "SELECT id,body,due,NULL FROM entries WHERE instr(lower(body),lower(?))>0 ORDER BY id DESC LIMIT 100"
        readableDatabase.rawQuery(sql, if (pending) null else arrayOf(query)).use {
            while (it.moveToNext()) result += Entry(it.getInt(0), it.getString(1),
                if (it.isNull(2)) null else it.getLong(2), null)
        }
        return result
    }

    fun get(id: Int): Entry? =
        readableDatabase.rawQuery("SELECT id,body,due,photo FROM entries WHERE id=?", arrayOf(id.toString())).use {
            if (!it.moveToFirst()) null else Entry(id, it.getString(1),
                if (it.isNull(2)) null else it.getLong(2), it.getBlob(3))
        }
}

class ReminderReceiver : BroadcastReceiver() {
    companion object {
        fun schedule(context: Context, id: Int, due: Long?) {
            val alarm = context.getSystemService(AlarmManager::class.java)
            val intent = Intent(context, ReminderReceiver::class.java).putExtra("id", id)
            val pending = PendingIntent.getBroadcast(context, id, intent, PendingIntent.FLAG_IMMUTABLE)
            if (due == null) alarm.cancel(pending)
            else alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, due, pending)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        Library(context).use { db ->
            if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
                db.search(pending = true).forEach { schedule(context, it.id, it.due) }
                return
            }
            val entry = db.get(intent.getIntExtra("id", -1)) ?: return
            if (entry.due == null) return
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel("reminders", "Reminders", NotificationManager.IMPORTANCE_DEFAULT))
            if (!manager.areNotificationsEnabled()) return
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            manager.notify(entry.id, Notification.Builder(context, "reminders")
                .setSmallIcon(android.R.drawable.ic_popup_reminder).setContentTitle("Pocket Lens")
                .setContentText(entry.body).setContentIntent(open).setAutoCancel(true).build())
            db.writableDatabase.execSQL("UPDATE entries SET due=NULL WHERE id=?", arrayOf(entry.id))
        }
    }
}
