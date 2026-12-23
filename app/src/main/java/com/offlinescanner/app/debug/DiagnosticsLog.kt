package com.offlinescanner.app.debug

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

@Serializable
enum class DiagnosticLevel {
    INFO,
    WARN,
    ERROR,
    CRASH,
}

@Serializable
data class DiagnosticEntry(
    val id: String,
    val timestamp: Long,
    val level: DiagnosticLevel,
    val tag: String,
    val message: String,
    val stackTrace: String? = null,
)

/**
 * 轻量级本地诊断日志：
 * - 最多保留 [MAX_ENTRIES] 条，每条消息和堆栈有长度上限，避免无限增长。
 * - 每次写入都先写临时文件、fsync，再原子替换，崩溃时尽量保住已有日志。
 * - 全局未捕获异常会由 [installCrashHandler] 先落盘，再交还给系统原处理器。
 */
class DiagnosticsLog(private val file: File) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    private val _entries = MutableStateFlow<List<DiagnosticEntry>>(emptyList())
    val entries: StateFlow<List<DiagnosticEntry>> = _entries.asStateFlow()

    // 实时找边以约 6 帧/秒运行，若每帧写盘会拖慢相机。这里在内存中保留最近每次检测耗时，
    // 复制诊断报告时随报告输出；真正落盘的仍是有上限的事件日志。
    private val detectionSamplesMs = ArrayDeque<Long>()
    private var detectionTotal = 0L
    private var detectionFailures = 0L
    private var edgeDetectionSummary = "（尚无实时找边记录）"

    init {
        loadFromDisk()
    }

    @Synchronized
    fun info(tag: String, message: String) {
        append(DiagnosticLevel.INFO, tag, message, null)
    }

    @Synchronized
    fun warn(tag: String, message: String) {
        append(DiagnosticLevel.WARN, tag, message, null)
    }

    @Synchronized
    fun error(tag: String, message: String, throwable: Throwable? = null) {
        append(DiagnosticLevel.ERROR, tag, message, throwable?.toLogStack())
    }

    /** 记录一次实时找边检测耗时，不单独写盘；会出现在复制出的诊断报告中。 */
    @Synchronized
    fun recordDetectionSample(durationMs: Long, found: Boolean) {
        detectionTotal++
        if (!found) detectionFailures++
        if (detectionSamplesMs.size >= MAX_DETECTION_SAMPLES) {
            detectionSamplesMs.removeFirst()
        }
        detectionSamplesMs.addLast(durationMs.coerceAtLeast(0L))
    }

    /**
     * 更新最近一次相机会话的找边统计（策略命中次数、失败原因计数、最大轮廓面积占比）。
     * 每帧调用，仅保存在内存中，不逐帧写盘；复制诊断报告时一并输出。
     */
    @Synchronized
    fun updateEdgeDetectionSummary(summary: String) {
        edgeDetectionSummary = summary.take(MAX_DETECTION_SUMMARY_LENGTH)
    }

    @Synchronized
    fun clear() {
        _entries.value = emptyList()
        detectionSamplesMs.clear()
        detectionTotal = 0L
        detectionFailures = 0L
        edgeDetectionSummary = "（尚无实时找边记录）"
        persist(emptyList())
    }

    @Synchronized
    fun buildReport(environmentHeader: String): String {
        val now = System.currentTimeMillis()
        val snapshot = _entries.value
        return buildString {
            appendLine("离线扫描 · 诊断报告")
            appendLine("导出时间：${formatDateTime(now)}")
            appendLine(environmentHeader.trimEnd())
            appendLine()
            appendLine("---- 最近日志（最新在前，共 ${snapshot.size} 条）----")
            if (snapshot.isEmpty()) {
                appendLine("（暂无日志）")
            } else {
                snapshot.asReversed().forEachIndexed { index, entry ->
                    appendLine("#${index + 1} [${formatDateTime(entry.timestamp)}] [${entry.level}] [${entry.tag}]")
                    appendLine(entry.message)
                    entry.stackTrace?.takeIf { it.isNotBlank() }?.let { stack ->
                        appendLine(stack.trimEnd())
                    }
                    appendLine()
                }
            }
            appendLine("---- 实时找边检测耗时（最近 ${detectionSamplesMs.size} 次，毫秒，旧→新；累计 $detectionTotal 次，未找到 $detectionFailures 次）----")
            if (detectionSamplesMs.isEmpty()) {
                appendLine("（本次进程尚无实时找边检测记录）")
            } else {
                appendLine(detectionSamplesMs.joinToString(", "))
            }
            appendLine()
            appendLine("---- 实时找边策略/失败原因统计（最近一次相机会话）----")
            appendLine(edgeDetectionSummary)
        }
    }

    /** 必须在 Application.onCreate 中调用一次。 */
    fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                append(DiagnosticLevel.CRASH, "Crash", "线程 ${thread.name} 出现未捕获异常：${throwable.describeForMessage()}", throwable.toLogStack())
            } catch (_: Throwable) {
                // 崩溃处理本身绝不能再抛出异常，否则会丢失原始堆栈。
            }
            if (previous != null) {
                previous.uncaughtException(thread, throwable)
            } else {
                android.os.Process.killProcess(android.os.Process.myPid())
                kotlin.system.exitProcess(10)
            }
        }
    }

    @Synchronized
    private fun append(level: DiagnosticLevel, tag: String, message: String, stackTrace: String?) {
        val entry = DiagnosticEntry(
            id = UUID.randomUUID().toString(),
            timestamp = System.currentTimeMillis(),
            level = level,
            tag = tag.take(MAX_TAG_LENGTH),
            message = message.take(MAX_MESSAGE_LENGTH),
            stackTrace = stackTrace?.take(MAX_STACK_LENGTH),
        )
        val updated = (_entries.value + entry).takeLast(MAX_ENTRIES)
        _entries.value = updated
        persist(updated)
    }

    private fun loadFromDisk() {
        if (!file.isFile) return
        try {
            val text = file.readText()
            if (text.isBlank()) return
            _entries.value = json.decodeFromString<List<DiagnosticEntry>>(text).takeLast(MAX_ENTRIES)
        } catch (_: Throwable) {
            // 损坏的日志不阻塞应用启动：留一份原始文件，页面从空日志开始。
            runCatching {
                val backup = File(file.parentFile, "diagnostics.corrupt.${System.currentTimeMillis()}.json")
                file.renameTo(backup)
            }
            _entries.value = emptyList()
        }
    }

    private fun persist(entries: List<DiagnosticEntry>) {
        try {
            val parent = file.parentFile
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                throw IOException("无法创建诊断日志目录")
            }
            val temp = File(file.parentFile, file.name + ".tmp")
            val bytes = json.encodeToString(entries).toByteArray(Charsets.UTF_8)
            FileOutputStream(temp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            moveAtomically(temp, file)
        } catch (_: Throwable) {
            // 诊断日志写入失败不能影响主流程。
        }
    }

    private fun moveAtomically(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    companion object {
        const val MAX_ENTRIES = 200
        const val MAX_DETECTION_SAMPLES = 40
        private const val MAX_DETECTION_SUMMARY_LENGTH = 1200
        private const val MAX_TAG_LENGTH = 40
        private const val MAX_MESSAGE_LENGTH = 4_000
        private const val MAX_STACK_LENGTH = 20_000

        private val DATE_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")

        fun formatDateTime(timestamp: Long): String =
            DATE_TIME_FORMATTER.format(Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()))
    }
}

private fun Throwable.describeForMessage(): String =
    "${this.javaClass.name}: ${message ?: "(无消息)"}"

private fun Throwable.toLogStack(): String =
    stackTraceToString().take(20_000)
