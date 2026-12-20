package com.sdprojectgh.distbuilder

import android.content.Context
import android.system.Os
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.ZipInputStream

/**
 * Runs the Node.js and npm that are bundled inside this app.
 *
 * - Node.js (full ICU build, with its libraries) is shipped as assets/runtime.zip and unpacked once.
 * - npm is shipped as assets/npm.zip and unpacked once into the app's private storage.
 */
class NodeRuntime(private val ctx: Context) {

    private val rtDir = File(ctx.filesDir, "rt")
    private val rtLib = File(rtDir, "lib")
    val nodeExec = File(rtDir, "bin/node")

    private val binDir = File(ctx.filesDir, "bin")
    private val nodeLink = File(binDir, "node")
    private val npmDir = File(ctx.filesDir, "npm")
    val npmCli = File(npmDir, "package/bin/npm-cli.js")
    private val homeDir = File(ctx.filesDir, "home")
    private val tmpDir = File(ctx.cacheDir, "tmp")
    private val npmCache = File(ctx.filesDir, "npm-cache")
    private val npmGlobal = File(ctx.filesDir, "npm-global")
    private val caFile = File(ctx.filesDir, "cacert.pem")

    /** Optional npm registry override (for example a mirror). */
    var registry: String? = null

    fun prepare(log: (String) -> Unit) {
        binDir.mkdirs()
        homeDir.mkdirs()
        tmpDir.mkdirs()
        npmCache.mkdirs()
        npmGlobal.mkdirs()

        val stamp = try {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime.toString()
        } catch (e: Exception) { "0" }
        val rtMarker = File(rtDir, ".ready")
        if (!nodeExec.exists() || !rtMarker.exists() || rtMarker.readText() != stamp) {
            log("Unpacking Node.js (first run only)...")
            rtDir.deleteRecursively()
            rtDir.mkdirs()
            unzipAsset("runtime.zip", rtDir)
            nodeExec.setExecutable(true, false)
            rtMarker.writeText(stamp)
        }
        if (!nodeExec.exists()) throw IOException("Node.js could not be unpacked")

        // `node` command for scripts: bin/node -> the real node binary.
        nodeLink.delete()
        Os.symlink(nodeExec.path, nodeLink.path)

        val marker = File(npmDir, ".ready-${BuildConfigVersion.NPM}")
        if (!npmCli.exists() || !marker.exists()) {
            log("Unpacking npm (first run only)...")
            npmDir.deleteRecursively()
            npmDir.mkdirs()
            unzipAsset("npm.zip", npmDir)
            marker.writeText("ok")
        }
        // Termux's node looks for an OpenSSL config under /data/data/com.termux, which is off limits here.
        File(rtDir, "openssl.cnf").writeText("openssl_conf = default_conf\n[default_conf]\n")
        buildCaBundle()
    }

    /** Runs `node <args>` inside [cwd] and streams the output to [log]. Returns the exit code. */
    fun run(args: List<String>, cwd: File, log: (String) -> Unit): Int {
        val pb = ProcessBuilder(listOf(nodeExec.path) + args)
            .directory(cwd)
            .redirectErrorStream(true)
        val env = pb.environment()
        env["HOME"] = homeDir.path
        env["TMPDIR"] = tmpDir.path
        env["TMP"] = tmpDir.path
        env["TEMP"] = tmpDir.path
        env["PATH"] = "${binDir.path}:/system/bin:/system/xbin"
        val oldLd = System.getenv("LD_LIBRARY_PATH")
        env["LD_LIBRARY_PATH"] = if (oldLd.isNullOrEmpty()) rtLib.path else "${rtLib.path}:$oldLd"
        env.remove("LD_PRELOAD")
        env["OPENSSL_CONF"] = File(rtDir, "openssl.cnf").path
        env["SHELL"] = "/system/bin/sh"
        env["NODE_OPTIONS"] = "--max-old-space-size=2048"
        if (caFile.exists()) env["NODE_EXTRA_CA_CERTS"] = caFile.path
        env["npm_config_cache"] = npmCache.path
        env["npm_config_prefix"] = npmGlobal.path
        env["npm_config_script_shell"] = "/system/bin/sh"
        env["npm_config_update_notifier"] = "false"
        env["npm_config_fund"] = "false"
        env["npm_config_audit"] = "false"
        env["npm_config_progress"] = "false"
        registry?.takeIf { it.isNotBlank() }?.let { env["npm_config_registry"] = it.trim() }
        env["FORCE_COLOR"] = "0"
        env["NO_COLOR"] = "1"
        env["TERM"] = "dumb"

        val p = pb.start()
        BuildState.process = p
        try {
            p.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { log(ANSI.replace(it, "")) }
            }
            return p.waitFor()
        } finally {
            BuildState.process = null
        }
    }

    /** Human readable exit status. Java reports 128 + n for a process killed by signal n. */
    fun describeExit(code: Int): String = when {
        code == 0 -> "ok"
        code > 128 -> "killed by signal ${code - 128} (${SIGNALS[code - 128] ?: "unknown"})"
        else -> "exit code $code"
    }

    /**
     * Android has no /usr/bin/env, so scripts that start with `#!/usr/bin/env node` cannot run.
     * Point them at this app's node instead.
     */
    fun fixShebangs(projectDir: File, log: (String) -> Unit) {
        val files = File(projectDir, "node_modules/.bin").listFiles() ?: return
        val seen = HashSet<String>()
        var fixed = 0
        for (f in files) {
            val real = try { f.canonicalFile } catch (e: IOException) { continue }
            if (!real.isFile || real.length() > 8_000_000 || !seen.add(real.path)) continue
            val bytes = try { real.readBytes() } catch (e: IOException) { continue }
            if (bytes.size < 2 || bytes[0] != '#'.code.toByte() || bytes[1] != '!'.code.toByte()) continue
            val nl = bytes.indexOf('\n'.code.toByte())
            if (nl < 0) continue
            val first = String(bytes, 0, nl, Charsets.UTF_8).trimEnd('\r')
            val m = SHEBANG.matchEntire(first) ?: continue
            val newFirst = "#!${nodeLink.path}${m.groupValues[1]}"
            try {
                real.writeBytes(newFirst.toByteArray(Charsets.UTF_8) + bytes.copyOfRange(nl, bytes.size))
                fixed++
            } catch (e: IOException) {
                log("Could not patch ${real.name}: ${e.message}")
            }
        }
        if (fixed > 0) log("Patched $fixed command script(s) to use this app's Node.js")
    }

    private fun unzipAsset(name: String, dest: File) {
        val destPath = dest.canonicalPath + File.separator
        ZipInputStream(ctx.assets.open(name).buffered()).use { zin ->
            var e = zin.nextEntry
            while (e != null) {
                val out = File(dest, e.name.replace('\\', '/'))
                if (!out.canonicalPath.startsWith(destPath)) throw IOException("Unsafe path in $name: ${e.name}")
                if (e.isDirectory) {
                    out.mkdirs()
                } else {
                    out.parentFile?.mkdirs()
                    FileOutputStream(out).use { zin.copyTo(it) }
                }
                zin.closeEntry()
                e = zin.nextEntry
            }
        }
    }

    /** Collects the phone's trusted certificates so npm also works behind custom CAs. */
    private fun buildCaBundle() {
        try {
            val pem = Regex("-----BEGIN CERTIFICATE-----[A-Za-z0-9+/=\\s]+-----END CERTIFICATE-----")
            val sb = StringBuilder()
            for (dir in listOf("/apex/com.android.conscrypt/cacerts", "/system/etc/security/cacerts")) {
                File(dir).listFiles()?.forEach { f ->
                    runCatching { pem.findAll(f.readText()).forEach { sb.append(it.value).append('\n') } }
                }
            }
            if (sb.isNotEmpty()) caFile.writeText(sb.toString()) else caFile.delete()
        } catch (e: Exception) {
            caFile.delete()
        }
    }

    private object BuildConfigVersion {
        const val NPM = "10.8.3"
    }

    companion object {
        private val SIGNALS = mapOf(
            1 to "SIGHUP", 2 to "SIGINT", 4 to "SIGILL", 6 to "SIGABRT", 7 to "SIGBUS",
            9 to "SIGKILL", 11 to "SIGSEGV", 13 to "SIGPIPE", 15 to "SIGTERM", 31 to "SIGSYS"
        )
        private val ANSI = Regex("\u001B\\[[;?0-9]*[A-Za-z]")
        private val SHEBANG = Regex("^#!\\s*/usr/bin/env\\s+(?:-S\\s+)?node((?:\\s+.*)?)$")
    }
}
