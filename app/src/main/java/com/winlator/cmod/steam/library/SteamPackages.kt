package com.winlator.cmod.steam.library

import android.content.Context
import android.util.Log
import com.winlator.cmod.container.Container
import org.tukaani.xz.LZMAInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipFile

// Steam's own unpacker runs inside Wine and spends minutes on the same packages.
// This checks the published manifest and unpacks only what changed before steam.exe starts.
// The client reads package/steam_client_win32.manifest for the installed version. The file
// without a suffix is a pending update, and Steam extracts it again while that file remains.
// steam_client_win32.installed is a hashed file list. A copy of the manifest fails that
// check, and the client then downloads and extracts even when the versions already match.
object SteamPackages {
    fun interface Status {
        fun report(text: String)
    }

    private const val TAG = "WinlatorSteam"
    private const val CDN = "https://cdn.steamstatic.com/client/"
    private const val MANIFEST = "steam_client_win32"

    @JvmStatic
    fun ensureCurrent(context: Context, container: Container?, onStatus: Status) {
        if (container == null) return
        val client = SteamClientLaunch.clientDir(context, container) ?: return
        try {
            onStatus.report("Checking Steam…")
            val manifest = fetch(CDN + MANIFEST)
            val text = manifest.toString(Charsets.UTF_8)
            val remoteVersion = versionOf(text)
            val remote = packagesOf(text)
            if (remoteVersion.isEmpty() || remote.isEmpty()) throw IOException("empty manifest")

            val packageDir = File(client, "package")
            val manifestFile = File(packageDir, "$MANIFEST.manifest")
            val installedFile = File(packageDir, "$MANIFEST.installed")
            val installedText = when {
                manifestFile.isFile -> manifestFile.readText()
                installedFile.isFile -> installedFile.readText()
                else -> ""
            }
            val ready = File(client, "steam.exe").isFile && File(client, "steamclient.dll").isFile
            val patched = if (ready) raiseHelperStacks(client) else false
            if (ready && remoteVersion == versionOf(installedText)) {
                val list = File(packageDir, "$MANIFEST.installed")
                val rewrite = patched || !isFileList(list)
                if (rewrite) onStatus.report("Checking Steam files…")
                settle(packageDir, manifest, client, rewriteList = rewrite)
                onStatus.report("Steam is up to date")
                return
            }

            val installedSha = packagesOf(installedText).map { it.sha2 }.toSet()
            var pending = remote.distinctBy { it.sha2 }
            if (ready) pending = pending.filter { it.sha2.isNotEmpty() && it.sha2 !in installedSha }
            if (pending.isEmpty()) {
                val rewrite = patched || !isFileList(installedFile)
                if (rewrite) onStatus.report("Checking Steam files…")
                settle(packageDir, manifest, client, rewriteList = rewrite)
                onStatus.report("Steam is up to date")
                return
            }

            client.mkdirs()
            packageDir.mkdirs()
            val work = File(context.cacheDir, "steam-pkg")
            work.mkdirs()
            pending.forEachIndexed { index, pkg ->
                val step = index + 1
                val total = pending.size
                onStatus.report("Updating Steam… $step of $total")
                val name = pkg.zipvz ?: pkg.file
                val dest = File(packageDir, name)
                val size = downloadSize(pkg)
                if (!dest.isFile || (size > 0 && dest.length() != size)) {
                    var reported = -1
                    download(CDN + URLEncoder.encode(name, "UTF-8"), dest, size) { read ->
                        if (size <= 0) return@download
                        val stepPct = ((read * 10) / size).toInt()
                        if (stepPct != reported) {
                            reported = stepPct
                            val pct = ((read * 100) / size).toInt()
                            onStatus.report("Updating Steam… $step of $total ($pct%)")
                        }
                    }
                }
                onStatus.report("Extracting Steam… $step of $total")
                try {
                    val zip = materializeZip(dest, work)
                    try {
                        extractZip(zip, client)
                    } finally {
                        if (zip != dest) zip.delete()
                    }
                } catch (error: Exception) {
                    dest.delete()
                    throw error
                }
            }
            raiseHelperStacks(client)
            onStatus.report("Checking Steam files…")
            settle(packageDir, manifest, client, rewriteList = true)
            onStatus.report("Steam is up to date")
        } catch (error: Exception) {
            Log.w(TAG, "Steam package update failed", error)
            onStatus.report("Steam update failed")
        }
    }

    private fun settle(packageDir: File, manifest: ByteArray, client: File, rewriteList: Boolean) {
        packageDir.mkdirs()
        File(packageDir, "$MANIFEST.manifest").writeBytes(manifest)
        if (rewriteList) writeInstalledList(client, File(packageDir, "$MANIFEST.installed"))
        File(packageDir, MANIFEST).delete()
        File(packageDir, "tmp").deleteRecursively()
    }

    // Proton 11 reports Windows 10 build 19045 as a workstation. This client records that as 16.
    // A different value makes it discard the list and extract the packages again.
    private const val OSVER = 16
    private val SKIP_DIRS = setOf(
        "package", "logs", "config", "userdata", "appcache",
        "depotcache", "dumps", "steamapps", "htmlcache"
    )

    private fun isFileList(file: File): Boolean {
        if (!file.isFile || file.length() < 32) return false
        val head = ByteArray(256)
        val n = FileInputStream(file).use { it.read(head) }
        if (n < 8) return false
        val headText = String(head, 0, n, Charsets.US_ASCII)
        if (headText.trimStart().startsWith("\"") || !headText.contains(",")) return false
        val tailLen = minOf(file.length(), 80L).toInt()
        val tail = ByteArray(tailLen)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(file.length() - tailLen)
            raf.readFully(tail)
        }
        if (!String(tail, Charsets.US_ASCII).contains("SHA1=")) return false
        // A log in the list changes size while Steam runs, and the client then extracts every package.
        if (file.length() > 2_000_000) return true
        return !file.readText(Charsets.US_ASCII).contains("debug.log,")
    }

    private fun writeInstalledList(client: File, dest: File) {
        val files = ArrayList<File>()
        client.walkTopDown().onEnter { dir ->
            val name = dir.name.lowercase()
            dir == client || (name !in SKIP_DIRS && !name.startsWith(".") && !name.startsWith("shader_cache"))
        }.filter { it.isFile && listedFile(it) }.forEach { files.add(it) }
        files.sortBy { it.relativeTo(client).invariantSeparatorsPath }
        val digest = MessageDigest.getInstance("SHA-1")
        val body = StringBuilder()
        for (file in files) {
            val rel = file.relativeTo(client).invariantSeparatorsPath.replace('/', '\\')
            val crc = if (checksummed(file.name)) crc32(file) else 0L
            val line = "$rel,${file.length()};0;$crc\n"
            body.append(line)
            digest.update(line.toByteArray(Charsets.US_ASCII))
        }
        val tail = "OSVER=$OSVER\nVERSION=3\n"
        digest.update(tail.toByteArray(Charsets.US_ASCII))
        val sha = digest.digest().joinToString("") { "%02X".format(it) }
        val text = body.toString() + tail + "SHA1=$sha\n"
        val part = File(dest.parentFile, dest.name + ".part")
        part.writeText(text, Charsets.US_ASCII)
        if (dest.exists() && !dest.delete()) throw IOException("installed list")
        if (!part.renameTo(dest)) {
            part.copyTo(dest, overwrite = true)
            part.delete()
        }
    }

    // The helper is built with a 1MB stack. Under Wine that overflows before the window exists.
    private val HELPERS = arrayOf(
        "bin/cef/cef.win7/steamwebhelper.exe",
        "bin/cef/cef.win7x64/steamwebhelper.exe"
    )
    private const val STACK_RESERVE = 8L * 1024 * 1024

    private fun raiseHelperStacks(client: File): Boolean {
        var changed = false
        for (relative in HELPERS) {
            val file = File(client, relative)
            if (file.isFile && raiseStackReserve(file)) changed = true
        }
        return changed
    }

    private fun raiseStackReserve(file: File): Boolean {
        RandomAccessFile(file, "rw").use { raf ->
            if (raf.length() < 0x200) return false
            val dos = ByteArray(0x40)
            raf.readFully(dos)
            if (dos[0] != 'M'.code.toByte() || dos[1] != 'Z'.code.toByte()) return false
            val pe = le32(dos, 0x3c)
            if (pe <= 0 || pe + 0x80 >= raf.length()) return false
            raf.seek(pe.toLong())
            val sig = ByteArray(4)
            raf.readFully(sig)
            if (sig[0] != 'P'.code.toByte() || sig[1] != 'E'.code.toByte()) return false
            raf.seek((pe + 24).toLong())
            val magic = ByteArray(2)
            raf.readFully(magic)
            val magicValue = (magic[0].toInt() and 0xff) or ((magic[1].toInt() and 0xff) shl 8)
            val offset = (pe + 24 + 72).toLong()
            raf.seek(offset)
            if (magicValue == 0x10b) {
                val current = readU32(raf)
                if (current >= STACK_RESERVE) return false
                raf.seek(offset)
                writeU32(raf, STACK_RESERVE)
                return true
            }
            if (magicValue == 0x20b) {
                val current = readU64(raf)
                if (current >= STACK_RESERVE) return false
                raf.seek(offset)
                writeU64(raf, STACK_RESERVE)
                return true
            }
            return false
        }
    }

    private fun le32(buf: ByteArray, offset: Int): Int {
        return (buf[offset].toInt() and 0xff) or
            ((buf[offset + 1].toInt() and 0xff) shl 8) or
            ((buf[offset + 2].toInt() and 0xff) shl 16) or
            ((buf[offset + 3].toInt() and 0xff) shl 24)
    }

    private fun readU32(raf: RandomAccessFile): Long {
        val buf = ByteArray(4)
        raf.readFully(buf)
        return le32(buf, 0).toLong() and 0xffffffffL
    }

    private fun readU64(raf: RandomAccessFile): Long {
        val low = readU32(raf)
        val high = readU32(raf)
        return (high shl 32) or low
    }

    private fun writeU32(raf: RandomAccessFile, value: Long) {
        raf.write(
            byteArrayOf(
                value.toByte(),
                (value shr 8).toByte(),
                (value shr 16).toByte(),
                (value shr 24).toByte()
            )
        )
    }

    private fun writeU64(raf: RandomAccessFile, value: Long) {
        writeU32(raf, value and 0xffffffffL)
        writeU32(raf, value ushr 32)
    }

    private fun listedFile(file: File): Boolean {
        val name = file.name.lowercase()
        if (name.startsWith(".")) return false
        if (name.endsWith(".log")) return false
        if (name == "crash_reporter.cfg" || name == "dwrite.dll") return false
        return true
    }

    private fun checksummed(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext == "exe" || ext == "dll"
    }

    private fun crc32(file: File): Long {
        val crc = CRC32()
        FileInputStream(file).use { input ->
            val buf = ByteArray(1024 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                crc.update(buf, 0, n)
            }
        }
        return crc.value
    }

    private fun downloadSize(pkg: Pkg): Long {
        val suffix = (pkg.zipvz ?: pkg.file).substringAfterLast('_', "")
        return suffix.toLongOrNull() ?: pkg.size
    }

    private fun fetch(url: String): ByteArray {
        val conn = open(url)
        try {
            if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                throw IOException("HTTP ${conn.responseCode}")
            }
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    private fun download(url: String, dest: File, expected: Long, onRead: (Long) -> Unit) {
        val part = File(dest.parentFile, dest.name + ".part")
        if (part.exists()) part.delete()
        val conn = open(url)
        try {
            if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                throw IOException("HTTP ${conn.responseCode} for ${dest.name}")
            }
            conn.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buf = ByteArray(256 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        total += n
                        onRead(total)
                    }
                }
            }
        } catch (error: Exception) {
            part.delete()
            throw error
        } finally {
            conn.disconnect()
        }
        if (expected > 0 && part.length() != expected) {
            part.delete()
            throw IOException("unexpected size for ${dest.name}")
        }
        if (dest.exists() && !dest.delete()) throw IOException("cannot replace ${dest.name}")
        if (!part.renameTo(dest)) {
            part.copyTo(dest, overwrite = true)
            part.delete()
        }
    }

    private fun open(url: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 20_000
        conn.readTimeout = 60_000
        conn.instanceFollowRedirects = true
        return conn
    }

    private fun materializeZip(pkg: File, work: File): File {
        val head = ByteArray(4)
        FileInputStream(pkg).use { input ->
            val n = input.read(head)
            if (n >= 2 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()) return pkg
            if (n >= 3 && head[0] == 'V'.code.toByte() && head[1] == 'Z'.code.toByte() && head[2] == 'a'.code.toByte()) {
                val zip = File(work, "pkg.zip")
                inflateVz(pkg, zip)
                return zip
            }
        }
        val zip = File(work, "pkg.zip")
        FileInputStream(pkg).use { input ->
            skipFully(input, 20)
            zip.outputStream().use { input.copyTo(it, 1024 * 1024) }
        }
        return zip
    }

    private fun inflateVz(src: File, dest: File) {
        FileInputStream(src).buffered().use { input ->
            val header = ByteArray(12)
            readFully(input, header)
            val dict = (header[8].toInt() and 0xff) or
                ((header[9].toInt() and 0xff) shl 8) or
                ((header[10].toInt() and 0xff) shl 16) or
                ((header[11].toInt() and 0xff) shl 24)
            LZMAInputStream(input, -1L, header[7], dict).use { lzma ->
                dest.outputStream().buffered().use { output -> lzma.copyTo(output, 1024 * 1024) }
            }
        }
    }

    private fun extractZip(zip: File, client: File) {
        ZipFile(zip).use { archive ->
            val entries = archive.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                val relative = entry.name.replace('\\', '/').trim('/')
                if (relative.isEmpty() || relative.split('/').any { it == ".." }) continue
                val dest = File(client, relative)
                if (entry.isDirectory) {
                    dest.mkdirs()
                    continue
                }
                dest.parentFile?.mkdirs()
                archive.getInputStream(entry).use { input ->
                    dest.outputStream().use { output -> input.copyTo(output, 1024 * 1024) }
                }
            }
        }
    }

    private fun readFully(input: InputStream, buf: ByteArray) {
        var got = 0
        while (got < buf.size) {
            val n = input.read(buf, got, buf.size - got)
            if (n < 0) throw EOFException("short package")
            got += n
        }
    }

    private fun skipFully(input: InputStream, count: Long) {
        var left = count
        while (left > 0) {
            val skipped = input.skip(left)
            if (skipped > 0) {
                left -= skipped
                continue
            }
            if (input.read() < 0) throw EOFException("short package")
            left--
        }
    }

    private data class Pkg(val file: String, val size: Long, val sha2: String, val zipvz: String?)

    private class Node(val value: String?, val children: LinkedHashMap<String, Node>)

    private fun versionOf(text: String): String {
        if (text.isEmpty()) return ""
        return Parser(text).parseMap()["win32"]?.children?.get("version")?.value ?: ""
    }

    private fun packagesOf(text: String): List<Pkg> {
        if (text.isEmpty()) return emptyList()
        val win = Parser(text).parseMap()["win32"] ?: return emptyList()
        val out = ArrayList<Pkg>()
        collect(win, out)
        return out
    }

    private fun collect(node: Node, out: MutableList<Pkg>) {
        val file = node.children["file"]?.value
        if (file != null) {
            out.add(
                Pkg(
                    file = file,
                    size = node.children["size"]?.value?.toLongOrNull() ?: 0L,
                    sha2 = node.children["sha2"]?.value ?: "",
                    zipvz = node.children["zipvz"]?.value
                )
            )
        }
        for (child in node.children.values) {
            if (child.value == null) collect(child, out)
        }
    }

    private class Parser(val text: String) {
        private var i = 0

        fun parseMap(): LinkedHashMap<String, Node> {
            val map = LinkedHashMap<String, Node>()
            while (true) {
                skip()
                if (i >= text.length || text[i] == '}') break
                val key = parseString()
                skip()
                val value = if (i < text.length && text[i] == '{') {
                    i++
                    val children = parseMap()
                    skip()
                    if (i < text.length && text[i] == '}') i++
                    Node(null, children)
                } else {
                    Node(parseString(), LinkedHashMap())
                }
                map[key] = value
            }
            return map
        }

        private fun parseString(): String {
            skip()
            if (i >= text.length || text[i] != '"') throw IOException("manifest")
            i++
            val sb = StringBuilder()
            while (i < text.length && text[i] != '"') {
                if (text[i] == '\\' && i + 1 < text.length) {
                    sb.append(text[i + 1])
                    i += 2
                } else {
                    sb.append(text[i])
                    i++
                }
            }
            if (i < text.length && text[i] == '"') i++
            return sb.toString()
        }

        private fun skip() {
            while (i < text.length && text[i].isWhitespace()) i++
        }
    }
}
