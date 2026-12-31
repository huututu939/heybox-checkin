# 平台契约测试夹具

这些文件是各平台官方接口的**响应形状**，用于 `*ContractTest` 的固定输入：

- 账号 id、昵称、session、token 全部是假值，不含任何真实凭据。
- 形状取自 2026-12 的代码注释、真机日志和现有单测（已脱敏）。
- 平台接口改版时，先更新对应夹具，再让契约测试暴露适配器需要跟着改的地方。

目录按平台分：`tieba/`、`smzdm/`、`cloud189/`、`skland/`、`sonkwo/`（2.5 首批），
以及 `bilibili/`、`netease/`、`mihoyo/`（2.6 续补）、`quark/`（2.9）、`vivo/`（2.9 之后）、`zaimanhua/`（2.10 之后）、`qidian/`、`baidupan/`、`workbuddy/`、`oppo/`。
`vivo/` 的 `auth_*.json` 与 `sign_*.json` 形状取自 2026-12-26 真实账号实测（已脱敏、假值）。
`zaimanhua/` 是 2026-12-27 按公开实现整理的比例夹具，尚未用真实账号复核。
`qidian/` 是 2026-12-27 按公开实现整理的比例夹具，QDInfo/SDKSign 为测试假值，尚未用真实账号复核。
`baidupan/` 是 2026-12-28 按 Sitoi/dailycheckin 与 xvkong233/qlscript 的公开响应形状整理的比例夹具，BDUSS/STOKEN 为测试假值，尚未用真实账号复核。
`workbuddy/` 是 2026-12-28 按 L0NE-6/WorkBuddy-Daily 与 88lin/workbuddy-auto-signin 的公开响应形状整理的比例夹具，accessToken/uid/积分为测试假值，尚未用真实账号复核。
其中 `growth_*.json` 是成长中心领奖那一套（任务表、礼包、补偿、活动页、补登、兑换、盲盒、Buddy 旅行），同样按上游公开响应整理，尚未用真实账号复核。
`workbuddy/intl_*.json` 是 2026-12-31 按 wbmux（HMuSeaB/wbmux）公开的 WorkBuddy AI 国际版实测响应形状整理的比例夹具，令牌/uid/积分为测试假值，插件 OAuth 路径尚未用真实国际账号复核。
`oppo/` 是 2026-12-28 按 AutoOPPO / QL_TimingScript / rh-docs 的公开协议整理的比例夹具；`activity_page*.html` 是活动页里 `window.__DSL__` / `window.__APP__` 的形状，活动 id 与签到组件名均为测试假值，尚未用真实账号复核。
