package com.daitday.subwayalarm.data

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

/**
 * 📜 진단 로그: 알람·추적·자동 추적·보정의 판단을 날짜별 파일로 쌓아요 (원인 분석용).
 *  - 저장 위치: 앱 폴더 files/logs/YYYY-MM-DD.log (14일 보관)
 *  - 관리자 화면에서 보기, '다운로드/지각노노 로그' 폴더로 내보내기, 공유(카톡 등)
 * 파일 쓰기는 백그라운드 한 줄씩이라 앱을 느리게 하지 않아요.
 */
object AppLog {
    private const val KEEP_DAYS = 14L
    private val io = Executors.newSingleThreadExecutor()
    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
    @Volatile private var dir: File? = null
    @Volatile private var crashHooked = false

    fun init(context: Context) {
        if (dir != null) return
        val d = File(context.applicationContext.filesDir, "logs").apply { mkdirs() }
        dir = d
        io.execute {
            val cutoff = LocalDate.now().minusDays(KEEP_DAYS)
            d.listFiles()?.forEach { f ->
                val day = runCatching { LocalDate.parse(f.nameWithoutExtension) }.getOrNull()
                if (day != null && day.isBefore(cutoff)) f.delete()
            }
        }
        hookCrashes(context.applicationContext)
    }

    fun folder(context: Context): File { init(context); return dir!! }

    /** 한 줄 기록. [tag] = 알람/추적/자동추적/보정/앱 등 */
    fun i(context: Context, tag: String, msg: String) {
        init(context)
        val d = dir ?: return
        val now = LocalDateTime.now()
        val line = "${now.format(timeFmt)} [$tag] $msg\n"
        io.execute { runCatching { File(d, "${now.toLocalDate()}.log").appendText(line) } }
    }

    fun files(context: Context): List<File> =
        folder(context).listFiles()?.filter { it.extension == "log" }?.sortedByDescending { it.name }.orEmpty()

    /** 최근 [lines]줄 (오늘 → 어제 순으로 모자라면 이어 붙임) */
    fun tail(context: Context, lines: Int = 200): List<String> {
        val out = ArrayDeque<String>()
        for (f in files(context)) {
            val l = runCatching { f.readLines() }.getOrDefault(emptyList())
            for (s in l.asReversed()) {
                out.addFirst(if (f.nameWithoutExtension == LocalDate.now().toString()) s else "${f.nameWithoutExtension.drop(5)} $s")
                if (out.size >= lines) return out.toList()
            }
        }
        return out.toList()
    }

    /** 전체 로그를 한 파일로 묶음 (공유용) */
    fun bundle(context: Context): File {
        val out = File(context.cacheDir, "jigaknono-logs.txt")
        out.writeText(
            "지각노노 진단 로그 · ${LocalDateTime.now().withNano(0)} · 앱 ${appVersion(context)} · Android ${Build.VERSION.RELEASE} · ${Build.MANUFACTURER} ${Build.MODEL}\n\n",
        )
        files(context).sortedBy { it.name }.forEach { f -> out.appendText("===== ${f.name} =====\n"); out.appendText(f.readText()) }
        return out
    }

    /** '다운로드/지각노노 로그' 폴더에 날짜별 파일로 복사. @return 복사한 파일 수 (실패 시 -1) */
    fun exportToDownloads(context: Context): Int {
        val list = files(context)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val r = context.contentResolver
                val rel = Environment.DIRECTORY_DOWNLOADS + "/지각노노 로그"
                list.forEach { f ->
                    // 같은 이름이 있으면 지우고 다시 (오늘 파일은 계속 늘어나니까)
                    r.delete(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} = ?",
                        arrayOf("$rel%", f.name),
                    )
                    val uri = r.insert(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        ContentValues().apply {
                            put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
                            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                            put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
                        },
                    ) ?: return -1
                    r.openOutputStream(uri)?.use { it.write(f.readBytes()) }
                }
                list.size
            } else -1
        } catch (_: Exception) { -1 }
    }

    private fun appVersion(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"

    /** 앱이 죽으면 그 이유를 로그에 남김 (바로 써야 해서 동기 기록) */
    private fun hookCrashes(context: Context) {
        if (crashHooked) return
        crashHooked = true
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val now = LocalDateTime.now()
                File(dir, "${now.toLocalDate()}.log").appendText(
                    "${now.format(timeFmt)} [💥앱 종료] ${t.name}: ${e.stackTraceToString().take(4000)}\n",
                )
            }
            prev?.uncaughtException(t, e)
        }
    }
}
