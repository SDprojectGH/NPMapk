package com.sdprojectgh.distbuilder

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.sdprojectgh.distbuilder.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private var zipUri: Uri? = null
    private var outUri: Uri? = null

    private val pickZip = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            zipUri = uri
            prefs.edit()
                .putString("zipUri", uri.toString())
                .putString("zipName", queryName(uri))
                .apply()
            renderInputs()
        }
    }

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            outUri = uri
            prefs.edit().putString("outUri", uri.toString()).apply()
            renderInputs()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        zipUri = prefs.getString("zipUri", null)?.let { Uri.parse(it) }
        outUri = prefs.getString("outUri", null)?.let { Uri.parse(it) }
        b.registry.setText(prefs.getString("registry", ""))
        b.ignoreLock.isChecked = prefs.getBoolean("ignoreLock", true)

        b.btnPickZip.setOnClickListener { pickZip.launch(arrayOf("*/*")) }
        b.btnPickFolder.setOnClickListener { pickFolder.launch(null) }
        b.btnStart.setOnClickListener { start() }
        b.btnStop.setOnClickListener { BuildState.cancel() }

        renderInputs()
    }

    override fun onStart() {
        super.onStart()
        BuildState.listener = { render() }
        render()
    }

    override fun onStop() {
        super.onStop()
        BuildState.listener = null
    }

    private fun start() {
        if (BuildState.phase == Phase.RUNNING) return
        if (!Build.SUPPORTED_64_BIT_ABIS.contains("arm64-v8a")) {
            toast(getString(R.string.err_abi))
            return
        }
        val zip = zipUri
        if (zip == null) {
            toast(getString(R.string.err_need_zip))
            return
        }
        val out = outUri
        if (out == null) {
            toast(getString(R.string.err_need_output))
            return
        }
        val registry = b.registry.text?.toString()?.trim().orEmpty()
        val ignoreLock = b.ignoreLock.isChecked
        prefs.edit().putString("registry", registry).putBoolean("ignoreLock", ignoreLock).apply()

        BuildState.reset()
        render()
        val intent = Intent(this, BuildService::class.java)
            .putExtra(BuildService.EXTRA_ZIP, zip.toString())
            .putExtra(BuildService.EXTRA_OUT, out.toString())
            .putExtra(BuildService.EXTRA_REGISTRY, registry)
            .putExtra(BuildService.EXTRA_IGNORE_LOCK, ignoreLock)
        ContextCompat.startForegroundService(this, intent)
    }

    private fun renderInputs() {
        val zipName = prefs.getString("zipName", null)
        b.tvZip.text = if (zipUri != null && zipName != null) {
            getString(R.string.zip_selected, zipName)
        } else {
            getString(R.string.zip_none)
        }
        b.tvOut.text = outUri?.let {
            getString(R.string.out_selected, Uri.decode(DocumentsContract.getTreeDocumentId(it)))
        } ?: getString(R.string.out_none)
    }

    private fun render() {
        val phase = BuildState.phase
        val running = phase == Phase.RUNNING
        b.progress.visibility = if (running) View.VISIBLE else View.GONE
        b.btnStart.isEnabled = !running
        b.btnStop.visibility = if (running) View.VISIBLE else View.GONE
        b.tvStatus.text = when (phase) {
            Phase.IDLE -> getString(R.string.status_idle)
            Phase.RUNNING -> getString(R.string.status_running)
            Phase.SUCCESS -> getString(R.string.status_success, BuildState.result)
            Phase.FAILED -> getString(R.string.status_failed, BuildState.result)
        }
        val text = BuildState.logText().takeLast(30_000)
        if (text != b.logText.text.toString()) {
            b.logText.text = text
            if (running) b.scroll.post { b.scroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun queryName(uri: Uri): String? =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
