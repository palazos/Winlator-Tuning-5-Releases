package com.winlator.cmod.steam.library

import java.io.File
import java.io.RandomAccessFile

// VKD3D replaces d3d12.dll. A game that never loads it should keep Wine's
// d3d12, so the check looks at the install folder before the shortcut is written.
internal object DirectXProbe {
    private const val MAX_DIRECTORIES = 2000
    private const val MAX_IMPORT_FILES = 400
    private const val MAX_STRING_BYTES = 160L * 1024 * 1024

    fun requiresDirectX12(root: File, launchExe: File): Boolean {
        if (!root.isDirectory) return false
        if (shipsDirectX12(root)) return true
        if (importsDirectX12(launchExe)) return true
        val sameDir = launchExe.parentFile?.listFiles().orEmpty()
        for (file in sameDir) {
            if (file == launchExe) continue
            if (isExecutableImage(file) && importsDirectX12(file)) return true
        }
        if (importsDirectX12InTree(root, launchExe)) return true
        if (mentionsDirectX12(launchExe)) return true
        for (file in sameDir) {
            if (file == launchExe || !isExecutableImage(file)) continue
            if (file.length() > MAX_STRING_BYTES) continue
            if (mentionsDirectX12(file)) return true
        }
        return false
    }

    private fun shipsDirectX12(root: File): Boolean {
        val pending = ArrayDeque<Pair<File, Int>>()
        pending.add(root to 0)
        var directories = 0
        while (pending.isNotEmpty() && directories < MAX_DIRECTORIES) {
            val (dir, depth) = pending.removeFirst()
            directories++
            for (child in dir.listFiles() ?: continue) {
                if (child.isDirectory) {
                    if (depth < 6 && !skippedDirectory(child.name)) pending.add(child to depth + 1)
                } else if (isDirectX12Library(child.name)) {
                    return true
                }
            }
        }
        return false
    }

    private fun importsDirectX12InTree(root: File, launchExe: File): Boolean {
        val pending = ArrayDeque<Pair<File, Int>>()
        pending.add(root to 0)
        var scanned = 0
        var directories = 0
        while (pending.isNotEmpty() && directories < MAX_DIRECTORIES && scanned < MAX_IMPORT_FILES) {
            val (dir, depth) = pending.removeFirst()
            directories++
            for (child in dir.listFiles() ?: continue) {
                if (child.isDirectory) {
                    if (depth < 6 && !skippedDirectory(child.name)) pending.add(child to depth + 1)
                } else if (child != launchExe && isExecutableImage(child)) {
                    scanned++
                    if (importsDirectX12(child)) return true
                }
            }
        }
        return false
    }

    private fun isDirectX12Library(name: String): Boolean {
        val lower = name.lowercase()
        return lower == "d3d12.dll" || lower == "d3d12core.dll"
    }

    private fun isExecutableImage(file: File): Boolean {
        if (!file.isFile) return false
        val lower = file.name.lowercase()
        return lower.endsWith(".exe") || lower.endsWith(".dll")
    }

    private fun skippedDirectory(name: String): Boolean {
        val lower = name.lowercase()
        return lower.startsWith(".") || lower.startsWith("_") ||
            lower.contains("redist") || lower.contains("directx") || lower.contains("dotnet")
    }

    private fun mentionsDirectX12(file: File): Boolean {
        if (!file.isFile || file.length() > MAX_STRING_BYTES) return false
        val ascii = "d3d12.dll".toByteArray(Charsets.US_ASCII)
        val utf16 = ByteArray(ascii.size * 2)
        for (i in ascii.indices) utf16[i * 2] = ascii[i]
        return try {
            file.inputStream().buffered().use { input ->
                val window = ByteArray(1024 * 1024 + utf16.size)
                var filled = 0
                while (true) {
                    val read = input.read(window, filled, window.size - filled)
                    if (read < 0) break
                    filled += read
                    if (indexOf(window, filled, ascii) >= 0 || indexOf(window, filled, utf16) >= 0) return true
                    if (filled <= utf16.size) continue
                    val keep = utf16.size
                    System.arraycopy(window, filled - keep, window, 0, keep)
                    filled = keep
                }
                false
            }
        } catch (error: Exception) {
            false
        }
    }

    private fun indexOf(data: ByteArray, length: Int, needle: ByteArray): Int {
        val last = length - needle.size
        var i = 0
        while (i <= last) {
            var matches = true
            for (j in needle.indices) {
                val value = data[i + j]
                val expected = needle[j]
                if (value != expected && value.toInt().toChar().lowercaseChar() != expected.toInt().toChar()) {
                    matches = false
                    break
                }
            }
            if (matches) return i
            i++
        }
        return -1
    }

    private fun importsDirectX12(file: File): Boolean {
        if (!isExecutableImage(file) || file.length() < 64) return false
        return try {
            RandomAccessFile(file, "r").use { image -> image.importsDirectX12() }
        } catch (error: Exception) {
            false
        }
    }

    private fun RandomAccessFile.importsDirectX12(): Boolean {
        if (u16() != 0x5A4D) return false
        seek(0x3C)
        val peOffset = u32()
        if (peOffset < 0x40 || peOffset > length() - 24) return false
        seek(peOffset)
        if (u32() != 0x4550L) return false
        u16()
        val sections = u16()
        if (sections <= 0 || sections > 96) return false
        skipBytes(12)
        val optionalSize = u16()
        if (optionalSize < 96 || optionalSize > 1024) return false
        val optional = ByteArray(optionalSize)
        if (read(optional) != optionalSize) return false
        val magic = u16(optional, 0)
        val directory = when (magic) {
            0x10B -> 96
            0x20B -> 112
            else -> return false
        }
        if (optionalSize < directory + 16) return false
        val sectionsStart = peOffset + 24 + optionalSize
        val table = readSections(sectionsStart, sections)
        val import = u32(optional, directory + 8)
        val importSize = u32(optional, directory + 12)
        val delay = if (optionalSize >= directory + 14 * 8) u32(optional, directory + 13 * 8) else 0L
        val delaySize = if (optionalSize >= directory + 14 * 8 + 4) u32(optional, directory + 13 * 8 + 4) else 0L
        return importNames(table, import, importSize) || importNames(table, delay, delaySize, delayLoad = true)
    }

    private fun RandomAccessFile.readSections(start: Long, count: Int): List<Section> {
        val sections = ArrayList<Section>(count)
        repeat(count) { index ->
            seek(start + index * 40L + 8)
            val virtualSize = u32()
            val virtualAddress = u32()
            val rawSize = u32()
            val rawPointer = u32()
            sections.add(Section(virtualAddress, virtualSize, rawPointer, rawSize))
        }
        return sections
    }

    private fun RandomAccessFile.importNames(
        sections: List<Section>,
        rva: Long,
        size: Long,
        delayLoad: Boolean = false,
    ): Boolean {
        if (rva == 0L) return false
        val entry = if (delayLoad) 32 else 20
        val nameAt = if (delayLoad) 4 else 12
        val limit = if (size > 0) minOf(256, (size / entry).toInt()) else 256
        repeat(limit) { index ->
            val offset = rvaToOffset(sections, rva + index.toLong() * entry) ?: return false
            if (offset < 0 || offset > length() - entry) return false
            seek(offset + nameAt)
            val nameRva = u32()
            if (nameRva == 0L) return false
            val nameOffset = rvaToOffset(sections, nameRva) ?: return false
            val name = cString(nameOffset).lowercase()
            if (name == "d3d12.dll" || name == "d3d12core.dll") return true
        }
        return false
    }

    private fun rvaToOffset(sections: List<Section>, rva: Long): Long? {
        for (section in sections) {
            val span = maxOf(section.virtualSize, section.rawSize)
            if (rva >= section.virtualAddress && rva < section.virtualAddress + span) {
                return section.rawPointer + (rva - section.virtualAddress)
            }
        }
        return null
    }

    private fun RandomAccessFile.cString(offset: Long): String {
        if (offset < 0 || offset >= length()) return ""
        seek(offset)
        val bytes = ByteArray(64)
        val read = read(bytes)
        if (read <= 0) return ""
        var end = 0
        while (end < read && bytes[end] != 0.toByte()) end++
        return String(bytes, 0, end, Charsets.US_ASCII)
    }

    private fun RandomAccessFile.u16(): Int {
        val low = read()
        val high = read()
        if (low < 0 || high < 0) return -1
        return low or (high shl 8)
    }

    private fun RandomAccessFile.u32(): Long {
        val bytes = ByteArray(4)
        if (read(bytes) != 4) return -1
        return u32(bytes, 0)
    }

    private fun u16(bytes: ByteArray, offset: Int): Int {
        return (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
    }

    private fun u32(bytes: ByteArray, offset: Int): Long {
        return (bytes[offset].toLong() and 0xFF) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFF) shl 24)
    }

    private data class Section(
        val virtualAddress: Long,
        val virtualSize: Long,
        val rawPointer: Long,
        val rawSize: Long,
    )
}
