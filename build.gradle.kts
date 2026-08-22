import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import java.util.UUID

plugins {
    kotlin("jvm") version "2.4.10"
    id("org.jetbrains.compose") version "1.11.1"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.10"
}

group = "com.ttxp"

// 1.0.0 是 AI Sync Tool 首个正式发布版本；预发布阶段版本不属于对外升级链。
// Gradle 工程版本、运行时版本资源与桌面安装包共用此值，避免三处重复维护。
val releaseVersion = "1.0.4"
version = releaseVersion

/*
 * Windows Installer 使用 UpgradeCode 判断两个不同 ProductCode 的 MSI 是否属于同一产品升级链。
 * 该 UUID 从 1.0.0 首版开始作为产品系列的稳定身份，后续版本必须永久保持不变；修改它会让
 * Windows 把新版识别为另一款产品，导致正式版无法覆盖升级并可能形成并列安装。
 */
val windowsUpgradeUuid = "3c3109bb-b0d5-3c9c-a5b6-584fab689160"
check(UUID.fromString(windowsUpgradeUuid).toString() == windowsUpgradeUuid) {
    "Windows UpgradeCode 必须是规范的小写 UUID：$windowsUpgradeUuid"
}

/*
 * 运行中的桌面应用需要用与安装包完全相同的版本号比较 GitHub Release。版本资源由 Gradle 在
 * processResources 前生成，避免 UI 或 Kotlin 常量重复维护版本；生成目录位于 build 下，不污染
 * 源码目录，也不会让一次构建修改工作区受管文件。
 */
val generatedApplicationVersionResources = layout.buildDirectory.dir("generated/resources/application-version")
val generateApplicationVersionResource by tasks.registering {
    val versionFile = generatedApplicationVersionResources.map { directory ->
        directory.file("application-version.properties")
    }
    outputs.file(versionFile)
    doLast {
        val output = versionFile.get().asFile
        output.parentFile.mkdirs()
        output.writeText("version=$releaseVersion\n", Charsets.UTF_8)
    }
}

sourceSets {
    main {
        resources.srcDir(generatedApplicationVersionResources)
    }
}

tasks.named("processResources") {
    dependsOn(generateApplicationVersionResource)
}

repositories {
    maven("https://mirrors.cloud.tencent.com/nexus/repository/maven-public/")
    mavenCentral()
    google()
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.compose.material3:material3:1.9.0")
    // 一级导航与指南页使用同一套 Material 线性图标，避免用 Unicode 字符模拟图标后在不同系统字体
    // 下产生尺寸、基线和笔画差异。Compose 1.8 起该兼容图标包固定停留在 1.7.3，因此按官方迁移
    // 提示显式声明版本，避免继续调用已弃用的 Gradle DSL 访问器。
    implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")
    // Markdown 仅用于中央 Skill 编辑器的只读预览。0.39.2 是该组件仍以 Java 17 字节码发布的
    // 最新版本；0.40.0 起改用 Java 21，虽然 Kotlin 编译可以通过，但应用运行到预览时会抛出
    // UnsupportedClassVersionError。图片转换器和链接处理仍由 UI 安全适配层关闭外部访问。
    implementation("com.mikepenz:multiplatform-markdown-renderer-m3-jvm:0.39.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    // Jackson Tree Model 用于 MCP JSON 的结构化解析与未知字段保留；锁定维护中的 2.x 版本，
    // 避免直接跨到包名和 API 均变化的 Jackson 3，降低当前 Kotlin/JVM 工程的迁移噪声。
    implementation("com.fasterxml.jackson.core:jackson-databind:2.21.3")
    // TomlJ 完整支持 TOML 1.0，并提供带位置的解析错误，适合校验 Codex config.toml。
    implementation("org.tomlj:tomlj:1.1.1")
    // JNA Platform 只用于调用 Windows DPAPI。密钥密文绑定当前 Windows 用户，应用不自行维护主密钥，
    // 也不会把可逆加密口令写入 SQLite、项目配置或安装目录。
    implementation("net.java.dev.jna:jna-platform:5.19.0")
    implementation("org.xerial:sqlite-jdbc:3.49.1.0")

    testImplementation(kotlin("test"))
}

kotlin {
    jvmToolchain(17)
}

tasks.test {
    useJUnitPlatform()
}

compose.desktop {
    application {
        mainClass = "com.ttxp.aisync.MainKt"
        jvmArgs += listOf(
            "-Dfile.encoding=UTF-8",
            // 代理选择器在应用设置和环境变量均未配置时继续读取操作系统代理；必须在 JVM 启动阶段
            // 启用，运行中设置该属性可能晚于 JDK 默认 ProxySelector 的初始化。
            "-Djava.net.useSystemProxies=true",
        )

        nativeDistributions {
            targetFormats(TargetFormat.Exe, TargetFormat.Msi)
            // 本应用同时使用 JDBC、JDK HttpClient、JNA、Compose/Skiko 以及包含反射和
            // ServiceLoader 的第三方库。jlink/jdeps 无法可靠推导所有运行期动态依赖；仅维护显式
            // 模块清单已经先后遗漏 java.sql 与 java.net.http，并且依赖审计还识别出
            // java.instrument、jdk.unsupported 等延迟路径。安装包因此保留完整 JDK 模块集，优先
            // 保证各功能入口在安装版中与开发环境行为一致，代价是可接受的安装包体积增长。
            includeAllModules = true
            packageName = "AI Sync Tool"
            packageVersion = releaseVersion
            description = "AI Sync Tool"
            vendor = "ttxp"

            windows {
                // Windows 原生打包必须显式使用多尺寸 ICO；仅给 Compose Window 设置 PNG 只会改变
                // 运行中的标题栏/任务栏图标，安装后的 EXE、MSI 和快捷方式仍可能继承 JDK 图标。
                iconFile.set(project.file("src/main/resources/icons/ai-sync-tool.ico"))
                /*
                 * 显式传给 jpackage --win-upgrade-uuid，保证版本变化只生成新的 ProductCode，而
                 * UpgradeCode 始终指向同一个 AI Sync Tool 产品系列。Windows 随后会以标准 Major
                 * Upgrade 移除旧程序文件并安装新版，用户数据仍位于安装目录之外。
                 */
                upgradeUuid = windowsUpgradeUuid
            }
        }
    }
}
