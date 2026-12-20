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
        val ignoreLock = intent.getBooleanExtra(EXTRA_IGNORE_LOCK, true)
        Thread { runJob(Uri.parse(zip), Uri.parse(out), registry, ignoreLock) }.start()
        return START_NOT_STICKY
    }

    private fun runJob(zipUri: Uri, outUri: Uri, registry: String?, ignoreLock: Boolean) {
        val log: (String) -> Unit = { BuildState.append(it) }
        BuildState.reset()
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "distbuilder:build").apply {
            acquire(2 * 60 * 60 * 1000L)
        }
        try {
            val node = NodeRuntime(this)
            node.registry = registry

            val mem = android.app.ActivityManager.MemoryInfo()
            getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(mem)
            log(
                "Device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, " +
                    "Android ${android.os.Build.VERSION.RELEASE}, " +
                    "RAM ${mem.totalMem / 1048576} MB (free ${mem.availMem / 1048576} MB)"
            )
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
            if (ignoreLock) {
                for (name in listOf("package-lock.json", "npm-shrinkwrap.json")) {
                    val lock = File(project, name)
                    if (lock.exists()) {
                        lock.delete()
                        log("==> Ignoring $name (so npm picks the packages that fit this phone)")
                    }
                }
            }

            log("==> node -v")
            if (node.run(listOf("-v"), project, log) != 0) throw StepFailed("Node.js could not start")
            log("==> npm -v")
            if (node.run(listOf(node.npmCli.path, "-v"), project, log) != 0) throw StepFailed("npm could not start")

            log("==> npm i")
            val installCode = node.run(listOf(node.npmCli.path, "i"), project, log)
            if (installCode != 0) {
                log("!! npm i: ${node.describeExit(installCode)}")
                diagnose(node, project, log)
                throw StepFailed("npm i failed (${node.describeExit(installCode)})")
            }
            node.fixShebangs(project, log)

            log("==> npm run build")
            val buildCode = node.run(listOf(node.npmCli.path, "run", "build"), project, log)
            if (buildCode != 0) {
                log("!! npm run build: ${node.describeExit(buildCode)}")
                diagnose(node, project, log)
                throw StepFailed("npm run build failed (${node.describeExit(buildCode)})")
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

    /** Small checks that show which part of the toolchain is broken when a step fails. */
    private fun diagnose(node: NodeRuntime, project: File, log: (String) -> Unit) {
        log("==> Diagnostics (to find out why it failed)")
        val probes = listOf(
            "system" to """
                const os=require('os');
                console.log('node '+process.version+', '+process.platform+' '+process.arch+', RAM free '+Math.round(os.freemem()/1048576)+' MB of '+Math.round(os.totalmem()/1048576)+' MB')
            """,
            "esbuild" to """
                try{require('esbuild').transform('let a=1',{}).then(function(r){console.log('esbuild: OK')},function(e){console.log('esbuild: FAILED '+e.message.split('\n')[0])})}
                catch(e){console.log('esbuild: '+e.message.split('\n')[0])}
            """,
            "vite" to """
                import('vite').then(
                  function(v){console.log('vite import: OK '+v.version)},
                  function(e){console.log('vite import FAILED: '+String((e&&e.stack)||e).split('\n').slice(0,5).join(' | '))})
            """,
            "rollup" to """
                try{require('@rollup/rollup-android-arm64');console.log('rollup native: OK')}
                catch(e){console.log('rollup native: '+e.message.split('\n')[0])}
            """,
            "tailwind" to """
                try{require('@tailwindcss/oxide');console.log('tailwind oxide: OK')}
                catch(e){let m=e.message.split('\n')[0],c=e.cause;while(c){m+=' <- '+String(c.message||c).split('\n')[0];c=c.cause}console.log('tailwind oxide: '+m)}
            """,
            "lightningcss" to """
                try{require('lightningcss');console.log('lightningcss: OK')}
                catch(e){console.log('lightningcss: '+e.message.split('\n')[0])}
            """
        )
        for ((name, js) in probes) {
            val code = node.run(listOf("-e", js.trimIndent()), project, log)
            if (code != 0) log("   $name probe: ${node.describeExit(code)}")
        }
        val viteCli = File(project, "node_modules/vite/bin/vite.js")
        if (viteCli.exists()) {
            log("-- vite --version")
            val code = node.run(listOf(viteCli.path, "--version"), project, log)
            if (code != 0) log("   vite: ${node.describeExit(code)}")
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
        const val EXTRA_IGNORE_LOCK = "ignoreLock"
        private const val CHANNEL = "build"
        private const val NOTIFICATION_ID = 1

        @Volatile
        private var busy = false
    }
}
