package com.ttxp.aisync.application

import java.nio.file.Files
import java.nio.file.Path

/**
 * 定义嵌套目录何时应被视为独立项目根，而不是父项目的普通模块或源码目录。
 *
 * 面向新人的背景说明：一个“工作区”里经常会同时存在“父项目”和被它包含的“子项目”，
 * 例如一个 monorepo 根目录下面既有多个 Maven/Gradle 子模块，也可能嵌套了一个完全独立的
 * 微服务（自己有 `.git`、自己的 `.cursor` 配置）。本对象就是用来回答一个核心问题：
 * “遇到这样一个子目录时，它应该被当成父项目的一部分继续往下扫描，还是应该在这里停下来，
 * 把它当成一个完全独立的项目？”
 *
 * `pom.xml` 和 `build.gradle` 不单独构成嵌套边界，因为 Maven/Gradle 多模块工程通常在子目录包含
 * 这些文件；`.idea/.vscode/.git`、Gradle settings 和 AI 工具根目录则明确表达独立作用域。
 *
 * 之所以单独抽出一个 `object`（Kotlin 里天生单例、无状态的“工具类”写法），而不是把这些判断
 * 逻辑直接写在 [ProjectDiscoveryService] 或 [WorkspaceDiscoveryService] 内部，是因为这两个类都
 * 需要用到完全相同的“独立边界”判定规则——把公共规则抽出来可以避免两处代码各写一份、
 * 未来只改一处就能同时生效，也更方便单独写单元测试验证边界规则本身是否正确。
 */
object ProjectBoundaryRules {
    /** 项目级 AI 工具目录；存在任意一个即说明该目录拥有独立配置作用域。 */
    private val aiToolDirectories = listOf(".agents", ".codex", ".cursor", ".claude")

    /**
     * 判断目录是否具有足以切断父项目扫描的独立根标志。
     *
     * @param directory 待检查的现有目录；方法只检查直属固定路径，不遍历或读取文件正文。
     * @return 命中 Git、IDE、Gradle settings 或 AI 工具根目录时返回 true。
     *
     * 该方法在两个地方被复用，对应两个不同的“停止时机”：
     * - [WorkspaceDiscoveryService] 用它判断“这个候选目录算不算独立候选项目”；
     * - [ProjectDiscoveryService] 用它判断“扫描到这个子目录时是否应该跳过（SKIP_SUBTREE），
     *   把它的 Skill/MCP/Rule 留给它自己作为独立项目去发现，而不计入父项目”。
     */
    fun hasIndependentRootMarker(directory: Path): Boolean =
        // Git 仓库根：嵌套的独立仓库应与父项目隔离，避免把子仓 Skill 算进父仓。
        Files.exists(directory.resolve(".git")) ||
            // IntelliJ / VS Code 工程作用域：用户已把它当作独立 IDE 项目。
            Files.isDirectory(directory.resolve(".idea")) ||
            Files.isDirectory(directory.resolve(".vscode")) ||
            // Gradle settings 表示多模块工程的“真正根”，子模块的 build.gradle 不足以切断边界。
            Files.isRegularFile(directory.resolve("settings.gradle.kts")) ||
            Files.isRegularFile(directory.resolve("settings.gradle")) ||
            // 直属 AI 工具目录：该目录已有自己的 Skill/MCP/Rule 配置作用域。
            aiToolDirectories.any { name -> Files.isDirectory(directory.resolve(name)) }

    /**
     * 判断目录是否可以在尚无可识别制品时作为未来同步目标登记。
     * IDE 和 AI 工具根目录都代表用户已经为该目录建立独立项目级配置作用域。
     *
     * 这里比 [hasIndependentRootMarker] 少了 `.git` 和 Gradle settings 两个条件——
     * 单纯的 Git 仓库或 Gradle 多模块根目录，即使暂时没有 Skill/MCP/Rule，也不足以说明
     * 用户打算把它当作 AI 配置同步的目标（很可能只是一个普通代码仓库）；只有 IDE 项目
     * 标志或 AI 工具目录才代表用户已经建立了值得追踪的“配置作用域”。
     */
    fun allowsEmptyRegistration(directory: Path): Boolean =
        Files.isDirectory(directory.resolve(".idea")) ||
            Files.isDirectory(directory.resolve(".vscode")) ||
            aiToolDirectories.any { name -> Files.isDirectory(directory.resolve(name)) }
}
