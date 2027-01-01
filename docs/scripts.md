# 自定义脚本

自定义脚本（`heybox-script/1`）用 JavaScript 描述每天要跑的流程：请求、签到、领奖都可以按接口的真实响应自己处理。在 App 内的「添加平台 → 配方与脚本 → 脚本」粘贴或导入 YAML 后使用，与配方共用 20 个自定义位置。

## 一份可以直接跑的示例

```yaml
schema: heybox-script/1
id: demo-httpbin
name: 示例脚本
version: 1
domains:
  - httpbin.org
credential:
  cookies: []
  secrets: []
timeout_ms: 20000
note: 演示一次 GET 请求、读取 JSON 与记日志
script: |
  const res = await host.http({ url: 'https://httpbin.org/json' });
  if (res.status !== 200) {
    return { success: false, summary: '请求失败：HTTP ' + res.status };
  }
  const data = JSON.parse(res.body);
  host.log('标题', data.slideshow && data.slideshow.title);
  return {
    summary: '示例：' + (data.slideshow ? data.slideshow.title : '无标题'),
    tasks: { checkin: 'finish' }
  };
```

导入后在详情页点「试运行」可以先看结果，再启用。

## 带凭据与签名的示例

下面是一个假想接口的写法：从凭据里取 `session` 与 `secret`，给请求加 md5 签名，签到成功后返回奖励与余额。

```yaml
schema: heybox-script/1
id: demo-signed-api
name: 带签名示例
version: 1
domains:
  - api.example.com
credential:
  cookies:
    - session
  secrets:
    - secret
timeout_ms: 60000
script: |
  const ts = String(host.now);
  const sign = host.crypto.md5('ts=' + ts + '&key=' + host.credentials.secret);
  const headers = {
    'Content-Type': 'application/json',
    'X-Timestamp': ts,
    'X-Sign': sign,
    'Cookie': 'session=' + host.credentials.session
  };
  const res = await host.http({
    method: 'POST',
    url: 'https://api.example.com/daily/sign',
    headers: headers,
    body: JSON.stringify({ channel: 'app' })
  });
  const data = JSON.parse(res.body);
  if (res.status !== 200 || data.code !== 0) {
    return { success: false, summary: '签到失败：' + (data.message || ('HTTP ' + res.status)) };
  }
  const reward = data.reward || 0;
  return {
    summary: '签到成功，获得 ' + reward + ' 积分',
    tasks: { checkin: 'finish', reward: 'finish' },
    rewards: { points: reward },
    balance: data.balance
  };
```

## YAML 字段

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `schema` | 是 | 固定 `heybox-script/1` |
| `id` | 是 | 1~80 字符，字母数字与 `. _ -`，不能以符号开头；与配方共享命名空间；`builtin-` 开头保留给内置脚本 |
| `name` | 是 | 显示名，最多 40 字符 |
| `version` | 否 | 1~100000 的整数，默认 1 |
| `domains` | 是 | 允许访问的域名列表（1~50 个）：只写域名，小写、精确匹配，不含协议、端口、路径或通配符，也不接受 IP 地址 |
| `credential.cookies` | 否 | Cookie 类凭据的键名列表（各最多 64 个） |
| `credential.secrets` | 否 | 其它密钥类凭据的键名列表（各最多 64 个） |
| `timeout_ms` | 否 | 本次执行的最长墙钟时间，1000~60000 毫秒，默认 60000 |
| `note` | 否 | 说明文字，最多 500 字符 |
| `script` | 是 | 内联 JavaScript 函数体，最多 128 KB；可 `await`，接收 `host`，返回结果对象 |
| `writable_credentials` | 否 | 只有内置脚本可以写 `true`；用户脚本写了会校验失败 |

YAML 文件（含 `script`）整体不超过 256 KB；不允许锚点、别名与重复键。

## host 对象

| 成员 | 说明 |
| --- | --- |
| `host.credentials.<key>` | 用户在凭据表单里填的值；键就是 `credential` 里声明的那些 |
| `host.now` | 本次运行开始的时间（毫秒时间戳） |
| `await host.http({ method, url, headers, body })` | 发请求，返回 `{ status, headers, body }`。非 2xx 不抛异常，由脚本自己判断；`headers` 的键名是小写 |
| `await host.sleep(ms)` | 等待，单次最多 5000 毫秒，一次运行最多 20 次 |
| `host.log(...args)` | 写进 App 日志（自动脱敏）；单次最多 1000 字符，每个参数最多 200 字符 |
| `host.crypto.*` | 摘要与编码：`md5`、`sha1`、`sha256`、`hmacMd5`、`hmacSha256`、`base64Encode`、`base64Decode`、`base64UrlEncode`、`urlEncode`、`aesCbcEncrypt`、`aesCbcDecrypt`、`aesEcbEncrypt`、`aesEcbDecrypt`、`randomHex` |
| `host.kv.get(key)` / `set(key, value)` / `remove(key)` | 按脚本隔离的本地存储；只存在本机，不进历史备份与换机迁移 |
| `host.updateCredential(key, value)` | 写回凭据；只有内置脚本且声明了 `writable_credentials: true` 才可用，用户脚本调用会报错 |

### host.http 的限制

- 只允许 `https` 且端口 443，域名必须在 `domains` 里；每次跳转都会重新校验域名
- 最多 3 跳重定向；跨域跳转时会去掉 `Cookie` 与 `Authorization`
- 一次运行最多 30 个请求；响应体最大 2 MB；请求体最大 1 MB；请求头最多 30 个
- 不能自己设置 `Host`、`Content-Length`、`Connection`、`Transfer-Encoding` 与代理相关请求头
- 支持的方法：`GET`、`POST`、`PUT`、`PATCH`、`DELETE`

## 返回值

脚本返回一个对象，字段都可选：

| 字段 | 说明 |
| --- | --- |
| `success` | 布尔值；返回 `false` 记为本次执行失败，`summary` 会作为失败原因；省略或 `true` 表示成功。失败也可以直接 `throw new Error('原因')` |
| `summary` | 本次运行摘要（最多 200 字符），显示在账号详情与记录里；里面的凭据值会被替换成 `<脱敏>` |
| `tasks` | 任务状态：`{ checkin: 'finish' }`；状态取 `waiting`、`executed`、`finish`、`failed`、`skipped` |
| `rewards` | 今日奖励增量：`{ points: 10 }`；只记记录，不计入今日收益与对账 |
| `balance` | 非负整数余额，显示在账号详情 |

失败时会尽量归类（超时记为「卡住」，HTTP 401/403 记为「登录过期」，429 记为「限流」，网络异常记为「网络」，5xx 记为「服务」，其余记为「其它」），方便在记录页和 Agent 的 `TEST_SCRIPT` 结果里看出该重登还是稍后重试。

## 沙箱限制

- 每次运行都是全新的 JavaScript 运行时（QuickJS），没有 `require`、`process`、`std`，也读不到文件
- 单次运行最多 60 秒（`timeout_ms` 只能收紧），内存 32 MB，调用栈 1 MB；超时会中止并记为失败
- KV 单脚本总量 64 KB，单个值 8 KB，键最长 128 字符

## 安全说明

- 导入脚本时要核对它的域名白名单与凭据键并手动确认，之后才能试运行或启用；启用前可以试运行看结果
- **用户脚本对凭据只读**：脚本只能拿到 `credential` 里声明的键，不能写回（`host.updateCredential` 会报错），也拿不到别的账号或平台的凭据
- 日志里的凭据值会被自动隐藏，请求日志同样脱敏；脚本返回的 `summary`、错误信息和任务 / 奖励键名里的凭据值也会替换成 `<脱敏>`
- 脚本只能通过 `host.http` 访问白名单里的域名，写操作与其它网络访问都不可用
- **DNS rebinding 限制**：发请求前会先解析域名并拒绝内网、回环与云元数据地址，但系统建立连接时会再次解析 DNS。校验通过之后、真正连接之前，若该域名的 DNS 解析被换成内网地址，这一层拦不住。请只导入可信来源的脚本，并在导入时确认域名白名单

## 备份、迁移与 Agent

- 历史备份与换机迁移会带上用户脚本的 YAML（含源码）；内置脚本只记 id 与版本号
- KV 不进历史备份，也不进换机迁移
- Agent 模式也可以写脚本草稿：`LIST_SCRIPTS` / `GET_SCRIPT` / `PUT_SCRIPT` / `DELETE_SCRIPT` / `TEST_SCRIPT`（与配方方法分开，凭据共用 `SET_CREDENTIAL`）。Agent 只能写草稿，启用仍要在 App 的「脚本」Tab 里核对域名与凭据后确认；`SET_CREDENTIAL` 对脚本只作用于草稿，已启用脚本的凭据不能用 Agent 修改（返回 `ENABLED_SCRIPT`）；`PUT_SCRIPT` 的 `warnings` 会列出未使用的凭据键、未声明的凭据引用、未出现的域名等非致命提示
