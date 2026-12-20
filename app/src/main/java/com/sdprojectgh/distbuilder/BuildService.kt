package com.sdprojectgh.distbuilder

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
import androidx.documentfile.provider.DocumentFile
import java.io.File

/** Foreground service so the build keeps running when the screen is off or the app is in the background. */
class BuildService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val zip = intent?.getStringExtra(EXTRA_ZIP)
        val out = intent?.getStringExtra(EXTRA_OUT)
        if (zip == null || out == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, notification(getString(R.string.notif_running)))
        if (busy) return START_NOT_STICKY
        busy = true
        val registry = intent.getStringExtra(EXTRA_REGISTRY)
        Thread { runJob(Uri.parse(zip), Uri.parse(out), registry) }.start()
        return START_NOT_STICKY
    }

    private fun runJob(zipUri: Uri, outUri: Uri, registry: String?) {
        val log: (String) -> Unit = { BuildState.append(it) }
        BuildState.reset()
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "distbuilder:build").apply {
            acquire(2 * 60 * 60 * 1000L)
        }
        try {
            val node = NodeRuntime(this)
            node.registry = registry

            log("==> Preparing Node.js and npm")
            node.prepare(log)

            val src = File(filesDir, "work/src")
            log("==> Extracting the ZIP")
            ProjectFiles.unzip(this, zipUri, src)
            val project = ProjectFiles.findProject(src)
                ?: throw StepFailed("package.json was not found in the ZIP")
            log("==> Project folder: ${project.relativeTo(src).path.ifEmpty { "." }}")

            val modules = File(project, "node_modules")
            if (modules.exists()) {
                log("==> Removing node_modules from the ZIP (it was installed for another system)")
                modules.deleteRecursively()
            }
            File(project, "dist").deleteRecursively()

            log("==> node -v")
            if (node.run(listOf("-v"), project, log) != 0) throw StepFailed("Node.js could not start")
            log("==> npm -v")
            if (node.run(listOf(node.npmCli.path, "-v"), project, log) != 0) throw StepFailed("npm could not start")

            log("==> npm i")
            if (node.run(listOf(node.npmCli.path, "i"), project, log) != 0) throw StepFailed("npm i failed")
            node.fixShebangs(project, log)

            log("==> npm run build")
            if (node.run(listOf(node.npmCli.path, "run", "build"), project, log) != 0) {
                throw StepFailed("npm run build failed")
            }

            val dist = File(project, "dist")
            if (!dist.isDirectory) throw StepFailed("The build finished but no dist folder was created")

            log("==> Saving dist to the folder you chose")
            val tree = DocumentFile.fromTreeUri(this, outUri)
                ?: throw StepFailed("Cannot open the output folder")
            tree.findFile("dist")?.delete()
            val target = tree.createDirectory("dist") ?: throw StepFailed("Cannot create dist in the output folder")
            val count = ProjectFiles.copyToTree(this, dist, target)
            log("==> Finished: $count files saved")

            val where = Uri.decode(outUri.lastPathSegment ?: "") + "/dist"
            BuildState.finish(Phase.SUCCESS, where)
        } catch (e: Throwable) {
            val msg = if (BuildState.cancelled) "stopped" else (e.message ?: e.javaClass.simpleName)
            log("ERROR: $msg")
            BuildState.finish(Phase.FAILED, msg)
        } finally {
            wakeLock?.takeIf { it.isHeld }?.release()
            busy = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    private class StepFailed(message: String) : Exception(message)

    companion object {
        const val EXTRA_ZIP = "zip"
        const val EXTRA_OUT = "out"
        const val EXTRA_REGISTRY = "registry"
        private const val CHANNEL = "build"
        private const val NOTIFICATION_ID = 1

        @Volatile
        private var busy = false
    }
}
