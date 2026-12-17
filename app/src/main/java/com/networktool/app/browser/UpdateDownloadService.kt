package com.networktool.app.browser

import com.networktool.app.R

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * 在线更新下载：前台服务 + 通知栏进度 + WakeLock。
 *
 * 不用 DownloadManager：部分系统（尤其模拟器/定制 ROM）会把它停在
 * 「等待网络」状态，既不下发通知也不继续，用户完全看不到进度。
 * 这里直接用 HttpURLConnection 下载到 App 专属目录，完成后发通知并广播给设置页。
 */
class UpdateDownloadService : Service() {

    private var worker: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != ACTION_START) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY
        val url = intent.getStringExtra(EXTRA_URL).orEmpty()
        val version = intent.getStringExtra(EXTRA_VERSION).orEmpty()
        val fileName = intent.getStringExtra(EXTRA_FILE_NAME).orEmpty()
        if (url.isBlank() || version.isBlank() || fileName.isBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }

        running = true
        startForeground(NOTIF_PROGRESS, progressNotification(version, 0, -1))
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DesktopBrowser:update")
            .apply { acquire(10 * 60 * 1000L) }
        worker = Thread({ download(url, version, fileName) }, "update-download").also { it.start() }
        return START_NOT_STICKY
    }

    private fun download(url: String, version: String, fileName: String) {
        val prefs = Prefs(this)
        var conn: HttpURLConnection? = null
        var part: File? = null
        try {
            val dir = UpdateChecker.updateDir(this)
            if (!dir.exists() && !dir.mkdirs()) throw IOException("无法创建更新目录")
            val target = File(dir, fileName)
            part = File(dir, "$fileName.part")
            part.delete()
            if (target.exists()) target.delete()

            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("Accept", "*/*")
                setRequestProperty(
                    "User-Agent",
                    "DesktopBrowser/${com.networktool.app.BuildConfig.VERSION_NAME} (${com.networktool.app.BuildConfig.VERSION_CODE})"
                )
            }
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: -1L
            var downloaded = 0L
            var lastNotify = 0L
            conn.inputStream.use { input ->
                FileOutputStream(part).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        downloaded += n
                        val now = System.currentTimeMillis()
                        if (now - lastNotify >= 500) {
                            lastNotify = now
                            notifyProgress(version, downloaded, total)
                        }
                    }
                    output.flush()
                }
            }
            if (!part.exists() || part.length() <= 0L) throw IOException("下载文件为空")
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            prefs.pendingUpdateId = -1L
            prefs.pendingUpdateVersion = version
            prefs.pendingUpdateFile = target.absolutePath
            BrowserLog.i(TAG, "更新下载完成：${target.absolutePath}（${target.length()} 字节）")
            sendBroadcast(
                Intent(ACTION_DONE).setPackage(packageName)
                    .putExtra(EXTRA_VERSION, version)
                    .putExtra(EXTRA_FILE, target.absolutePath)
            )
            notifyReady(version, target)
        } catch (e: Exception) {
            BrowserLog.e(TAG, "更新下载失败", e)
            part?.delete()
            prefs.pendingUpdateId = -1L
            prefs.pendingUpdateVersion = ""
            prefs.pendingUpdateFile = ""
            val message = e.message?.takeIf { it.isNotBlank() } ?: "未知错误"
            sendBroadcast(
                Intent(ACTION_FAILED).setPackage(packageName)
                    .putExtra(EXTRA_ERROR, message)
            )
            notifyFailed(version, message)
        } finally {
            conn?.disconnect()
            releaseWakeLock()
            running = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun progressNotification(version: String, bytes: Long, total: Long): Notification {
        val percent = if (total > 0) ((bytes * 100) / total).toInt().coerceIn(0, 100) else -1
        val text = if (percent >= 0) {
            getString(R.string.db_update_notif_downloading_text, percent)
        } else {
            getString(R.string.db_update_notif_downloading_unknown)
        }
        return NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.db_ic_update)
            .setContentTitle(getString(R.string.db_update_notif_downloading_title, version))
            .setContentText(text)
            .setProgress(100, percent.coerceAtLeast(0), percent < 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun notifyProgress(version: String, bytes: Long, total: Long) {
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
            .notify(NOTIF_PROGRESS, progressNotification(version, bytes, total))
    }

    private fun notifyReady(version: String, file: File) {
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val install = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, UpdateChecker.APK_MIME)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pending = PendingIntent.getActivity(
            this,
            0,
            install,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_READY)
            .setSmallIcon(R.drawable.db_ic_update)
            .setContentTitle(getString(R.string.db_update_notif_ready_title, version))
            .setContentText(getString(R.string.db_update_notif_ready_text))
            .setAutoCancel(true)
            .setContentIntent(pending)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
            .notify(NOTIF_READY, notification)
    }

    private fun notifyFailed(version: String, message: String) {
        val open = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pending = PendingIntent.getActivity(
            this,
            1,
            open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_READY)
            .setSmallIcon(R.drawable.db_ic_update)
            .setContentTitle(getString(R.string.db_update_notif_failed_title))
            .setContentText(message)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
            .notify(NOTIF_FAILED, notification)
    }

    private fun createChannels() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_PROGRESS,
                getString(R.string.db_update_notif_channel_download),
                NotificationManager.IMPORTANCE_LOW
            ).apply { setShowBadge(false) }
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_READY,
                getString(R.string.db_update_notif_channel_ready),
                NotificationManager.IMPORTANCE_DEFAULT
            )
        )
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    override fun onDestroy() {
        val wasRunning = running
        running = false
        worker?.interrupt()
        releaseWakeLock()
        if (wasRunning) {
            // 服务被系统杀掉：清掉“正在下载”标记，避免设置页永远停在下载中
            val prefs = Prefs(this)
            prefs.pendingUpdateId = -1L
            prefs.pendingUpdateVersion = ""
            prefs.pendingUpdateFile = ""
            sendBroadcast(
                Intent(ACTION_FAILED).setPackage(packageName)
                    .putExtra(EXTRA_ERROR, "下载被系统中断")
            )
        }
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.networktool.app.browser.UPDATE_DOWNLOAD_START"
        const val ACTION_DONE = "com.networktool.app.browser.UPDATE_DOWNLOAD_DONE"
        const val ACTION_FAILED = "com.networktool.app.browser.UPDATE_DOWNLOAD_FAILED"
        const val EXTRA_URL = "url"
        const val EXTRA_VERSION = "version"
        const val EXTRA_FILE_NAME = "file_name"
        const val EXTRA_FILE = "file"
        const val EXTRA_ERROR = "error"

        private const val TAG = "UpdateDownload"
        private const val CHANNEL_PROGRESS = "update_download"
        private const val CHANNEL_READY = "update_ready"
        private const val NOTIF_PROGRESS = 2001
        private const val NOTIF_READY = 2002
        private const val NOTIF_FAILED = 2003
    }
}
