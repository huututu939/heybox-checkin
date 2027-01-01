---
name: heybox-recipe
description: 通过盒签 App 的 Agent 模式（局域网 TCP）为盒签「自定义配方」或「自定义脚本（JavaScript）」写 YAML 草稿、设置凭据并试运行。用于用户想在盒签里接入新的签到站点时。
---

# 盒签自定义配方与脚本（Agent 模式）

让电脑上的 Agent 通过局域网给盒签 App 写「自定义配方」或「自定义脚本」YAML 草稿：盒签按这份配方 / 脚本每天自动请求站点完成签到，并把结果写进账号记录。

- **配方（`heybox-recipe/1`）**：步骤式 DSL（请求 / 条件 / 保存变量 / 奖励），适合 Cookie + 简单摘要签名的常规站点。
- **脚本（`heybox-script/1`）**：内联 JavaScript（QuickJS 沙箱），能写循环、条件与任意流程，通过 `host.http` 发请求、`host.crypto` 做签名、`host.kv` 存状态；适合动态任务列表、需要循环领奖或 AES 等较复杂签名的站点。

## 安装与分发

本 Skill 随盒签仓库发布：`agent-skill/`（本 `SKILL.md`、`schema/recipe-1.schema.json`、`schema/script-1.schema.json`、`client/heybox_agent.py`、`examples/`）。

- GitHub：<https://github.com/huututu939/heybox-checkin/tree/main/agent-skill>
- Gitee 镜像：<https://gitee.com/hututu00/heybox-checkin/tree/master/agent-skill>

用户首次使用时，盒签 App 的「添加平台 → 配方与脚本 → Agent 模式 → 电脑怎么连」里有「复制安装提示」，会把安装说明与仓库地址发给电脑 Agent；也可以手动把 `agent-skill/` 放进电脑 Agent 的 skills 目录。装一次即可，之后每次只需把 App 里的配对串粘给你。

## 什么时候用

- 用户想给盒签加一个新的每日签到站点，且该站点可以用纯 HTTP 请求完成：
  - **配方**：Cookie + 无签名，或简单 md5/hmac 摘要签名；步骤线性、不需要循环。
  - **脚本**：需要循环（例如任务列表逐个完成、领奖）、复杂签名（AES-CBC/ECB、多步加密）或较复杂的响应解析时。
- 用户已经在盒签 App 里打开「添加平台 → 配方与脚本 → Agent 模式 → 开始 Agent 模式」，并把配对串（`heybox-agent://...`）交给你。

## 安全边界（必须遵守）

- 你只能写**草稿**（`PUT_RECIPE` / `PUT_SCRIPT`）；启用/停用必须用户在 App 里手动点。没有 `ENABLE_RECIPE` / `ENABLE_SCRIPT` 之类的方法。
- 你只能操作 CUSTOM 槽位，读不到任何内置平台、任何已有账号或其它配方 / 脚本的凭据。
- 盒签不会把凭据值回显给你；不要尝试在 `GET_RECIPE` / `GET_SCRIPT` / `LIST_*` 里找凭据值。
- 配方里的 `cred.*` 只能用于与配方 `baseUrl` 同源的请求；域名变更后旧凭据作废。
- 脚本只能访问 `domains` 白名单里的 https 443 域名；用户脚本对凭据只读（`host.updateCredential` 会报错，`writable_credentials` 不能为 true）。
- 不要生成需要以下能力的配方或脚本，直接告诉用户不支持：
  - 设备指纹、图形验证码、短信验证、人机验证
  - 发帖、评论、点赞、关注、私信等社区写操作
  - 非公开/内网地址、云元数据地址，或 `http`（除非用户在盒签里显式放行该域名）
  - RSA / 3DES 等配方表达式与脚本宿主都没有的加密（配方没有 AES；脚本有 AES-CBC/ECB 与 md5/hmac）
- 配方与脚本里只声明凭据**键名**，绝不写入具体凭据值；凭据值只能由用户在 App 里填写，或用户明确同意后通过 `SET_CREDENTIAL` 提交给盒签（值不会回显）。

## 连接盒签

用户在盒签里点「Agent 模式 → 开始」后会给出一串可复制的配对串（App 不显示二维码，不要让用户扫码）：

```
heybox-agent://192.168.1.23:54321?t=a7f3b91c2e5d4890a1c6f2b7e3d8c9a1
```

用仓库自带客户端（Python 3 标准库，无第三方依赖）：

```bash
python3 agent-skill/client/heybox_agent.py "heybox-agent://..." ping
python3 agent-skill/client/heybox_agent.py "heybox-agent://..." probe --method GET --header "Accept: application/json" "https://example-site.invalid/api/status"
python3 agent-skill/client/heybox_agent.py "heybox-agent://..." put-recipe ./example-site.daily.yaml
python3 agent-skill/client/heybox_agent.py "heybox-agent://..." test-recipe example-site.daily
python3 agent-skill/client/heybox_agent.py "heybox-agent://..." put-script ./example-script.daily.yaml
python3 agent-skill/client/heybox_agent.py "heybox-agent://..." test-script example-script.daily
```

也可以在自己的代码里 `from heybox_agent import AgentClient`，用 `AgentClient(pairing_string)` 连接并调用 14 个方法（`ping` / `list_recipes` / `get_recipe` / `put_recipe` / `delete_recipe` / `set_credential` / `test_recipe` / `probe` / `list_custom_accounts` / `list_scripts` / `get_script` / `put_script` / `delete_script` / `test_script`）。

连接要点：App 是服务端（监听 Wi-Fi IPv4 的随机端口）；握手由 App 发 nonce，客户端回 `HMAC-SHA256(token, nonce)`，token 不发明文。请求/响应是长度前缀 JSON 帧（`REQ <len>\n` / `RES <len>\n`），单帧上限 512 KiB。配额 60 次/分钟、200 次/连接、600 次/窗口。配对串在用户关闭 Agent 模式或系统超时前有效，可断线重连（同一时刻只有一个活动连接，新连接会替换旧连接）。

## 工作流

### 配方（`heybox-recipe/1`）

1. **问清楚站点**：用户给出站点名、签到接口（最好带请求样例 / Cookie 名 / 抓包结果）。能抓包或导出 cURL 最好。
2. **先探针确认**：用 `probe` 看接口状态码、响应结构与错误码（不带任何 Cookie）。
3. **写配方 YAML**：按下面格式写，只做签到与领奖，步骤尽量少、条件与失败映射明确：
   - 顶层必须有 `schema: heybox-recipe/1`、`id`、`name`、`baseUrl`、`steps`、`success`；
   - `baseUrl` 必须是站点根地址且全流程同源（跨域请求会被拒绝，跨域时也不能用 `cred.*`）；
   - 只在 `credential.cookies` / `credential.secrets` 写**键名**；
   - 用 `summary` 生成记录页显示的一行摘要；
   - 可选 `rewards`（自定义奖励不进今日收益卡与月报，只进记录摘要与导出历史）。
4. **提交草稿**：`put-recipe` / `PUT_RECIPE`；校验失败会返回 `VALIDATION_FAILED` 与字段路径，按提示改 YAML 再提交。若 `id` 已启用，新提交是「待确认更新草稿」，原配方继续生效，直到用户在 App 里确认。
5. **凭据**：
   - 告诉用户需要在盒签 App 的「填写凭据」里填哪些项（由前序步骤 `save_credential` 或同源 `Set-Cookie` 产出的键会自动补齐，可留空）；或者
   - 在用户明确同意并已把值交给你的情况下调用 `SET_CREDENTIAL`（只提交配方声明的键；传空字符串清除该项）；值不回显、不进日志。
6. **试运行**：`test-recipe` / `TEST_RECIPE` 干跑（不写历史、不进收益汇总、不写回 Cookie）；按返回的步骤摘要和失败信息修配方。
7. **让用户启用**：交给用户在盒签 App 里点「启用」；你不能替用户启用或停用。
8. **收尾**：告诉用户这份配方会从哪个域名、在什么时候发起什么请求；提醒随时可以停用/删除。

### 脚本（`heybox-script/1`）

1. **问清楚站点**：同配方；确认确实需要脚本（循环、动态任务、复杂签名或解析）。
2. **先探针确认**：用 `probe` 看接口状态码、响应结构与错误码（不带任何 Cookie）。
3. **写脚本 YAML**：按下面格式写，只做签到与领奖：
   - 顶层必须有 `schema: heybox-script/1`、`id`、`name`、`domains`、`script`；
   - `domains` 只写要访问的精确域名（小写、无协议/端口/通配符，不能写 IP 地址）；
   - 只在 `credential.cookies` / `credential.secrets` 写**键名**，脚本里用 `host.credentials.<key>` 取；
   - `script` 是 async 函数体（直接使用 `host`，可 `await`），最后 `return` 结果对象 `{ success?, summary?, tasks?, rewards?, balance? }`；
   - 用 `host.http({ method, url, headers, body })` 发请求：非 2xx 不抛异常，返回 `{ status, headers, body }`，自己判断；
   - 失败时返回 `{ success: false, summary: '原因' }` 或直接 `throw`；成功返回 `tasks` / `rewards` / `balance`（`success` 省略按成功）。
4. **提交草稿**：`put-script` / `PUT_SCRIPT`；校验失败会返回 `VALIDATION_FAILED` 与字段路径，按提示改 YAML 再提交。若 `id` 已启用，新提交是「待确认更新草稿」，原脚本继续生效，直到用户在 App 里确认。返回的 `warnings` 会提示没使用的凭据键、没声明的 `host.credentials` 引用、没出现的域名等非致命问题。
5. **凭据**：与配方共用 `SET_CREDENTIAL`（按 `id` 自动区分配方 / 脚本）；对脚本只对草稿生效（已启用脚本的凭据不能用 Agent 改，会返回 `ENABLED_SCRIPT`）；告诉用户在 App 的「填写凭据」里填哪些项，或用户明确同意后提交；值不回显、不进日志。
6. **试运行**：`test-script` / `TEST_SCRIPT` 真跑一遍脚本（不写历史、不进收益汇总、不写回凭据）；按返回的 `success` / `summary` / `tasks` / `rewards` / `balance` / `error` 修脚本。
7. **让用户启用**：交给用户在盒签 App 的「脚本」Tab 里点「待确认草稿」→ 核对域名与凭据 → 确认 → 启用；你不能替用户启用或停用。
8. **收尾**：告诉用户这份脚本会访问哪些域名、做什么请求；提醒随时可以停用/删除。

## 配方格式（YAML / `heybox-recipe/1`）

字段表：

| 字段 | 必填 | 说明 |
|---|---|---|
| `schema` | 是 | 固定 `heybox-recipe/1` |
| `id` / `name` | 是 | 稳定 id（字母数字与 `. _ -`）/ 显示名 |
| `baseUrl` | 是 | 根地址；相对路径基于它拼接，凭据只认同源域名（scheme+host+port） |
| `note` | 否 | 备注 |
| `credential.cookies` / `.secrets` | 否 | 凭据键名列表（不是值）；cookies 会在同源请求自动附在 Cookie 头里。首次执行前用不到、会由前序步骤产出的键可以留空 |
| `steps[]` | 是 | 顺序执行的步骤；`name` / `method`（GET/POST/PUT/PATCH/DELETE）/ `path` / `headers` / `query` / `body` / `if` / `expect.http` / `expect.json` / `save` / `save_credential` |
| `success` | 是 | 成功条件（`all` 或 `any` 表达式列表） |
| `rewards[]` | 否 | `key` / `label` / `unit` / `from`，结果进记录摘要与导出历史 |
| `failures[]` | 否 | `when` / `kind`（`network`/`server`/`session`/`captcha`/`rate_limit`/`verify`/`stalled`/`other`）/ `message` / `as: already` |
| `summary` | 否 | 一行摘要模板，如 `积分 +{{ vars.gained }}` |
| `balance.from` | 否 | 余额表达式 |

步骤细节：

- `headers` 里不能设置 `Host`、`Content-Length`、`Cookie`、`Connection`、`Transfer-Encoding` 等受控头；`Cookie` 由引擎按 `credential.cookies` 自动附加（同源时）。
- `body` 是 `{ type: json | form | text, content: ... }`；`json` 的 content 支持嵌套模板，`form` 的 content 是键→值映射，`text` 的 content 是字符串。`GET` 步骤不能带 body。
- `expect.http` 期望状态码；`expect.json` 按点路径比较（如 `data.code`、`data.items[0].id`）。期望不满足/状态非 2xx 时先按 `failures` 映射；`as: already` 表示「已签过」算正常成功。
- `save` 把表达式结果存进 `vars.<名字>`；`save_credential` 把表达式结果写回声明的凭据键（只能是 `credential.cookies` 或 `credential.secrets` 里的键）。响应里同源 `Set-Cookie` 若命中 `credential.cookies` 声明的键也会自动更新。
- 表达式：`$.a.b` / `$.items[0].id`（当前步骤响应 JSON）、`vars.x`、`cred.x`（只在同源请求里可用）、`env.now_ms` / `env.today`（北京时间 `YYYY-MM-DD`）/ `env.year` / `env.month` / `env.day` / `env.ua` / `env.slot`、`http_status`、`body`；比较 `== != > >= < <=`、`&& || !`、括号、`+` 拼接；函数 `int/floor/ceil/round`、`len/lower/upper/trim/contains/startsWith/endsWith/replace/split/join`、`md5/sha1/sha256/hmac_md5/hmac_sha256/base64/base64url/urlencode/json`。没有循环、递归、自定义函数、任意脚本。
- `path` 相对 `baseUrl` 拼接；绝对 URL 也允许但必须通过同样的公网/https 守卫；跨域请求不能使用 `cred.*`。

最小 T0 示例（纯 Cookie）：见 `examples/example-site.daily.yaml`。

T1 摘要签名示例（把 key 放进 `credential.secrets`，只拼在请求里）：见 `examples/example-sign.daily.yaml`。

## 脚本格式（YAML / `heybox-script/1`）

字段表：

| 字段 | 必填 | 说明 |
|---|---|---|
| `schema` | 是 | 固定 `heybox-script/1` |
| `id` | 是 | 稳定 id（字母数字与 `. _ -`，1~80 字符）；与配方共享命名空间；`builtin-` 前缀保留给内置脚本 |
| `name` | 是 | 显示名，最多 40 字符 |
| `version` | 否 | 1~100000 的整数，默认 1 |
| `domains` | 是 | 允许访问的域名列表（1~50 个）：精确域名，小写，无协议/端口/路径/通配符，不接受 IP 地址 |
| `credential.cookies` / `.secrets` | 否 | 凭据键名列表（不是值）；各最多 64 个 |
| `timeout_ms` | 否 | 单次运行墙钟上限，1000~60000 毫秒，默认 60000 |
| `note` | 否 | 备注，最多 500 字符 |
| `script` | 是 | 内联 JavaScript 函数体，最多 128 KB |
| `writable_credentials` | 否 | 只能省略或 `false`；用户脚本不能写回凭据 |

`host` 对象：

| 成员 | 说明 |
|---|---|
| `host.credentials.<key>` | 用户填写的凭据值 |
| `host.now` | 本次运行开始的时间（毫秒时间戳） |
| `await host.http({ method, url, headers, body })` | 发请求，返回 `{ status, headers, body }`（`headers` 键名小写）；非 2xx 不抛异常；只允许 https 443 且域名在白名单内 |
| `await host.sleep(ms)` | 等待，单次最多 5000 ms，一次运行最多 20 次 |
| `host.log(...args)` | 写进 App 日志（自动脱敏）；单次最多 1000 字符 |
| `host.crypto.*` | `md5` / `sha1` / `sha256` / `hmacMd5` / `hmacSha256` / `base64Encode` / `base64Decode` / `base64UrlEncode` / `urlEncode` / `aesCbcEncrypt` / `aesCbcDecrypt` / `aesEcbEncrypt` / `aesEcbDecrypt` / `randomHex` |
| `host.kv.get(key)` / `set(key, value)` / `remove(key)` | 按脚本隔离的本地存储（总量 64 KB，单值 8 KB；不进备份与迁移） |

限制：单次最多 30 个请求；响应体最大 2 MB；请求体最大 1 MB；请求头最多 30 个；最多 3 跳重定向（跨域跳转剥离 `Cookie` 与 `Authorization`）；不能设置 `Host` / `Content-Length` / `Connection` / `Transfer-Encoding` / 代理头；单次运行内存 32 MB、调用栈 1 MB、墙钟最多 60 秒。

返回值：`{ success?, summary?, tasks?, rewards?, balance? }`；`success: false` 记为失败（`summary` 作为失败原因），失败也可以直接 `throw`；`tasks` 状态取 `waiting` / `executed` / `finish` / `failed` / `skipped`。失败会按观测到的请求状态归类（超时 `stalled`、401/403 `session`、429 `rate_limit`、网络异常 `network`）。

示例：见 `examples/example-script.daily.yaml`。完整说明见仓库的 `docs/scripts.md`。

## 错误处理速查

- `VALIDATION_FAILED`：按 `details.field` / `details.message` 修 YAML；不要猜字段。配方常见：未知字段、缺少必填、步骤名不合法、GET 带 body、模板/表达式语法错误、`save_credential` 写未声明的键；脚本常见：缺少必填、`domains` 格式不对、`script` 为空或超 128 KB、`writable_credentials` 不能为 true、id 用了 `builtin-` 前缀或与配方冲突。
- `NETWORK_BLOCKED`：协议/地址被安全规则拒绝（私网、回环、非 https 等）；告诉用户不支持或请用户在 App 里显式放行 http 域名。
- `QUOTA_EXCEEDED`：降低探针/试运行频率，或让用户关闭再重新开启 Agent 模式。
- `ENABLED_RECIPE` / `ENABLED_SCRIPT`：已启用配方 / 脚本不能删；`ENABLED_SCRIPT` 也表示已启用脚本的凭据不能通过 `SET_CREDENTIAL` 修改；只能在 App 里停用/删除或先提交待确认草稿。
- `NOT_FOUND`：先 `list-recipes` / `list-scripts` 确认 id。
- `BAD_REQUEST`：参数缺失或类型不对（例如 `id`/`yaml`/`url` 不是字符串、`probe` 使用了禁用的请求头）。
- 连接断开：Agent 模式仍在时可用同一配对串重连；窗口关闭后需用户在 App 里重新开启。`PING` 返回的方法列表与 limits 是当前协议能力的准绳。
