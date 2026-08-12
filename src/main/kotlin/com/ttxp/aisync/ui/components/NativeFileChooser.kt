package com.ttxp.aisync.ui.components

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.platform.win32.COM.Unknown
import com.sun.jna.platform.win32.Guid
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.platform.win32.WinNT.HRESULT
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import java.awt.Dialog
import java.awt.FileDialog
import java.awt.Frame
import java.awt.KeyboardFocusManager
import java.awt.Window
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask

/**
 * 使用 Windows/macOS 原生“打开文件”窗口选择单个既有文件。
 *
 * Windows 直接调用现代 `IFileOpenDialog`，稳定提供 Explorer 面包屑、可编辑地址栏、搜索框和文件名
 * 输入；macOS 使用 AWT 对原生文件面板的桥接。两端都不是 Swing `JFileChooser`，也不设置扩展名
 * 筛选，因此行为与网页 `<input type="file">` 的“所有文件”选择相同。Skill 文件夹本身由拖放接收。
 */
object NativeFileChooser {
    /**
     * 打开系统原生单文件选择窗口。
     *
     * @param title 原生窗口标题，不可为空白。
     * @param initialDirectory 初始目录，可空；不存在时由系统恢复最近使用位置。
     * @return 用户确认的规范化绝对文件，取消时返回 `null`。
     * @throws IllegalArgumentException 标题为空或系统返回的目标不是既有普通文件时抛出。
     * 本方法显示模态窗口并阻塞调用线程；不读取、创建、复制、删除或修改所选文件。
     */
    fun chooseFile(title: String, initialDirectory: Path? = null): Path? {
        require(title.isNotBlank()) { "文件选择器标题不能为空。" }
        val normalizedInitial = initialDirectory
            ?.toAbsolutePath()
            ?.normalize()
            ?.takeIf(Files::isDirectory)
        val owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow
        val osName = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
        val selected = if (osName.contains("windows")) {
            chooseWindowsFile(title, normalizedInitial, owner)
        } else {
            choosePlatformFileDialog(title, normalizedInitial, owner)
        } ?: return null
        require(Files.isRegularFile(selected)) { "请选择一个既有普通文件。" }
        return selected
    }

    /** 使用 AWT 对 macOS 等平台原生文件面板的桥接；不设置过滤器即可展示全部文件。 */
    private fun choosePlatformFileDialog(title: String, initialDirectory: Path?, owner: Window?): Path? {
        val dialog = when (owner) {
            is Frame -> FileDialog(owner, title, FileDialog.LOAD)
            is Dialog -> FileDialog(owner, title, FileDialog.LOAD)
            else -> FileDialog(null as Frame?, title, FileDialog.LOAD)
        }
        initialDirectory?.let { dialog.directory = it.toString() }
        dialog.isMultipleMode = false
        // 不设置 FilenameFilter：系统面板不限制可见文件类型。
        dialog.isVisible = true
        val selectedName = dialog.file ?: return null
        val selectedParent = dialog.directory?.let(Path::of)
            ?: error("系统文件选择器没有返回父目录。")
        return selectedParent.resolve(selectedName).toAbsolutePath().normalize()
    }

    /** 在独立 STA 线程显示 Windows `IFileOpenDialog`，避免 Compose EDT 的 COM apartment 状态不确定。 */
    private fun chooseWindowsFile(title: String, initialDirectory: Path?, owner: Window?): Path? {
        val ownerPointer = owner?.takeIf(Window::isShowing)?.let(Native::getWindowPointer)
        val task = FutureTask { showWindowsFileDialog(title, initialDirectory, ownerPointer) }
        Thread(task, "native-file-chooser-sta").apply {
            isDaemon = true
            start()
        }
        return try {
            task.get()
        } catch (error: ExecutionException) {
            val cause = error.cause ?: error
            throw IllegalStateException(cause.message ?: "Windows 原生文件选择器调用失败。", cause)
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IllegalStateException("等待 Windows 原生文件选择器时线程被中断。", error)
        }
    }

    /** 创建不带扩展名过滤的现代 Windows 文件窗口，并读取用户确认的文件系统路径。 */
    private fun showWindowsFileDialog(title: String, initialDirectory: Path?, ownerPointer: Pointer?): Path? {
        checkHresult(Ole32.INSTANCE.CoInitializeEx(Pointer.NULL, COINIT_APARTMENTTHREADED), "初始化 Windows COM STA")
        var dialog: FileOpenDialogCom? = null
        try {
            val dialogPointer = PointerByReference()
            checkHresult(
                Ole32.INSTANCE.CoCreateInstance(
                    FILE_OPEN_DIALOG_CLSID,
                    Pointer.NULL,
                    CLSCTX_INPROC_SERVER,
                    FILE_OPEN_DIALOG_IID,
                    dialogPointer,
                ),
                "创建 Windows 文件选择器",
            )
            dialog = FileOpenDialogCom(dialogPointer.value)
            val existingOptions = IntByReference()
            checkHresult(dialog.getOptions(existingOptions), "读取 Windows 文件选择器选项")
            checkHresult(
                dialog.setOptions(
                    existingOptions.value or FOS_FORCEFILESYSTEM or FOS_PATHMUSTEXIST or
                        FOS_FILEMUSTEXIST or FOS_DONTADDTORECENT,
                ),
                "设置 Windows 文件选择器选项",
            )
            checkHresult(dialog.setTitle(title), "设置 Windows 文件选择器标题")
            checkHresult(dialog.setOkButtonLabel("打开"), "设置 Windows 文件选择器确认按钮")
            initialDirectory?.let { setWindowsInitialDirectory(dialog, it) }

            val showResult = dialog.show(ownerPointer)
            if (showResult.toInt() == HRESULT_CANCELLED) return null
            checkHresult(showResult, "显示 Windows 文件选择器")

            val resultPointer = PointerByReference()
            checkHresult(dialog.getResult(resultPointer), "读取 Windows 文件选择结果")
            val shellItem = ShellItemCom(resultPointer.value)
            try {
                val displayNamePointer = PointerByReference()
                checkHresult(shellItem.getDisplayName(SIGDN_FILESYSPATH, displayNamePointer), "读取 Windows 文件路径")
                val nativePath = displayNamePointer.value ?: error("Windows 文件选择器返回了空路径。")
                return try {
                    Path.of(nativePath.getWideString(0)).toAbsolutePath().normalize()
                } finally {
                    Ole32.INSTANCE.CoTaskMemFree(nativePath)
                }
            } finally {
                shellItem.Release()
            }
        } finally {
            dialog?.Release()
            Ole32.INSTANCE.CoUninitialize()
        }
    }

    /** 把现有目录转换为 `IShellItem`，作为面包屑导航的初始位置。 */
    private fun setWindowsInitialDirectory(dialog: FileOpenDialogCom, initialDirectory: Path) {
        val shellItemPointer = PointerByReference()
        checkHresult(
            Shell32Native.INSTANCE.SHCreateItemFromParsingName(
                WString(initialDirectory.toString()),
                Pointer.NULL,
                Guid.REFIID(SHELL_ITEM_IID),
                shellItemPointer,
            ),
            "设置 Windows 文件选择器初始目录",
        )
        val shellItem = ShellItemCom(shellItemPointer.value)
        try {
            checkHresult(dialog.setFolder(shellItem.pointer), "切换 Windows 文件选择器初始目录")
        } finally {
            shellItem.Release()
        }
    }

    /** HRESULT 为负数表示 Win32/COM 失败；用户取消由显示调用单独处理。 */
    private fun checkHresult(result: HRESULT, action: String) {
        check(result.toInt() >= 0) {
            "$action 失败，HRESULT=0x${result.toInt().toUInt().toString(16).uppercase(Locale.ROOT)}"
        }
    }

    /** `IFileOpenDialog` 最小 COM 包装；vtable 序号与 Windows SDK 接口声明严格一致。 */
    private class FileOpenDialogCom(pointer: Pointer) : Unknown(pointer) {
        fun show(owner: Pointer?): HRESULT = invokeHresult(3, pointer, owner)
        fun setOptions(options: Int): HRESULT = invokeHresult(9, pointer, options)
        fun getOptions(options: IntByReference): HRESULT = invokeHresult(10, pointer, options)
        fun setFolder(folder: Pointer): HRESULT = invokeHresult(12, pointer, folder)
        fun setTitle(title: String): HRESULT = invokeHresult(17, pointer, WString(title))
        fun setOkButtonLabel(label: String): HRESULT = invokeHresult(18, pointer, WString(label))
        fun getResult(result: PointerByReference): HRESULT = invokeHresult(20, pointer, result)

        private fun invokeHresult(index: Int, vararg arguments: Any?): HRESULT =
            _invokeNativeObject(index, arguments, HRESULT::class.java) as HRESULT
    }

    /** `IShellItem` 最小 COM 包装，只读取用户确认项的文件系统显示名。 */
    private class ShellItemCom(pointer: Pointer) : Unknown(pointer) {
        fun getDisplayName(nameType: Int, result: PointerByReference): HRESULT =
            _invokeNativeObject(5, arrayOf(pointer, nameType, result), HRESULT::class.java) as HRESULT
    }

    /** JNA Platform 未暴露的 Shell32 工厂，用于把初始路径转换为 `IShellItem`。 */
    private interface Shell32Native : Library {
        fun SHCreateItemFromParsingName(
            path: WString,
            bindContext: Pointer?,
            shellItemIid: Guid.REFIID,
            result: PointerByReference,
        ): HRESULT

        companion object {
            val INSTANCE: Shell32Native = Native.load("shell32", Shell32Native::class.java)
        }
    }

    private const val COINIT_APARTMENTTHREADED = 0x2
    private const val CLSCTX_INPROC_SERVER = 0x1
    private const val FOS_FORCEFILESYSTEM = 0x40
    private const val FOS_PATHMUSTEXIST = 0x800
    private const val FOS_FILEMUSTEXIST = 0x1000
    private const val FOS_DONTADDTORECENT = 0x02000000
    private const val SIGDN_FILESYSPATH = 0x80058000.toInt()
    private const val HRESULT_CANCELLED = 0x800704C7.toInt()
    private val FILE_OPEN_DIALOG_CLSID = Guid.CLSID("{DC1C5A9C-E88A-4DDE-A5A1-60F82A20AEF7}")
    private val FILE_OPEN_DIALOG_IID = Guid.IID("{D57C7288-D4AD-4768-BE02-9D969532D960}")
    private val SHELL_ITEM_IID = Guid.IID("{43826D1E-E718-42EE-BC55-A1E261C37BFE}")
}
