package com.lingshou.ai.core

import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 只导出明确的报告文件；旧版本遗留图片和其他未知文件不得进入 ZIP。 */
object ReportArchive {
    private val names = listOf("events.jsonl", "summary.json", "graph.json", "report.html")

    fun write(folder: File, output: OutputStream) {
        ZipOutputStream(output).use { zip ->
            for (name in names) {
                val file = File(folder, name)
                if (!file.isFile || Files.isSymbolicLink(file.toPath())) continue
                zip.putNextEntry(ZipEntry(name))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }
}
