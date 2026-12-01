package com.hyperboom.core

import android.content.Context
import android.provider.Settings

/**
 * 系统级「长按延迟」读写。
 *
 * ## 为什么需要它
 * 我们的长按识别与系统自己的长按会冲突：
 * 文字上系统弹选择菜单、图片上系统弹"保存/识图"。
 *
 * 用户实测发现：**把系统的长按延迟调大**，系统菜单就不会抢在前面弹出来，
 * 我们的长按因此能正常接管 —— 这是最干净的共存方式，
 * 不需要 hook 任何东西，也不用去关别人的菜单。
 *
 * ## 对应哪个设置
 * `Settings.Secure.long_press_timeout`（毫秒）：
 * - 系统默认 400（部分 ROM 500）；
 * - 调大到 1200~2000 后，普通长按（<那个时间）不会触发系统菜单，
 *   用户按住足够久才由我们接管。
 *
 * ## 权限
 * 写 `secure` 表需要 `WRITE_SECURE_SETTINGS`。
 * 普通 App 拿不到，本应用靠 root（Magisk/KernelSU）用 `settings` 命令写入。
 * 读则不需要权限，随时可读。
 */
object SystemLongPress {

    /** 系统默认值，用于"恢复默认"。 */
    const val DEFAULT_MS = 400

    /** 允许范围：太小会误触，太大则系统长按几乎不可用。 */
    val RANGE = 200..3000

    /**
     * 读取当前系统长按延迟（毫秒）。
     *
     * 读 secure 表不需要权限，失败时返回 [DEFAULT_MS]。
     */
    fun read(context: Context): Int = runCatching {
        Settings.Secure.getInt(context.contentResolver, "long_press_timeout")
    }.getOrDefault(DEFAULT_MS)

    /**
     * 写入系统长按延迟。
     *
     * 必须走 root：`WRITE_SECURE_SETTINGS` 是系统签名权限。
     * 用 `settings put secure` 命令，比反射或私有 API 稳。
     *
     * @return true 表示写入成功（已回读校验）
     */
    fun write(ms: Int): Boolean {
        val value = ms.coerceIn(RANGE.first, RANGE.last)
        val result = RootShell.exec("settings put secure long_press_timeout $value")
        if (!result.ok) return false
        /*
         * 回读校验：命令返回 0 不代表值真的生效
         * （个别 ROM 会静默拒绝或落到别的用户空间），再读一次确认。
         */
        return runCatching {
            val out = RootShell.exec("settings get secure long_press_timeout")
            out.output.trim().toIntOrNull() == value
        }.getOrDefault(false)
    }

    /** 恢复系统默认值。 */
    fun restoreDefault(): Boolean = write(DEFAULT_MS)
}
