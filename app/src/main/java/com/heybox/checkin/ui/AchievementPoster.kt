package com.heybox.checkin.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.heybox.checkin.data.AchievementState
import com.heybox.checkin.data.AnnualSummary
import java.io.File

/** 成就/年度报告长图，1080px 宽，风格与月报长图一致。 */
internal object AchievementPoster {

    private const val WIDTH = 1080
    private const val PAD = 72

    private val canvasColor = Color.parseColor("#F6F6F4")
    private val ink = Color.parseColor("#111113")
    private val muted = Color.parseColor("#6E6E73")
    private val accent = Color.parseColor("#B4791F")
    private val success = Color.parseColor("#3F7D58")
    private val line = Color.parseColor("#DCDCD8")
    private val gold = Color.parseColor("#B4791F")

    fun shareAnnual(context: Context, summary: AnnualSummary): Boolean = runCatching {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "盒签年度-${summary.year}.png")
        file.outputStream().use { out -> renderAnnual(summary).compress(Bitmap.CompressFormat.PNG, 100, out) }
        shareImage(context, file, "盒签年度报告", "分享年度长图")
        true
    }.getOrDefault(false)

    fun share(context: Context, states: List<AchievementState>): Boolean = runCatching {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "盒签成就.png")
        file.outputStream().use { out -> renderAchievements(states).compress(Bitmap.CompressFormat.PNG, 100, out) }
        shareImage(context, file, "盒签成就", "分享成就长图")
        true
    }.getOrDefault(false)

    private fun renderAnnual(summary: AnnualSummary): Bitmap {
        val height = PAD + 80 + 150 + 220 + 80 + summary.topPlatforms.size * 64 + 150
        val bitmap = Bitmap.createBitmap(WIDTH, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(canvasColor)
        val label = paint(22f, muted, bold = true)
        val title = paint(44f, ink, bold = true)
        val big = paint(72f, ink, bold = true, mono = true)
        val sub = paint(24f, muted)
        val rowTitle = paint(26f, ink, bold = true)
        val rowSub = paint(21f, muted)
        var y = PAD.toFloat()
        canvas.drawText("盒签 · 年度报告", PAD.toFloat(), y, label)
        y += 72f
        canvas.drawText("${summary.year}", PAD.toFloat(), y, title)
        y += 54f
        canvas.drawText("有 ${summary.signedDays} 天在盒签签了到", PAD.toFloat(), y, sub)
        y += 52f
        drawStat(canvas, PAD.toFloat(), y, "最长连签", "${summary.longestStreak} 天", big, label)
        drawStat(canvas, PAD + 330f, y, "覆盖平台", "${summary.platforms} 个", big, label)
        drawStat(canvas, PAD + 660f, y, "有奖励", "${summary.rewardDays} 天", big, label)
        y += 180f
        val ongoing = summary.year == java.time.Year.now().value
        val tierText = when {
            ongoing -> "进行中"
            summary.tier == com.heybox.checkin.data.AnnualTier.NONE -> "未达铜章"
            else -> "${summary.tier.label}章"
        }
        val daysInYear = java.time.Year.of(summary.year).length()
        canvas.drawText("$tierText · ${summary.signedDays} / $daysInYear 天", PAD.toFloat(), y, title)
        y += 55f
        canvas.drawText("最常签到的平台", PAD.toFloat(), y, label)
        y += 40f
        summary.topPlatforms.forEachIndexed { index, item ->
            canvas.drawText("0${index + 1}", PAD.toFloat(), y + 24f, rowSub)
            canvas.drawText(item.platform.label, PAD + 52f, y + 24f, rowTitle)
            val barLeft = PAD + 260f
            canvas.drawRoundRect(RectF(barLeft, y + 8f, WIDTH - PAD - 120f, y + 20f), 6f, 6f, paintFill(line))
            val fraction = item.days.toFloat() / summary.topPlatforms.first().days.coerceAtLeast(1)
            canvas.drawRoundRect(
                RectF(barLeft, y + 8f, barLeft + (WIDTH - PAD - 120f - barLeft) * fraction, y + 20f),
                6f, 6f, paintFill(gold),
            )
            canvas.drawText("${item.days} 天", WIDTH - PAD - 90f, y + 24f, rowSub)
            y += 64f
        }
        canvas.drawLine(PAD.toFloat(), y + 12f, (WIDTH - PAD).toFloat(), y + 12f, paintStroke(line))
        canvas.drawText("盒签 · 每天自动签到", PAD.toFloat(), y + 54f, sub)
        return bitmap
    }

    private fun renderAchievements(states: List<AchievementState>): Bitmap {
        val unlocked = states.filter { it.unlocked }
        val columns = 4
        val rows = ((unlocked.size + columns - 1) / columns).coerceAtLeast(1)
        val height = PAD + 80 + 70 + rows * 150 + 130
        val bitmap = Bitmap.createBitmap(WIDTH, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(canvasColor)
        val label = paint(22f, muted, bold = true)
        val title = paint(44f, ink, bold = true)
        val sub = paint(24f, muted)
        val name = paint(20f, ink, bold = true)
        var y = PAD.toFloat()
        canvas.drawText("盒签 · 成就", PAD.toFloat(), y, label)
        y += 70f
        canvas.drawText("我的勋章墙", PAD.toFloat(), y, title)
        y += 50f
        canvas.drawText("已收集 ${unlocked.size} / ${states.size} 张勋章卡", PAD.toFloat(), y, sub)
        y += 58f
        val gap = 18f
        val cell = (WIDTH - PAD * 2 - gap * (columns - 1)) / columns
        unlocked.forEachIndexed { index, state ->
            val col = index % columns
            val row = index / columns
            val left = PAD + col * (cell + gap)
            val top = y + row * 150f
            val tint = posterTint(state)
            canvas.drawCircle(left + cell / 2f, top + 48f, 42f, paintFill(alpha(tint, 0.13f)))
            canvas.drawCircle(left + cell / 2f, top + 48f, 42f, paintStroke(tint, 2f))
            canvas.drawText(
                state.def.title.take(2),
                left + cell / 2f,
                top + 54f,
                paint(17f, tint, bold = true).apply { textAlign = Paint.Align.CENTER },
            )
            canvas.drawText(
                state.def.title,
                left + cell / 2f,
                top + 112f,
                name.apply { textAlign = Paint.Align.CENTER },
            )
        }
        canvas.drawText("盒签 · 每天自动签到", PAD.toFloat(), height - 45f, sub)
        return bitmap
    }

    private fun posterTint(state: AchievementState): Int = when (state.def.group) {
        com.heybox.checkin.data.AchievementGroup.PERSIST -> accent
        com.heybox.checkin.data.AchievementGroup.PERFECT -> success
        com.heybox.checkin.data.AchievementGroup.EXPLORE -> Color.parseColor("#3F6E9E")
        com.heybox.checkin.data.AchievementGroup.HARVEST -> Color.parseColor("#8A5A2B")
        com.heybox.checkin.data.AchievementGroup.FUN -> Color.parseColor("#A8505E")
        com.heybox.checkin.data.AchievementGroup.SECRET -> Color.parseColor("#6B5A8E")
    }

    private fun drawStat(canvas: Canvas, x: Float, y: Float, label: String, value: String, valuePaint: Paint, labelPaint: Paint) {
        canvas.drawText(value, x, y + 54f, valuePaint)
        canvas.drawText(label, x, y + 92f, labelPaint)
    }

    private fun paint(size: Float, color: Int, bold: Boolean = false, mono: Boolean = false): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        this.color = color
        typeface = when {
            mono -> Typeface.MONOSPACE
            bold -> Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            else -> Typeface.DEFAULT
        }
    }

    private fun paintFill(color: Int): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        this.color = color
    }

    private fun paintStroke(color: Int, width: Float = 1.5f): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        this.color = color
        strokeWidth = width
    }

    private fun alpha(color: Int, factor: Float): Int = Color.argb(
        (Color.alpha(color) * factor).toInt(),
        Color.red(color),
        Color.green(color),
        Color.blue(color),
    )
}
