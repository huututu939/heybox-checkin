# 盒签

多平台每日自动签到 · Android 原生 · 协议层直调官方接口

![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)
![Release](https://img.shields.io/github/v/release/huututu939/heybox-checkin?label=release)
![CI](https://github.com/huututu939/heybox-checkin/actions/workflows/android.yml/badge.svg)
![License](https://img.shields.io/badge/license-MIT-yellow)

每天在你设定的时段里随机挑一个时刻，把已添加平台的签到一次跑完。跑完给你一条通知，平时不用打开 App。

不跑 Docker、不用无障碍点击、没有中转服务器，登录凭据只加密存在这台手机上。

**iOS 版**：另有社区维护的原生 SwiftUI 移植 [heybox-ios](https://github.com/dzt4y8b8mm-rgb/heybox-ios)，协议与签到流程同源；该仓库只提供未签名 IPA，需自行签名或用侧载工具安装。

> **非官方工具**：与各平台官方无关联或授权，仅供个人学习自用。请勿用于代签、售卖等商业行为；账号风险与平台协议请自行评估。完整条款见 [使用声明与免责声明](docs/disclaimer.md)。

## 支持的平台

| 平台 | 登录方式 | 每天做这些 |
| :--- | :--- | :--- |
| 小黑盒 | 手机号 + 验证码 | 签到、分享帖子、游戏、评价（默认全关） |
| B 站 | 扫码或手机号 | 观看经验、漫画、大会员权益、分享视频（默认关） |
| 贴吧 | 手机号 + 验证码 | 关注的吧逐个签到 |
| 网易云音乐 | 扫码或手机号 | 成长值 +2、云贝中心再领一次云贝；黑胶乐签（默认关） |
| 米游社 | 米哈游通行证网页登录 | 原神、崩坏：星穹铁道、绝区零、崩坏3、星布谷地 每日签到；可选社区打卡（酒馆） |
| 森空岛 | 扫码或网页登录 | 明日方舟、终末地 每日签到 |
| 库街区 | 网页登录（手机号 + 短信验证码备用） | 鸣潮、战双帕弥什 每日签到 |
| 杉果 | 网页登录 | 任务中心每日签到得果豆 |
| 微博 | 网页登录 | 关注超话逐个签到 |
| 天翼云盘 | 扫码 | 每日签到，领取随机的网盘空间 |
| 什么值得买 | 网页登录 | 每日签到，得积分与连签（金币、碎银为账户余额） |
| 夸克网盘 | 扫码 | 每日签到，领网盘空间（连签第 7 天翻十倍） |
| vivo 社区 | 网页登录 | 每日签到领积分 |
| 再漫画 | 网页登录 | 每日签到领积分 |
| 起点读书 | App 抓包凭据 | 每日签到，查看连签天数与本周进度 |
| 百度网盘 | 百度账号网页登录 | 成长值签到（超级会员）、每日答题、PC 积分签到 |
| WorkBuddy | 官方授权页登录（国内版 / 国际版） | 每日签到领积分；国内版另领成长中心里已完成任务的奖励、礼包、补登与兑换，国际版看当月累计 3/7/14 天奖励 |
| OPPO商城 | 网页登录 | 每日签到领积分，累计签到到档位时领券 |
| 自定义配方 | 粘贴或导入 YAML 配方 | 按配方里的步骤签到与领奖，支持 Cookie 与 md5 / hmac 签名（与脚本共用 20 份） |
| 自定义脚本 | 粘贴或导入 YAML 脚本 | 用 JavaScript 写每日流程，可请求白名单域名、读写本机 KV（与配方共用 20 份） |

18 个内置平台每个最多 2 个账号，另有 20 个自定义配方与脚本位置，共 56 个。只做每日签到与上面列出的日常，不发帖、不评论、不做任何社区行为。

## 截图

| 今天 · 多平台看板 | 添加平台 |
| :---: | :---: |
| ![今天](docs/screenshots/home-light.png) | ![添加平台](docs/screenshots/platforms.png) |

| 设置 | 今天 · 夜间 |
| :---: | :---: |
| ![设置](docs/screenshots/settings.png) | ![今天 夜间](docs/screenshots/home-dark.png) |

截图使用演示数据拍摄，账号与数字均非真实数据。

## 下载安装

到 [最新 Release](https://github.com/huututu939/heybox-checkin/releases/latest) 下载 `app-release.apk`，允许「安装未知来源应用」后侧载。

国内网络可直接用 [Gitee 镜像](https://gitee.com/hututu00/heybox-checkin/releases/latest)：同一个安装包，SHA-256 与 GitHub 一致。

- 需要 Android 8.0 及以上
- 长期挂着跑的话建议插电，并关掉系统对它的省电限制
- debug 包与 release 包签名不同，不能互相覆盖安装

各版本的更新说明见 [docs/release-notes/](docs/release-notes/)。

## 它能做什么

- **一个看板管所有平台**：今天页按状态分组：要处理的排最前，还没签的跟在后面，已完成与已暂停收成一行。账号卡往左滑可直接执行、暂停、继续或重登，长按可在同组内拖动调整顺序；点卡片进详情看这个平台的收益、开关和最近七天
- **全局搜索**：今天页右上角的放大镜，搜账号、平台或功能入口（记录、成就、对账、换机迁移等）。可按平台、今日状态、登录状态和「只看有收益」筛选
- **账号能改名**：账号与登录页点账号名后面的铅笔，给同平台的多个账号起备注；留空保存恢复成平台昵称。通知与小组件同步更新
- **自定义配方与脚本**：添加平台页末尾的「配方与脚本」可粘贴或导入 YAML。配方按步骤签到与领奖，支持 Cookie 与 md5 / hmac 签名；脚本用 JavaScript 写流程，可发请求、签名、读写本机 KV，导入时核对域名白名单与凭据权限后启用，可试运行、看运行日志、暂停或删除；两者共用最多 20 份，自定义奖励只记账号记录。也可开「Agent 模式」用配对串连电脑上的 Agent，经局域网写配方或脚本草稿、设凭据、探针和试运行；Agent 只能写草稿，启用必须在 App 里点
- **每天自动签到**：在可配置时段（默认 08:00–20:00）内随机挑时刻，跑完自动排下一天。也可以在今天页按住「执行 N」立刻跑，或全部跑完后按住「一键执行」重跑一遍；按住约 1.4 秒才生效，中途松手取消，避免误触
- **第一次跑通再放手**：首个账号登录后，先检查通知、电池、精确闹钟与自启动，并试跑一次真实签到。每天自动签到默认打开
- **结果可见**：失败会写明是哪一类问题（网络、服务、登录、验证、限流、核对、卡住、其它）和下一步做什么，通知上带「立即重试」；登录过期给「重新登录」。多个账号的成功结果合并成一条通知原地更新，全部完成后显示「今日签到全部完成」并可直接查看今日收益；只有一个账号时保持原样，失败与登录过期仍每个账号单独提醒。Android 16 上执行中的通知会显示当天进度和进度条
- **今天领到了什么**：今天页的「今日收益」卡按平台一行列出今天拿到的奖励，点「查看全部」进全屏页。只算今天拿到的增量（余额、连签天数这类不算），不同平台的币种不跨平台相加
- **奖励对账**：签到成功不等于奖励到账。小黑盒、B 站、天翼云盘、什么值得买、夸克网盘有独立账本或余额快照，每天自动核对，连续两天没到账会提醒；其余平台明确标「无法核对」
- **月报**：记录页首屏直接看本月完成率和这个月的日历，日历右上角可切换周、月。月报里还有平台汇总，可分享长图，也可每月 1 号自动推送到已开启的群机器人
- **成就墙**：记录页顶部的「成就墙」里有 66 枚勋章收藏卡，分坚持、圆满、探索、收获、奇趣、彩蛋 6 组；稀有度分普通、稀有、史诗、传说四档，对应珐琅、金属拉丝、浮雕与全息四种材质。顶部展示台自动陈列 3 枚，史诗及以上或隐藏勋章解锁时全屏庆祝；从旧版本升级时，过去 365 天的记录会按新条件静默补发勋章
- **年度报告**：从成就页打开，看这一年的签到天数、最长连签、覆盖平台、有奖励天数与最常签到平台，按天数评铜 / 银 / 金章，可翻面看勋章、分享长图
- **换机迁移**：设置 → 数据与备份 → 换机迁移，把账号登录态、签到历史、平台选项、推送渠道和设置加密带到新手机。两台手机连同一个 Wi-Fi 可扫码直传，也可以导出带口令的迁移包文件
- **漏签与失败有兜底**：闹钟被系统清掉，窗口结束后也会自动补一次；网络恢复后当晚还能再补一次；另有周期性看门狗检查，重启或覆盖安装后自动恢复。执行时段结束两小时后仍没有任何记录，会发一条「未执行提醒」；连着两天没签上（包括闹钟没响、整天没有记录）会响一次，今天页顶部也有提示
- **每个平台自己的选项**：在账号详情里按开关调。B 站可开关观看视频与分享视频，网易云可开关黑胶乐签，贴吧设最多签多少个吧，米游社选签哪几款游戏和是否酒馆打卡，森空岛选方舟还是终末地，库街区选鸣潮还是战双。默认保守，分享与黑胶乐签默认关
- **记录可读、可带走**：一年历史按月切换，连续签到天数、本月完成一眼可见。点日期看当天明细，每天奖励的柱子可以点选，看那天的数值和日期；设置里「导出签到记录」生成 CSV，走系统分享，Excel 直接打开不乱码
- **推送可选**：签到结果也能推到企业微信、钉钉或飞书群，三个渠道各自独立开关；地址与加签密钥只存在本机
- **公告收件箱**：今天页右上角的信封，点进去是全屏公告页；打开 App 自动拉取，有新公告时显示小红点
- **有问题先自检**：设置里「运行自检」一次检查登录、通知、电池、精确闹钟、看门狗与各平台登录态，「运行状态」看下次执行、今天进度和近 7 天成功率。常见现象到「设置 → 更多 → 常见问题」按分类查处理办法；还解决不了就到「设置 → 关于盒签 → 遇到问题」生成诊断包，环境、自检、最近日志和 14 天记录一次打包（凭据已脱敏）
- **两套外观与小组件**：夜间、白天，可跟随系统；桌面有 4×1 与 2×2 小组件
- **桌面直接签**：下拉通知栏的快捷设置里放一个「盒签」磁贴，随时看今天的进度，点一下就把还没签的签掉。长按桌面图标还有立即执行、运行状态、签到记录三个快捷入口

## 怎么登录

每个平台的登录方式不一样，盒签用平台自己的官方页面或官方扫码，不自己拼表单：

| 平台 | 怎么登 |
| :--- | :--- |
| 小黑盒 | 手机号 → 获取验证码 → 填验证码。第一次会加载官方设备指纹组件，可能要十几秒 |
| B 站 | 扫码（用另一台设备上的 B 站扫），或手机号走官方登录页 |
| 贴吧 | 百度账号页输手机号 →「下一步」→ 短信验证码（或用密码） |
| 网易云音乐 | 扫码，或手机号走官方页面收短信；同一台手机装了网易云时用后者 |
| 米游社 | 米哈游通行证官方页面，手机号验证码或账号密码，登录后自动读取凭据；酒馆打卡需再用米游社 App 扫一次码补全社区凭据 |
| 森空岛 | 扫码，或「网页」页签用森空岛官方网页登录 |
| 库街区 | 库街区官方网页登录为主；手机号 + 短信验证码作为备用 |
| 杉果 | 杉果官方网页登录；账号密码或手机验证码 |
| 微博 | 微博官方网页登录；短信验证码、账号密码或扫码 |
| 天翼云盘 | 用天翼云盘 App 扫码，小翼管家、支付宝也能扫；不走账号密码，新设备用密码登录会被设备锁拦下 |
| 什么值得买 | 什么值得买官方网页登录；账号密码或手机验证码 |
| 夸克网盘 | 用夸克 App 扫一次码；登录态过期会自己续，续不动才需要重扫 |
| vivo 社区 | 在 vivo 官方登录页扫码、手机号短信或账号密码登录 |
| 再漫画 | 再漫画官方网页登录：账号密码、手机验证码或 QQ、微博登录 |
| 起点读书 | 从起点读书 App 的「福利中心」抓包一次，粘贴 QDInfo、SDKSign、ywkey、ywguid 四项凭据；ywkey 过期后需要重新抓 |
| 百度网盘 | 百度账号官方登录页；已经在盒签登录过贴吧的话，同一份百度账号会话多半还在，确认一下即可 |
| WorkBuddy | 官方授权页：登录页顶部可选国内版或国际版；国内版用手机号、微信、QQ 或邮箱，国际版用 Google、Email、企业 SSO 或 One ID；应用内打不开时可用系统浏览器打开授权链接 |
| OPPO商城 | OPPO 账号官方网页登录（手机号 + 短信验证码）；任意手机号都能注册 OPPO 账号 |

自定义配方与脚本走单独的入口：在「添加平台 → 配方与脚本」里切到「配方」或「脚本」页签，粘贴或导入 YAML，填好声明的凭据（公开接口可以没有凭据）并试运行通过后启用；配方与脚本也可从「Agent 模式」配合仓库里的 [agent-skill](agent-skill/) 让电脑上的 Agent 写草稿，启用同样要你自己在 App 里点。脚本的格式、`host` 接口、限制与示例见 [docs/scripts.md](docs/scripts.md)。

登录带「新设备」标记，会把手机端对应 App 挤下线一次，重新登录手机端即可。

手机号、登录凭据、设备标识用 Android Keystore 加密，只存在这台机器上。

## 装好之后

国产 ROM 会在夜里清理后台。首个账号登录后会先走一次「就绪检查」，之后要复查，到「设置 → 工具 → 保活向导」，它会按当前机型给出对应路径：

| 条件 | 作用 |
| --- | --- |
| 通知权限 | 显示执行进度和结果 |
| 忽略电池优化 | 降低夜间被杀的几率 |
| 精确闹钟（Android 12+） | 保证定时准时触发 |
| 自启动、后台运行 | 防止 ROM 清理，按机型图文指引手动打开 |

通知、电池优化、精确闹钟都能一键跳转并自动复查；「自启动」和「最近任务锁定」没有系统接口可查，按向导里的机型步骤设置后手动确认即可。

「设置 → 显示」里有一个**最近任务隐藏**开关：开启后离开 App 时会结束任务，多任务里不再留下盒签卡片，EMUI 这类不认系统级「排除」的 ROM 也有效，且闹钟不受影响。开启前请先在最近任务里长按盒签卡片并锁定，没锁定时卡片直接消失，系统可能连带回收进程。

## 常见问题

| 现象 | 说明 |
| --- | --- |
| 签到成功但奖励没到账 | 先看「设置 → 工具 → 奖励对账」，小黑盒、B 站、天翼云盘、什么值得买、夸克网盘会自动核对，连续两天没到账会提醒；其余平台没有可读的余额或流水，只能以平台 App 为准 |
| 提示需要人机验证 | 小黑盒：打开小黑盒 App 手动签一次。米游社社区打卡：是风控不是掉登录，到米游社 App 手动完成一次酒馆打卡并过掉弹窗验证即可恢复；重新扫码和反复重试都没用 |
| 某个平台一直失败 | 先看通知里写的是哪一类问题；「登录」类进对应账号详情重登；「验证」类去平台官方 App 手动签一次 |
| 某天完全没跑 | 多半是后台被杀，到「设置 → 工具 → 保活向导」按机型检查 |
| 今天页显示「登录已过期」 | 点重新登录，历史与定时不会丢 |
| 打开 App 没看到更新检查 | 成功检查后 6 小时内不重复；到「关于盒签 → 检查更新」可立即查，下方会显示上次自动检查时间 |
| 收件箱一直没有新公告 | 打开 App 会自动检查，成功 10 分钟内不重复；在收件箱里点「刷新」可立即查，仍没有就是暂时没有发布 |
| 提示设备令牌组件已更新 | 官方指纹 SDK 升版了。到「关于盒签 → 检查更新」看有没有新包，登录页出现这类失败时也会直接给下载入口 |
| 今天显示「已由其它入口完成」 | 当天已在官方 App 或其他设备签到，本次不会重复执行 |
| 多个账号会同时签到吗 | 不会：各自在同一个时段里独立随机，撞车时串行推迟，不并发请求 |
| 群推送没收到 | 先在「设置 → 通知 → 推送渠道」里点「发送测试」，按提示排查：地址失效、关键词没填「盒签」、开了加签但密钥为空 |
| 换手机要重新登录吗 | 不用。旧手机打开「设置 → 数据与备份 → 换机迁移」把登录态带过去，导入前会先预览，口令不会被保存 |
| 换手机或重装后历史没了 | 每个账号执行后都会把历史自动备份到「Documents/盒签/」目录（文件名以「盒签备份」开头），新机上登录同一个账号后今天页会提示恢复。历史备份不含登录态，想连账号一起带走请用「换机迁移」 |
| 遇到说不清的问题 | 设置 → 关于盒签 → 遇到问题 → 「抓取日志」，复制或分享出来；日志含每一步请求与返回内容，已脱敏，不含账号密码 |

## 自己编译

### 环境

| 需要 | 版本 |
| --- | --- |
| JDK | 17 |
| Android SDK | Platform 37.2 及对应 build-tools（缺平台包时 Gradle 会自动下载） |
| Gradle | 9.9.2（使用仓库自带的 wrapper，无需额外安装） |
| Android NDK | 30.0.16248370（编译内嵌的脚本运行时） |
| CMake | 3.31.6 |

应用 `minSdk 26`、`targetSdk 36`，包名 `com.heybox.checkin`。使用 Android Studio 打开仓库根目录，同步完成后即可运行。

NDK 与 CMake 用于编译自定义脚本的 JavaScript 运行时；可在 Android Studio 中按提示安装，或用 sdkmanager 安装：`sdkmanager "ndk;30.0.16248370" "cmake;3.31.6"`。

在 `local.properties` 中指定 SDK 路径（Windows 下用正斜杠，反斜杠需转义）：

```properties
sdk.dir=/path/to/Android/Sdk
```

### 常用命令

```bash
./gradlew testDebugUnitTest   # 单元测试
./gradlew assembleDebug       # 调试包
./gradlew lintDebug           # 静态检查
```

- 调试包产物：`app/build/outputs/apk/debug/app-debug.apk`
- Windows 下使用 `gradlew.bat`
- 首次运行会下载 Gradle 9.9.2；网络受限时可改用本机已安装的 Gradle 9.9.2+ 执行同名任务

### 预览界面

debug 包支持预览参数，无需登录、不改动本地数据即可直接打开指定界面（release 包中这些参数关闭）：

```bash
adb shell am start -n com.heybox.checkin/.ui.MainActivity --ez preview_home true
adb shell am start -n com.heybox.checkin/.ui.MainActivity --ez preview_running true
adb shell am start -n com.heybox.checkin/.ui.MainActivity --es preview_tab settings
adb shell am start -n com.heybox.checkin/.ui.MainActivity --es preview_platform bilibili
```

可用的预览参数：

- 今天页与任务：`preview_home`、`preview_accounts`、`preview_running`、`preview_motion`、`preview_missed`、`preview_toast`、`preview_tab`（Today、Record、Settings）、`preview_platform`（bilibili、tieba、smzdm 等）
- 登录与首启：`preview_login`、`preview_code`、`preview_expired`、`preview_welcome`、`preview_ready`
- 二级页：`preview_glass`、`preview_inbox`、`preview_report`、`preview_annual`、`preview_achievements`、`preview_achievement_celebration`、`preview_achievement_toast`、`preview_search`（可配 `preview_search_query`）、`preview_audit`、`preview_migration`（home、send、passphrase、scan、preview、result）、`preview_keepalive`（可配 `preview_keepalive_rom`）、`preview_status`、`preview_update`

### 界面测试

```bash
ANDROID_SERIAL=emulator-5554 ./gradlew connectedDebugAndroidTest
```

`connected*` 任务只允许在模拟器上运行：它会把调试测试包安装到所有已连接的设备上，若与设备上已有 release 包的签名不一致，会先卸载原包并清除账号、凭据与设置。构建在检测到真机时会直接失败，可通过 `ANDROID_SERIAL=<模拟器序列>` 指定目标设备。界面断言位于 `app/src/androidTest/`。

### 出正式包

签名材料不入库（已在 `.gitignore` 中排除）。在仓库根目录放置：

`keystore.properties`：

```properties
storeFile=keystore/heybox-release.jks
storePassword=keystore 密码
keyAlias=别名
keyPassword=密钥密码
```

`keystore/heybox-release.jks`：签名文件。

然后执行：

```bash
./gradlew assembleRelease
```

- 产物：`app/build/outputs/apk/release/app-release.apk`
- 没有 `keystore.properties` 也能构建，但产出的是未签名包，无法安装
- release 开启 R8 压缩与资源裁剪；新增反射或 JS 桥时需要补充 keep 规则，并在真机上验证登录与小组件
- **keystore 丢失后将无法向已安装的用户覆盖升级，务必备份**

### 版本号

`app/build.gradle.kts` 中的 `versionCode` 与 `versionName`。`versionCode` 必须递增，否则已安装的用户无法收到更新。

### 目录结构

| 目录 | 内容 |
| --- | --- |
| `app/src/main/java/com/heybox/checkin/ui/` | 界面（Compose） |
| `app/src/main/java/com/heybox/checkin/core/platform/` | 各平台的协议实现，一平台一目录 |
| `app/src/main/java/com/heybox/checkin/core/recipe/` | 自定义配方解析、校验与执行引擎 |
| `app/src/main/java/com/heybox/checkin/core/script/` | 自定义脚本解析、校验与 QuickJS 运行时 |
| `app/src/main/cpp/` | 内嵌的 QuickJS 引擎与 JNI 桥 |
| `app/src/main/java/com/heybox/checkin/data/` | 账号、平台、成就、备份、公告、存储 |
| `app/src/main/java/com/heybox/checkin/work/` | 定时签到、通知与调度 |
| `app/src/main/java/com/heybox/checkin/device/` | 设备指纹与官方 App 身份 |
| `app/src/main/java/com/heybox/checkin/widget/` | 桌面小组件 |
| `agent-skill/` | 自定义配方的 Agent 技能、客户端与示例配方 |
| `app/src/test/` | 单元测试（多为纯函数） |
| `app/src/androidTest/` | 界面冒烟测试 |

## 许可

本项目以 **MIT License** 发布，完整文本见 [LICENSE](LICENSE)。

小黑盒的签到与分享流程、请求签名、设备指纹实现参考并移植自 [`Cansiny0320/heybox-daily`](https://github.com/Cansiny0320/heybox-daily)（MIT）与 [`XiaHouSheng/heybox-core`](https://github.com/XiaHouSheng/heybox-core)（MIT）；贴吧、网易云音乐的登录态判定与签到流程参考 [`Sitoi/dailycheckin`](https://github.com/Sitoi/dailycheckin)（MIT）；米游社的 DS 签名与游戏签到接口参考 [`seriaati/genshin.py`](https://github.com/seriaati/genshin.py)（MIT）、[`Womsxd/MihoyoBBSTools`](https://github.com/Womsxd/MihoyoBBSTools)（MIT）与 [`Marchen-orz/MiyoQian`](https://github.com/Marchen-orz/MiyoQian)（MIT）；森空岛的 cred / sign 流程参考 [`GuGuMur/nonebot-plugin-skland-arksign`](https://github.com/GuGuMur/nonebot-plugin-skland-arksign)（MIT）；库街区的鸣潮活动签到参考 [`NameHitherto/browser-checkin`](https://github.com/NameHitherto/browser-checkin)（MIT）；米游社社区打卡的 BBS 接口与 DS 参考 [`Womsxd/MihoyoBBSTools`](https://github.com/Womsxd/MihoyoBBSTools)（MIT）与 [`Marchen-orz/MiyoQian`](https://github.com/Marchen-orz/MiyoQian)（MIT）；杉果的签到接口按官网任务中心的公开请求实现；微博的超话列表与签到按网页端公开请求实现；天翼云盘的扫码登录、换会话与续期参考并移植自 [`wes-lin/cloud189-sdk`](https://github.com/wes-lin/cloud189-sdk)（MIT）；什么值得买的 App 签到签名与 `sk` 生成参考并移植自 [`hex-ci/smzdm_script`](https://github.com/hex-ci/smzdm_script)（MIT）；夸克网盘的扫码登录与凭据计算参考并移植自 [`nircikt/magpie-kbot`](https://github.com/nircikt/magpie-kbot)（MIT）；vivo 社区的签到接口按官网社区页的公开请求实现；再漫画的网页登录与签到流程参考 [`WeMingT/zaimanhua-auto-chick-in`](https://github.com/WeMingT/zaimanhua-auto-chick-in)（MIT）；起点读书的 App 签到签名与福利中心接口按公开的 qdapi 实现整理；百度网盘的成长值签到与每日答题参考 [`Sitoi/dailycheckin`](https://github.com/Sitoi/dailycheckin)（MIT）的 baiduwp 模块，PC 积分签到按客户端公开请求实现；WorkBuddy 的授权登录、签到状态/领取错误码处理与成长中心领奖流程参考 [`L0NE-6/WorkBuddy-Daily`](https://github.com/L0NE-6/WorkBuddy-Daily)（MIT）、[`88lin/workbuddy-auto-signin`](https://github.com/88lin/workbuddy-auto-signin)（MIT）与 [`HMuSeaB/wbmux`](https://github.com/HMuSeaB/wbmux)（MIT）；OPPO商城的登录、活动发现与签到按商城官网公开请求实现；自定义脚本运行时的 JavaScript 引擎内嵌自 [`quickjs-ng/quickjs`](https://github.com/quickjs-ng/quickjs)（MIT）。第三方许可全文见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)，App 内「关于盒签 → 开源许可」展示同一份文本。

> 本项目为非官方客户端，与小黑盒、哔哩哔哩、百度贴吧、网易云音乐、米哈游、鹰角网络、库洛游戏、杉果、微博、中国电信、什么值得买、夸克网盘、vivo 社区、再漫画、起点读书、百度网盘、WorkBuddy（含国内版、国际版）、OPPO商城官方均无任何关联或授权。因使用本工具产生的账号风险或数据异常，由使用者自行承担。
