package dev.openworkbench.android

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

/** User-started network work only. Restart never replays a write or grants approval. */
class TaskService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    override fun onCreate() {
        super.onCreate()
        channel(this)
        startForeground(42, notification(this, "正在处理你发起的任务"))
        val controller = (application as WorkbenchApplication).controller
        serviceScope.launch {
            controller.state.collectLatest { state ->
                if (state.longKeys.isEmpty()) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
                else getSystemService(NotificationManager::class.java).notify(42, notification(this@TaskService, if (!state.foreground && !state.stored.preferences.continueInBackground) "任务在安全节点等待你返回 App" else "${state.longKeys.size} 个任务正在处理"))
            }
        }
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() { serviceScope.cancel(); super.onDestroy() }
    override fun onTimeout(startId: Int, fgsType: Int) {
        (application as WorkbenchApplication).controller.cancelLongTasks()
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }
    companion object {
        private const val CHANNEL = "workbench-tasks"
        private fun channel(context: Context) {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "任务与待确认操作", NotificationManager.IMPORTANCE_LOW))
        }
        private fun notification(context: Context, text: String): Notification {
            val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("open_tasks", true)
            val open = PendingIntent.getActivity(context, 42, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            return NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle("开源工作台").setContentText(text).setContentIntent(open)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setOnlyAlertOnce(true).setOngoing(true).build()
        }
        fun notifyApproval(context: Context) {
            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
            channel(context)
            val intent = Intent(context, MainActivity::class.java).putExtra("open_tasks", true)
            val open = PendingIntent.getActivity(context, 43, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            context.getSystemService(NotificationManager::class.java).notify(43, NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher).setContentTitle("有工具操作等待你确认")
                .setContentText("打开 App 查看准确范围；通知不会自动批准。").setContentIntent(open)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setAutoCancel(true).build())
        }
    }
}
