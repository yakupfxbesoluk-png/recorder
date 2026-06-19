package com.voicerecorder

import android.app.*
import android.content.Context
import android.content.Intent
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

class RecordingService : Service() {

    companion object {
        const val CHANNEL_ID = "VoiceRecorderChannel"
        const val NOTIFICATION_ID = 2001

        const val ACTION_START = "ACTION_START"
        const val ACTION_PAUSE = "ACTION_PAUSE"
        const val ACTION_RESUME = "ACTION_RESUME"
        const val ACTION_STOP = "ACTION_STOP"

        // MainActivity'ye durum bildirmek için
        const val BROADCAST_STATE = "com.voicerecorder.STATE_UPDATE"
        const val EXTRA_STATE = "state"          // "recording" | "paused" | "stopped"
        const val EXTRA_ELAPSED_MS = "elapsed_ms"

        var isRecording = false
        var isPaused = false
    }

    private var mediaRecorder: MediaRecorder? = null
    private var outputFile: String = ""
    private var elapsedBeforePause = 0L     // duraklatmadan önce biriken süre
    private var segmentStartTime = 0L       // mevcut (devam eden) segmentin başlangıcı
    private var recordingStartTimestamp = 0L // ilk başlangıç (dosya adı/zaman damgası için)

    private val handler = Handler(Looper.getMainLooper())
    private val repository by lazy { RecordingRepository(this) }

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (isRecording && !isPaused) {
                val elapsed = currentElapsedMs()
                updateNotification(elapsed)
                broadcastState("recording", elapsed)
                handler.postDelayed(this, 1000)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startRecording()
            ACTION_PAUSE -> pauseRecording()
            ACTION_RESUME -> resumeRecording()
            ACTION_STOP -> stopRecording()
        }
        return START_STICKY
    }

    // ============= KAYIT KONTROLLERİ =============

    private fun startRecording() {
        if (isRecording) return

        try {
            outputFile = createOutputFilePath()
            recordingStartTimestamp = System.currentTimeMillis()
            elapsedBeforePause = 0L
            segmentStartTime = System.currentTimeMillis()

            mediaRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }

            mediaRecorder?.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(44100)
                setAudioEncodingBitRate(128000)
                setOutputFile(outputFile)
                prepare()
                start()
            }

            isRecording = true
            isPaused = false

            startForeground(NOTIFICATION_ID, buildNotification(0L, false))
            handler.post(tickRunnable)
            broadcastState("recording", 0L)

        } catch (e: Exception) {
            isRecording = false
            mediaRecorder?.release()
            mediaRecorder = null
        }
    }

    private fun pauseRecording() {
        if (!isRecording || isPaused) return

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                mediaRecorder?.pause()
            } else {
                // API 24 altı: pause desteklenmiyor, doğrudan durdurmak gerekir.
                // minSdk 26 olduğu için bu dal pratikte çalışmaz.
            }
            elapsedBeforePause += System.currentTimeMillis() - segmentStartTime
            isPaused = true
            handler.removeCallbacks(tickRunnable)
            updateNotification(elapsedBeforePause, true)
            broadcastState("paused", elapsedBeforePause)
        } catch (e: Exception) {
            // sessizce yoksay
        }
    }

    private fun resumeRecording() {
        if (!isRecording || !isPaused) return

        try {
            mediaRecorder?.resume()
            segmentStartTime = System.currentTimeMillis()
            isPaused = false
            handler.post(tickRunnable)
            broadcastState("recording", elapsedBeforePause)
        } catch (e: Exception) {
            // sessizce yoksay
        }
    }

    private fun stopRecording() {
        if (!isRecording) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        val finalElapsed = currentElapsedMs()

        try {
            mediaRecorder?.apply {
                stop()
                reset()
                release()
            }
        } catch (e: Exception) {
            // kayıt çok kısaysa stop() hata fırlatabilir
        }
        mediaRecorder = null

        handler.removeCallbacks(tickRunnable)

        if (finalElapsed < 1000) {
            File(outputFile).delete()
        } else {
            val recording = Recording(
                title = SimpleDateFormat("dd MMM yyyy, HH:mm", Locale("tr")).format(Date(recordingStartTimestamp)),
                filePath = outputFile,
                duration = finalElapsed,
                timestamp = recordingStartTimestamp,
                fileSize = File(outputFile).length()
            )
            repository.insertRecording(recording)
        }

        isRecording = false
        isPaused = false
        elapsedBeforePause = 0L

        broadcastState("stopped", finalElapsed)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun currentElapsedMs(): Long {
        return if (isPaused) elapsedBeforePause
        else elapsedBeforePause + (System.currentTimeMillis() - segmentStartTime)
    }

    // ============= BİLDİRİM =============

    private fun createOutputFilePath(): String {
        val dir = File(getExternalFilesDir(null), "Recordings")
        if (!dir.exists()) dir.mkdirs()
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        return File(dir, "REC_$ts.m4a").absolutePath
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "Ses Kaydedici", NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Aktif kayıt bildirimi"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun updateNotification(elapsedMs: Long, paused: Boolean = false) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(elapsedMs, paused))
    }

    private fun buildNotification(elapsedMs: Long, paused: Boolean): Notification {
        val contentIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        val pauseResumeAction = if (paused) {
            NotificationCompat.Action(
                R.drawable.ic_play, "Devam Et",
                servicePendingIntent(ACTION_RESUME, 1)
            )
        } else {
            NotificationCompat.Action(
                R.drawable.ic_pause, "Duraklat",
                servicePendingIntent(ACTION_PAUSE, 2)
            )
        }

        val stopAction = NotificationCompat.Action(
            R.drawable.ic_stop, "Durdur",
            servicePendingIntent(ACTION_STOP, 3)
        )

        val timeText = formatTime(elapsedMs)
        val statusText = if (paused) "Duraklatıldı • $timeText" else "Kaydediliyor • $timeText"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("🔴 Ses Kaydedici")
            .setContentText(statusText)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setSilent(true)
            .addAction(pauseResumeAction)
            .addAction(stopAction)
            .build()
    }

    private fun servicePendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, RecordingService::class.java).apply { this.action = action }
        return PendingIntent.getService(
            this, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun broadcastState(state: String, elapsedMs: Long) {
        val intent = Intent(BROADCAST_STATE).apply {
            putExtra(EXTRA_STATE, state)
            putExtra(EXTRA_ELAPSED_MS, elapsedMs)
        }
        LocalBroadcastManager.getInstance(this).sendBroadcast(intent)
    }

    private fun formatTime(ms: Long): String {
        val totalSeconds = ms / 1000
        val h = totalSeconds / 3600
        val m = (totalSeconds % 3600) / 60
        val s = totalSeconds % 60
        return if (h > 0) String.format("%02d:%02d:%02d", h, m, s)
        else String.format("%02d:%02d", m, s)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        handler.removeCallbacks(tickRunnable)
        if (isRecording) stopRecording()
        super.onDestroy()
    }
}
