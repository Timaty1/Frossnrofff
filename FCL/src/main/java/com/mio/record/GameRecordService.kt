package com.mio.record

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.MediaScannerConnection
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.tungsten.fcl.R
import com.tungsten.fcl.activity.JVMActivity
import com.tungsten.fclcore.util.Logging
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.logging.Level

/**
 * Unrealnoob: запись игры (экран -> mp4).
 *
 * Foreground-сервис типа mediaProjection (обязателен с Android 10/14): держит MediaProjection,
 * VirtualDisplay и MediaRecorder. Видео сохраняется в публичную папку `Movies/UnrealNoob`
 * (через MediaStore на Android 10+, обычным файлом на более старых), поэтому оно видно в галерее.
 *
 * Пока только видео, без звука.
 */
class GameRecordService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var recorder: MediaRecorder? = null

    // Куда пишем: либо MediaStore-запись (API 29+), либо обычный файл.
    private var outputUri: Uri? = null
    private var outputFile: File? = null
    private var outputPfd: ParcelFileDescriptor? = null
    private var displayName: String = ""

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            // Пользователь остановил проекцию из системы (шторка, статус-бар) - корректно завершаем запись.
            mainHandler.post { finishRecording(notifyUser = true) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> handleStart(intent)
            ACTION_STOP -> finishRecording(notifyUser = true)
            else -> stopSelfSafe()
        }
        return START_NOT_STICKY
    }

    private fun handleStart(intent: Intent) {
        if (recording) return
        // Сначала foreground с типом mediaProjection, и только потом getMediaProjection (требование Android 14+).
        startForegroundCompat()

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        @Suppress("DEPRECATION")
        val data: Intent? = intent.getParcelableExtra(EXTRA_RESULT_DATA)
        val width = intent.getIntExtra(EXTRA_WIDTH, 0)
        val height = intent.getIntExtra(EXTRA_HEIGHT, 0)
        val dpi = intent.getIntExtra(EXTRA_DPI, 320)
        if (resultCode != Activity.RESULT_OK || data == null || width <= 0 || height <= 0) {
            fail(getString(R.string.unreal_record_no_permission))
            return
        }

        try {
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val proj = manager.getMediaProjection(resultCode, data)
                ?: throw IllegalStateException("MediaProjection is null")
            projection = proj
            // На Android 14+ callback нужно зарегистрировать до createVirtualDisplay.
            proj.registerCallback(projectionCallback, mainHandler)

            val rec = createRecorder(width, height)
            recorder = rec

            virtualDisplay = proj.createVirtualDisplay(
                "UnrealnoobRecord",
                width, height, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                rec.surface, null, mainHandler
            )
            rec.start()
            recording = true
            startedAt = System.currentTimeMillis()
            notifyState(true)
        } catch (t: Throwable) {
            Logging.LOG.log(Level.WARNING, "Failed to start recording", t)
            cleanup(deleteOutput = true)
            fail(getString(R.string.unreal_record_failed, t.message ?: t.javaClass.simpleName))
        }
    }

    @Suppress("DEPRECATION")
    private fun createRecorder(width: Int, height: Int): MediaRecorder {
        val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this) else MediaRecorder()
        rec.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        rec.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        rec.setVideoSize(width, height)
        rec.setVideoFrameRate(FRAME_RATE)
        rec.setVideoEncodingBitRate(
            (width.toLong() * height * FRAME_RATE * 0.15).toLong()
                .coerceIn(4_000_000L, 20_000_000L).toInt()
        )
        displayName = "UnrealNoob_" + SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
        openOutput(rec)
        rec.prepare()
        return rec
    }

    private fun openOutput(rec: MediaRecorder) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "$displayName.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/$FOLDER_NAME")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MediaStore insert failed")
            outputUri = uri
            val pfd = contentResolver.openFileDescriptor(uri, "w")
                ?: throw IllegalStateException("Cannot open output file")
            outputPfd = pfd
            rec.setOutputFile(pfd.fileDescriptor)
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), FOLDER_NAME)
            if (!dir.exists() && !dir.mkdirs()) throw IllegalStateException("Cannot create $dir")
            val file = File(dir, "$displayName.mp4")
            outputFile = file
            rec.setOutputFile(file.absolutePath)
        }
    }

    /** Останавливает запись, финализирует файл и (по желанию) сообщает пользователю результат. */
    private fun finishRecording(notifyUser: Boolean) {
        if (!recording) {
            stopSelfSafe()
            return
        }
        recording = false
        var ok = true
        try {
            recorder?.stop()
        } catch (t: RuntimeException) {
            // stop() бросает исключение, если не записано ни одного кадра - файл бесполезен.
            Logging.LOG.log(Level.WARNING, "MediaRecorder.stop failed", t)
            ok = false
        }
        val name = "$displayName.mp4"
        val uri = outputUri
        val file = outputFile
        cleanup(deleteOutput = !ok)
        if (ok) {
            if (uri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                try {
                    contentResolver.update(uri, values, null, null)
                } catch (t: Throwable) {
                    Logging.LOG.log(Level.WARNING, "Failed to publish recording", t)
                }
            } else if (file != null) {
                MediaScannerConnection.scanFile(this, arrayOf(file.absolutePath), arrayOf("video/mp4"), null)
            }
        }
        outputUri = null
        outputFile = null
        notifyState(false)
        if (notifyUser) {
            val msg = if (ok) getString(R.string.unreal_record_saved, "Movies/$FOLDER_NAME/$name") else getString(R.string.unreal_record_empty)
            mainHandler.post { listener?.onMessage(msg) }
        }
        stopSelfSafe()
    }

    private fun cleanup(deleteOutput: Boolean) {
        try { virtualDisplay?.release() } catch (_: Throwable) {}
        virtualDisplay = null
        try { recorder?.reset() } catch (_: Throwable) {}
        try { recorder?.release() } catch (_: Throwable) {}
        recorder = null
        try { outputPfd?.close() } catch (_: Throwable) {}
        outputPfd = null
        projection?.let {
            try { it.unregisterCallback(projectionCallback) } catch (_: Throwable) {}
            try { it.stop() } catch (_: Throwable) {}
        }
        projection = null
        if (deleteOutput) {
            try { outputUri?.let { contentResolver.delete(it, null, null) } } catch (_: Throwable) {}
            try { outputFile?.delete() } catch (_: Throwable) {}
            outputUri = null
            outputFile = null
        }
    }

    private fun fail(message: String) {
        recording = false
        notifyState(false)
        mainHandler.post { listener?.onMessage(message) }
        stopSelfSafe()
    }

    private fun notifyState(isRecording: Boolean) {
        mainHandler.post { listener?.onStateChanged(isRecording) }
    }

    private fun stopSelfSafe() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (recording) {
            recording = false
            try { recorder?.stop() } catch (_: Throwable) {}
            cleanup(deleteOutput = false)
            notifyState(false)
        }
        super.onDestroy()
    }

    // ---------------- уведомление ----------------

    private fun startForegroundCompat() {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.unreal_record_channel), NotificationManager.IMPORTANCE_LOW)
            )
        }
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, JVMActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, GameRecordService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_baseline_videogame_asset_24)
            .setContentTitle(getString(R.string.unreal_record_notification_title))
            .setContentText(getString(R.string.unreal_record_notification_text))
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.unreal_record_notification_stop), stopIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    interface Listener {
        fun onStateChanged(recording: Boolean)
        fun onMessage(message: String)
    }

    companion object {
        const val FOLDER_NAME = "UnrealNoob"
        private const val FRAME_RATE = 30
        private const val NOTIFICATION_ID = 1303
        private const val CHANNEL_ID = "game_record"

        private const val ACTION_START = "com.mio.record.START"
        private const val ACTION_STOP = "com.mio.record.STOP"
        private const val EXTRA_RESULT_CODE = "resultCode"
        private const val EXTRA_RESULT_DATA = "resultData"
        private const val EXTRA_WIDTH = "width"
        private const val EXTRA_HEIGHT = "height"
        private const val EXTRA_DPI = "dpi"

        @Volatile
        @JvmStatic
        var recording = false
            private set

        /** Время начала записи (ms, System.currentTimeMillis), для таймера на кнопке. */
        @Volatile
        @JvmStatic
        var startedAt = 0L
            private set

        /** Слушатель состояния (кнопка в игре). Вызывается в главном потоке. */
        @Volatile
        @JvmStatic
        var listener: Listener? = null

        @JvmStatic
        fun start(context: Context, resultCode: Int, data: Intent, width: Int, height: Int, dpi: Int) {
            val intent = Intent(context, GameRecordService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_RESULT_DATA, data)
                .putExtra(EXTRA_WIDTH, width)
                .putExtra(EXTRA_HEIGHT, height)
                .putExtra(EXTRA_DPI, dpi)
            context.startForegroundService(intent)
        }

        @JvmStatic
        fun stop(context: Context) {
            if (!recording) return
            context.startService(Intent(context, GameRecordService::class.java).setAction(ACTION_STOP))
        }
    }
}
