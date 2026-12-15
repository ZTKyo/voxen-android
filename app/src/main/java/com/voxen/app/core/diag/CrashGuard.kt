package com.voxen.app.core.diag

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.util.Log
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.voxen.app.BuildConfig
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 零依赖全局崩溃捕获守卫：
 * 一旦发生未捕获异常，立即把完整堆栈写入私有文件并拉起独立 :crash 进程页面，
 * 彻底杜绝“闪退但看不到原因”的黑盒排查困境。
 */
object CrashGuard {
    private const val TAG = "VoxenCrashGuard"
    private const val CRASH_FILE = "last_crash.txt"
    const val EXTRA_TRACE = "voxen_crash_trace"

    @Volatile
    private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val appCtx = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            val trace = formatTrace(thread, throwable)
            Log.e(TAG, trace)
            runCatching {
                File(appCtx.filesDir, CRASH_FILE).writeText(trace, Charsets.UTF_8)
            }
            runCatching {
                val intent = Intent(appCtx, CrashReportActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TASK or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION,
                    )
                    putExtra(EXTRA_TRACE, trace)
                }
                appCtx.startActivity(intent)
            }
            runCatching { Thread.sleep(250L) }
            if (previous != null) {
                previous.uncaughtException(thread, throwable)
            } else {
                Process.killProcess(Process.myPid())
            }
        }
    }

    private fun formatTrace(thread: Thread, throwable: Throwable): String {
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date())
        return buildString {
            appendLine("Voxen ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) 异常诊断报告")
            appendLine("时间: $ts")
            appendLine("设备: ${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("线程: ${thread.name}")
            appendLine("---")
            append(sw.toString())
        }
    }
}

/**
 * 运行在独立 :crash 进程中的极简原生崩溃诊断页（不依赖 Compose、DataStore 或 sherpa-onnx），
 * 保证任何启动异常都能稳定展示并一键复制堆栈。
 */
class CrashReportActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val trace = intent.getStringExtra(CrashGuard.EXTRA_TRACE)
            ?: runCatching { File(filesDir, "last_crash.txt").readText(Charsets.UTF_8) }.getOrNull()
            ?: "未捕获到详细堆栈信息"

        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F7F7F8"))
            setPadding(pad, pad * 2, pad, pad)
        }

        val title = TextView(this).apply {
            text = "Voxen 遇到了异常（已自动拦截并保存日志）"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#141418"))
        }
        val sub = TextView(this).apply {
            text = "点击下方「一键复制崩溃日志」发给我即可秒级定位修复："
            textSize = 13.5f
            setTextColor(Color.parseColor("#5A5A66"))
            setPadding(0, pad / 2, 0, pad)
        }
        val copyBtn = Button(this).apply {
            text = "一键复制崩溃日志"
            setOnClickListener {
                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("VoxenCrash", trace))
                Toast.makeText(this@CrashReportActivity, "已复制崩溃日志", Toast.LENGTH_SHORT).show()
            }
        }
        val traceView = TextView(this).apply {
            text = trace
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#222228"))
            setTextIsSelectable(true)
            setPadding(0, pad, 0, pad)
        }
        val scroll = ScrollView(this).apply {
            addView(traceView)
        }

        root.addView(title)
        root.addView(sub)
        root.addView(copyBtn)
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }
}
