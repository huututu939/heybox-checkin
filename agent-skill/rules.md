# 判定规则（Agent 必须遵守）

写配方或脚本前先按这份清单判断站点能不能做、该用配方还是脚本；不能做就明确告诉用户，不要硬写一份不可能成功的配方。

## 先选形态：配方还是脚本

- 常规站点（Cookie + 无签名，或简单 md5/hmac 摘要签名，步骤线性）→ 用**配方**（`heybox-recipe/1`），步骤少、可读、好审。
- 需要循环（任务列表逐个完成 / 领奖）、动态任务、AES-CBC/ECB 等复杂加密、或较复杂的响应处理 → 用**脚本**（`heybox-script/1`）。
- 不确定时先写配方；配方表达不了的再换脚本。

## 可以做（T0 / T1 / 脚本）

- **T0**：纯 Cookie 直调接口，无签名。
- **T1**：简单摘要签名（`md5(...)` / `hmac_md5(...)` / `sha1` / `sha256` / `hmac_sha256`），签名参数可放在 query 或请求头里。
- 先查状态再签到（配方的 `if` 条件 / 脚本里的判断跳过已签到）——推荐，减少请求次数。
- 多步骤（先取 token/nonce，再签名提交）用 `save` + `vars` 串起来；脚本里直接用变量。
- 会轮换 cookie / 下发新 token 的站点：配方里同源 `Set-Cookie` 命中声明的 `credential.cookies` 会自动写回，显式更新的用 `save_credential`；脚本里 `host.updateCredential` 只对内置脚本开放，用户脚本对凭据只读。
- 脚本可用 `host.crypto`：md5 / sha1 / sha256 / hmacMd5 / hmacSha256 / base64 / base64Url / urlEncode / aesCbc / aesEcb / randomHex。

## 不要生成配方或脚本（直接说明不支持）

- **T2 签名（配方不支持）**：AES / RSA / 3DES、自定义加解密混淆、客户端证书。配方表达式白名单里没有这些；脚本可用 `host.crypto` 的 AES-CBC/ECB，但 RSA / 3DES / 客户端证书仍不支持（要接请走 Kotlin 代码 PR）。
- **设备指纹 / 原生注入 / 反调试**：需要运行时设备身份或原生库参与的站点。
- **人机验证**：图形验证码、滑块、短信验证、行为验证（极验等）——自动签到过不去。
- **社区写操作**：发帖、评论、点赞、关注、私信、分享等。盒签只做签到与领奖。
- **非公开地址**：私网、回环、link-local、云元数据地址；`http` 未在 App 里显式放行的站点；以及任何跨域携带 `cred.*` 的请求。
- **需要账号密码登录换取会话且不能直接拿到 Cookie**：让用户自己在盒签 App 里填写 Cookie；不要让配方或脚本里出现明文账号密码。

## 安全与凭据纪律

1. 配方与脚本里只写 `credential.cookies` / `credential.secrets` 的**键名**，绝不写具体值。
2. 配方里 `cred.*` 只允许出现在与 `baseUrl` 同源的请求（跨域引用会被盒签直接拒绝）；脚本只能访问 `domains` 白名单里的 https 443 域名。
3. 不要把凭据值拼进 `summary`、失败消息或 `host.log` 里；盒签的日志与 `TEST_RECIPE` / `TEST_SCRIPT` 响应也会按运行时的凭据值再脱敏一遍。
4. 只提交用户明确同意提交的凭据；`SET_CREDENTIAL` 传空字符串表示清除该项；值不会回显。
5. 你只能写草稿与试跑；启用/停用必须用户在盒签 App 里手动完成。对脚本，`SET_CREDENTIAL` 也只对草稿生效，已启用脚本的凭据不能通过 Agent 修改（返回 `ENABLED_SCRIPT`）。
6. 脚本里不能写 `writable_credentials: true`（用户脚本对凭据只读），id 不能用 `builtin-` 前缀，也不能与已有配方同 id。
7. PROBE 只是探路：不带任何盒签 Cookie，只用 GET/POST，遵守 64KB / 15 秒 / 重定向 2 次 / 单窗口 20 个域名上限。

## 配方交付前自检

- [ ] 顶层 `schema: heybox-recipe/1`、`id`、`name`、`baseUrl`（https、公网可达）齐全。
- [ ] 步骤 ≤ 20；步骤名只含字母数字下划线；至少 1 步。
- [ ] `GET` 步骤没有 `body`；受控请求头（`Host` / `Content-Length` / `Cookie`）没有出现在 `headers` 里。
- [ ] 所有 `credential.*` 键名都真的用到了；`save_credential` 的键都在 `credential.cookies` 或 `.secrets` 里。
- [ ] 失败映射覆盖登录过期（`session` / 401）与「今天已签过」（`as: already`）；`success` 表达式能反映成功。
- [ ] `TEST_RECIPE` 走通一遍（或失败原因明确是缺少凭据，等待用户在 App 里填写后再试）。

## 脚本交付前自检

- [ ] 顶层 `schema: heybox-script/1`、`id`、`name`、`domains`（https、精确域名、不能是 IP）、`script` 齐全。
- [ ] `script` ≤ 128 KB；`timeout_ms` 在 1000~60000 之间；没有 `writable_credentials: true`。
- [ ] 只请求 `domains` 里的域名；请求数 ≤ 30；单次响应 ≤ 2 MB；`sleep` 单次 ≤ 5000 ms 且 ≤ 20 次。
- [ ] 所有 `credential.*` 键名都在脚本里通过 `host.credentials.<key>` 用到。
- [ ] 非 2xx / 业务失败返回 `{ success: false, summary: '...' }` 或直接 `throw`；成功时返回约定的 `{ summary, tasks, rewards, balance }`。
- [ ] `TEST_SCRIPT` 走通一遍（或失败原因明确是缺少凭据，等待用户在 App 里填写后再试）。
