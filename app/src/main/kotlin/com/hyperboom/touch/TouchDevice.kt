package com.hyperboom.touch

import com.hyperboom.core.BoomLog
import java.io.File

/**
 * 触摸设备发现。
 *
 * ## 关键坑：`B: ABS=...` 是**位掩码**，不是 ID 列表
 * `/proc/bus/input/devices` 里 `B: ABS=26d800000000003` 这种十六进制数每一位
 * 代表一个 ABS 能力码：第 0x35 位 = ABS_MT_POSITION_X，第 0x36 位 = ABS_MT_POSITION_Y。
 *
 * 早期版本误把它当字符串列表去 `contains("0035")`，结果：
 * - 永远查不到 0035/0036（这串里没有 "0035" 子串）；
 * - 又因为 `0000` 恰好出现在十六进制串里，被判成"有 ABS_X 无 ABS_Y"，
 *   于是真正的触摸屏 goodix_ts 反而被排除，报「触摸设备：未识别」。
 *
 * 正确的做法是解析成 Long 再逐位移位判断。
 *
 * ## 选定依据
 * 1. 有 ABS_MT_POSITION_X + ABS_MT_POSITION_Y（多点触摸）→ +60；
 * 2. `B: PROP` 的 bit1 = INPUT_PROP_DIRECT（直触屏）→ +30；
 * 3. 名字含 goodix/touch/ts… → +20。
 * 得分最高者胜出，本机结果为 `goodix_ts /dev/input/event5`（110 分）。
 */
object TouchDevice {

    data class Info(
        val path: String,
        val name: String,
        val absXMax: Int,
        val absYMax: Int,
        val direct: Boolean,
    ) {
        fun describe(): String = "$name ($path)  x0..$absXMax y0..$absYMax direct=$direct"
    }

    private val nameKeywords = listOf(
        "touch", "goodix", "fts_", "synaptics", "sec_touch", "tpd", "novatek",
        "ilitek", "focus", "himax", "chipone", "mi_touch", "cs40l26",
    )

    /** ABS 能力码 */
    private const val ABS_X = 0x00
    private const val ABS_Y = 0x01
    private const val ABS_MT_POSITION_X = 0x35
    private const val ABS_MT_POSITION_Y = 0x36

    /** INPUT_PROP_DIRECT = 0x02 */
    private const val PROP_DIRECT_BIT = 1

    fun detect(): Info? {
        val blocks = readBlocks()
        if (blocks.isEmpty()) {
            BoomLog.w("Touch", "/proc/bus/input/devices unreadable, try sysfs")
            return detectFromSysfs()
        }

        var best: Info? = null
        var bestScore = -1

        for (block in blocks) {
            val name = block["N"]?.removePrefix("Name=")?.trim('"') ?: continue
            val handlers = block["H"]?.removePrefix("Handlers=")?.trim() ?: continue
            val event = handlers.split(' ').firstOrNull { it.startsWith("event") } ?: continue
            val absMask = parseMask(block["ABS"].orEmpty())
            val propMask = parseMask(block["PROP"].orEmpty())

            val hasMtX = hasBit(absMask, ABS_MT_POSITION_X)
            val hasMtY = hasBit(absMask, ABS_MT_POSITION_Y)
            val hasX = hasBit(absMask, ABS_X)
            val hasY = hasBit(absMask, ABS_Y)
            val isCoordinate = (hasMtX && hasMtY) || (hasX && hasY)
            if (!isCoordinate) continue

            val direct = hasBit(propMask, PROP_DIRECT_BIT)
            val lower = name.lowercase()
            var score = 0
            if (hasMtX && hasMtY) score += 60
            if (direct) score += 30
            if (nameKeywords.any { lower.contains(it) }) score += 20
            // 没有多点能力、又不是直触屏的，大概率不是我们要的
            if (score == 0) continue

            BoomLog.d("Touch", "candidate $name ($event) score=$score direct=$direct")
            if (score > bestScore) {
                bestScore = score
                best = buildInfo("/dev/input/$event", name, direct)
            }
        }

        if (best != null) {
            BoomLog.i("Touch", "chosen ${best.describe()} score=$bestScore")
        } else {
            BoomLog.w("Touch", "no coordinate device matched")
        }
        return best
    }

    /**
     * `/proc` 里的 mask 形如 `26d800000000003` 或 `400040420 0 0 8000 ...`（多字）。
     * 只取第一个字即可覆盖 ABS 0x00–0x3f，触摸屏用到的码都在这个范围。
     */
    private fun parseMask(raw: String): Long {
        val first = raw.trim().split(' ').firstOrNull { it.isNotBlank() } ?: return 0L
        return runCatching { java.lang.Long.parseLong(first, 16) }.getOrDefault(0L)
    }

    private fun hasBit(mask: Long, bit: Int): Boolean {
        if (bit < 0 || bit > 63) return false
        return (mask shr bit) and 1L == 1L
    }

    private fun readBlocks(): List<Map<String, String>> {
        // 注意：/proc/bus/input/devices 是 root:root 0644，
        // 普通应用进程读不到（会 EACCES）。必须先直接读，失败再借 root 读。
        val text = readDevicesText() ?: return emptyList()
        return parseBlocks(text)
    }

    private fun readDevicesText(): String? {
        val file = File("/proc/bus/input/devices")
        val direct = runCatching { if (file.canRead()) file.readText() else null }.getOrNull()
        if (!direct.isNullOrBlank()) return direct

        // 应用进程无权限，走 root。
        val result = com.hyperboom.core.RootShell.exec("cat /proc/bus/input/devices", 5000)
        if (result.ok && result.output.isNotBlank()) return result.output
        BoomLog.w("Touch", "read devices failed: ${result.output.take(120)}")
        return null
    }

    private fun parseBlocks(text: String): List<Map<String, String>> {
        val blocks = mutableListOf<MutableMap<String, String>>()
        var current: MutableMap<String, String>? = null

        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) {
                current = null
                continue
            }
            if (current == null) {
                current = mutableMapOf()
                blocks += current
            }
            when {
                line.startsWith("N: ") -> current["N"] = line.removePrefix("N: ").trim()
                line.startsWith("H: ") -> current["H"] = line.removePrefix("H: ").trim()
                line.startsWith("B: ") -> {
                    val body = line.removePrefix("B: ").trim()
                    val key = body.substringBefore('=')
                    val value = if (body.contains('=')) body.substringAfter('=').trim() else ""
                    current[key] = value
                }
            }
        }
        return blocks
    }

    private fun detectFromSysfs(): Info? {
        val base = File("/sys/class/input")
        val events = base.list()?.filter { it.startsWith("event") }?.sorted() ?: return null
        for (event in events) {
            val name = runCatching { File(base, "$event/device/name").readText().trim() }.getOrNull()
                ?: continue
            val lower = name.lowercase()
            if (nameKeywords.none { lower.contains(it) }) continue
            BoomLog.i("Touch", "sysfs fallback picked $name $event")
            return buildInfo("/dev/input/$event", name, direct = true)
        }
        return null
    }

    private fun buildInfo(path: String, name: String, direct: Boolean): Info {
        val (maxX, maxY) = readAbsMax(path)
        return Info(path, name, maxX, maxY, direct)
    }

    /**
     * 用 `getevent -p` 取坐标上限。
     *
     * evdev 的 absinfo 只能靠 ioctl 读，应用层没权限，所以借 root 跑一次
     * getevent 把 max 抄下来。拿不到时退回屏幕尺寸（比例 1:1）。
     */
    private var cachedAbs: Map<String, Pair<Int, Int>> = emptyMap()

    private fun readAbsMax(path: String): Pair<Int, Int> {
        cachedAbs[path]?.let { return it }
        val out = com.hyperboom.core.RootShell.exec("getevent -p $path", 4000).output
        var xMax = 0
        var yMax = 0
        for (line in out.lineSequence()) {
            val trimmed = line.trim()
            // 形如 "0000  : value 0, min 0, max 127999, fuzz 0, ..."
            val code = trimmed.substringBefore(':').trim()
            if (code.length < 4 || code.any { it !in "0123456789abcdefABCDEF" }) continue
            val maxPart = trimmed.substringAfter("max ", "").substringBefore(',').trim()
            val max = maxPart.toIntOrNull() ?: continue
            when (code.lowercase()) {
                "0035" -> xMax = max
                "0036" -> yMax = max
                "0000" -> if (xMax == 0) xMax = max
                "0001" -> if (yMax == 0) yMax = max
            }
        }
        if (xMax <= 0 || yMax <= 0) {
            BoomLog.w("Touch", "abs max unknown for $path, fallback estimate")
            xMax = 1280
            yMax = 2772
        }
        val pair = xMax to yMax
        cachedAbs = cachedAbs + (path to pair)
        BoomLog.i("Touch", "abs max $path = $xMax x $yMax")
        return pair
    }

    /** 供诊断页直接展示原始块，出问题时不用连电脑。 */
    fun rawDump(): String {
        val blocks = readBlocks()
        if (blocks.isEmpty()) return "(无法读取 /proc/bus/input/devices)"
        return blocks.joinToString("\n\n") { block ->
            block.entries.joinToString("\n") { "${it.key}: ${it.value}" }
        }
    }
}
