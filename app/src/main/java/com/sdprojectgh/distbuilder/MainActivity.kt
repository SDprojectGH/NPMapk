package com.sdprojectgh.distbuilder

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.sdprojectgh.distbuilder.databinding.ActivityMainBinding
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private var startedAt = 0L
    private var lastLog = ""
    private var manualMode = false

    private val workDir: File get() = File(Environment.getExternalStorageDirectory(), "ReactDistBuilder/work")
    private val zipFile: File get() = File(workDir, "input.zip")
    private val logFile: File get() = File(workDir, "log.txt")
    private val statusFile: File get() = File(workDir, "status.txt")
    private val scriptFile: File get() = File(workDir, "build.sh")

    private val pickZip = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importZip(uri)
    }

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val path = treeUriToPath(uri)
            if (path != null) {
                b.outputPath.setText(path)
                prefs.edit().putString("out", path).apply()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        b.outputPath.setText(
            prefs.getString("out", null)
                ?: File(Environment.getExternalStorageDirectory(), "Download").absolutePath
        )

        b.btnCopySetup.setOnClickListener { copySetupCommand() }
        b.btnGrant.setOnClickListener { grantPermissions() }
        b.btnPickZip.setOnClickListener {
            if (hasStorageAccess()) pickZip.launch(arrayOf("*/*")) else grantPermissions()
        }
        b.btnPickFolder.setOnClickListener { pickFolder.launch(null) }
        b.btnStart.setOnClickListener { startBuild() }
        b.btnManual.setOnClickListener { startManual() }
        b.btnSimple.setOnClickListener { startSimple() }
        b.zipPath.setText(prefs.getString("zipPath", ""))

        b.tvStatus.setText(R.string.status_idle)
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        val status = readStatus()
        if (status == "QUEUED" || status == "RUNNING") {
            setBusy(true)
            handler.removeCallbacks(poller)
            handler.post(poller)
        }
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(poller)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshStatus()
        if (requestCode == REQ_PERMS &&
            permissions.contains(TermuxBridge.PERMISSION) &&
            !hasTermuxPermission()
        ) {
            // Android denied it without asking (or the user refused): send them to the app settings.
            AlertDialog.Builder(this)
                .setTitle(R.string.perm_fix_title)
                .setMessage(R.string.perm_fix_message)
                .setPositiveButton(R.string.btn_open_settings) { _, _ ->
                    startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:$packageName")
                        )
                    )
                }
                .setNegativeButton(R.string.btn_close, null)
                .show()
        }
    }

    // ---------------------------------------------------------------- permissions

    private fun hasStorageAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }

    private fun hasTermuxPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, TermuxBridge.PERMISSION) == PackageManager.PERMISSION_GRANTED

    private fun grantPermissions() {
        if (!hasStorageAccess()) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                    )
                } catch (e: Exception) {
                    startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            } else {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(
                        Manifest.permission.READ_EXTERNAL_STORAGE,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE
                    ),
                    REQ_PERMS
                )
            }
            return
        }
        if (TermuxBridge.isInstalled(this) && !hasTermuxPermission()) {
            ActivityCompat.requestPermissions(this, arrayOf(TermuxBridge.PERMISSION), REQ_PERMS)
            return
        }
        refreshStatus()
    }

    private fun refreshStatus() {
        val installed = TermuxBridge.isInstalled(this)
        b.tvTermux.text = mark(installed) + getString(if (installed) R.string.termux_installed else R.string.termux_missing)

        val termuxPerm = hasTermuxPermission()
        b.tvTermuxPerm.text = mark(termuxPerm) + getString(if (termuxPerm) R.string.perm_termux_ok else R.string.perm_termux_missing)

        val storage = hasStorageAccess()
        b.tvStorage.text = mark(storage) + getString(if (storage) R.string.storage_ok else R.string.storage_missing)

        val zipName = prefs.getString("zipName", null)
        val hasPath = !b.zipPath.text.isNullOrBlank()
        if (zipName != null && (hasPath || (zipFile.exists() && zipFile.length() > 0))) {
            b.tvZipName.text = getString(R.string.zip_selected, zipName)
        } else {
            b.tvZipName.setText(R.string.zip_none)
        }
    }

    private fun mark(ok: Boolean) = if (ok) "\u2705 " else "\u274C "

    // ---------------------------------------------------------------- input

    private fun copySetupCommand() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("termux-setup", TermuxBridge.SETUP_COMMAND))
        AlertDialog.Builder(this)
            .setTitle(R.string.setup_title)
            .setMessage(getString(R.string.setup_copied) + "\n\n" + TermuxBridge.SETUP_COMMAND)
            .setPositiveButton(R.string.btn_close, null)
            .show()
    }

    private fun importZip(uri: Uri) {
        val displayName = queryName(uri) ?: "project.zip"
        val path = uriToPath(uri)
        if (path != null) {
            b.zipPath.setText(path)
            prefs.edit().putString("zipPath", path).apply()
        }
        if (!hasStorageAccess()) {
            // No permission needed for the simple mode: only the path matters.
            prefs.edit().putString("zipName", displayName).apply()
            b.tvZipName.text = getString(R.string.zip_selected, displayName)
            if (path == null) toast(getString(R.string.err_zip_path))
            return
        }
        b.tvZipName.setText(R.string.zip_importing)
        Thread {
            try {
                workDir.mkdirs()
                val input = contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("cannot open file")
                input.use { src ->
                    FileOutputStream(zipFile).use { dst -> src.copyTo(dst) }
                }
                val name = queryName(uri) ?: "project.zip"
                prefs.edit().putString("zipName", name).apply()
                runOnUiThread { b.tvZipName.text = getString(R.string.zip_selected, name) }
            } catch (e: Exception) {
                runOnUiThread {
                    b.tvZipName.setText(R.string.zip_none)
                    toast(getString(R.string.err_zip_copy, e.message ?: ""))
                }
            }
        }.start()
    }

    private fun queryName(uri: Uri): String? =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    /** Converts a picked file into a real path Termux can read, when the provider allows it. */
    private fun uriToPath(uri: Uri): String? = try {
        val docId = DocumentsContract.getDocumentId(uri)
        when (uri.authority) {
            "com.android.externalstorage.documents" -> {
                val parts = docId.split(":", limit = 2)
                if (parts.size < 2) {
                    null
                } else {
                    val base = if (parts[0] == "primary") {
                        Environment.getExternalStorageDirectory().absolutePath
                    } else {
                        "/storage/${parts[0]}"
                    }
                    "$base/${parts[1]}"
                }
            }
            "com.android.providers.downloads.documents" ->
                if (docId.startsWith("raw:")) docId.removePrefix("raw:") else null
            else -> null
        }
    } catch (e: Exception) {
        null
    }

    /** Converts a folder picked with the system picker into a real path Termux can use. */
    private fun treeUriToPath(uri: Uri): String? {
        val docId = DocumentsContract.getTreeDocumentId(uri)
        val parts = docId.split(":", limit = 2)
        val volume = parts[0]
        val relative = parts.getOrElse(1) { "" }
        val base = if (volume == "primary") {
            Environment.getExternalStorageDirectory().absolutePath
        } else {
            "/storage/$volume"
        }
        return if (relative.isEmpty()) base else "$base/$relative"
    }

    // ---------------------------------------------------------------- build

    private fun startBuild() {
        if (!TermuxBridge.isInstalled(this)) {
            showMessage(getString(R.string.err_need_termux))
            return
        }
        if (!hasStorageAccess() || !hasTermuxPermission()) {
            toast(getString(R.string.err_need_permissions))
            grantPermissions()
            return
        }
        if (!zipFile.exists() || zipFile.length() == 0L) {
            toast(getString(R.string.err_need_zip))
            return
        }
        val out = b.outputPath.text?.toString()?.trim().orEmpty().trimEnd('/')
        if (!out.startsWith("/")) {
            toast(getString(R.string.err_need_output))
            return
        }
        prefs.edit().putString("out", out).apply()

        try {
            workDir.mkdirs()
            logFile.writeText("")
            statusFile.writeText("QUEUED")
            scriptFile.writeText(renderScript(workDir.absolutePath, out))
            TermuxBridge.runScript(this, scriptFile.absolutePath)
        } catch (e: SecurityException) {
            runCatching { statusFile.writeText("IDLE") }
            showMessage(getString(R.string.err_security))
            return
        } catch (e: Exception) {
            runCatching { statusFile.writeText("IDLE") }
            showMessage(getString(R.string.err_start, e.message ?: ""))
            return
        }

        manualMode = false
        startedAt = System.currentTimeMillis()
        lastLog = ""
        b.logText.text = ""
        setBusy(true)
        b.tvStatus.setText(R.string.status_waiting)
        handler.removeCallbacks(poller)
        handler.post(poller)
    }

    /**
     * Needs no permission at all: the whole script is packed into one command that the user
     * pastes into Termux. Termux reads the ZIP and writes dist itself and shows the progress.
     */
    private fun startSimple() {
        val zip = b.zipPath.text?.toString()?.trim().orEmpty()
        if (!zip.startsWith("/")) {
            toast(getString(R.string.err_need_zip_path))
            return
        }
        val out = b.outputPath.text?.toString()?.trim().orEmpty().trimEnd('/')
        if (!out.startsWith("/")) {
            toast(getString(R.string.err_need_output))
            return
        }
        prefs.edit().putString("out", out).putString("zipPath", zip).apply()

        val script = assets.open("build_simple.sh").bufferedReader().use { it.readText() }
            .replace("__ZIP__", shellQuote(zip))
            .replace("__OUT__", shellQuote(out))
        val encoded = android.util.Base64.encodeToString(
            script.toByteArray(Charsets.UTF_8),
            android.util.Base64.NO_WRAP
        )
        val command = "echo '$encoded' | base64 -d > ~/rdb-build.sh && bash ~/rdb-build.sh"

        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("termux-run", command))
        b.tvStatus.setText(R.string.status_simple)

        AlertDialog.Builder(this)
            .setTitle(R.string.simple_title)
            .setMessage(getString(R.string.simple_copied, "$out/dist"))
            .setPositiveButton(R.string.btn_close, null)
            .show()
    }

    /** Fallback that needs no Termux permission: the user pastes one command into Termux. */
    private fun startManual() {
        if (!hasStorageAccess()) {
            toast(getString(R.string.err_need_permissions))
            grantPermissions()
            return
        }
        if (!zipFile.exists() || zipFile.length() == 0L) {
            toast(getString(R.string.err_need_zip))
            return
        }
        val out = b.outputPath.text?.toString()?.trim().orEmpty().trimEnd('/')
        if (!out.startsWith("/")) {
            toast(getString(R.string.err_need_output))
            return
        }
        prefs.edit().putString("out", out).apply()

        try {
            workDir.mkdirs()
            logFile.writeText("")
            statusFile.writeText("QUEUED")
            scriptFile.writeText(renderScript(workDir.absolutePath, out))
        } catch (e: Exception) {
            showMessage(getString(R.string.err_start, e.message ?: ""))
            return
        }

        val command = "bash " + shellQuote(scriptFile.absolutePath)
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("termux-run", command))

        manualMode = true
        startedAt = System.currentTimeMillis()
        lastLog = ""
        b.logText.text = ""
        setBusy(true)
        b.tvStatus.setText(R.string.status_manual_wait)
        handler.removeCallbacks(poller)
        handler.post(poller)

        AlertDialog.Builder(this)
            .setTitle(R.string.manual_title)
            .setMessage(getString(R.string.manual_copied) + "\n\n" + command)
            .setPositiveButton(R.string.btn_close, null)
            .show()
    }

    private fun renderScript(work: String, out: String): String {
        val template = assets.open("build.sh").bufferedReader().use { it.readText() }
        return template
            .replace("__WORK__", shellQuote(work))
            .replace("__OUT__", shellQuote(out))
    }

    private fun shellQuote(s: String) = "'" + s.replace("'", "'\\''") + "'"

    private val poller = object : Runnable {
        override fun run() {
            val status = readStatus()
            val log = cleanLog(readTail(logFile, 24_000))
            if (log != lastLog) {
                lastLog = log
                b.logText.text = log
                if (status == "RUNNING" || status == "QUEUED") {
                    b.scroll.post { b.scroll.fullScroll(View.FOCUS_DOWN) }
                }
            }
            when {
                status == "SUCCESS" -> {
                    setBusy(false)
                    val out = b.outputPath.text?.toString()?.trim().orEmpty().trimEnd('/')
                    b.tvStatus.text = getString(R.string.status_success, "$out/dist")
                }
                status.startsWith("FAILED") -> {
                    setBusy(false)
                    b.tvStatus.text = getString(R.string.status_failed, status.substringAfter(':', "?"))
                }
                status == "RUNNING" -> {
                    b.tvStatus.setText(R.string.status_running)
                    handler.postDelayed(this, 1000)
                }
                status == "QUEUED" -> {
                    val waited = System.currentTimeMillis() - startedAt
                    b.tvStatus.setText(
                        when {
                            manualMode -> R.string.status_manual_wait
                            waited > 25_000 -> R.string.status_stuck
                            else -> R.string.status_waiting
                        }
                    )
                    handler.postDelayed(this, 1000)
                }
                else -> setBusy(false)
            }
        }
    }

    private fun readStatus(): String =
        runCatching { statusFile.readText().trim() }.getOrDefault("")

    private fun readTail(f: File, max: Int): String {
        if (!f.exists()) return ""
        return try {
            RandomAccessFile(f, "r").use { raf ->
                val len = raf.length()
                val start = maxOf(0L, len - max)
                raf.seek(start)
                val buf = ByteArray((len - start).toInt())
                raf.readFully(buf)
                String(buf, Charsets.UTF_8)
            }
        } catch (e: Exception) {
            ""
        }
    }

    private val ansi = Regex("\u001B\\[[;?0-9]*[A-Za-z]")

    private fun cleanLog(s: String) = s.replace(ansi, "").replace("\r\n", "\n").replace('\r', '\n')

    private fun setBusy(busy: Boolean) {
        b.progress.visibility = if (busy) View.VISIBLE else View.GONE
        b.btnStart.isEnabled = !busy
        b.btnManual.isEnabled = !busy
    }

    // ---------------------------------------------------------------- helpers

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun showMessage(msg: String) {
        AlertDialog.Builder(this)
            .setMessage(msg)
            .setPositiveButton(R.string.btn_close, null)
            .show()
    }

    companion object {
        private const val REQ_PERMS = 42
    }
}
