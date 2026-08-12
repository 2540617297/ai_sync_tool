package com.ttxp.aisync.infrastructure

import com.ttxp.aisync.domain.RawCliOutputSnapshot
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * 用户主动导出 CLI 原始输出的基础设施边界。
 *
 * 本服务只写用户在文件选择器中明确选择的普通文件，不自动选择项目目录、不创建后台日志，也不把
 * 导出文件纳入识别 Hash。调用方必须在导出前提示内容可能包含源码、绝对路径或敏感配置。
 */
class RawCliOutputExportService {
    /**
     * 以 UTF-8 纯文本导出当前内存快照。
     *
     * @param snapshot 原始输出头尾缓冲快照；截断标记已经作为普通 Chunk 包含其中。
     * @param target 用户选择的目标文件；父目录必须存在，目标不能是目录或符号链接。
     * @return 规范化绝对目标路径。
     */
    fun export(snapshot: RawCliOutputSnapshot, target: Path): Path {
        val normalized = target.toAbsolutePath().normalize()
        require(normalized.parent != null && Files.isDirectory(normalized.parent)) { "导出目录不存在：${normalized.parent}" }
        require(!Files.isDirectory(normalized) && !Files.isSymbolicLink(normalized)) { "导出目标不能是目录或符号链接" }
        val text = buildString {
            snapshot.chunks.forEach { chunk ->
                append('[').append(chunk.channel.name.lowercase()).append("] ")
                append(chunk.text)
                if (!chunk.text.endsWith('\n')) appendLine()
            }
        }
        Files.writeString(
            normalized,
            text,
            StandardCharsets.UTF_8,
            StandardOpenOption.CREATE,
            StandardOpenOption.TRUNCATE_EXISTING,
            StandardOpenOption.WRITE,
        )
        return normalized
    }
}
