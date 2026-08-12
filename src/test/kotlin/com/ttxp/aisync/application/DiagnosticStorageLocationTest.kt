package com.ttxp.aisync.application

import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** 验证设置页打开尚未创建的诊断目录时只回退到已有祖先，不产生文件系统副作用。 */
class DiagnosticStorageLocationTest {
    /**
     * 场景：Revision 历史的多级目录尚未按需创建。
     * 输入：临时数据根下不存在的 `registry/.history`。
     * 预期：返回临时数据根，且缺失目录在检查后仍不存在。
     */
    @Test
    fun fallsBackToExistingAncestorWithoutCreatingDiagnosticDirectory() {
        val existingRoot = createTempDirectory("ai-sync-storage-open-")
        try {
            val missingHistory = existingRoot.resolve("registry").resolve(".history")

            val resolved = nearestExistingDiagnosticDirectory(missingHistory)

            assertEquals(existingRoot.toAbsolutePath().normalize(), resolved)
            assertFalse(Files.exists(missingHistory), "只读打开动作不得创建 Revision 历史目录")
        } finally {
            Files.deleteIfExists(existingRoot)
        }
    }
}
