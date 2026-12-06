package com.marvis.hipda.util

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import com.marvis.hipda.model.PostItem
import com.marvis.hipda.net.HiApi
import com.marvis.hipda.net.HiUrls
import java.io.File
import java.util.concurrent.Executors

/**
 * 整帖导出：把一个帖子的所有楼层抓齐，拼成 TXT / Markdown 存进手机「下载/HiPDA」。
 *
 * <p>墨水屏用户的实际用法是「导出来丢进阅读器慢慢看」，所以导出必须是整帖而不是当前页：
 * 这里按最后一页循环抓取，逐楼去重（翻页时站点偶尔会重复输出相邻楼层），
 * 再按楼层顺序拼正文。图片只留地址 / 图注，不内嵌二进制，保证文件小、打开快。</p>
 *
 * <p>正文拼装规则在 [ExportFormat] 里（纯文本逻辑，可离线验证）；这里只负责抓取和落盘。
 * 导出跑在独立单线程上，进度经 [onProgress] 抛回主线程，页面显示「导出中 3/12 页」，
 * 避免长帖导出时界面像卡死。</p>
 */
object ThreadExporter {

    const val FMT_MD = ExportFormat.FMT_MD
    const val FMT_TXT = ExportFormat.FMT_TXT

    private const val FOLDER = "HiPDA"
    private const val MAX_PAGES = 200

    private val pool = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    var running = false
        private set

    /** 用户点了「取消导出」：下一页开始前就退出循环，不写半截文件 */
    @Volatile
    private var cancelled = false

    fun cancel() {
        if (running) cancelled = true
    }

    fun formatName(format: Int): String = ExportFormat.formatName(format)

    fun extOf(format: Int): String = ExportFormat.extOf(format)

    /**
     * 开始导出。
     *
     * @param tid     帖子 id
     * @param title   帖子标题（用于文件名与正文开头）
     * @param format  [FMT_MD] 或 [FMT_TXT]
     * @param onProgress 进度回调（主线程）：已抓页数 / 总页数
     * @param onDone  结束回调（主线程）：成功与否 + 说明（成功后说明里带保存路径）
     */
    fun start(
        app: Context,
        tid: String,
        title: String,
        format: Int,
        onProgress: (done: Int, total: Int) -> Unit,
        onDone: (ok: Boolean, message: String) -> Unit
    ) {
        if (running) {
            onDone(false, "已经有一个导出在跑了，等它结束再说。")
            return
        }
        if (tid.isBlank()) {
            onDone(false, "没有帖子 id，导不了。")
            return
        }
        running = true
        cancelled = false
        val ctx = app.applicationContext
        pool.execute {
            var ok = false
            var msg = ""
            try {
                val posts = LinkedHashMap<String, PostItem>()
                var lastPage = 1
                var page = 1
                var failedPages = 0
                val at = System.currentTimeMillis()
                while (page <= lastPage && page <= MAX_PAGES) {
                    if (cancelled) break
                    val url = HiUrls.threadDetail(tid, page)
                    // 移动网络下抓整帖很容易偶发失败：每页最多试 2 次，
                    // 第二次才失败记进 failedPages，避免因为一次抖动整篇导出缺页
                    var parsed: com.marvis.hipda.model.PostPage? = null
                    var attempt = 0
                    while (attempt < 2 && parsed == null && !cancelled) {
                        if (attempt > 0) runCatching { Thread.sleep(400L) }
                        attempt++
                        val html = runCatching { com.marvis.hipda.net.HiHttp.get(url, HiUrls.baseUrl, quiet = true) }
                            .getOrNull()
                        parsed = if (html == null || html.code != 200 || html.body.isBlank()) {
                            null
                        } else {
                            runCatching { HiApi.threadDetailFromHtml(html.body, url, tid, "", "") }.getOrNull()
                        }
                        if (parsed != null && parsed.posts.isEmpty()) parsed = null
                    }
                    if (parsed == null) {
                        failedPages++
                        if (page == 1) break
                    } else {
                        lastPage = parsed.lastPage.coerceAtLeast(1)
                        for (p in parsed.posts) {
                            val key = p.postId.ifBlank { p.floor.toString() }
                            if (!posts.containsKey(key)) posts[key] = p
                        }
                    }
                    val shown = page
                    val total = lastPage.coerceAtLeast(1)
                    main.post { onProgress(shown, total) }
                    if (page >= lastPage) break
                    page++
                    // 页与页之间留一点间隔：整帖几十页连发容易触发站点的频率限制
                    runCatching { Thread.sleep(120L) }
                }
                if (cancelled) {
                    msg = "已取消导出，没有生成文件。"
                } else if (posts.isEmpty()) {
                    msg = "没抓到正文，可能是登录状态或网络问题，稍后再试。"
                } else {
                    val ordered = posts.values.sortedBy { it.floor }
                    val source = HiUrls.threadDetail(tid, 1)
                    val text = if (format == FMT_MD) {
                        ExportFormat.markdown(title, source, ordered, at)
                    } else {
                        ExportFormat.text(title, source, ordered, at)
                    }
                    val name = ExportFormat.fileName(title, tid, format, at)
                    val saved = save(ctx, name, text, format)
                    ok = saved != null
                    msg = if (saved != null) {
                        "已导出 " + ordered.size + " 楼 · " + lastPage + " 页 → " + saved +
                            (if (failedPages > 0) "（" + failedPages + " 页没抓到，已跳过）" else "")
                    } else {
                        "文件写入失败，可能是存储空间不足或没有下载目录权限。"
                    }
                }
            } catch (t: Throwable) {
                msg = "导出中断：" + (t.message ?: t.javaClass.simpleName)
            }
            running = false
            val finalOk = ok
            val finalMsg = msg
            main.post { onDone(finalOk, finalMsg) }
        }
    }

    // ── 落盘 ────────────────────────────────────────────────────

    private fun mimeOf(format: Int): String =
        if (format == FMT_MD) "text/markdown" else "text/plain"

    /** 返回给人看的保存位置；失败返回 null */
    private fun save(ctx: Context, name: String, text: String, format: Int): String? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveToMediaStore(ctx, name, text, format)
        } else {
            saveToPublicDir(name, text) ?: saveToAppDir(ctx, name, text)
        }
    } catch (t: Throwable) {
        null
    }

    private fun saveToMediaStore(ctx: Context, name: String, text: String, format: Int): String? {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeOf(format))
            put(
                MediaStore.MediaColumns.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER
            )
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val uri: Uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: return null
        var ok = false
        try {
            resolver.openOutputStream(uri, "w")?.use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                ok = true
            }
        } finally {
            if (!ok) runCatching { resolver.delete(uri, null, null) }
        }
        if (!ok) return null
        val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        runCatching { resolver.update(uri, done, null, null) }
        return "下载/" + FOLDER + "/" + name
    }

    private fun saveToPublicDir(name: String, text: String): String? {
        if (Environment.getExternalStorageState() != Environment.MEDIA_MOUNTED) return null
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            FOLDER
        )
        if (!dir.exists() && !dir.mkdirs()) return null
        val file = File(dir, name)
        file.writeText(text, Charsets.UTF_8)
        return file.absolutePath
    }

    /** 兜底：应用私有外部目录，用系统文件管理器能进 Android/data 时也能取出来 */
    private fun saveToAppDir(ctx: Context, name: String, text: String): String? {
        val dir = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "export")
        if (!dir.exists() && !dir.mkdirs()) return null
        val file = File(dir, name)
        file.writeText(text, Charsets.UTF_8)
        return file.absolutePath
    }
}
