package com.heybox.checkin.data

import android.content.Context
import android.os.Build

/**
 * 保活向导的数据层：系统能查的自动查，查不到的自启动/最近任务锁定让用户手动确认。
 *
 * 各家 ROM 的后台限制入口不是公开 API，这里只负责给出**当前机型**的路径，
 * 具体跳转仍由界面层尝试对应的系统页面，失败再退回应用详情。
 */
enum class RomFamily {
    XIAOMI,
    HUAWEI,
    OPPO,
    VIVO,
    SAMSUNG,
    MEIZU,
    OTHER,
}

data class RomGuide(
    val family: RomFamily,
    val label: String,
    val steps: List<String>,
)

enum class KeepAliveStatus {
    /** 系统状态已经满足，不用动。 */
    READY,

    /** 系统状态不满足，可以点进对应系统页面处理。 */
    TODO,

    /** 没有系统接口可查，需要用户按路径设置后手动确认。 */
    CONFIRM,
}

data class KeepAliveItem(
    val id: String,
    val title: String,
    val detail: String,
    val status: KeepAliveStatus,
    val manual: Boolean = false,
)

data class KeepAliveSnapshot(
    val guide: RomGuide,
    val items: List<KeepAliveItem>,
) {
    val pendingCount: Int get() = items.count { it.status != KeepAliveStatus.READY }
    val readyCount: Int get() = items.count { it.status == KeepAliveStatus.READY }
    val total: Int get() = items.size
}

fun romFamily(manufacturer: String, brand: String): RomFamily {
    val raw = "$manufacturer $brand".lowercase()
    return when {
        listOf("xiaomi", "redmi", "poco").any { it in raw } -> RomFamily.XIAOMI
        listOf("huawei", "honor").any { it in raw } -> RomFamily.HUAWEI
        listOf("oppo", "oneplus", "realme").any { it in raw } -> RomFamily.OPPO
        listOf("vivo", "iqoo").any { it in raw } -> RomFamily.VIVO
        "samsung" in raw -> RomFamily.SAMSUNG
        "meizu" in raw -> RomFamily.MEIZU
        else -> RomFamily.OTHER
    }
}

fun romGuide(manufacturer: String, brand: String): RomGuide {
    val family = romFamily(manufacturer, brand)
    val (label, steps) = when (family) {
        RomFamily.XIAOMI -> "小米 / Redmi" to listOf(
            "设置 → 应用设置 → 应用管理 → 盒签 → 自启动：打开",
            "设置 → 应用设置 → 应用管理 → 盒签 → 省电策略：改为「无限制」",
            "最近任务：长按盒签卡片 → 锁定",
        )
        RomFamily.HUAWEI -> "华为 / 荣耀" to listOf(
            "设置 → 应用和服务 → 应用启动管理 → 盒签：关闭「自动管理」",
            "打开自启动、关联启动、后台活动三项",
            "设置 → 电池 → 更多电池设置：打开「休眠时始终保持网络连接」",
        )
        RomFamily.OPPO -> "OPPO / 一加 / realme" to listOf(
            "设置 → 应用 → 应用管理 → 盒签 → 耗电管理：允许后台活动",
            "设置 → 电池 → 应用耗电管理 → 盒签：允许自启动、后台运行",
        )
        RomFamily.VIVO -> "vivo / iQOO" to listOf(
            "设置 → 应用与权限 → 权限管理 → 自启动：允许盒签",
            "设置 → 电池 → 后台耗电管理 → 盒签：允许后台高耗电",
        )
        RomFamily.SAMSUNG -> "三星" to listOf(
            "设置 → 电池 → 后台使用限制：把盒签加入「从不休眠的应用」",
            "设置 → 应用 → 盒签 → 电池：取消限制",
        )
        RomFamily.MEIZU -> "魅族" to listOf(
            "设置 → 应用管理 → 盒签 → 权限：允许自启动、后台运行",
            "设置 → 电池 → 省电模式：把盒签加入白名单",
        )
        RomFamily.OTHER -> "其他 Android" to listOf(
            "设置 → 应用 → 盒签 → 电池：设为「不限制」",
            "设置 → 应用 → 盒签 → 权限：允许自启动 / 后台运行",
            "最近任务：长按盒签卡片 → 锁定",
        )
    }
    return RomGuide(family, label, steps)
}

/** 当前机型的保活清单；默认参数方便单测直接传假机型。 */
fun keepAliveSnapshot(
    context: Context,
    store: SessionStore,
    manufacturer: String = Build.MANUFACTURER,
    brand: String = Build.BRAND,
): KeepAliveSnapshot {
    val notificationBlocked = PermissionState.notificationBlockedReason(context)
    val battery = PermissionState.batteryAllowed(context)
    val exact = PermissionState.exactAlarmAllowed(context)
    val restricted = PermissionState.backgroundRestricted(context)
    val autostart = store.startupConfirmed()
    val recentLock = store.keepAliveConfirmedAt(RECENT_TASK_ID) > 0L

    val items = listOf(
        KeepAliveItem(
            id = "notify",
            title = "通知权限",
            detail = notificationBlocked ?: "已允许",
            status = if (notificationBlocked == null) KeepAliveStatus.READY else KeepAliveStatus.TODO,
        ),
        KeepAliveItem(
            id = "battery",
            title = "忽略电池优化",
            detail = if (battery) "已忽略" else "未忽略，夜间容易被系统清理",
            status = if (battery) KeepAliveStatus.READY else KeepAliveStatus.TODO,
        ),
        KeepAliveItem(
            id = "alarm",
            title = "精确闹钟",
            detail = when {
                Build.VERSION.SDK_INT < Build.VERSION_CODES.S -> "系统版本无需该权限"
                exact -> "已允许"
                else -> "未允许，触发时间可能推迟"
            },
            status = if (exact) KeepAliveStatus.READY else KeepAliveStatus.TODO,
        ),
        KeepAliveItem(
            id = "background",
            title = "后台活动",
            detail = if (restricted) "系统限制了盒签的后台活动" else "未限制",
            status = if (restricted) KeepAliveStatus.TODO else KeepAliveStatus.READY,
        ),
        KeepAliveItem(
            id = "autostart",
            title = "自启动 / 后台运行",
            detail = if (autostart) "已手动确认" else "按上面机型步骤设置后，在这里打开开关",
            status = if (autostart) KeepAliveStatus.READY else KeepAliveStatus.CONFIRM,
            manual = true,
        ),
        KeepAliveItem(
            id = RECENT_TASK_ID,
            title = "最近任务锁定",
            detail = if (recentLock) "已手动确认" else "最近任务里长按盒签卡片并锁定",
            status = if (recentLock) KeepAliveStatus.READY else KeepAliveStatus.CONFIRM,
            manual = true,
        ),
    )
    return KeepAliveSnapshot(romGuide(manufacturer, brand), items)
}

const val RECENT_TASK_ID = "recent_task"

/** 诊断用的一行摘要，不碰任何凭据。 */
fun keepAliveSummary(snapshot: KeepAliveSnapshot): String =
    "${snapshot.readyCount}/${snapshot.total} 项已就绪" +
        if (snapshot.pendingCount > 0) "，待处理 ${snapshot.pendingCount} 项" else ""
