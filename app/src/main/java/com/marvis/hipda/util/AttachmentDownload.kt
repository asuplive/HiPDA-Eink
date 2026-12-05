package com.marvis.hipda.util

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.marvis.hipda.net.HiHttp
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.Charset

/** Android 10 以下写公共下载目录需要存储权限；调用方据此去申请 */
class StoragePermissionException : IOException("没有存储权限，无法写入下载目录")

/** 附件落盘结果：uri 可直接喂给系统 Intent，where 是给用户看的目录说明 */
class AttachmentFile(
    val uri: Uri,
    val displayName: String,
    val where: String,
    val size: Long
)

/**
 * 帖子附件（zip / apk / pdf / txt / rar…）的下载与落盘。
 *
 * 三个必须点：
 * 1) 请求必须带登录 Cookie 与帖子页 Referer —— 站点对附件做了防盗链，缺 Referer 直接 403；
 *    Cookie 由 HiHttp 的 CookieJar 自动带，所以统一走 HiHttp.stream()。
 * 2) 必须流式写盘，不能整包读进内存 —— 附件动辄几十 MB，整包读会 OOM。
 * 3) 落点要「用户自己在文件管理器里找得到」：Android 10+ 走 MediaStore 公共 Downloads，
 *    更低版本走公共下载目录；随后用 FileProvider / MediaStore Uri 交给系统 Intent 打开。
 *
 * 不做断点续传（站点不一定支持 Range），只做「整包下载 + 失败自动重试一次」。
 */
object AttachmentDownload {

    /** 公共 Downloads 下的子目录名，便于用户按名字找到附件 */
    const val FOLDER = "HiPDA"

    /**
     * 下载附件并保存到本机。
     *
     * @param referer  帖子正文地址（防盗链校验必需）
     * @param fileName 期望的文件名（来自正文里的附件名）
     * @param onProgress 进度回调，单位百分比；-1 表示总长度未知（在后台线程回调）
     * @throws StoragePermissionException 低版本没有存储权限
     * @throws IOException 网络或落盘失败（内部已自动重试一次）
     */
    fun download(
        context: Context,
        url: String,
        referer: String?,
        fileName: String,
        onProgress: (Int) -> Unit = {}
    ): AttachmentFile {
        var last: IOException? = null
        for (attempt in 0..1) {
            if (attempt > 0) runCatching { Thread.sleep(400L) }
            try {
                return once(context, url, referer, fileName, onProgress)
            } catch (e: StoragePermissionException) {
                throw e
            } catch (e: IOException) {
                // 断线 / 读超时 / 写盘被中断：整包重来一次（半截文件已在 once() 里清掉）
                last = e
            }
        }
        throw last ?: IOException("下载失败")
    }

    private fun once(
        context: Context,
        url: String,
        referer: String?,
        fileName: String,
        onProgress: (Int) -> Unit
    ): AttachmentFile {
        val response = HiHttp.stream(url, referer)
        response.use { r ->
            when {
                r.code == 401 || r.code == 403 ->
                    throw IOException("站点拒绝了下载（" + r.code + "），可能是登录失效或需要过 Cloudflare 验证")
                r.code == 404 -> throw IOException("附件已不存在（404）")
                !r.isSuccessful -> throw IOException("服务器返回 " + r.code)
            }
            val type = (r.header("Content-Type") ?: "").lowercase()
            if (type.startsWith("text/html")) {
                // 登录页 / Cloudflare 挑战页 / 权限提示页都会以 HTML 返回，不能当成附件存下来
                throw IOException("下载到的不是附件（可能登录已失效或站点要求验证）")
            }
            val body = r.body ?: throw IOException("响应为空")
            val expect = body.contentLength()
            val name = resolveName(fileName, r)
            val input = body.byteStream()
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveToMediaStore(context, name, input, expect, onProgress)
            } else {
                saveToPublicDir(context, name, input, expect, onProgress)
            }
        }
    }

    // ────────────────────────────────────────────────────────────────
    // 落盘：Android 10+ 走 MediaStore，低版本走公共下载目录
    // ────────────────────────────────────────────────────────────────

    private fun saveToMediaStore(
        context: Context,
        name: String,
        input: InputStream,
        expect: Long,
        onProgress: (Int) -> Unit
    ): AttachmentFile {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mimeOf(name))
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER)
            // 写完才把 IS_PENDING 清掉，避免半截文件被别的应用看到
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values)
            ?: throw IOException("无法在下载目录创建文件")
        var done = false
        try {
            resolver.openOutputStream(uri)?.use { out ->
                copy(input, out, expect, onProgress)
            } ?: throw IOException("无法写入下载目录")
            resolver.update(
                uri,
                ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) },
                null,
                null
            )
            done = true
            return AttachmentFile(uri, name, "下载/" + FOLDER, expect.takeIf { it > 0 } ?: -1L)
        } finally {
            if (!done) runCatching { resolver.delete(uri, null, null) }
        }
    }

    private fun saveToPublicDir(
        context: Context,
        name: String,
        input: InputStream,
        expect: Long,
        onProgress: (Int) -> Unit
    ): AttachmentFile {
        if (Environment.getExternalStorageState() != Environment.MEDIA_MOUNTED) {
            throw IOException("外部存储不可用，无法保存附件")
        }
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            FOLDER
        )
        if (!dir.exists() && !dir.mkdirs()) throw StoragePermissionException()
        val file = uniqueFile(dir, name)
        try {
            FileOutputStream(file).use { out -> copy(input, out, expect, onProgress) }
        } catch (e: SecurityException) {
            runCatching { file.delete() }
            throw StoragePermissionException()
        } catch (e: Throwable) {
            // 半截文件不能留着，否则用户点开会是个坏包
            runCatching { file.delete() }
            throw e
        }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        return AttachmentFile(uri, file.name, "下载/" + FOLDER, file.length())
    }

    /** 同名文件不覆盖：xxx.zip 已存在就落到 xxx(1).zip */
    private fun uniqueFile(dir: File, name: String): File {
        var file = File(dir, name)
        if (!file.exists()) return file
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (i < 200) {
            file = File(dir, base + "(" + i + ")" + ext)
            if (!file.exists()) return file
            i++
        }
        return File(dir, base + "-" + System.currentTimeMillis() + ext)
    }

    private fun copy(input: InputStream, output: OutputStream, total: Long, onProgress: (Int) -> Unit) {
        val buf = ByteArray(64 * 1024)
        var read = 0L
        var lastPct = -2
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            output.write(buf, 0, n)
            read += n
            val pct = if (total > 0) ((read * 100) / total).toInt().coerceIn(0, 100) else -1
            if (pct != lastPct) {
                lastPct = pct
                runCatching { onProgress(pct) }
            }
        }
        output.flush()
        if (total > 0 && read < total) {
            throw IOException("下载中断，只收到 " + read + " / " + total + " 字节")
        }
    }

    // ────────────────────────────────────────────────────────────────
    // 文件名与 MIME：站点给的显示名不一定带扩展名，需要兜底补齐
    // ────────────────────────────────────────────────────────────────

    private fun resolveName(fileName: String, r: okhttp3.Response): String {
        var name = safeName(fileName)
        val cdName = contentDispositionName(r.header("Content-Disposition"))
        if (name.isBlank()) name = safeName(cdName)
        if (name.isBlank()) {
            val tail = r.request.url.encodedPath.substringAfterLast('/')
            name = safeName(runCatching { java.net.URLDecoder.decode(tail, "UTF-8") }.getOrDefault(tail))
        }
        if (name.isBlank() || name.equals("attachment.php", ignoreCase = true)) name = "附件"
        if (!name.contains('.')) {
            val ext = extensionOf(cdName)
            if (ext != null && ext.isNotBlank()) name = name + "." + ext
        }
        return name
    }

    /** 去掉路径分隔符等非法字符，并限制长度（保留扩展名） */
    private fun safeName(raw: String): String {
        var s = raw.replace('\u00a0', ' ').trim()
        s = s.replace(Regex("[\\\\/:*?\"<>|\\r\\n\\t]"), "_").trim().trimEnd('.')
        if (s.length > 96) {
            val dot = s.lastIndexOf('.')
            s = if (dot > 0 && s.length - dot <= 12) {
                s.substring(0, 96 - (s.length - dot)) + s.substring(dot)
            } else {
                s.substring(0, 96)
            }
        }
        return s
    }

    private fun extensionOf(name: String): String? {
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.length - 1) return null
        val ext = name.substring(dot + 1).trim().lowercase()
        if (ext.isEmpty() || ext.length > 10 || !ext.all { it.isLetterOrDigit() }) return null
        return ext
    }

    /**
     * Content-Disposition 里的文件名。
     * 站点是 GBK，OkHttp 把头按 ISO-8859-1 解出来是乱码，这里按原始字节还原一次 GB18030。
     */
    private fun contentDispositionName(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val star = Regex("filename\\*\\s*=\\s*([^';]+)'[^']*'([^;]+)", RegexOption.IGNORE_CASE).find(raw)
        if (star != null) {
            val enc = star.groupValues[1].trim().ifBlank { "UTF-8" }
            val v = star.groupValues[2].trim()
            val decoded = runCatching { java.net.URLDecoder.decode(v, enc) }.getOrNull()
            if (!decoded.isNullOrBlank()) return decoded
        }
        val plain = Regex("filename\\s*=\\s*\"?([^\";]+)\"?", RegexOption.IGNORE_CASE)
            .find(raw)?.groupValues?.get(1)?.trim() ?: return ""
        if (plain.all { it.code < 128 }) return plain
        val gb = runCatching {
            String(plain.toByteArray(Charsets.ISO_8859_1), Charset.forName("GB18030"))
        }.getOrDefault(plain)
        return gb
    }

    /** 扩展名 → MIME。先用系统表，再补几个系统表里缺的（zip/rar/apk 在部分机型上查不到） */
    fun mimeOf(name: String): String {
        val ext = extensionOf(name) ?: return "application/octet-stream"
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
        return when (ext) {
            "zip" -> "application/zip"
            "rar" -> "application/x-rar-compressed"
            "7z" -> "application/x-7z-compressed"
            "apk" -> "application/vnd.android.package-archive"
            "pdf" -> "application/pdf"
            "txt", "log", "md" -> "text/plain"
            "epub" -> "application/epub+zip"
            "doc" -> "application/msword"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "xls" -> "application/vnd.ms-excel"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "ppt" -> "application/vnd.ms-powerpoint"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            "mobi" -> "application/x-mobipocket-ebook"
            "azw3" -> "application/vnd.amazon.ebook"
            else -> "application/octet-stream"
        }
    }

    /** 给用户看的大小：站点没标就用落盘后的真实字节数 */
    fun humanSize(bytes: Long): String {
        if (bytes <= 0) return ""
        if (bytes < 1024) return bytes.toString() + " B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format("%.0f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format("%.1f MB", mb)
        return String.format("%.2f GB", mb / 1024.0)
    }

    /** 用系统 Intent 打开已下载的附件；返回 null 表示已打开，否则返回给用户看的失败原因 */
    fun open(context: Context, file: AttachmentFile): String? {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(file.uri, mimeOf(file.displayName))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            null
        } catch (e: Throwable) {
            "本机没有能打开该类型文件的应用，文件已保存到 " + file.where + "（" + file.displayName + "）"
        }
    }
}
