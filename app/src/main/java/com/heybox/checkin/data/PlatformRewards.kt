package com.heybox.checkin.data

/**
 * 每个平台 rewards 字典里哪些 key 是「今天新拿到的增量」。
 *
 * 与 `ui/RewardRows` 的字段表保持一致：余额（金币/碎银/积分余额）、连签天数、
 * 签到个数、角色数、容量总量这些不是收益，不能算进 achievements / 年度报告的「有奖励」。
 * 成就模块在 data 层，不能反向依赖 UI 的展示表，所以这份 key 清单放在这里。
 */
internal fun platformGainKeys(platform: Platform): Set<String> = when (platform) {
    Platform.HEYBOX -> setOf("exp", "coin", "battery")
    Platform.BILIBILI -> setOf("exp")
    Platform.TIEBA -> emptySet()
    Platform.NETEASE -> setOf("point", "yunbei", "vip_points")
    Platform.MIHOYO -> setOf("bbs_points")
    Platform.SKLAND -> emptySet()
    Platform.KURO -> emptySet()
    Platform.SONKWO -> setOf("beans")
    Platform.WEIBO -> emptySet()
    Platform.CLOUD189 -> setOf("bonus")
    Platform.SMZDM -> setOf("points_add")
    Platform.VIVO -> setOf("points")
    Platform.ZAIMANHUA -> setOf("points")
    Platform.QIDIAN -> emptySet()
    Platform.BAIDUPAN -> setOf("growth")
    Platform.WORKBUDDY -> setOf("credit", "growth", "energy")
    Platform.OPPO -> setOf("points")
    Platform.QUARK -> setOf("bonus")
    Platform.CUSTOM -> emptySet()
}
