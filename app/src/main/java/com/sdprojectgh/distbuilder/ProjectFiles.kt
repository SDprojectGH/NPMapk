package com.sdprojectgh.distbuilder

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.ZipInputStream

object ProjectFiles {

    /** Unpacks the ZIP the user picked into [dest] (which is emptied first). */
    fun unzip(ctx: Context, uri: Uri, dest: File) {
        dest.deleteRecursively()
        dest.mkdirs()
        val destPath = dest.canonicalPath + File.separator
        val input = ctx.contentResolver.openInputStream(uri) ?: throw IOException("Cannot open the ZIP")
        ZipInputStream(input.buffered()).use { zin ->
            var e = zin.nextEntry
            while (e != null) {
                val out = File(dest, e.name.replace('\\', '/'))
                if (!out.canonicalPath.startsWith(destPath)) throw IOException("Unsafe path in ZIP: ${e.name}")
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

    /** The folder with the shallowest package.json (handles ZIPs that wrap the project in a folder). */
    fun findProject(root: File): File? {
        var best: File? = null
        var bestDepth = Int.MAX_VALUE
        root.walkTopDown()
            .onEnter { it.name != "node_modules" && it.name != "__MACOSX" }
            .forEach { f ->
                if (f.isFile && f.name == "package.json") {
                    val depth = f.relativeTo(root).path.count { it == File.separatorChar }
                    if (depth < bestDepth) {
                        best = f.parentFile
                        bestDepth = depth
                    }
                }
            }
        return best
    }

    /** Copies [src] into the folder the user picked. Returns the number of files written. */
    fun copyToTree(ctx: Context, src: File, target: DocumentFile): Int {
        var count = 0
        val children = src.listFiles() ?: return 0
        for (f in children) {
            if (f.isDirectory) {
                val dir = target.createDirectory(f.name) ?: throw IOException("Cannot create folder ${f.name}")
                count += copyToTree(ctx, f, dir)
            } else {
                val mime = MimeTypeMap.getSingleton()
                    .getMimeTypeFromExtension(f.extension.lowercase()) ?: "application/octet-stream"
                val doc = target.createFile(mime, f.name) ?: throw IOException("Cannot create file ${f.name}")
                val out = ctx.contentResolver.openOutputStream(doc.uri) ?: throw IOException("Cannot write ${f.name}")
                out.use { o -> f.inputStream().use { it.copyTo(o) } }
                count++
            }
        }
        return count
    }
}
