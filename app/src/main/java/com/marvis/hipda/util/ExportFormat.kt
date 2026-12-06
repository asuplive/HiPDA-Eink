package com.marvis.hipda.util

import com.marvis.hipda.model.Block
import com.marvis.hipda.model.PostItem
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 导出正文的拼装规则（纯文本逻辑，不碰 Android 任何东西）。
 *
 * <p>单独拆出来的原因很实际：这部分要能被离线跑起来验证——抓一个真帖、把楼层喂进来、
 * 看输出有没有丢图片/附件/引用，比在模拟器上点一遍「导出」按钮可靠得多。
 * 落盘由 [ThreadExporter] 负责。</p>
 */
object ExportFormat {

    const val FMT_MD = 0
    const val FMT_TXT = 1

    fun formatName(format: Int): String = if (format == FMT_MD) "Markdown" else "TXT"

    fun extOf(format: Int): String = if (format == FMT_MD) "md" else "txt"

    fun stamp(at: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(at))

    /** 文件名用的紧凑时间戳：同一个帖子导多次不会互相覆盖，阅读器里也按时间排得开 */
    fun stampFile(at: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("yyyyMMdd-HHmm", Locale.CHINA).format(Date(at))

    fun blockLine(b: Block, md: Boolean): String = when (b) {
        is Block.Text -> b.text.trim()
        is Block.Quote -> {
            val body = b.text.trim()
            if (!md) {
                "【引用】" + body
            } else {
                body.lines().joinToString("\n") { if (it.isBlank()) ">" else "> " + it }
            }
        }
        is Block.Link -> if (md) "[" + b.text.trim() + "](" + b.url + ")" else b.text.trim() + " " + b.url
        is Block.Image -> if (md) "![图片](" + b.url + ")" else "[图片] " + b.url
        is Block.Attachment -> {
            val size = if (b.size.isBlank()) "" else " (" + b.size + ")"
            "[附件] " + b.name + size + " " + b.url
        }
    }

    fun markdown(title: String, url: String, posts: List<PostItem>, at: Long = System.currentTimeMillis()): String {
        val sb = StringBuilder()
        sb.append("# ").append(title.ifBlank { "HiPDA 帖子" }).append("\n\n")
        sb.append("- 来源：").append(url).append("\n")
        sb.append("- 导出：").append(stamp(at)).append(" · 共 ").append(posts.size).append(" 楼\n\n")
        sb.append("---\n\n")
        for (p in posts) {
            val who = if (p.author.isBlank()) "匿名" else p.author
            sb.append("## 第 ").append(p.floor).append(" 楼 · ").append(who)
            if (p.time.isNotBlank()) sb.append(" · ").append(p.time)
            sb.append("\n\n")
            for (b in p.blocks) {
                val line = blockLine(b, md = true)
                if (line.isNotBlank()) sb.append(line).append("\n\n")
            }
            if (p.signature.isNotBlank()) sb.append("*签名：").append(p.signature.trim()).append("*\n\n")
            sb.append("---\n\n")
        }
        return sb.toString()
    }

    fun text(title: String, url: String, posts: List<PostItem>, at: Long = System.currentTimeMillis()): String {
        val sb = StringBuilder()
        sb.append(title.ifBlank { "HiPDA 帖子" }).append("\n")
        sb.append("来源：").append(url).append("\n")
        sb.append("导出：").append(stamp(at)).append(" · 共 ").append(posts.size).append(" 楼\n")
        sb.append("========================================\n\n")
        for (p in posts) {
            val who = if (p.author.isBlank()) "匿名" else p.author
            sb.append("第 ").append(p.floor).append(" 楼　").append(who)
            if (p.time.isNotBlank()) sb.append("　").append(p.time)
            sb.append("\n")
            for (b in p.blocks) {
                val line = blockLine(b, md = false)
                if (line.isNotBlank()) sb.append(line).append("\n")
            }
            if (p.signature.isNotBlank()) sb.append("签名：").append(p.signature.trim()).append("\n")
            sb.append("\n----------------------------------------\n\n")
        }
        return sb.toString()
    }

    /** 文件名里不能出现路径分隔符等字符，过长也截断 */
    fun safeName(raw: String): String {
        val cleaned = raw.replace(Regex("[\\\\/:*?\"<>|\\r\\n\\t]"), " ").trim()
        val base = if (cleaned.isEmpty()) "帖子" else cleaned
        return if (base.length > 60) base.take(60) else base
    }

    fun fileName(title: String, tid: String, format: Int, at: Long = System.currentTimeMillis()): String =
        safeName(title.ifBlank { "帖子" }) + "_" + tid + "_" + stampFile(at) + "." + extOf(format)
}
