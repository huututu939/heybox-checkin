package com.heybox.checkin.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.heybox.checkin.data.MonthlyReport
import java.io.File

/**
 * 月报长图：1080px 宽的分享图。
 *
 * 只画平台汇总，不画账号名和凭据信息。用 Canvas 直接排版，避免依赖截图工具和
 * 设备分辨率；生成后写到 cacheDir/exports，再走系统分享。
 */
internal object MonthlyReportPoster {

    private const val WIDTH = 1080
    private const val PAD = 72

    private val canvasColor = Color.parseColor("#F6F6F4")
    private val ink = Color.parseColor("#111113")
    private val muted = Color.parseColor("#6E6E73")
    private val accent = Color.parseColor("#B4791F")
    private val success = Color.parseColor("#3F7D58")
    private val error = Color.parseColor("#C2452D")
    private val line = Color.parseColor("#DCDCD8")

    fun render(report: MonthlyReport): Bitmap {
        val platformRows = report.platforms.size.coerceAtLeast(1)
        val calendarRows = ((report.days.size + firstWeekdayOffset(report) + 6) / 7).coerceAtLeast(1)
        // 排版累计：PAD + 60 + 80 + 62 + 150 + 34 + 52 + 34 = PAD + 472，
        // 再加每行内容、页脚基线 56 与底边距；少算 10px 会把页脚裁到画布外。
        val height = PAD + 472 + calendarRows * 92 + platformRows * 92 + 56 + 48
        val bitmap = Bitmap.createBitmap(WIDTH, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(canvasColor)

        val titlePaint = textPaint(38f, ink, bold = true)
        val subPaint = textPaint(24f, muted)
        val bigPaint = textPaint(64f, ink, bold = true, mono = true)
        val labelPaint = textPaint(22f, muted)
        val sectionPaint = textPaint(22f, muted, bold = true)
        val rowTitlePaint = textPaint(27f, ink, bold = true)
        val rowSubPaint = textPaint(22f, muted)
        val footerPaint = textPaint(20f, muted)

        var y = PAD.toFloat()
        canvas.drawText("盒签 · 月报", PAD.toFloat(), y, labelPaint)
        y += 60f
        canvas.drawText("${report.year}年${report.month}月", PAD.toFloat(), y + 20f, titlePaint)
        y += 80f
        canvas.drawText("${report.accounts.size} 个账号 · 每天自动签到", PAD.toFloat(), y, subPaint)
        y += 62f

        val statTop = y
        drawStat(canvas, PAD.toFloat(), statTop, "完成率", "${report.rate}%", bigPaint, labelPaint)
        drawStat(canvas, PAD + 300f, statTop, "签到次数", "${report.completed}", bigPaint, labelPaint)
        val best = report.bestStreak
        drawStat(canvas, PAD + 600f, statTop, "最长连续", best?.let { "${it.second} 天" } ?: "—", bigPaint, labelPaint)
        y = statTop + 150f

        canvas.drawText("本月日历", PAD.toFloat(), y, sectionPaint)
        y += 34f
        drawCalendar(canvas, report, y)
        y += calendarRows * 92 + 52

        canvas.drawText("平台", PAD.toFloat(), y, sectionPaint)
        y += 34f
        if (report.platforms.isEmpty()) {
            canvas.drawText("这个月还没有记录", PAD.toFloat(), y + 36f, rowSubPaint)
            y += 92
        } else {
            report.platforms.forEach { platform ->
                drawPlatformRow(
                    canvas = canvas,
                    name = platform.platform.label,
                    done = platform.done + platform.skipped,
                    failed = platform.failed,
                    unpaid = platform.unpaid,
                    expected = platform.expected,
                    top = y,
                    titlePaint = rowTitlePaint,
                    subPaint = rowSubPaint,
                )
                y += 92f
            }
        }

        canvas.drawLine(PAD.toFloat(), y + 20f, (WIDTH - PAD).toFloat(), y + 20f, linePaint())
        canvas.drawText("盒签 · 每天自动签到", PAD.toFloat(), y + 56f, footerPaint)
        canvas.drawText("${report.year}-${report.month.toString().padStart(2, '0')}", (WIDTH - PAD - 150).toFloat(), y + 56f, footerPaint)
        return bitmap
    }

    /** 分享：写到 cacheDir/exports，再交给系统分享面板。 */
    fun share(context: Context, report: MonthlyReport): Boolean = runCatching {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "盒签月报-${report.year}${report.month.toString().padStart(2, '0')}.png")
        file.outputStream().use { out -> render(report).compress(Bitmap.CompressFormat.PNG, 100, out) }
        shareImage(context, file, "盒签月报", "分享月报长图")
        true
    }.getOrDefault(false)

    private fun drawStat(canvas: Canvas, x: Float, y: Float, label: String, value: String, valuePaint: Paint, labelPaint: Paint) {
        canvas.drawText(value, x, y + 54f, valuePaint)
        canvas.drawText(label, x, y + 90f, labelPaint)
    }

    private fun drawCalendar(canvas: Canvas, report: MonthlyReport, top: Float) {
        val gap = 12f
        val cell = (WIDTH - PAD * 2 - gap * 6) / 7f
        val headerPaint = textPaint(18f, muted)
        val dayPaint = textPaint(20f, ink, mono = true)
        val week = listOf("一", "二", "三", "四", "五", "六", "日")
        week.forEachIndexed { index, name ->
            canvas.drawText(name, PAD + index * (cell + gap) + cell / 2f - 9f, top, headerPaint)
        }
        val offset = firstWeekdayOffset(report)
        val cellTop = top + 22f
        report.days.forEachIndexed { index, day ->
            val col = (index + offset) % 7
            val row = (index + offset) / 7
            val left = PAD + col * (cell + gap)
            val topY = cellTop + row * (cell.toFloat().coerceAtMost(74f) + 12f)
            val rect = RectF(left, topY, left + cell, topY + cell.toFloat().coerceAtMost(74f))
            val fill = when {
                day.failed > 0 -> Color.argb(42, 168, 69, 43)
                day.done + day.skipped > 0 && day.missed == 0 -> Color.argb(38, 47, 125, 87)
                day.done + day.skipped > 0 -> Color.argb(32, 160, 90, 18)
                else -> Color.TRANSPARENT
            }
            if (fill != Color.TRANSPARENT) {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill }
                canvas.drawRoundRect(rect, 14f, 14f, paint)
            }
            val textColor = when {
                day.failed > 0 -> error
                day.done + day.skipped > 0 -> success
                else -> muted
            }
            canvas.drawText(day.day.toString(), left + cell / 2f - 8f, topY + cell.toFloat().coerceAtMost(74f) / 2f + 7f, textPaint(20f, textColor, mono = true))
        }
    }

    private fun drawPlatformRow(
        canvas: Canvas,
        name: String,
        done: Int,
        failed: Int,
        unpaid: Int,
        expected: Int,
        top: Float,
        titlePaint: Paint,
        subPaint: Paint,
    ) {
        val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#ECEAE5") }
        canvas.drawRoundRect(RectF(PAD.toFloat(), top, PAD + 56f, top + 56f), 16f, 16f, iconPaint)
        canvas.drawText(name.take(1), PAD + 16f, top + 37f, textPaint(24f, accent, bold = true))
        canvas.drawText(name, PAD + 78f, top + 27f, titlePaint)
        val detail = buildString {
            append("完成 ")
            append(done)
            append(" 天")
            if (failed > 0) append(" · 失败 $failed 次")
            if (unpaid > 0) append(" · 未到账 $unpaid 天")
        }
        canvas.drawText(detail, PAD + 78f, top + 55f, subPaint)
        val rate = if (expected == 0) "—" else "$done/$expected"
        canvas.drawText(
            rate,
            WIDTH - PAD - 110f,
            top + 38f,
            textPaint(24f, if (unpaid > 0) error else success, bold = true, mono = true),
        )
    }

    /** 1 号在「周一排第一」的日历里前面的空格数。 */
    private fun firstWeekdayOffset(report: MonthlyReport): Int =
        java.time.LocalDate.of(report.year, report.month, 1).dayOfWeek.value - 1

    private fun textPaint(size: Float, color: Int, bold: Boolean = false, mono: Boolean = false) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            this.color = color
            typeface = Typeface.create(
                if (mono) Typeface.MONOSPACE else Typeface.SANS_SERIF,
                if (bold) Typeface.BOLD else Typeface.NORMAL,
            )
        }

    private fun linePaint() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = line
        strokeWidth = 2f
    }
}
