package dev.openworkbench.android

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

/** Separate user-started CPU foreground service; no sticky restart or code replay. */
class RuntimeTaskService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("offline-runtime", "离线代码执行", NotificationManager.IMPORTANCE_LOW))
        val note = notification("用户发起的离线解释器任务")
        if (Build.VERSION.SDK_INT >= 34) startForeground(44, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(44, note)
        val controller = (application as WorkbenchApplication).controller
        scope.launch {
            controller.state.collectLatest { state ->
                if (state.runtimeKeys.isEmpty()) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
                else manager.notify(44, notification("${state.runtimeKeys.size} 个本地任务正在排队或执行；没有系统文件权限"))
            }
        }
    }
    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 44, Intent(this, MainActivity::class.java).putExtra("open_tasks", true), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, "offline-runtime").setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("离线 Python / JavaScript").setContentText(text).setContentIntent(open)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setOnlyAlertOnce(true).setOngoing(true).build()
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_NOT_STICKY
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
    override fun onTimeout(startId: Int, fgsType: Int) { (application as WorkbenchApplication).controller.cancelRuntimeTasks(); stopSelf() }
}
