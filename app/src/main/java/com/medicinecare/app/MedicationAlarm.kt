package com.medicinecare.app

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import java.time.LocalDateTime

@Serializable
internal data class AlarmSession(
    val detail: String,
    val privateDetails: Boolean,
    val test: Boolean,
    val doses: List<AlarmDose> = emptyList(),
    val confirmOnDismiss: Boolean = false,
    val token: String = id(),
) {
    val id get() = doses.firstOrNull()?.id.orEmpty()
    val count get() = doses.size
    val confirmsDose get() = confirmOnDismiss && !test && doses.isNotEmpty()
    val dismissLabel get() = if (confirmsDose) "关闭并确认服药" else "关闭闹钟"
}

internal object MedicationAlarm {
    const val DISMISS = "com.medicinecare.app.DISMISS_MEDICATION_ALARM"
    const val TIMEOUT = "com.medicinecare.app.MEDICATION_ALARM_TIMEOUT"
    const val SESSION_TOKEN = "alarm-token"
    const val STOPPED_AT = "alarm-stopped-at"
    private const val SESSION = "alarm-session"
    const val NOTIFICATION_ID = 8421
    const val CHANNEL = "medication-alarm"

    private val current = MutableStateFlow<AlarmSession?>(null)
    val active = current.asStateFlow()

    fun publish(session: AlarmSession?) { current.value = session }

    fun start(context: Context, session: AlarmSession): Boolean = try {
        val intent = Intent(context, MedicationAlarmService::class.java)
            .putExtra(SESSION, careJson.encodeToString(AlarmSession.serializer(), session))
        ContextCompat.startForegroundService(context, intent)
        true
    } catch (_: IllegalStateException) {
        false
    } catch (_: SecurityException) {
        false
    }

    fun read(intent: Intent): AlarmSession? = intent.getStringExtra(SESSION)?.let {
        runCatching { careJson.decodeFromString(AlarmSession.serializer(), it) }.getOrNull()
    }

    fun dismissIntent(context: Context, session: AlarmSession): Intent =
        Intent(context, ReminderReceiver::class.java).setAction(DISMISS)
            .setData("medicinecare://alarm/${session.token}".toUri())
            .putExtra(SESSION_TOKEN, session.token)

    // Android matches stopService by the explicit component, regardless of the Intent instance.
    @android.annotation.SuppressLint("ImplicitSamInstance")
    fun stop(context: Context, token: String? = null): Boolean {
        if (token == null) publish(null) else {
            val session = current.value?.takeIf { it.token == token } ?: return false
            if (!current.compareAndSet(session, null)) return false
        }
        context.stopService(Intent(context, MedicationAlarmService::class.java))
        return true
    }

    fun finishByTimeout(context: Context, token: String, stoppedAt: LocalDateTime = LocalDateTime.now()) {
        val expired = active.value?.takeIf { it.token == token } ?: return
        if (!stop(context, token) || expired.test) return
        context.sendBroadcast(Intent(context, ReminderReceiver::class.java)
            .setAction(TIMEOUT)
            .putExtra(SESSION, careJson.encodeToString(AlarmSession.serializer(), expired))
            .putExtra(STOPPED_AT, stoppedAt.toString()))
    }

    fun notification(context: Context, session: AlarmSession): Notification {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "服药闹钟", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "响铃和锁屏亮屏提示"
            setSound(null, null)
        })
        val display = PendingIntent.getActivity(context, 0,
            Intent(context, MedicationAlarmActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val dismiss = PendingIntent.getBroadcast(context, 0, dismissIntent(context, session), PendingIntent.FLAG_IMMUTABLE)
        val notice = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_reminder)
            .setContentTitle(if (session.test) "测试服药闹钟" else "服药时间到了")
            .setContentText(if (session.test) "点按查看亮屏提示" else "有 ${session.count} 项用药提醒")
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setContentIntent(display)
            .addAction(0, session.dismissLabel, dismiss)
        if (AlarmPreferences.canShowOnLockScreen(context)) notice.setFullScreenIntent(display, true)
        return notice.build()
    }
}

class MedicationAlarmService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val timeout = Runnable {
        session?.let { MedicationAlarm.finishByTimeout(this, it.token) }
    }
    private val alarmAudio = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()
    private var player: MediaPlayer? = null
    private var session: AlarmSession? = null
    private var volume = 1f
    private val audioFocus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(alarmAudio)
        .setOnAudioFocusChangeListener { change ->
            if (change == AudioManager.AUDIOFOCUS_LOSS) stopSelf()
        }.build()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val requested = intent?.let(MedicationAlarm::read)
        if (requested == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        session = requested
        volume = AlarmPreferences.read(this).volumePercent / 100f
        MedicationAlarm.publish(requested)
        try {
            val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
            ServiceCompat.startForeground(this, MedicationAlarm.NOTIFICATION_ID,
                MedicationAlarm.notification(this, requested), type)
        } catch (_: RuntimeException) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (!requested.test && ReminderScheduler.canNotify(this) &&
            getSystemService(NotificationManager::class.java).getNotificationChannel(MedicationAlarm.CHANNEL)?.importance !=
            NotificationManager.IMPORTANCE_NONE) {
            DoseReminderDelivery.record(this, requested.doses)
        }
        handler.removeCallbacks(timeout)
        handler.postDelayed(timeout, if (requested.test) 15_000L else 120_000L)
        releasePlayer()
        val focus = getSystemService(AudioManager::class.java).requestAudioFocus(audioFocus)
        if (focus == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            val defaultAlarm = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM)
            val bundled = "android.resource://$packageName/${R.raw.medication_alarm}".toUri()
            play(listOfNotNull(AlarmPreferences.customSound(this)?.let(Uri::fromFile), defaultAlarm, bundled))
        }
        return START_NOT_STICKY
    }

    private fun play(sources: List<Uri>) {
        val source = sources.firstOrNull() ?: return
        val media = MediaPlayer()
        player = media
        fun nextSource() {
            releasePlayer()
            play(sources.drop(1))
        }
        try {
            media.setAudioAttributes(alarmAudio)
            media.setVolume(volume, volume)
            media.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK)
            media.isLooping = true
            media.setDataSource(this, source)
            media.setOnPreparedListener {
                if (player === it) {
                    if (runCatching { it.start() }.isFailure) nextSource()
                    else session?.takeUnless(AlarmSession::test)?.let { ringing ->
                        DoseReminderDelivery.record(this, ringing.doses)
                    }
                }
            }
            media.setOnErrorListener { failed, _, _ ->
                if (player === failed) nextSource()
                true
            }
            media.prepareAsync()
        } catch (_: Exception) {
            nextSource()
        }
    }

    private fun releasePlayer() {
        val previous = player
        player = null
        previous?.release()
    }

    override fun onDestroy() {
        handler.removeCallbacks(timeout)
        releasePlayer()
        getSystemService(AudioManager::class.java).abandonAudioFocusRequest(audioFocus)
        if (MedicationAlarm.active.value == session) MedicationAlarm.publish(null)
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}

class MedicationAlarmActivity : ComponentActivity() {
    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableEdgeToEdge()
        setContent {
            val session by MedicationAlarm.active.collectAsStateWithLifecycle()
            val alarm = session
            LaunchedEffect(alarm) { if (alarm == null) finish() }
            if (alarm != null) {
                BackHandler {
                    MedicationAlarm.stop(this@MedicationAlarmActivity, alarm.token)
                    finish()
                }
                MaterialTheme(colorScheme = careColors) {
                    Column(
                        Modifier.fillMaxSize().background(paper).safeDrawingPadding().padding(28.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(if (alarm.test) "测试服药闹钟" else "服药时间到了",
                            style = MaterialTheme.typography.headlineMedium)
                        val locked = getSystemService(KeyguardManager::class.java).isKeyguardLocked
                        val detail = if (!alarm.privateDetails && !locked && alarm.count == 1) alarm.detail
                            else if (alarm.test) "锁屏闹钟测试" else "有 ${alarm.count} 项用药提醒"
                        Body(detail)
                        Button(onClick = {
                            sendBroadcast(MedicationAlarm.dismissIntent(this@MedicationAlarmActivity, alarm))
                            finish()
                        }) { Text(alarm.dismissLabel) }
                        if (!alarm.test) {
                            OutlinedButton(onClick = {
                                MedicationAlarm.stop(this@MedicationAlarmActivity, alarm.token)
                                val target = Intent(this@MedicationAlarmActivity, MainActivity::class.java)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                                target.putExtra(ReminderScheduler.EXTRA_ID, if (alarm.count == 1) alarm.id else "")
                                target.putExtra(ReminderScheduler.EXTRA_KIND, ReminderKind.DOSE.name)
                                startActivity(target)
                                finish()
                            }) { Text("查看用药") }
                        }
                    }
                }
            }
        }
    }
}
