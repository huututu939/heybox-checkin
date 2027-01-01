package com.heybox.checkin.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AchievementStore
import com.heybox.checkin.data.AnnualSummary
import com.heybox.checkin.data.AnnualTier
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.buildAnnualReport
import com.heybox.checkin.data.buildCurrentAnnualReport
import com.heybox.checkin.ui.theme.AppRadius
import com.heybox.checkin.ui.theme.AppType
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.glass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId

/** 年度报告页（Native）：年度勋章 + 一年概览 + 平台 Top 3。 */
@Composable
internal fun AnnualReportScreen(
    accounts: List<AccountEntry>,
    dayStamp: Int,
    refreshTick: Int,
    year: Int,
    previewHistory: Map<Platform, List<RunRecord>>? = null,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val histories by rememberAccountHistories(accounts, dayStamp, refreshTick, previewHistory)
    val store = remember { AchievementStore(context) }
    val currentYear = remember { Instant.now().atZone(ZoneId.systemDefault()).year }
    var selectedYear by remember { mutableStateOf(year) }
    val archived by produceState(initialValue = store.annual(), histories) {
        value = withContext(Dispatchers.IO) { store.annual() }
    }
    val years = remember(archived, currentYear) {
        (archived.keys + currentYear).sortedDescending()
    }
    val summary by produceState<AnnualSummary?>(null, histories, accounts, selectedYear) {
        value = withContext(Dispatchers.Default) {
            if (selectedYear == currentYear) buildCurrentAnnualReport(accounts, histories)
            else archived[selectedYear] ?: buildAnnualReport(accounts, histories, selectedYear)
        }
    }
    androidx.activity.compose.BackHandler { onBack() }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        BackCircleButton(onBack = onBack)
        Spacer(Modifier.height(12.dp))
        Text(
            "年度报告",
            style = AppType.pageTitle,
            color = Ink.ink,
            modifier = Modifier.padding(start = 2.dp),
        )
        Spacer(Modifier.height(12.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .rightEdgeFade(Ink.canvas, 28.dp),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(end = 28.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                years.forEach { y ->
                    FilterChip(label = "$y", selected = y == selectedYear, onClick = { selectedYear = y })
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        val data = summary
        if (data == null) {
            Text("正在整理这一年…", style = AppType.note, color = Ink.ink2)
        } else {
            AnnualHero(data, ongoing = selectedYear == currentYear)
            Spacer(Modifier.height(12.dp))
            AnnualStats(data)
            Spacer(Modifier.height(12.dp))
            AnnualTopPlatforms(data)
            Spacer(Modifier.height(14.dp))
            val busy = remember { mutableStateOf(false) }
            val message = remember { mutableStateOf<String?>(null) }
            GlowButton(
                text = if (busy.value) "正在生成…" else "分享年度长图",
                onClick = {
                    busy.value = true
                    message.value = null
                    if (AchievementPoster.shareAnnual(context, data)) {
                        message.value = "年度长图已生成"
                    } else {
                        message.value = "生成长图失败"
                    }
                    busy.value = false
                },
                enabled = !busy.value,
            )
            message.value?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, style = AppType.caption, color = Ink.ink2)
            }
        }
        Spacer(Modifier.height(30.dp))
    }
}

@Composable
private fun AnnualHero(summary: AnnualSummary, ongoing: Boolean) {
    val motion = rememberMotionScale()
    val density = LocalDensity.current
    val daysInYear = remember(summary.year) { java.time.Year.of(summary.year).length() }
    // 切换年份时重置勋章翻面状态：不然新年份一上来就直接显示背面
    var flipped by remember(summary.year) { mutableStateOf(false) }
    val angle by animateFloatAsState(
        targetValue = if (flipped) 180f else 0f,
        animationSpec = MotionToken.Bounce.spec(motion),
        label = "annualMedal",
    )
    val glint = remember(summary.year) { Animatable(0f) }
    LaunchedEffect(flipped, summary.year) {
        if (flipped) {
            glint.snapTo(0f)
            glint.animateTo(1f, tween(700))
        } else {
            glint.snapTo(0f)
        }
    }
    val gold = Ink.tint
    val glow = Ink.glow
    Column(
        Modifier
            .fillMaxWidth()
            .glass(AppRadius.Hero, raised = true)
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(112.dp)
                .graphicsLayer {
                    rotationY = angle
                    cameraDistance = 12f * density.density
                }
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        listOf(
                            glow.copy(alpha = 0.42f),
                            gold.copy(alpha = 0.08f),
                        ),
                    ),
                )
                .border(2.5.dp, gold, CircleShape)
                .clickable { flipped = !flipped }
                .semantics {
                    contentDescription = if (flipped) "年度勋章背面，点击翻回正面" else "年度勋章，点击翻面"
                },
            contentAlignment = Alignment.Center,
        ) {
            if (angle <= 90f) {
                Text(
                    "${summary.year}",
                    color = gold,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        when {
                            ongoing -> "进行中"
                            summary.tier == AnnualTier.NONE -> "未达铜章"
                            else -> summary.tier.label + "章"
                        },
                        color = gold,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "${summary.signedDays} DAYS",
                        color = Ink.ink2,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
            if (glint.value > 0f) {
                Canvas(Modifier.matchParentSize()) {
                    val x = size.width * (glint.value * 1.5f - 0.25f)
                    drawRect(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color.White.copy(alpha = 0.32f),
                                Color.Transparent,
                            ),
                            start = androidx.compose.ui.geometry.Offset(x - 100f, 0f),
                            end = androidx.compose.ui.geometry.Offset(x + 100f, size.height),
                        ),
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            "${summary.year} · 你的签到年报",
            style = AppType.statement,
            color = Ink.ink,
        )
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier
                .clip(RoundedCornerShape(percent = 50))
                .background(Ink.well)
                .padding(horizontal = 12.dp, vertical = 5.dp),
        ) {
            Text(
                "已签到 ${summary.signedDays} / $daysInYear 天",
                style = AppType.caption.copy(fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"),
                color = Ink.ink2,
            )
        }
        Text(
            "↻",
            color = Ink.ink2,
            fontSize = 15.sp,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
private fun AnnualStats(summary: AnnualSummary) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        AnnualStat("最长连签", "${summary.longestStreak}", "天", Modifier.weight(1f))
        AnnualStat("覆盖平台", "${summary.platforms}", "个", Modifier.weight(1f))
    }
    Spacer(Modifier.height(12.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        AnnualStat("有奖励的天数", "${summary.rewardDays}", "天", Modifier.weight(1f))
        AnnualStat(
            "年度等级",
            if (summary.tier == AnnualTier.NONE) "未定" else summary.tier.label,
            if (summary.tier == AnnualTier.NONE) "" else "章",
            Modifier.weight(1f),
        )
    }
}

@Composable
private fun AnnualStat(label: String, value: String, unit: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .glass(AppRadius.Tile, raised = true)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text(label, style = AppType.sectionLabel, color = Ink.ink2)
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = value,
                style = AppType.tileNumber,
                color = Ink.ink,
            )
            if (unit.isNotEmpty()) {
                Text(
                    unit,
                    style = AppType.tileUnit,
                    color = Ink.ink2,
                    modifier = Modifier.padding(start = 2.dp, bottom = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun AnnualTopPlatforms(summary: AnnualSummary) {
    if (summary.topPlatforms.isEmpty()) return
    Column(
        Modifier
            .fillMaxWidth()
            .glass(AppRadius.Panel, raised = true)
            .padding(horizontal = 18.dp, vertical = 14.dp),
    ) {
        Text("最常签到的平台", style = AppType.sectionLabel, color = Ink.ink2)
        Spacer(Modifier.height(8.dp))
        val maxDays = summary.topPlatforms.first().days.coerceAtLeast(1)
        summary.topPlatforms.forEachIndexed { index, item ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "0${index + 1}",
                    style = AppType.caption.copy(fontFeatureSettings = "tnum"),
                    color = Ink.ink2,
                    modifier = Modifier.width(22.dp),
                )
                Text(
                    item.platform.label,
                    style = AppType.rowSub.copy(fontWeight = FontWeight.Medium),
                    color = Ink.ink,
                    maxLines = 1,
                    modifier = Modifier.width(88.dp),
                )
                Box(
                    Modifier
                        .weight(1f)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Ink.well),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(item.days.toFloat() / maxDays)
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(Ink.tint),
                    )
                }
                Text(
                    "${item.days} 天",
                    style = AppType.rowValue,
                    color = Ink.ink2,
                    textAlign = TextAlign.End,
                    modifier = Modifier.width(56.dp),
                )
            }
        }
    }
}
