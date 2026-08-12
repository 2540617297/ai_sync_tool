package com.ttxp.aisync.infrastructure

import java.awt.Desktop
import java.nio.file.Files
import java.nio.file.Path

/**
 * 通过操作系统文件管理器打开 Skill（或项目）所在本地目录（基础设施层）。
 *
 * ## 业务场景
 * 制品库、项目页和 AI 识别目录树调用本类：把用户带到资源管理器中的真实目录，
 * 方便对照查看文件。本类**只打开文件夹，不修改、不删除、不复制任何项目文件**。
 *
 * ## 路径处理规则
 * - 目录型 Skill（如 `.codex/skills/java-review/` 或 `.agents/skills/java-review/`）：直接打开该目录。
 * - 单文件 Skill / 规则（如某条 `.md`）：打开其**父目录**，因为资源管理器只能浏览文件夹。
 * - 路径必须已存在；失效路径只抛异常给 UI 提示，不修改登记数据（与 README 约定一致）。
 *
 * ## 可测试性设计
 * 构造函数可注入 [launcher]，默认走 AWT [Desktop]。单元测试可传入“只记录路径、不弹窗”的假实现，
 * 避免 CI 环境弹出真实资源管理器。
 *
 * @param launcher 真正触发“用系统方式打开目录”的回调；默认 [openWithDesktop]。
 */
class LocalFolderOpener(
    private val launcher: (Path) -> Unit = ::openWithDesktop,
) {
    /**
     * 打开指定 Skill（或任意目标）路径对应的本地文件夹。
     *
     * @param skillPath 扫描得到的本地文件或目录，不可为空且必须存在。
     * @return 已传给系统文件管理器的规范化绝对**目录**路径，便于 UI 展示成功消息。
     * @throws IllegalArgumentException 路径不存在、不是普通文件/目录、或单文件没有父目录时抛出。
     * @throws IllegalStateException 当前桌面环境不支持 OPEN 动作时抛出（见 [openWithDesktop]）。
     * @throws java.io.IOException 系统文件管理器启动失败时由默认 launcher 抛出。
     */
    fun openFolderFor(skillPath: Path): Path {
        // 先变成绝对路径并 normalize，去掉 `.` / `..` 等冗余片段，保证后续判断与展示一致。
        val normalized = skillPath.toAbsolutePath().normalize()
        require(Files.exists(normalized)) { "本地 Skill 路径不存在：$normalized" }
        // 资源管理器只能打开“文件夹”：目录直接用；普通文件改用父目录；其他类型（如设备节点）拒绝。
        val folder = when {
            Files.isDirectory(normalized) -> normalized
            Files.isRegularFile(normalized) -> requireNotNull(normalized.parent) {
                "本地 Skill 文件没有父目录：$normalized"
            }
            else -> throw IllegalArgumentException("不支持打开该本地 Skill 路径：$normalized")
        }
        require(Files.isDirectory(folder)) { "待打开路径不是文件夹：$folder" }
        launcher(folder)
        return folder
    }

    companion object {
        /**
         * 使用当前桌面环境的默认文件管理器打开目录。
         *
         * AWT [Desktop] 是 JDK 自带的“与操作系统桌面交互”API：在 Windows 上通常会打开资源管理器。
         * 无图形界面（如纯服务器 CI）或 Desktop 不支持 OPEN 时，用 [check] 尽早失败并给出中文原因，
         * 避免返回含糊的底层异常。
         *
         * @param folder 已确认存在的目录绝对路径。
         */
        private fun openWithDesktop(folder: Path) {
            check(Desktop.isDesktopSupported()) { "当前系统不支持打开本地文件夹。" }
            val desktop = Desktop.getDesktop()
            check(desktop.isSupported(Desktop.Action.OPEN)) { "当前系统不支持文件夹打开操作。" }
            // Desktop.open 需要 java.io.File；NIO Path 通过 toFile() 桥接。
            desktop.open(folder.toFile())
        }
    }
}
