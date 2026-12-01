package com.hyperboom.hook.keepalive

import android.util.Log
import java.io.File

/**
 * 开机时把 touch daemon 拉起来（**不依赖 KernelSU / Magisk 脚本**）。
 *
 * ---
 *
 * ## 一、为什么需要这一层
 *
 * 触摸监听在 `TouchDaemon`（root 侧常驻进程）里。它必须：
 *
 * - **开机就起来** —— 否则用户重启手机后，无后台长按立刻失效；
 * - **不依赖应用** —— 应用被 force-stop 后不能自启（Android 语义），
 *   所以不能指望应用把自己拉起来。
 *
 * 常规做法是写 `/data/adb/service.d/` 开机脚本，但那要求装 Magisk 或
 * KernelSU 的脚本目录。用户明确要求不走那条路，于是改成：
 *
 * **由已经注入 system_server 的模块钩子在启动阶段直接拉起。**
 *
 * ## 二、为什么这个位置可靠
 *
 * system_server 是 Android 启动流程里**必然存在、且最早完成初始化**的
 * 关键进程之一。模块已经通过 LSPosed 注入了它（作用域 `system`），
 * 所以：
 *
 * - 不需要额外权限声明；
 * - 不需要用户装额外框架；
 * - 手机一开机，system_server 起来时这段代码就会被执行。
 *
 * ## 三、怎么拉起
 *
 * 用 `su -c` 起 `app_process`，并立刻让它脱离（setsid），
 * 这样 daemon 的父进程变成 init，system_server 重启也不会带走它。
 *
 * 命令自己写完就退出，不阻塞 system_server 启动。
 *
 * ## 四、为什么用 --nice-name
 *
 * 便于在 `ps` 和日志里一眼认出是哪个进程；也方便排查时
 * `pkill -f hyperboom.touch` 精确清理，不会误伤别的 app_process。
 */
object TouchDaemonLauncher {

    private const val TAG = "HB-TouchLauncher"

    /** daemon 主类。 */
    private const val MAIN_CLASS = "com.hyperboom.capture.root.TouchDaemon"

    /** 进程名，便于识别与精确清理。 */
    private const val NICE_NAME = "hyperboom.touch"

    /** 应用包名（用来定位 APK 路径）。 */
    private const val SELF_PACKAGE = "com.hyperboom"

    /**
     * 启动 daemon（幂等：已在跑就直接返回）。
     *
     * @return 是否发出了启动命令
     */
    fun launch(): Boolean {
        /*
         * ==================== 检查「在跑的 daemon 是不是当前版本」 ====================
         *
         * 只判断"有没有进程"是不够的。安装新 APK 后：
         *
         * - 旧 daemon 还活着（ppid=1，应用被杀也不死）；
         * - `apkPath()` 已经变成**新的** `/data/app/~~xxx==/.../base.apk`；
         * - 但旧进程的 CLASSPATH 仍指向**已经不存在**的旧路径。
         *
         * 于是 daemon"在跑"却什么都干不了，日志里也看不出问题
         * （它的 stderr 被 `>/dev/null` 丢了）。
         *
         * 所以这里额外比对 cmdline 里的 CLASSPATH：
         * 路径对不上 = 那是旧版本的进程，杀掉重拉。
         */
        val currentApk = apkPath()
        if (isRunning()) {
            val runningApk = runningDaemonApk()
            if (currentApk != null && runningApk != null && runningApk != currentApk) {
                log("daemon runs stale apk, restarting. running=" + runningApk + " current=" + currentApk)
                killDaemon()
            } else {
                log("daemon already running, skip")
                return true
            }
        }

        val apk = apkPath() ?: run {
            log("apk path unavailable, cannot launch daemon")
            return false
        }

        /*
         * 注意这里**不加 `su -c`**。
         *
         * 我们已经在 system_server（uid 1000）里，但 system_server
         * 的 SELinux 上下文是 `u:r:system_server:s0`，
         * 直接 exec app_process 起不了 root 进程。
         *
         * 走 `su` 拿到 uid 0；`/system/bin/su` 在本机由 root 方案提供，
         * 而且已经授权给 shell/root 使用，不需要额外弹窗。
         */
        /*
         * ==================== 为什么必须写脚本文件，不能直接 su -c ====================
         *
         * 实测了三种写法，只有第三种能真正让 daemon 活下来：
         *
         * | 写法 | 结果 |
         * |---|---|
         * | `su -c "CLASSPATH=.. setsid app_process .. &"` | ✗ 进程立刻消失 |
         * | `su -c "sh -c '.. exec setsid app_process ..' &"` | ✗ 同样消失 |
         * | 写脚本 → `su -c "sh script.sh"` | ✓ ppid=1，稳定存活 |
         *
         * 根因：`su -c` 退出时会**清理它自己创建的子进程**（整个进程组）。
         * 直接后台化时，`su` 的 shell 一退出就把 app_process 带走了；
         * `setsid`/`nohup` 都拦不住，因为清理发生在更外层。
         *
         * 而脚本里 `cmd &` 之后立刻 `exit 0`，脚本本身先退出，
         * 此时 app_process 已被 init 收养（ppid=1），
         * 再没有人会去清理它。
         *
         * 所以这里把启动逻辑写成临时脚本再执行 —— 多一次文件写，
         * 但这是唯一实测可靠的路径。
         */
        val script = buildString {
            append("#!/system/bin/sh\n")
            append("CLASSPATH=").append(apk)
            /*
             * `setsid` 是这里最关键的一环。
             *
             * ## 实测：没有 setsid 必死
             *
             * 曾经用 `cmd & exit 0` 以为够了，结果 daemon 在几秒内消失。
             * 查到的原因是 **进程组连坐**：
             *
             * 启动它的 shell 属于某个进程组，而调用方（应用进程、
             * 或者自动化工具）在结束时会把 **pgid 相同的所有进程**
             * 一起 `kill -9`。daemon 继承了同一个 pgid，于是被连带杀掉。
             *
             * 日志上完全看不出异常 —— 进程只是安静地消失，
             * 没有任何错误输出，极难排查。
             *
             * ## setsid 之后
             *
             * 实测对比：
             *   pid=29182  ppid=1  pgid=29182   ← 独立进程组
             *   本 shell    pgid=29350          ← 与它无关
             *
             * 两者 pgid 不同，清理逻辑就碰不到它了。
             */
            /*
             * ==================== 参数顺序不能错 ====================
             *
             * app_process 的用法是：
             * ```
             * app_process [java-options] cmd-dir start-class-name [options]
             * ```
             * `--nice-name` 属于 **start-class-name 之后**的选项。
             *
             * ## 实测：放在前面会静默退出
             *
             * 写成 `app_process --nice-name=X /system/bin com.x.TouchDaemon`，
             * 会把 `/system/bin` 当成 java-option、类名解析失败：
             * ```
             * exit=1        ← 没有任何输出，一行日志都没有
             * ```
             * 排查时极难定位：看着像"进程起来了又消失"，
             * 实际是**根本没起来**。
             *
             * 正确写法（同一份代码，只调顺序）：
             * ```
             * app_process /system/bin com.x.TouchDaemon --nice-name=X
             * HBTouchDaemon: start uid=0
             * HBTouchDaemon: device=goodix_ts (/dev/input/event5) ...
             * HBTouchDaemon: socket listening @hyperboom.touch
             * ```
             */
            append(" setsid app_process /system/bin ").append(MAIN_CLASS)
            append(" --nice-name=").append(NICE_NAME)
            append(" >/dev/null 2>&1 &\n")
            /* 关键：立刻退出，让 app_process 被 init 收养。 */
            append("exit 0\n")
        }

        /*
         * ==================== 脚本由 root 写，不由调用方写 ====================
         *
         * ## 两个调用方，两条路都失败过
         *
         * `/data/local/tmp` 是 `drwxrwx--x shell shell`，实测：
         * ```
         * su 10372 -c 'echo x > /data/local/tmp/hb_probe.sh' → Permission denied   ← 应用 uid
         * su  1000 -c 'echo x > /data/local/tmp/hb_probe1000.sh' → Permission denied ← system_server
         * ```
         *
         * 也就是说：
         * - **应用进程**（BoomRunService）写不了 → daemon 从来没被拉起过；
         * - **system_server**（BoomModule 开机自启）同样写不了 →
         *   「重启手机也没拉起」。
         *
         * 之前只在日志里看到 `launch requested: false`，看不到原因，
         * 排查时完全走偏（会去怀疑 su 或 app_process）。
         *
         * ## 现在怎么做
         *
         * 不再由调用方落盘，而是把脚本内容交给 **root 的 shell**，
         * 用 heredoc 写进 `/data/local/tmp`（root 一定可写）。
         * 这样两个调用方走同一条路径，不依赖各自 uid 的写权限。
         *
         * `su -c` 退出会清理自己创建的进程组，所以脚本里仍然保留
         * `cmd & exit 0` 的写法，让 `app_process` 被 init 收养
         * （详见下面 [SETSID] 处的说明）。
         */
        val scriptPath = "/data/local/tmp/hb_launch.sh"

        return runCatching {
            /*
             * 用 `sh -c` 包一层：`su -c` 的参数里有空格和引号，
             * 直接由 ProcessBuilder 传给 su 在某些实现上会被截断。
             */
            /*
             * 用裸 `su` 而不是 `/system/bin/su`。
             *
             * 上游《完整.txt》里所有调用点都是 `ProcessBuilder("su", "-c", ...)`
             * （见 4.3 / 7 章与阶段 2 验证脚本），靠 PATH 解析。
             *
             * 本项目其余几处（RootShell、RootNodeClient、TouchMonitor）也都是裸 `su`，
             * 只有这里写了绝对路径 —— 换 root 方案（KernelSU ↔ Magisk）
             * 或不同 ROM 时该路径可能不存在，daemon 就起不来，
             * 连带"无后台长按"整个失效。
             */
            /*
             * 用 heredoc 把脚本交给 root 写：`cat > 路径 << 'EOF' ... EOF`。
             *
             * 引号包住 'EOF' 是必须的 —— 不加引号，shell 会展开脚本里的
             * `$` 等字符（这里暂时没有，但保持这个习惯更安全）。
             */
            val cmd = "cat > " + scriptPath + " << 'HBEOF'\n" + script + "HBEOF\n" +
                "chmod 755 " + scriptPath + "\n" +
                "sh " + scriptPath

            val pb = ProcessBuilder(com.hyperboom.core.RootShell.suPath(), "-c", cmd)
                .redirectErrorStream(true)
                .start()
            val out = pb.inputStream.bufferedReader().readText()
            val code = pb.waitFor()
            log("launch issued exit=" + code + " out=" + out.take(120))
            true
        }.getOrElse {
            log("launch failed: " + it.javaClass.simpleName + ": " + it.message)
            false
        }
    }

    /**
     * daemon 是否已经在跑。
     *
     * ## ⚠️ 不能用 `pidof <nice-name>`
     *
     * 原来用 `pidof hyperboom.touch`，实测**永远返回空**：
     *
     * ```
     * cmdline: app_process /system/bin com...TouchDaemon --nice-name=hyperboom.touch
     * comm:    main          ← --nice-name 在本机 Android 17 上根本没改 comm
     * pidof main → 4193 3872 1877 1850 1277   ← 一堆无关进程
     * ```
     *
     * 后果不只是"查不到"：`isRunning()` 恒为 false，
     * 每次服务启动都会**再拉起一个 daemon**，多个 daemon 抢同一个
     * 抽象 socket（`@hyperboom.touch`），只有一个能 listen 成功，
     * 其余在重试循环里空转，还会互相踢掉客户端连接。
     *
     * ## 现在按 cmdline 精确匹配
     *
     * 读 `/proc/<pid>/cmdline`（NUL 分隔），找同时包含
     * [MAIN_CLASS] 的进程 —— 这是唯一可靠的判据，
     * 不依赖 `--nice-name`、也不依赖 `ps` 的列名支持。
     */
    /**
     * 取当前在跑的 daemon 所用的 APK 路径（来自它的 cmdline）。
     *
     * cmdline 形如：
     * ```
     * app_process /system/bin com.hyperboom.capture.root.TouchDaemon --nice-name=...
     * ```
     * **CLASSPATH 不在 cmdline 里**（那是环境变量），
     * 所以改从 `/proc/<pid>/environ` 读。
     */
    private fun runningDaemonApk(): String? = runCatching {
        File("/proc").list()?.firstNotNullOfOrNull { name ->
            if (!name.all(Char::isDigit)) return@firstNotNullOfOrNull null
            val cmdline = runCatching {
                File("/proc/" + name + "/cmdline").readText()
            }.getOrNull() ?: return@firstNotNullOfOrNull null
            if (!cmdline.contains(MAIN_CLASS)) return@firstNotNullOfOrNull null
            val env = runCatching {
                File("/proc/" + name + "/environ").readBytes().toString(Charsets.UTF_8)
            }.getOrNull() ?: return@firstNotNullOfOrNull null
            env.split('\u0000').firstOrNull { it.startsWith("CLASSPATH=") }
                ?.removePrefix("CLASSPATH=")
        }
    }.getOrNull()

    /** 杀掉在跑的 daemon（只按 [MAIN_CLASS] 精确匹配）。 */
    private fun killDaemon() {
        runCatching {
            File("/proc").list()?.forEach { name ->
                if (!name.all(Char::isDigit)) return@forEach
                val cmdline = runCatching {
                    File("/proc/" + name + "/cmdline").readText()
                }.getOrNull() ?: return@forEach
                if (!cmdline.contains(MAIN_CLASS)) return@forEach
                runCatching {
                    /* 同一进程内不能 kill 自己，这里都是别的 pid，安全。 */
                    android.os.Process.sendSignal(name.toInt(), 9)
                    log("killed stale daemon pid=" + name)
                }
            }
            Thread.sleep(300)
        }
    }

    private fun isRunning(): Boolean = runCatching {
        val proc = File("/proc")
        proc.list()?.any { name ->
            if (!name.all(Char::isDigit)) return@any false
            val cmdline = runCatching {
                File("/proc/" + name + "/cmdline").readText()
            }.getOrNull() ?: return@any false
            cmdline.contains(MAIN_CLASS)
        } ?: false
    }.getOrDefault(false)

    /**
     * 找到本 APK 的路径。
     *
     * system_server 里没有应用 Context，拿不到 `PackageManager`，
     * 所以直接读 `pm path`。
     *
     * 输出形如：
     *   package:/data/app/~~xxx==/com.hyperboom-yyy==/base.apk
     */
    private fun apkPath(): String? = runCatching {
        val pb = ProcessBuilder("sh", "-c", "pm path " + SELF_PACKAGE)
            .redirectErrorStream(true)
            .start()
        val out = pb.inputStream.bufferedReader().readText()
        pb.waitFor()
        out.lineSequence()
            .firstOrNull { it.startsWith("package:") }
            ?.removePrefix("package:")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    /** 供日志使用（本对象独立，避免依赖 RootProcessKeepAliveHook）。 */
    private fun log(message: String) {
        RootProcessKeepAliveHook.logLine(TAG + ": " + message)
    }
}
