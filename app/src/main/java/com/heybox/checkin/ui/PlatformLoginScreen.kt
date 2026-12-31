package com.heybox.checkin.ui

import androidx.compose.foundation.interaction.MutableInteractionSource

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.heybox.checkin.core.platform.PlatformAuthenticator
import com.heybox.checkin.core.platform.QrState
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.heybox.checkin.core.platform.kuro.KuroLoginResult
import com.heybox.checkin.core.platform.kuro.KuroSmsResult
import com.heybox.checkin.core.platform.qidian.QidianCredentials
import com.heybox.checkin.core.platform.workbuddy.WorkBuddyClient
import com.heybox.checkin.data.Platform
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberTiny
import com.heybox.checkin.ui.theme.glass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONTokener

/** 登录方式。B 站两种都支持；贴吧没有可用的短信接口，只留网页登录。 */
private enum class LoginMethod(val label: String) {
    QR("扫码"),
    PHONE("手机号"),
}

/** 网易云会检查 WebView UA 里的 "wv" 标记；用干净的手机 Chrome UA 降低被拦概率。 */
private const val UA_MOBILE_CHROME =
    "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

/** 电脑版 Chrome UA：vivo 账号登录页在手机宽度下排不下，用它拿完整的电脑版布局。 */
private const val UA_DESKTOP_CHROME =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

/** vivo 社区页：社区的会话 Cookie 只在它自己的域上，登录要靠这一跳领回来。 */
private const val VIVO_COMMUNITY_URL = "https://bbs.vivo.com.cn/newbbs/"

/**
 * 让页面以为自己在电脑浏览器里。
 *
 * 响应式登录页判移动端常看 `navigator.userAgentData.mobile`，而这个值在 Android WebView 里
 * 恒为 true：改 UA 字符串只影响站点看到的 UA，判移动端时它不看 UA。
 * 这段脚本要在文档开始前跑（页面自己的脚本之前），否则首屏已经按移动版渲染完了。
 */
private const val DESKTOP_USER_AGENT_JS = """
(function(){
  try {
    var brands = [
      {brand: 'Chromium', version: '120'},
      {brand: 'Google Chrome', version: '120'},
      {brand: 'Not:A-Brand', version: '8'}
    ];
    Object.defineProperty(Navigator.prototype, 'userAgentData', {
      configurable: true,
      get: function() {
        return {
          mobile: false,
          platform: 'Windows',
          brands: brands,
          getHighEntropyValues: function() {
            return Promise.resolve({
              mobile: false,
              platform: 'Windows',
              platformVersion: '10.0.0',
              architecture: 'x86',
              bitness: '64',
              model: '',
              uaFullVersion: '120.0.0.0',
              fullVersionList: brands,
              wow64: false
            });
          }
        };
      }
    });
  } catch (e) {}
})();
"""

/** JS Bridge 只允许在这些自家域名上挂载；外部页面一律拦掉。 */
private val SKLAND_HOSTS = setOf("skland.com", "hypergryph.com")
private val KURO_HOSTS = setOf("kurobbs.com", "kurogame.com", "kurogame.net")

private fun webHostAllowed(url: String?, domains: Set<String>): Boolean {
    if (url.isNullOrBlank() || url.startsWith("about:", ignoreCase = true)) return true
    val host = runCatching { Uri.parse(url).host?.lowercase() }.getOrNull() ?: return false
    return domains.any { host == it || host.endsWith(".$it") }
}

/**
 * 网页登录页的返回拦截：页面内的「← 返回」和系统返回共用同一套顺序——
 * 先关网页弹窗、再退 WebView 历史，没有历史才退出登录页。
 */
private class LoginBackController {
    var handler: (() -> Boolean)? = null
}

private val LocalLoginBackHandler = staticCompositionLocalOf<LoginBackController?> { null }

/**
 * 新平台的登录页。
 *
 * 小黑盒不在这里——它一直是手机号 + 验证码的原生表单，路由到这儿说明状态错了。
 */
@Composable
internal fun PlatformLoginScreen(
    platform: Platform,
    onBack: () -> Unit,
    onLoggedIn: (cookies: Map<String, String>, accountId: String, displayName: String?) -> Unit,
) {
    val backController = remember { LoginBackController() }
    // 页面内的返回按钮与系统返回走同一条路径：优先网页弹窗/历史，最后才退出登录页
    val handleBack: () -> Unit = {
        if (backController.handler?.invoke() != true) onBack()
    }
    BackHandler { handleBack() }

    if (platform == Platform.HEYBOX) {
        // 小黑盒走自己的验证码登录；给个网页只会让用户多输一遍
        LaunchedEffect(Unit) { onBack() }
        return
    }

    val context = LocalContext.current
    // 进页面先清掉旧的网页会话：不清的话一进页面就读到上一次的 Cookie，
    // 会被当成已经登录，重登也成了空转。清完再挂网页，避免旧会话先加载一遍。
    var cookiesCleared by remember(platform) { mutableStateOf(false) }
    LaunchedEffect(platform) {
        // WebStorage.deleteAllData / CookieManager 都按 UI 线程调用最稳
        PlatformAuthenticator(context).clearWebCookies()
        cookiesCleared = true
    }
    if (!cookiesCleared) return

    CompositionLocalProvider(LocalLoginBackHandler provides backController) {
    if (platform == Platform.BILIBILI) {
        BilibiliLoginScreen(onBack = handleBack, onLoggedIn = onLoggedIn)
    } else if (platform == Platform.NETEASE) {
        // 网易云扫码会被风控拦（8821），手机号是备用通道
        NeteaseLoginScreen(onBack = handleBack, onLoggedIn = onLoggedIn)
    } else if (platform == Platform.MIHOYO) {
        MihoyoLoginScreen(onBack = handleBack, onLoggedIn = onLoggedIn)
    } else if (platform == Platform.SKLAND) {
        SklandLoginScreen(onBack = handleBack, onLoggedIn = onLoggedIn)
    } else if (platform == Platform.KURO) {
        KuroLoginScreen(onBack = handleBack, onLoggedIn = onLoggedIn)
    } else if (platform == Platform.CLOUD189) {
        Cloud189LoginScreen(onBack = handleBack, onLoggedIn = onLoggedIn)
    } else if (platform == Platform.QUARK) {
        QuarkLoginScreen(onBack = handleBack, onLoggedIn = onLoggedIn)
    } else if (platform == Platform.QIDIAN) {
        QidianLoginScreen(onBack = handleBack, onLoggedIn = onLoggedIn)
    } else if (platform == Platform.WORKBUDDY) {
        WorkBuddyLoginScreen(onBack = handleBack, onLoggedIn = onLoggedIn)
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            Spacer(Modifier.height(6.dp))
            Box(modifier = Modifier.padding(horizontal = 20.dp)) {
                LoginHead(platform = platform, onBack = handleBack)
            }
            Spacer(Modifier.height(8.dp))
            WebLoginPane(
                platform = platform,
                onLoggedIn = onLoggedIn,
                note = if (platform == Platform.WEIBO) {
                    "短信验证码提示「系统错误」时，改用扫码或粘贴 Cookie"
                } else {
                    null
                },
                modifier = Modifier.weight(1f),
            )
        }
    }
    }
}

/* ------------------------------------------------------------------ B 站 */

@Composable
private fun BilibiliLoginScreen(
    onBack: () -> Unit,
    onLoggedIn: (Map<String, String>, String, String?) -> Unit,
) {
    var method by remember { mutableStateOf(LoginMethod.QR) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Spacer(Modifier.height(6.dp))
        Box(modifier = Modifier.padding(horizontal = 20.dp)) {
            LoginHead(platform = Platform.BILIBILI, onBack = onBack)
        }
        Spacer(Modifier.height(12.dp))
        Box(modifier = Modifier.padding(horizontal = 20.dp)) {
            LoginTabs(selected = method, onSelect = { method = it })
        }
        Spacer(Modifier.height(12.dp))
        when (method) {
            LoginMethod.QR -> QrLoginPane(
                platform = Platform.BILIBILI,
                onLoggedIn = onLoggedIn,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 20.dp),
            )
            LoginMethod.PHONE -> WebLoginPane(
                platform = Platform.BILIBILI,
                onLoggedIn = onLoggedIn,
                note = "未注册的手机号会被 B 站自动注册成新账号",
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun LoginTabs(selected: LoginMethod, onSelect: (LoginMethod) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Ink.raised)
            .padding(3.dp),
    ) {
        LoginMethod.entries.forEach { method ->
            SegmentedOption(
                text = method.label,
                selected = method == selected,
                modifier = Modifier.weight(1f),
            ) { onSelect(method) }
        }
    }
}

/* ------------------------------------------------------------------ 扫码 */

/** 米游社：只保留官方通行证网页登录（手机号验证码 / 扫码）。 */
@Composable
private fun MihoyoLoginScreen(
    onBack: () -> Unit,
    onLoggedIn: (Map<String, String>, String, String?) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Spacer(Modifier.height(6.dp))
        Box(modifier = Modifier.padding(horizontal = 20.dp)) {
            LoginHead(platform = Platform.MIHOYO, onBack = onBack)
        }
        Spacer(Modifier.height(10.dp))
        WebLoginPane(
            platform = Platform.MIHOYO,
            onLoggedIn = onLoggedIn,
            modifier = Modifier.weight(1f),
        )
    }
}

/** 森空岛：扫码或官方网页登录（网页登录态在 localStorage）。 */
@Composable
private fun SklandLoginScreen(
    onBack: () -> Unit,
    onLoggedIn: (Map<String, String>, String, String?) -> Unit,
) {
    var web by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Spacer(Modifier.height(6.dp))
        Box(modifier = Modifier.padding(horizontal = 20.dp)) {
            LoginHead(platform = Platform.SKLAND, onBack = onBack)
        }
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Ink.raised)
                .padding(3.dp),
        ) {
            SegmentedOption("扫码", !web, Modifier.weight(1f)) { web = false }
            SegmentedOption("网页", web, Modifier.weight(1f)) { web = true }
        }
        Spacer(Modifier.height(10.dp))
        if (web) {
            SklandWebLoginPane(onLoggedIn = onLoggedIn, modifier = Modifier.weight(1f))
        } else {
            QrLoginPane(
                platform = Platform.SKLAND,
                onLoggedIn = onLoggedIn,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 20.dp),
            )
        }
    }
}

/**
 * 天翼云盘：只扫官方的登录码。
 *
 * 扫码换到的是一对能长期续期的 token。不做账号密码（撞设备锁），也不做网页登录：
 * 手机上打开天翼的网页登录只剩「本机号码一键登录」，没有电信卡加移动数据就是白屏，
 * 桌面版的登录页又是 1200px 的居中布局，手机上要横向拖动才看得到登录框。
 */
@Composable
private fun Cloud189LoginScreen(
    onBack: () -> Unit,
    onLoggedIn: (Map<String, String>, String, String?) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Spacer(Modifier.height(6.dp))
        Box(modifier = Modifier.padding(horizontal = 20.dp)) {
            LoginHead(platform = Platform.CLOUD189, onBack = onBack)
        }
        Spacer(Modifier.height(10.dp))
        QrLoginPane(
            platform = Platform.CLOUD189,
            onLoggedIn = onLoggedIn,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 20.dp),
        )
    }
}

/** 夸克网盘：扫一次码就算登录，票据过期时会自动续。 */
@Composable
private fun QuarkLoginScreen(
    onBack: () -> Unit,
    onLoggedIn: (Map<String, String>, String, String?) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Spacer(Modifier.height(6.dp))
        Box(modifier = Modifier.padding(horizontal = 20.dp)) {
            LoginHead(platform = Platform.QUARK, onBack = onBack)
        }
        Spacer(Modifier.height(10.dp))
        QrLoginPane(
            platform = Platform.QUARK,
            onLoggedIn = onLoggedIn,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 20.dp),
        )
    }
}

/** 森空岛网页登录：自动点「登录」，登录后读 localStorage 的 cred/token。 */
@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@Composable
private fun SklandWebLoginPane(
    onLoggedIn: (Map<String, String>, String, String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val handler = remember { Handler(Looper.getMainLooper()) }
    var finished by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf<String?>(null) }
    var payload by remember { mutableStateOf<String?>(null) }
    var web by remember { mutableStateOf<WebView?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var canGoBack by remember { mutableStateOf(false) }

    LaunchedEffect(payload) {
        val raw = payload ?: return@LaunchedEffect
        if (finished) return@LaunchedEffect
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return@LaunchedEffect
        val credRaw = json.optString("cred").trim()
        val tokenRaw = json.optString("token").trim()
        if (credRaw.isBlank() || tokenRaw.isBlank()) return@LaunchedEffect
        val credJson = runCatching { JSONObject(credRaw) }.getOrNull()
        val tokenJson = runCatching { JSONObject(tokenRaw) }.getOrNull()
        val cred = credJson?.optString("cred")?.takeIf { it.isNotBlank() } ?: credRaw
        val token = tokenJson?.optString("token")?.takeIf { it.isNotBlank() }
            ?: tokenJson?.optString("signToken")?.takeIf { it.isNotBlank() }
            ?: tokenRaw
        val uid = credJson?.optString("userId").orEmpty()
            .ifBlank { tokenJson?.optString("userId").orEmpty() }
        val oauth = json.optString("oauth_token").trim()
        // 没有 OAuth token 就不算登录完成：cred 两小时就过期，
        // 没有它签到时换不了新凭据，第二天必然报「登录已过期」，
        // 用户只能每天重登一次。等带 token 的那次回调上来再收尾。
        if (oauth.isBlank()) {
            hint = "正在读取凭据…"
            return@LaunchedEffect
        }
        val cookies = buildMap {
            put("cred", cred)
            put("token", token)
            if (uid.isNotBlank()) put("user_id", uid)
            put("oauth_token", oauth)
        }
        finished = true
        onLoggedIn(
            cookies,
            uid.ifBlank {
                java.security.MessageDigest.getInstance("MD5")
                    .digest(cred.toByteArray(Charsets.UTF_8))
                    .joinToString("") { "%02x".format(it.toInt() and 0xff) }
                    .take(16)
            },
            null,
        )
    }

    fun readNow() {
        val view = web ?: return
        // 两个脚本都跑：READ 只看 localStorage，WEB 负责把 OAuth token 一起抓回来。
        // 谁先带回 oauth_token 就用谁——两个脚本都可能是先到的那个。
        fun accept(raw: String) {
            val text = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull()
            if (text.isNullOrBlank()) return
            val json = runCatching { JSONObject(text) }.getOrNull() ?: return
            if (json.optString("oauth_token").isNullOrBlank()) return
            payload = text
        }
        view.evaluateJavascript(SKLAND_WEB_JS, null)
        view.evaluateJavascript(SKLAND_READ_JS) { raw ->
            accept(raw)
            if (payload == null) {
                hint = "正在读取凭据…"
            }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            AndroidView(
                modifier = Modifier
                    .fillMaxSize()
                    .onSizeChanged { size ->
                        if (!loaded && size.width > 0 && size.height > 0) {
                            loaded = true
                            web?.loadUrl("https://www.skland.com/")
                        }
                    },
                factory = {
                    WebView(context).apply {
                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            databaseEnabled = true
                            useWideViewPort = true
                            loadWithOverviewMode = false
                            setInitialScale(45)
                            setSupportZoom(true)
                            builtInZoomControls = true
                            displayZoomControls = false
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            allowFileAccess = false
                            allowContentAccess = false
                            userAgentString = KURO_WEB_UA
                        }
                        val view = this
                        CookieManager.getInstance().apply {
                            setAcceptCookie(true)
                            setAcceptThirdPartyCookies(view, false)
                        }
                        addJavascriptInterface(object {
                            @JavascriptInterface
                            fun onAuth(value: String) {
                                handler.post { payload = value }
                            }
                        }, "HxSkland")
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView,
                                request: WebResourceRequest,
                            ): Boolean {
                                val scheme = request.url.scheme?.lowercase()
                                if (scheme != "http" && scheme != "https") return true
                                // JS Bridge 只应暴露给森空岛/鹰角自家页面；外部页面直接拦掉
                                return !webHostAllowed(request.url.toString(), SKLAND_HOSTS)
                            }

                            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                                if (!webHostAllowed(url, SKLAND_HOSTS)) {
                                    view.stopLoading()
                                    hint = "只允许在森空岛官方页面完成登录"
                                }
                            }

                            override fun onPageFinished(view: WebView, url: String?) {
                                // 返回键该退网页还是关登录页，取决于这里；canGoBack() 不是状态，
                                // 只读一次会一直是 false，于是返回键把整个登录页关掉
                                canGoBack = view.canGoBack()
                                if (webHostAllowed(url, SKLAND_HOSTS)) {
                                    view.evaluateJavascript(SKLAND_WEB_JS, null)
                                }
                            }

                            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                canGoBack = view?.canGoBack() == true
                            }
                        }
                        web = this
                    }
                },
                onRelease = { view ->
                    view.stopLoading()
                    view.destroy()
                },
            )
        }

        hint?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = Ink.error,
                fontSize = 12.sp,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.weight(1f))
            val readSource = remember { MutableInteractionSource() }
            Text(
                "我已登录",
                style = MaterialTheme.typography.bodyMedium,
                color = Ink.onInk,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
                modifier = Modifier
                    .pressScale(readSource, pressedScale = 0.94f)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Ink.ink)
                    .clickable(interactionSource = readSource) { readNow() }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }

    // 页面内的「← 返回」和系统返回都先退网页历史，没有历史才退出登录页
    val backController = LocalLoginBackHandler.current
    val view = web
    DisposableEffect(backController, view, canGoBack) {
        val handler: (() -> Boolean)? = if (view != null && canGoBack) {
            {
                if (view.canGoBack()) {
                    view.goBack()
                    true
                } else {
                    false
                }
            }
        } else {
            null
        }
        if (backController != null) backController.handler = handler
        onDispose {
            if (backController != null && backController.handler === handler) backController.handler = null
        }
    }
}

private const val SKLAND_WEB_JS = """
(function(){
  if (window.__hxSkTimer) clearInterval(window.__hxSkTimer);
  try {
    window.open = function(u){ if (u) location.href = u; return null; };
  } catch(e) {}
  var oauth = '';
  var oauthTries = 0;
  var sent = false;
  // 森空岛的 cred 只活两小时，光存它第二天签到就会被判「登录过期」。
  // 这接口返回的 content 是长期 OAuth token，存下来就能让签到自己换新 cred。
  function fetchOauth(){
    if (oauth) return;
    try {
      fetch('https://web-api.skland.com/account/info/hg', {
        credentials: 'include',
        headers: {'Accept': 'application/json'}
      }).then(function(r){ return r.json(); }).then(function(d){
        var c = d && d.data && d.data.content;
        if (c) oauth = c;
      }).catch(function(){});
    } catch(e) {}
  }
  function send(){
    try {
      if (sent) return;
      var cred = localStorage.getItem('SK_OAUTH_CRED_KEY') || '';
      var token = localStorage.getItem('SK_TOKEN_CACHE_KEY') || '';
      if (!cred || !token) return;
      // OAuth token 没拿到就再要一次，但**先等它回来再回调**。
      // 以前是「有 cred/token 就立刻回调」，oauth 是异步的、还没到，
      // 结果回调出去的那份凭据里永远没有 oauth_token —— 签到永远换不了新 cred，
      // 第二天必然报「登录已过期」。
      if (!oauth) {
        // 网络抖动会让第一次 fetch 失败：允许重试几次，别一次不成就永远拿不到
        if (oauthTries < 5) {
          oauthTries++;
          fetchOauth();
        }
        setTimeout(send, 800);
        return;
      }
      var payload = {cred: cred, token: token, oauth_token: oauth};
      sent = true;
      HxSkland.onAuth(JSON.stringify(payload));
    } catch(e) {}
  }
  function openLogin(){
    try {
      var btn = document.querySelector('.header-button');
      if (btn) {
        btn.dispatchEvent(new MouseEvent('click', {bubbles: true, cancelable: true}));
        if (typeof btn.click === 'function') btn.click();
      }
    } catch(e) {}
  }
  send();
  window.__hxSkTimer = setInterval(send, 1500);
  setTimeout(openLogin, 1200);
  setTimeout(openLogin, 3500);
})();
"""

private const val SKLAND_READ_JS = """
(function(){
  try {
    var cred = localStorage.getItem('SK_OAUTH_CRED_KEY') || '';
    var token = localStorage.getItem('SK_TOKEN_CACHE_KEY') || '';
    if (!cred || !token) return '';
    // 这里也要带上 OAuth token：cred 两小时就过期，
    // 没有它签到时换不了新凭据，第二天必然掉登录。
    // 拿不到就返回空，让上层重试——只回 cred/token 等于把问题往后拖。
    var oauth = '';
    var done = false;
    try {
      var xhr = new XMLHttpRequest();
      xhr.open('GET', 'https://web-api.skland.com/account/info/hg', false);
      xhr.withCredentials = true;
      xhr.send();
      var d = JSON.parse(xhr.responseText);
      oauth = (d && d.data && d.data.content) || '';
    } catch(e) {}
    if (!oauth) return '';
    return JSON.stringify({cred: cred, token: token, oauth_token: oauth});
  } catch(e) { return ''; }
})();
"""

/** 只有扫码一种方式的平台（森空岛旧实现保留给 QR 页签）。 */
@Composable
private fun QrLoginScreen(
    platform: Platform,
    note: String,
    onBack: () -> Unit,
    onLoggedIn: (Map<String, String>, String, String?) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Spacer(Modifier.height(6.dp))
        Box(modifier = Modifier.padding(horizontal = 20.dp)) {
            LoginHead(platform = platform, onBack = onBack)
        }
        Spacer(Modifier.height(10.dp))
        Text(
            note,
            style = NumberTiny,
            color = Ink.muted,
            fontSize = 11.sp,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        Spacer(Modifier.height(8.dp))
        QrLoginPane(
            platform = platform,
            onLoggedIn = onLoggedIn,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 20.dp),
        )
    }
}

/**
 * 网易云：扫码为主，被风控拦（8821）时切手机号。
 *
 * 手机号走官方登录页，短信、滑块、安全验证都由页面自己处理。
 */
@Composable
private fun NeteaseLoginScreen(
    onBack: () -> Unit,
    onLoggedIn: (Map<String, String>, String, String?) -> Unit,
) {
    var method by remember { mutableStateOf(LoginMethod.QR) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Spacer(Modifier.height(6.dp))
        Box(modifier = Modifier.padding(horizontal = 20.dp)) {
            LoginHead(platform = Platform.NETEASE, onBack = onBack)
        }
        Spacer(Modifier.height(12.dp))
        Box(modifier = Modifier.padding(horizontal = 20.dp)) {
            LoginTabs(selected = method, onSelect = { method = it })
        }
        Spacer(Modifier.height(12.dp))
        when (method) {
            LoginMethod.QR -> QrLoginPane(
                platform = Platform.NETEASE,
                onLoggedIn = onLoggedIn,
                onUsePhone = { method = LoginMethod.PHONE },
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 20.dp),
            )
            LoginMethod.PHONE -> WebLoginPane(
                platform = Platform.NETEASE,
                onLoggedIn = onLoggedIn,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun QrLoginPane(
    platform: Platform,
    onLoggedIn: (Map<String, String>, String, String?) -> Unit,
    onUsePhone: (() -> Unit)? = null,
    /** 只取社区凭据（stoken），不要求 ltoken；目前仅米游社补全用。 */
    stokenOnly: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val auth = remember { PlatformAuthenticator(context) }
    var qr by remember { mutableStateOf<Bitmap?>(null) }
    var state by remember { mutableStateOf<QrState>(QrState.Waiting) }
    var error by remember { mutableStateOf<String?>(null) }
    var key by remember { mutableStateOf("") }

    // 生成二维码 → 轮询 → 成功后交出凭据；过期就换一张，用户不用退出重进
    LaunchedEffect(Unit) {
        while (true) {
            if (key.isEmpty()) {
                try {
                    val (url, qrKey) = auth.qrPayload(platform)
                    key = qrKey
                    qr = withContext(Dispatchers.Default) { encodeQr(url) }
                    error = null
                } catch (e: Exception) {
                    error = e.message?.takeIf { it.isNotBlank() } ?: "二维码生成失败"
                    delay(1_500L)
                    continue
                }
            }
            val next = try {
                if (stokenOnly) {
                    auth.pollQrForStoken(platform, key)
                } else {
                    auth.pollQr(platform, key)
                }
            } catch (e: Exception) {
                QrState.Failed(e.message?.takeIf { it.isNotBlank() } ?: "网络异常")
            }
            state = next
            when (next) {
                is QrState.Success -> {
                    val cookies = next.auth.cookies
                    onLoggedIn(
                        cookies,
                        auth.accountId(platform, cookies) ?: next.auth.accountId,
                        auth.displayName(platform, cookies) ?: next.auth.displayName,
                    )
                    return@LaunchedEffect
                }
                is QrState.Expired -> {
                    key = ""
                    qr = null
                    state = QrState.Waiting
                }
                is QrState.Failed -> {
                    error = next.message
                    delay(1_200L)
                    key = ""
                    qr = null
                    state = QrState.Waiting
                }
                // 风控拒绝：换二维码也没用，停止轮询，让用户切手机号
                is QrState.Blocked -> {
                    state = next
                    return@LaunchedEffect
                }
                else -> Unit
            }
            delay(2_000L)
        }
    }

    Column(modifier = modifier) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(26.dp))
                .background(Color.White)
                .padding(20.dp),
            contentAlignment = Alignment.Center,
        ) {
            val bitmap = qr
            if (bitmap == null) {
                Text(
                    error ?: "正在取二维码…",
                    style = NumberTiny,
                    color = Color(0xFF6B7176),
                    fontSize = 12.sp,
                )
            } else {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = "登录二维码",
                    modifier = Modifier
                        .fillMaxWidth(0.72f)
                        .aspectRatio(1f),
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        Text(
            when (val s = state) {
                is QrState.Waiting -> "用${platform.label} App 扫一扫"
                is QrState.Scanned -> "已扫码，在手机上确认"
                is QrState.Success -> "登录成功"
                is QrState.Expired -> "二维码已过期，正在换一张"
                is QrState.Failed -> s.message
                is QrState.Blocked -> s.message
            },
            style = MaterialTheme.typography.bodyMedium,
            color = Ink.ink,
            fontSize = 14.sp,
        )
        if (platform == Platform.NETEASE) {
            Spacer(Modifier.height(4.dp))
            Text(
                "同一台手机装了网易云时，用另一台设备扫码",
                style = NumberTiny,
                color = Ink.muted,
                fontSize = 11.sp,
            )
        }
        if (state is QrState.Blocked && onUsePhone != null) {
            Spacer(Modifier.height(12.dp))
            val phoneSource = remember { MutableInteractionSource() }
            Text(
                "改用手机号登录 →",
                style = MaterialTheme.typography.bodyMedium,
                color = Ink.accent,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
                modifier = Modifier
                    .pressScale(phoneSource, pressedScale = 0.94f)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Ink.accent.copy(alpha = 0.12f))
                    .clickable(interactionSource = phoneSource) { onUsePhone() }
                    .padding(horizontal = 14.dp, vertical = 9.dp),
            )
        }
        if (platform == Platform.CLOUD189) {
            Spacer(Modifier.height(4.dp))
            Text(
                "小翼管家、支付宝也能扫",
                style = NumberTiny,
                color = Ink.muted,
                fontSize = 11.sp,
            )
        }
        Spacer(Modifier.weight(1f))
    }
}

/**
 * 米游社社区打卡的「补全 stoken」弹窗。
 *
 * 只补社区凭据，不替换网页登录的 ltoken；扫的是米游社 App 官方二维码。
 */
@Composable
internal fun MihoyoStokenDialog(
    onDismiss: () -> Unit,
    onStoken: (cookies: Map<String, String>, accountId: String) -> Unit,
) {
    GlassDialog(onDismissRequest = onDismiss, scrollable = true) {
        DialogTitle("扫码补全社区凭据")
        Spacer(Modifier.height(8.dp))
        DialogBody("只用于酒馆打卡，不影响已有的游戏签到。")
        Spacer(Modifier.height(10.dp))
        Box(modifier = Modifier.fillMaxWidth().height(420.dp)) {
            QrLoginPane(
                platform = Platform.MIHOYO,
                stokenOnly = true,
                onLoggedIn = { cookies, id, _ -> onStoken(cookies, id) },
                modifier = Modifier.fillMaxSize(),
            )
        }
        DialogActions(
            primary = "取消",
            onPrimary = onDismiss,
            secondary = null,
        )
    }
}

/* ------------------------------------------------------------------ 起点 */

/**
 * 起点读书：签到只在 App 福利中心里，网页端没有签到入口。
 *
 * 因此不复用 WebLoginPane，只收从起点 App 抓包得到的四项凭据。
 * QidianClient 会先解密 QDInfo / SDKSign 校验格式，再用主页面确认账号。
 */
@Composable
private fun QidianLoginScreen(
    onBack: () -> Unit,
    onLoggedIn: (Map<String, String>, String, String?) -> Unit,
) {
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var loggingIn by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    fun login() {
        if (loggingIn) return
        error = null
        val cookies = QidianCredentials.parse(text)
        val missing = listOf("QDInfo", "SDKSign", "ywkey", "ywguid").filter {
            cookies[it].isNullOrBlank()
        }
        if (missing.isNotEmpty()) {
            error = "还缺 ${missing.joinToString("、")}，检查是否复制完整"
            return
        }
        loggingIn = true
        scope.launch {
            val auth = PlatformAuthenticator(context).resolve(Platform.QIDIAN, cookies)
            loggingIn = false
            if (auth == null) {
                error = "这组凭据读不到账号，可能已经过期或复制不完整"
            } else {
                onLoggedIn(auth.cookies, auth.accountId, auth.displayName)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Spacer(Modifier.height(6.dp))
        Box(modifier = Modifier.padding(horizontal = 20.dp)) {
            LoginHead(platform = Platform.QIDIAN, onBack = onBack)
        }
        Spacer(Modifier.height(12.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            Text(
                "在起点读书 App 的「福利中心」抓包一次。",
                style = MaterialTheme.typography.bodyMedium,
                color = Ink.ink,
                fontSize = 13.sp,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "用抓包工具抓 h5.if.qidian.com 的请求，选「复制为 cURL」直接粘到下面；也可以手动填四项：\n" +
                    "· QDInfo —— Cookie\n" +
                    "· SDKSign —— 请求头\n" +
                    "· ywkey —— Cookie（会过期，过期后要重新抓）\n" +
                    "· ywguid —— Cookie",
                style = NumberTiny,
                color = Ink.muted,
                fontSize = 12.sp,
            )
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                minLines = 6,
                maxLines = 12,
                placeholder = {
                    Text(
                        "QDInfo=...; SDKSign=...; ywkey=...; ywguid=...",
                        style = NumberTiny,
                        color = Ink.muted,
                        fontSize = 11.sp,
                    )
                },
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = Ink.raised,
                    unfocusedContainerColor = Ink.raised,
                    focusedBorderColor = Ink.accent,
                    unfocusedBorderColor = Ink.line,
                    focusedTextColor = Ink.ink,
                    unfocusedTextColor = Ink.ink,
                    cursorColor = Ink.accent,
                ),
                textStyle = NumberTiny,
                modifier = Modifier.fillMaxWidth(),
            )
            error?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = Ink.error, fontSize = 12.sp)
            }
            Spacer(Modifier.height(16.dp))
            val loginSource = remember { MutableInteractionSource() }
            Text(
                if (loggingIn) "正在读取账号…" else "登录",
                style = MaterialTheme.typography.bodyMedium,
                color = Ink.onInk,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .pressScale(loginSource, pressedScale = 0.97f, enabled = !loggingIn)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (loggingIn) Ink.muted else Ink.ink)
                    .clickable(interactionSource = loginSource, enabled = !loggingIn) { login() }
                    .padding(vertical = 13.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Spacer(Modifier.height(20.dp))
        }
    }
}

/* ------------------------------------------------------------------ WorkBuddy */

/**
 * WorkBuddy 登录：走官方插件授权页，支持国内版 / 国际版。
 *
 * 打开页面前先向官方接口申请一个 `state` 和授权地址；用户在网页里登录后，
 * 授权结果由服务端按 state 记账，盒签在后台轮询把它取回来。
 * 不依赖 Cookie，国内版可用微信、手机号、QQ、邮箱登录，国际版可用 Google、Email、企业 SSO、One ID。
 */
@Composable
private fun WorkBuddyLoginScreen(
    onBack: () -> Unit,
    onLoggedIn: (Map<String, String>, String, String?) -> Unit,
) {
    val context = LocalContext.current
    val auth = remember { PlatformAuthenticator(context) }
    var region by remember { mutableStateOf(WorkBuddyClient.Region.CN) }
    var start by remember { mutableStateOf<WorkBuddyClient.LoginStart?>(null) }
    var preparing by remember { mutableStateOf(true) }
    var hint by remember { mutableStateOf<String?>(null) }
    var finished by remember { mutableStateOf(false) }
    var retryTick by remember { mutableStateOf(0) }

    LaunchedEffect(retryTick, region) {
        preparing = true
        start = null
        hint = null
        finished = false
        val next = try {
            auth.startWorkBuddyLogin(region)
        } catch (_: Exception) {
            null
        }
        preparing = false
        if (next == null) {
            hint = "申请登录授权失败，请检查网络后重试"
        } else {
            start = next
        }
    }

    val currentStart = start
    LaunchedEffect(currentStart?.state, region) {
        val state = currentStart?.state ?: return@LaunchedEffect
        val deadline = System.currentTimeMillis() + 5 * 60_000L
        while (!finished && System.currentTimeMillis() < deadline) {
            delay(2_000L)
            val resolved = try {
                auth.pollWorkBuddyLogin(state, region)
            } catch (_: Exception) {
                null
            }
            if (resolved != null) {
                finished = true
                onLoggedIn(resolved.cookies, resolved.accountId, resolved.displayName)
                return@LaunchedEffect
            }
        }
        if (!finished) {
            hint = "授权已超时，请点「重试」重新申请"
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Spacer(Modifier.height(6.dp))
        Box(modifier = Modifier.padding(horizontal = 20.dp)) {
            LoginHead(platform = Platform.WORKBUDDY, onBack = onBack)
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Ink.raised)
                .padding(3.dp),
        ) {
            WorkBuddyClient.Region.entries.forEach { option ->
                SegmentedOption(
                    text = option.label,
                    selected = option == region,
                    modifier = Modifier.weight(1f),
                ) {
                    if (region != option) region = option
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        if (preparing) {
            Text(
                "正在申请登录授权…",
                style = NumberTiny,
                color = Ink.muted,
                fontSize = 11.sp,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            Spacer(Modifier.height(8.dp))
        }
        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            if (currentStart != null) {
                key(region, currentStart.state) {
                    LoginWebView(
                        url = currentStart.authUrl,
                        // 官方授权页按电脑版布局渲染：手机 UA 下登录入口挤在窄列里，
                        // 换成电脑版 UA 后整页按桌面宽度排版，用概览模式缩进屏幕，
                        // 再给用户留一个随手放大缩小的按钮
                        userAgent = UA_DESKTOP_CHROME,
                        overviewMode = true,
                        zoomControls = true,
                        // 页面自己写的是 width=device-width，只换 UA 布局还是窄版：
                        // 把视口宽度钉成桌面宽度，它才出电脑版那套「扫码 + 其他方式」排版。
                        // 640 是实测里卡片最大、二维码又能直接扫的宽度
                        desktopViewportWidth = 640,
                        // 页面判移动端看的是 navigator.userAgentData.mobile，
                        // 这个值在 WebView 里恒为 true，只能在文档开始前改掉
                        desktopUserAgentData = true,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        hint?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = Ink.error,
                fontSize = 12.sp,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            currentStart?.let { link ->
                WorkBuddyLinkAction("复制链接") {
                    copyToClipboard(context, link.authUrl)
                    ToastCenter.show(context, "已复制授权链接", ToastKind.Info)
                }
                Spacer(Modifier.width(6.dp))
                WorkBuddyLinkAction("用浏览器打开") {
                    openUrl(context, link.authUrl)
                }
                Spacer(Modifier.width(6.dp))
            }
            Spacer(Modifier.weight(1f))
            val retrySource = remember { MutableInteractionSource() }
            Text(
                "重试",
                style = MaterialTheme.typography.bodyMedium,
                color = Ink.onInk,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
                modifier = Modifier
                    .pressScale(retrySource, pressedScale = 0.94f)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Ink.ink)
                    .clickable(interactionSource = retrySource) { retryTick += 1 }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
private fun WorkBuddyLinkAction(text: String, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = Ink.muted,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        modifier = Modifier
            .pressScale(source, pressedScale = 0.94f)
            .clip(RoundedCornerShape(999.dp))
            .background(Ink.raised)
            .clickable(interactionSource = source, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
    )
}

/* ------------------------------------------------------------------ 网页 */

/**
 * 平台自己的 H5 登录页，通栏铺满，兜底按钮放在网页下面。
 *
 * 登录成功后 Cookie 一出现就自动收，用户不用再点按钮；
 * 「我已登录」只是手动兜底，点了立刻给结果，不会像以前那样默默等 15 秒。
 */
@Composable
private fun WebLoginPane(
    platform: Platform,
    onLoggedIn: (Map<String, String>, String, String?) -> Unit,
    note: String? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val auth = remember { PlatformAuthenticator(context) }
    val scope = rememberCoroutineScope()
    var finished by remember { mutableStateOf(false) }
    var verifying by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf<String?>(null) }
    var pasteOpen by remember { mutableStateOf(false) }
    var pasteText by remember { mutableStateOf("") }
    // 同一个 Cookie 只解析一次：微博等平台未登录也可能带 SUB，反复解析会每秒打一遍接口
    var lastAttempt by remember { mutableStateOf<String?>(null) }

    fun signature(found: Pair<Map<String, String>, String>): String =
        found.second + "|" + (found.first["SUB"] ?: "") + "|" + (found.first["smzdm_id"] ?: "")

    fun submit(found: Pair<Map<String, String>, String>, force: Boolean = false) {
        if (finished) return
        val sig = signature(found)
        if (!force && lastAttempt == sig) return
        lastAttempt = sig
        finished = true
        verifying = true
        scope.launch {
            try {
                val cookies = found.first
                val resolved = auth.resolve(platform, cookies)
                // 网易云的 userId / 微博的 uid、什么值得买的 smzdm_id、vivo 社区的 uid
                // 只能查接口拿；查不到就别把 Cookie 当账号 id 存进去
                if (resolved == null &&
                    (platform == Platform.NETEASE || platform == Platform.WEIBO ||
                        platform == Platform.SMZDM || platform == Platform.VIVO ||
                        platform == Platform.ZAIMANHUA || platform == Platform.OPPO)
                ) {
                    verifying = false
                    finished = false
                    hint = when (platform) {
                        Platform.WEIBO -> "还没读到微博登录态，先在网页里完成登录"
                        Platform.SMZDM -> "还没读到什么值得买账号，确认已登录且网络正常后重试"
                        Platform.VIVO -> "还没读到 vivo社区 账号，确认已登录且网络正常后重试"
                        Platform.ZAIMANHUA -> "还没读到再漫画登录态，确认已登录且网络正常后重试"
                        Platform.OPPO -> "还没读到 OPPO商城 账号，确认已登录且网络正常后重试"
                        else -> "登录成功但读取账号失败，稍等再点「我已登录」"
                    }
                    return@launch
                }
                // resolve() 可能补出 smzdm_id、刷新 sess；必须把这份完整 Cookie 落盘
                val finalCookies = resolved?.cookies ?: cookies
                onLoggedIn(
                    finalCookies,
                    resolved?.accountId ?: auth.accountId(platform, cookies) ?: found.second,
                    resolved?.displayName,
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // 读取账号的接口可能超时/网络抖动/解析异常；不兜住的话遮罩会永远停在
                // 「正在读取账号…」，自动轮询也因 finished=true 提前退出。
                verifying = false
                finished = false
                hint = "读取账号失败，确认网络正常后再点「我已登录」"
            }
        }
    }

    // 自动盯 Cookie：页面里一登完就接管，不用用户找按钮
    LaunchedEffect(platform) {
        while (!finished) {
            delay(1_000L)
            val found = auth.cookiesFromBrowser(platform) ?: continue
            // 登录成功那一瞬间 Cookie 可能还没写全，稍等一下再读，拿最完整的一份
            delay(1_200L)
            submit(auth.cookiesFromBrowser(platform) ?: found)
        }
    }

    fun checkNow() {
        if (finished || verifying) return
        hint = null
        val found = auth.cookiesFromBrowser(platform)
        if (found == null) {
            hint = "还没读到登录凭据，先在页面里完成登录"
            return
        }
        submit(found, force = true)
    }

    Column(modifier = modifier.fillMaxSize()) {
        note?.let {
            Text(
                it,
                style = NumberTiny,
                color = Ink.muted,
                fontSize = 11.sp,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 4.dp),
            )
        }
        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            LoginWebView(
                url = auth.webLoginUrl(platform),
                // 网易云/米游社会把 WebView 默认 UA 里的 "wv" 当成风险环境，用干净的手机 Chrome UA；
                // 微博的短信登录也会因为 WebView 标记报 system error，统一用干净 UA
                userAgent = when (platform) {
                    Platform.NETEASE, Platform.MIHOYO, Platform.WEIBO -> UA_MOBILE_CHROME
                    // vivo 账号登录页在手机宽度下会把「请阅读并同意以下条款」弹窗排到屏幕外，
                    // 换成电脑版 UA：页面给的是完整的一屏布局，缩到屏幕里也能看清、双指还能放大。
                    // OPPO 商城同理：手机版只给密码登录，电脑版才有完整的登录方式。
                    Platform.VIVO, Platform.OPPO -> UA_DESKTOP_CHROME
                    else -> null
                },
                // vivo / OPPO 走电脑版布局：宽视口 + 概览模式，整页按宽度缩放到屏幕内
                overviewMode = platform == Platform.VIVO || platform == Platform.OPPO,
                // 页面内容多，给用户留一个可以随手放大缩小的按钮
                zoomControls = platform == Platform.VIVO || platform == Platform.OPPO,
                // OPPO 商城登录页是响应式的，只换 UA 仍按视口宽度出手机版：
                // 把视口钉成桌面宽度，并在页面脚本前改掉 navigator.userAgentData.mobile
                desktopViewportWidth = if (platform == Platform.OPPO) 1200 else null,
                desktopUserAgentData = platform == Platform.OPPO,
                modifier = Modifier.fillMaxSize(),
            )
            if (verifying) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Ink.canvas.copy(alpha = 0.6f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("正在读取账号…", style = NumberTiny, color = Ink.muted, fontSize = 12.sp)
                }
            }
        }

        // 兜底按钮放在网页下面而不是浮在网页上：WebView 是真正的 View，
        // 盖在它上面的 Compose 浮层收不到点击。
        hint?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = Ink.error,
                fontSize = 12.sp,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val pasteSource = remember { MutableInteractionSource() }
            Text(
                "粘贴 Cookie",
                style = NumberTiny,
                color = Ink.muted,
                fontSize = 11.sp,
                modifier = Modifier
                    .pressScale(pasteSource, pressedScale = 0.92f)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Ink.surface.copy(alpha = 0.9f))
                    .clickable(interactionSource = pasteSource) { pasteOpen = true }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
            Spacer(Modifier.weight(1f))
            val checkSource = remember { MutableInteractionSource() }
            Text(
                "我已登录",
                style = MaterialTheme.typography.bodyMedium,
                color = Ink.onInk,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
                modifier = Modifier
                    .pressScale(checkSource, pressedScale = 0.94f)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Ink.ink)
                    .clickable(interactionSource = checkSource) { checkNow() }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }

    if (pasteOpen) {
        var pasteError by remember { mutableStateOf<String?>(null) }
        GlassDialog(onDismissRequest = { pasteOpen = false }, scrollable = true) {
            DialogTitle("粘贴 Cookie")
            Spacer(Modifier.height(8.dp))
            DialogBody(
                "从浏览器开发者工具复制整段 Cookie；只要含 " +
                    when (platform) {
                        Platform.TIEBA -> "BDUSS"
                        Platform.NETEASE -> "MUSIC_U"
                        Platform.MIHOYO -> "ltoken 和 ltuid"
                        Platform.SONKWO -> "access_token 和 id"
                        Platform.WEIBO -> "SUB"
                        Platform.SMZDM -> "sess"
                        Platform.VIVO -> "refresh_token"
                        Platform.ZAIMANHUA -> "lginfo、addinfo 或 token"
                        Platform.BAIDUPAN -> "BDUSS"
                        Platform.OPPO -> "opposhop.cn 域名下的登录 Cookie（整段复制即可）"
                        else -> "SESSDATA 和 DedeUserID"
                    } + " 就行。" +
                    if (platform == Platform.NETEASE) "\nMUSIC_U 是 HttpOnly，要从请求头里复制。" else "",
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = pasteText,
                onValueChange = { pasteText = it },
                minLines = 3,
                maxLines = 6,
                placeholder = {
                    Text(
                        when (platform) {
                            Platform.TIEBA -> "BDUSS=...; STOKEN=..."
                            Platform.NETEASE -> "MUSIC_U=...; __csrf=..."
                            Platform.MIHOYO -> "ltoken=...; ltuid=...; cookie_token=..."
                            Platform.SONKWO -> "access_token=...; id=...; refresh_token=..."
                            Platform.WEIBO -> "SUB=...; SUBP=..."
                            Platform.SMZDM -> "sess=...; smzdm_id=..."
                            Platform.VIVO -> "refresh_token=...; BBS-CSRF-TOKEN=..."
                            Platform.ZAIMANHUA -> "lginfo=...; addinfo=...; token=..."
                            Platform.BAIDUPAN -> "BDUSS=...=..."
                            Platform.OPPO -> "source_type=504; s_channel=h5_m; ..."
                            else -> "SESSDATA=...; bili_jct=...; DedeUserID=..."
                        },
                        style = NumberTiny,
                        color = Ink.muted,
                        fontSize = 11.sp,
                    )
                },
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = Ink.raised,
                    unfocusedContainerColor = Ink.raised,
                    focusedBorderColor = Ink.accent,
                    unfocusedBorderColor = Ink.line,
                    focusedTextColor = Ink.ink,
                    unfocusedTextColor = Ink.ink,
                    cursorColor = Ink.accent,
                ),
                textStyle = NumberTiny,
                modifier = Modifier.fillMaxWidth(),
            )
            pasteError?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = Ink.error, fontSize = 12.sp)
            }
            DialogActions(
                primary = "登录",
                onPrimary = {
                    val cookies = parseCookieText(pasteText)
                    val ok = when (platform) {
                        Platform.TIEBA -> cookies.containsKey("BDUSS")
                        Platform.NETEASE -> cookies.containsKey("MUSIC_U")
                        Platform.MIHOYO -> {
                            val hasToken = cookies["ltoken"].isNullOrBlank().not() ||
                                cookies["ltoken_v2"].isNullOrBlank().not()
                            val hasUid = listOf("ltuid", "ltuid_v2", "account_id", "account_id_v2")
                                .any { cookies[it].isNullOrBlank().not() }
                            hasToken && hasUid
                        }
                        Platform.SONKWO -> cookies.containsKey("access_token") &&
                            cookies.containsKey("id")
                        Platform.WEIBO -> cookies.containsKey("SUB")
                        Platform.SMZDM -> cookies.containsKey("sess")
                        Platform.VIVO -> cookies.containsKey("refresh_token") ||
                            cookies.containsKey("BBS-CSRF-TOKEN")
                        Platform.ZAIMANHUA -> cookies.containsKey("lginfo") ||
                            cookies.containsKey("addinfo") ||
                            cookies.containsKey("token")
                        Platform.BAIDUPAN -> cookies.containsKey("BDUSS")
                        Platform.OPPO -> cookies.isNotEmpty()
                        else -> cookies.containsKey("SESSDATA") && cookies.containsKey("DedeUserID")
                    }
                    if (!ok) {
                        pasteError = "没找到关键 Cookie，检查是否复制完整"
                    } else if (platform == Platform.NETEASE ||
                        platform == Platform.WEIBO ||
                        platform == Platform.SMZDM ||
                        platform == Platform.VIVO ||
                        platform == Platform.ZAIMANHUA ||
                        platform == Platform.OPPO
                    ) {
                        // MUSIC_U / SUB / sess / vivo / 再漫画的会话 Cookie 不能当账号 id：先查账号信息，再交给上层落库
                        scope.launch {
                            try {
                                val resolved = auth.resolve(platform, cookies)
                                if (resolved == null) {
                                    pasteError = "这个 Cookie 读不到账号，可能已经失效"
                                } else {
                                    pasteOpen = false
                                    onLoggedIn(resolved.cookies, resolved.accountId, resolved.displayName)
                                }
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                pasteError = "读取账号失败，检查网络后再试"
                            }
                        }
                    } else {
                        pasteOpen = false
                        onLoggedIn(
                            cookies,
                            auth.accountId(platform, cookies) ?: "unknown",
                            null,
                        )
                    }
                },
                secondary = "取消",
                onSecondary = { pasteOpen = false },
            )
        }
    }
}

@Composable
private fun LoginHead(platform: Platform, onBack: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onBack, contentPadding = PaddingValues(0.dp)) {
            Text("← 返回", style = MaterialTheme.typography.bodySmall, color = Ink.muted)
        }
        Spacer(Modifier.weight(1f))
        PlatformIcon(platform = platform, iconSize = 26)
        Spacer(Modifier.width(6.dp))
        Text(
            "登录${platform.label}",
            style = MaterialTheme.typography.bodyMedium,
            color = Ink.ink,
            fontWeight = FontWeight.Medium,
            fontSize = 15.sp,
        )
    }
}

/**
 * 内嵌登录网页。
 *
 * 开启 [WebSettings.useWideViewPort]，但故意保持 [WebSettings.loadWithOverviewMode] = false：
 * 这些平台用的都是移动页，按 device-width 排版即可；桌面版页面会按 980px 排版，
 * 需要缩放的平台（如什么值得买）由 `onPageFinished` 按页面单独注入 rem 修正。
 * 同时开双指缩放，页面排版再挤也能放大看清楚。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun LoginWebView(
    url: String,
    userAgent: String? = null,
    modifier: Modifier = Modifier,
    /**
     * 是否按网页里的 viewport meta 撑开视口。
     *
     * false 时视口就是设备宽度：页面脚本算出来的根字号才对，固定在底部的弹窗也锚在可视区里。
     */
    wideViewport: Boolean = true,
    /** 概览模式：页面比视口宽时整体缩小到屏幕内（vivo 账号登录页用电脑版布局时需要）。 */
    overviewMode: Boolean = false,
    /** 是否显示页面自带的放大/缩小按钮。 */
    zoomControls: Boolean = false,
    /**
     * 强制桌面视口宽度（CSS 像素）。
     *
     * 响应式登录页的 `viewport` 常写成 `width=device-width`，于是布局永远按手机宽度排，
     * 换 UA 也不变——UA 只影响站点看到的浏览器身份。要让它出电脑版布局，得把
     * viewport 宽度改成桌面宽度，再靠 initial-scale 把整页缩进屏幕，用户再双指放大细看。
     * null 表示不动页面自己的视口。
     */
    desktopViewportWidth: Int? = null,
    /**
     * 让页面以为自己在电脑浏览器里。
     *
     * 页面判移动端常看 `navigator.userAgentData.mobile`，而这个值在 WebView 里恒为 true，
     * 改 UA 字符串没用。只能在文档开始前（页面脚本跑之前）把它改成 false，
     * 否则首屏就已经按移动版渲染完了。这里用 [WebViewCompat.addDocumentStartJavaScript]。
     */
    desktopUserAgentData: Boolean = false,
) {
    val context = LocalContext.current
    var web by remember { mutableStateOf<WebView?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var canGoBack by remember { mutableStateOf(false) }
    // vivo：通行证显示「账号中心」说明已经登录，但社区的会话 Cookie 还没下发。
    // 记一下跳转次数，回社区页走一次「社区 → 通行证 → 跳回社区」；别无限来回。
    var vivoHops by remember { mutableIntStateOf(0) }
    AndroidView(
        // 等 WebView 真正量出尺寸再加载：页面在 attach 之前拿到的视口高度是 0，
        // B 站 H5 会拿这个 0 去算布局，底部协议文字就会叠到登录按钮上。
        modifier = modifier.onSizeChanged { size ->
            if (!loaded && size.width > 0 && size.height > 0) {
                loaded = true
                // 等这一帧布局和 attach 都落定再加载：杉果的移动页用 height:100% 铺满，
                // 加载得太早会把布局视口算成 0，整页只剩下白底。
                web?.post { web?.loadUrl(url) }
            }
        },
        factory = {
            WebView(context).apply {
                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    useWideViewPort = wideViewport
                    loadWithOverviewMode = overviewMode
                    setSupportZoom(true)
                    builtInZoomControls = true
                    displayZoomControls = zoomControls
                    // H5 登录页只应加载 HTTPS 首方资源；不接受混合内容，也不让网页读本地文件
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    allowFileAccess = false
                    allowContentAccess = false
                    userAgent?.let { userAgentString = it }
                }
                val view = this
                CookieManager.getInstance().apply {
                    setAcceptCookie(true)
                    // 登录凭据只应写在当前站点；第三方 Cookie 没用到，关掉减少被跨站页面带走的风险
                    setAcceptThirdPartyCookies(view, false)
                }
                // 文档开始前注入：页面脚本跑之前就把「我是电脑浏览器」写好，
                // 否则首屏已经按移动版渲染完了，事后改也来不及。
                if (desktopUserAgentData &&
                    WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
                ) {
                    runCatching {
                        WebViewCompat.addDocumentStartJavaScript(
                            view,
                            DESKTOP_USER_AGENT_JS,
                            setOf(
                                "https://www.codebuddy.cn",
                                "https://codebuddy.cn",
                                "https://workbuddy.ai",
                                "https://www.workbuddy.ai",
                                "https://id.oppo.com",
                                "https://hd.opposhop.cn",
                                "https://msec.opposhop.cn",
                            ),
                        )
                    }
                }
                webViewClient = object : WebViewClient() {
                    // bilibili://、intent:// 这类深链在 WebView 里打不开，拦掉别让页面报错
                    override fun shouldOverrideUrlLoading(
                        view: WebView,
                        request: WebResourceRequest,
                    ): Boolean {
                        val scheme = request.url.scheme?.lowercase()
                        return scheme != "http" && scheme != "https"
                    }

                    override fun onPageFinished(view: WebView, url: String?) {
                        canGoBack = view.canGoBack()
                        // 桌面视口：把页面自己的 viewport meta 改成桌面宽度，
                        // 布局就会按电脑版排版；再用 initial-scale 把整页缩进屏幕。
                        // 实测这版 WebView 只有 initial-scale 能决定缩放（概览模式不生效），
                        // 所以缩放比按「屏幕 CSS 宽度 / 桌面宽度」现算，各个机型都对得上。
                        // 同时放开 maximum-scale / user-scalable，否则页面禁止双指放大。
                        desktopViewportWidth?.let { width ->
                            view.evaluateJavascript(
                                "(function(){var target=$width;" +
                                    "function fit(){var m=document.querySelector('meta[name=viewport]');" +
                                    "if(!m){m=document.createElement('meta');m.setAttribute('name','viewport');" +
                                    "document.head.appendChild(m);}" +
                                    "var sw=(window.screen&&window.screen.width)||window.innerWidth||target;" +
                                    "var scale=Math.min(1,sw/target);" +
                                    "var want='width='+target+', initial-scale='+(Math.round(scale*1000)/1000)+" +
                                    "', maximum-scale=5.0, user-scalable=yes';" +
                                    // 只在内容真的变了时才写：用户双指放大后别把它顶回去
                                    "if((m.getAttribute('content')||'')!==want){m.setAttribute('content',want);}}" +
                                    "fit();if(!window.__hxVpTimer){window.__hxVpTimer=setInterval(fit,500);}" +
                                    "window.setTimeout(fit,300);})()",
                                null,
                            )
                        }
                        // vivo 通行证停在「账号中心」= 已登录，但社区 Cookie 还没落到 bbs 上。
                        // 回社区页让它把会话领走；次数有上限，避免来回打转。
                        if (url != null &&
                            url.contains("passport.vivo.com.cn") &&
                            url.contains("personalCenter") &&
                            vivoHops < 3
                        ) {
                            vivoHops += 1
                            view.loadUrl(VIVO_COMMUNITY_URL)
                            return
                        }
                        // B 站 H5 的容器高度靠 100vh，而 WebView 里 vh 会解析成 0，
                        // 底部协议文字会叠到登录按钮上。按实际视口高度补一个最小高度。
                        if (webHostAllowed(url, setOf("bilibili.com"))) {
                            view.evaluateJavascript(
                                "(function(){var h=window.innerHeight;if(!h)return;" +
                                    "var s=document.getElementById('hx-vh');" +
                                    "if(!s){s=document.createElement('style');s.id='hx-vh';document.head.appendChild(s);}" +
                                    "s.textContent='.login-wrap{min-height:'+h+'px!important}';})()",
                                null,
                            )
                        }
                        // 杉果移动页整页用 vh 铺满，WebView 里 vh 同样是 0，会只剩白底。
                        // 把 html/body 撑到真实视口高度，页面内部的百分比高度就恢复正常。
                        if (webHostAllowed(url, setOf("sonkwo.cn"))) {
                            view.evaluateJavascript(
                                "(function(){var h=window.innerHeight;if(!h)return;" +
                                    "var s=document.getElementById('hx-sonkwo-vh');" +
                                    "if(!s){s=document.createElement('style');s.id='hx-sonkwo-vh';document.head.appendChild(s);}" +
                                    "s.textContent='html,body{height:'+h+'px!important;min-height:'+h+'px!important;" +
                                    "overflow:auto!important}';})()",
                                null,
                            )
                        }
                        // 什么值得买的移动页用 rem 排版（10rem = 设计宽度），但 WebView 里
                        // 页面脚本可能按物理屏宽算根字号，结果整页比视口宽。按真实视口重设一次。
                        if (webHostAllowed(url, setOf("smzdm.com"))) {
                            view.evaluateJavascript(
                                "(function(){function fit(){var w=window.innerWidth;if(!w)return;" +
                                    "document.documentElement.style.setProperty('font-size',(w/10)+'px','important');}" +
                                    "fit();setTimeout(fit,300);" +
                                    "if(!window.__hxSmzdmFit){window.__hxSmzdmFit=fit;" +
                                    "window.addEventListener('resize',fit);}})()",
                                null,
                            )
                        }
                        // vivo 账号登录页在 WebView 里要把几处排版拉回来：
                        // 1) 页面自己加 "horizontal-pad"（按平板横屏排版），内容被挤到右边只露半截；
                        // 2) 「请阅读并同意以下条款」弹窗的正文容器只按标题高度算，
                        //    协议文字和「同意并继续」按钮被排在可视区下面，用户只看到一条标题；
                        // 3) 安全验证（滑块）那层 .captcha-pop 是 absolute，挂在文档最底下，
                        //    整块被顶到屏幕外，滑块够不着；
                        // 4) 弹窗开着时页面还能滚：滑块要横向拖动，拖动会被页面滚动抢走。
                        if (webHostAllowed(url, setOf("vivo.com.cn"))) {
                            view.evaluateJavascript(
                                "(function(){function fit(){" +
                                    "var h=document.documentElement;if(!h)return;" +
                                    "h.classList.remove('horizontal-pad');h.classList.remove('pad-full');" +
                                    "h.classList.remove('vertical-pad');" +
                                    "h.style.setProperty('width','100%','important');" +
                                    // 社区页还没登录：直接去通行证（带 redirect_uri，登录完会跳回社区，
                                    // 社区自己的会话 Cookie 才会下发）
                                    "try{var lg=document.querySelector('.vp-user-login');" +
                                    "if(lg&&!sessionStorage.getItem('hx-vivo-passport')){" +
                                    "sessionStorage.setItem('hx-vivo-passport','1');" +
                                    "location.href='https://passport.vivo.com.cn/v3/web/login/authorize" +
                                    "?client_id=10&response_type=code&redirect_uri='+" +
                                    "encodeURIComponent('https://bbs.vivo.com.cn/newbbs/');}}catch(e){}" +
                                    "var open=false;" +
                                    "var ps=document.querySelectorAll('.nx-popup');" +
                                    "for(var i=0;i<ps.length;i++){var p=ps[i];" +
                                    "if(p.style.display==='none')continue;" +
                                    "open=true;" +
                                    "var t=p.querySelector('.nx-dialog-title');" +
                                    "var tt=t?(t.innerText||t.textContent||''):'';" +
                                    "if(tt.indexOf('同意')<0)continue;" +
                                    "var c=p.querySelector('.nx-dialog-content');if(!c)continue;" +
                                    // 高度只量一次：按内容高度撑开会变成「撑开→更高→再撑开」的死循环
                                    "var need=c.getAttribute('data-hx-need');" +
                                    "if(!need){need=c.scrollHeight+40;c.setAttribute('data-hx-need',need);}" +
                                    "p.style.setProperty('position','fixed','important');" +
                                    "p.style.setProperty('top','auto','important');" +
                                    "p.style.setProperty('bottom','0','important');" +
                                    "p.style.setProperty('height','auto','important');" +
                                    "var b=p.querySelector('.nx-popup-box');" +
                                    "var w=p.querySelector('.nx-dialog-squishy-wrapper');" +
                                    "if(b){b.style.setProperty('transform','none','important');" +
                                    "b.style.setProperty('animation','none','important');" +
                                    "b.style.setProperty('height',need+'px','important');}" +
                                    "if(w){w.style.setProperty('height',need+'px','important');" +
                                    "w.style.setProperty('flex','none','important');}" +
                                    "c.style.setProperty('height',(need-20)+'px','important');" +
                                    "c.style.setProperty('max-height','none','important');" +
                                    "c.style.setProperty('overflow','visible','important');" +
                                    "c.style.setProperty('flex','none','important');}" +
                                    // 安全验证（滑块）：面板挂在弹窗正文里，而正文上方有个
                                    // will-change:transform 的祖先，fixed 定位会被它接管、
                                    // 面板跑到屏幕外够不着。清掉祖先的 will-change/transform，
                                    // 再把面板钉在可视区底部居中。
                                    "var cbox=document.querySelector('.captcha-pop-box');" +
                                    "if(cbox){open=true;" +
                                    "var up=cbox.parentElement;" +
                                    "while(up&&up!==document.body){" +
                                    "if(up.style){up.style.setProperty('will-change','auto','important');" +
                                    "up.style.setProperty('transform','none','important');}" +
                                    "up=up.parentElement;}" +
                                    "cbox.style.setProperty('position','fixed','important');" +
                                    "cbox.style.setProperty('left','50%','important');" +
                                    "cbox.style.setProperty('bottom','28px','important');" +
                                    "cbox.style.setProperty('top','auto','important');" +
                                    "cbox.style.setProperty('transform','translateX(-50%)','important');" +
                                    "cbox.style.setProperty('z-index','100000','important');}" +
                                    "h.style.setProperty('overflow',open?'hidden':'auto','important');" +
                                    "if(document.body){document.body.style.setProperty('width','100%','important');" +
                                    "document.body.style.setProperty('overflow',open?'hidden':'auto','important');}}" +
                                    "fit();setTimeout(fit,300);" +
                                    "if(!window.__hxVivoFit){window.__hxVivoFit=1;" +
                                    "window.setInterval(fit,300);" +
                                    "window.addEventListener('resize',fit);}})()",
                                null,
                            )
                        }
                    }

                    override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                        canGoBack = view.canGoBack()
                    }
                }
                web = this
            }
        },
        onRelease = { view ->
            view.stopLoading()
            view.destroy()
        },
    )

    // 页面内的「← 返回」和系统返回都先退网页历史，没有历史才退出登录页
    val backController = LocalLoginBackHandler.current
    val view = web
    DisposableEffect(backController, view, canGoBack) {
        val handler: (() -> Boolean)? = if (view != null && canGoBack) {
            {
                if (view.canGoBack()) {
                    view.goBack()
                    true
                } else {
                    false
                }
            }
        } else {
            null
        }
        if (backController != null) backController.handler = handler
        onDispose {
            if (backController != null && backController.handler === handler) backController.handler = null
        }
    }
}

/** 把用户粘贴的 Cookie 字符串切成 Map。 */
private fun parseCookieText(raw: String): Map<String, String> =
    raw.split(';').mapNotNull { part ->
        val item = part.trim()
        if (!item.contains("=")) return@mapNotNull null
        val name = item.substringBefore("=").trim()
        val value = item.substringAfter("=").trim()
        if (name.isEmpty() || value.isEmpty()) null else name to value
    }.toMap()

/* ------------------------------------------------------------------ 库街区 */

private const val KURO_WEB_URL = "https://www.kurobbs.com/mc/home/9"

/** 库街区网页对手机 UA 会跳下载页，必须用桌面 UA。 */
private const val KURO_WEB_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

/**
 * 库街区：网页登录为主，手机号做备用。
 *
 * H5 发码接口现在会要求极验，纯接口走不通；网页登录页自己带极验，
 * 用户在网页里完成滑块后，我们从 localStorage 读 auth_token。
 */
@Composable
private fun KuroLoginScreen(
    onBack: () -> Unit,
    onLoggedIn: (Map<String, String>, String, String?) -> Unit,
) {
    var web by remember { mutableStateOf(true) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Spacer(Modifier.height(6.dp))
        Box(modifier = Modifier.padding(horizontal = 20.dp)) {
            LoginHead(platform = Platform.KURO, onBack = onBack)
        }
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Ink.raised)
                .padding(3.dp),
        ) {
            SegmentedOption(
                text = "网页登录",
                selected = web,
                modifier = Modifier.weight(1f),
            ) { web = true }
            SegmentedOption(
                text = "手机号",
                selected = !web,
                modifier = Modifier.weight(1f),
            ) { web = false }
        }
        Spacer(Modifier.height(10.dp))
        if (web) {
            KuroWebLoginPane(
                onLoggedIn = onLoggedIn,
                modifier = Modifier.weight(1f),
            )
        } else {
            KuroPhoneForm(onLoggedIn = onLoggedIn, modifier = Modifier.weight(1f))
        }
    }
}

/** 网页登录：自动打开登录弹窗，登录后从 localStorage 取 token。 */
@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@Composable
private fun KuroWebLoginPane(
    onLoggedIn: (Map<String, String>, String, String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val handler = remember { Handler(Looper.getMainLooper()) }
    var finished by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf<String?>(null) }
    var payload by remember { mutableStateOf<String?>(null) }
    var dialogOpen by remember { mutableStateOf(false) }
    var web by remember { mutableStateOf<WebView?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var canGoBack by remember { mutableStateOf(false) }

    LaunchedEffect(payload) {
        val raw = payload ?: return@LaunchedEffect
        if (finished) return@LaunchedEffect
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return@LaunchedEffect
        val token = json.optString("token").trim()
        if (token.isBlank()) return@LaunchedEffect
        val auth = runCatching { JSONObject(json.optString("auth")) }.getOrNull()
        val userId = auth?.optString("userId").orEmpty()
        val cookies = buildMap {
            put("token", token)
            json.optString("dc").takeIf { it.isNotBlank() }?.let { put("devcode", it) }
            json.optString("distinct_id").takeIf { it.isNotBlank() }?.let { put("distinct_id", it) }
            userId.takeIf { it.isNotBlank() }?.let { put("user_id", it) }
        }
        finished = true
        onLoggedIn(
            cookies,
            userId.ifBlank { "kuro" },
            auth?.optString("userName")?.takeIf { it.isNotBlank() },
        )
    }

    fun readNow() {
        val view = web ?: return
        view.evaluateJavascript(KURO_READ_JS) { raw ->
            val text = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull()
            if (text.isNullOrBlank()) hint = "还没读到登录态，先在网页里完成登录"
            else handler.post { payload = text }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            AndroidView(
                modifier = Modifier
                    .fillMaxSize()
                    .onSizeChanged { size ->
                        if (!loaded && size.width > 0 && size.height > 0) {
                            loaded = true
                            web?.loadUrl(KURO_WEB_URL)
                        }
                    },
                factory = {
                    WebView(context).apply {
                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            databaseEnabled = true
                            useWideViewPort = true
                            loadWithOverviewMode = false
                            setInitialScale(45)
                            setSupportZoom(true)
                            builtInZoomControls = true
                            displayZoomControls = false
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            allowFileAccess = false
                            allowContentAccess = false
                            userAgentString = KURO_WEB_UA
                        }
                        val view = this
                        CookieManager.getInstance().apply {
                            setAcceptCookie(true)
                            setAcceptThirdPartyCookies(view, false)
                        }
                        addJavascriptInterface(object {
                            @JavascriptInterface
                            fun onAuth(value: String) {
                                handler.post { payload = value }
                            }

                            @JavascriptInterface
                            fun onDialog(value: String) {
                                handler.post { dialogOpen = value == "1" }
                            }
                        }, "HxKuro")
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView,
                                request: WebResourceRequest,
                            ): Boolean {
                                val scheme = request.url.scheme?.lowercase()
                                if (scheme != "http" && scheme != "https") return true
                                // JS Bridge 只应暴露给库街区自家页面
                                return !webHostAllowed(request.url.toString(), KURO_HOSTS)
                            }

                            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                                if (!webHostAllowed(url, KURO_HOSTS)) {
                                    view.stopLoading()
                                    hint = "只允许在库街区官方页面完成登录"
                                }
                            }

                            override fun onPageFinished(view: WebView, url: String?) {
                                canGoBack = view.canGoBack()
                                if (webHostAllowed(url, KURO_HOSTS)) {
                                    view.evaluateJavascript(KURO_WEB_JS, null)
                                }
                            }

                            override fun doUpdateVisitedHistory(
                                view: WebView,
                                url: String?,
                                isReload: Boolean,
                            ) {
                                canGoBack = view.canGoBack()
                            }
                        }
                        web = this
                    }
                },
                onRelease = { view ->
                    view.stopLoading()
                    view.destroy()
                },
            )
        }

        hint?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = Ink.error,
                fontSize = 12.sp,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.weight(1f))
            val readSource = remember { MutableInteractionSource() }
            Text(
                "我已登录",
                style = MaterialTheme.typography.bodyMedium,
                color = Ink.onInk,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
                modifier = Modifier
                    .pressScale(readSource, pressedScale = 0.94f)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Ink.ink)
                    .clickable(interactionSource = readSource) { readNow() }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }

    val current = web
    // 登录弹窗是网页 DOM，不是 WebView 历史：先关弹窗，再退网页；无历史交给外层。
    // 页面内返回按钮与系统返回共用这条优先级。
    val backController = LocalLoginBackHandler.current
    DisposableEffect(backController, current, dialogOpen, canGoBack) {
        val handler: (() -> Boolean)? = when {
            current != null && dialogOpen -> {
                {
                    current.evaluateJavascript(KURO_CLOSE_JS, null)
                    dialogOpen = false
                    true
                }
            }
            current != null && canGoBack -> {
                {
                    if (current.canGoBack()) {
                        current.goBack()
                        true
                    } else {
                        false
                    }
                }
            }
            else -> null
        }
        if (backController != null) backController.handler = handler
        onDispose {
            if (backController != null && backController.handler === handler) backController.handler = null
        }
    }
}

/** 手机号验证码：有些号码/环境不会触发极验，留作备用。 */
@Composable
private fun KuroPhoneForm(
    onLoggedIn: (Map<String, String>, String, String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val auth = remember { PlatformAuthenticator(context) }
    val scope = rememberCoroutineScope()
    var phone by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var loggingIn by remember { mutableStateOf(false) }
    var countdown by remember { mutableIntStateOf(0) }
    var hint by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(countdown > 0) {
        while (countdown > 0) {
            delay(1_000L)
            countdown -= 1
        }
    }

    fun validPhone(): String? {
        val value = phone.filter(Char::isDigit)
        return value.takeIf { Regex("^1\\d{10}$").matches(it) }
    }

    fun sendCode() {
        val value = validPhone() ?: run {
            error = "请输入 11 位手机号"
            return
        }
        if (sending || countdown > 0) return
        sending = true
        error = null
        hint = null
        scope.launch {
            when (val result = auth.sendKuroSms(value)) {
                is KuroSmsResult.Sent -> {
                    countdown = 60
                    hint = "验证码已发送"
                }
                is KuroSmsResult.NeedCaptcha -> error = "库街区要求人机验证，请切到「网页登录」"
                is KuroSmsResult.Failed -> error = result.message
            }
            sending = false
        }
    }

    fun login() {
        val number = validPhone() ?: run {
            error = "请输入 11 位手机号"
            return
        }
        val sms = code.filter(Char::isDigit)
        if (sms.isEmpty() || sms.length != code.trim().length) {
            error = "请输入短信验证码"
            return
        }
        if (loggingIn) return
        loggingIn = true
        error = null
        hint = null
        scope.launch {
            when (val result = auth.loginKuro(number, sms)) {
                is KuroLoginResult.Success -> onLoggedIn(
                    result.auth.cookies,
                    result.auth.accountId,
                    result.auth.displayName,
                )
                is KuroLoginResult.Failed -> error = result.message
            }
            loggingIn = false
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .glass(24.dp)
                .padding(horizontal = 16.dp, vertical = 18.dp),
        ) {
            OutlinedTextField(
                value = phone,
                onValueChange = { phone = it.filter(Char::isDigit).take(11) },
                singleLine = true,
                placeholder = {
                    Text("手机号", style = NumberTiny, color = Ink.muted, fontSize = 12.sp)
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = Ink.raised,
                    unfocusedContainerColor = Ink.raised,
                    focusedBorderColor = Ink.accent,
                    unfocusedBorderColor = Ink.line,
                    focusedTextColor = Ink.ink,
                    unfocusedTextColor = Ink.ink,
                    cursorColor = Ink.accent,
                ),
                textStyle = NumberTiny,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it.filter(Char::isDigit) },
                    singleLine = true,
                    placeholder = {
                        Text("短信验证码", style = NumberTiny, color = Ink.muted, fontSize = 12.sp)
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = Ink.raised,
                        unfocusedContainerColor = Ink.raised,
                        focusedBorderColor = Ink.accent,
                        unfocusedBorderColor = Ink.line,
                        focusedTextColor = Ink.ink,
                        unfocusedTextColor = Ink.ink,
                        cursorColor = Ink.accent,
                    ),
                    textStyle = NumberTiny,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(10.dp))
                val codeSource = remember { MutableInteractionSource() }
                Text(
                    when {
                        sending -> "发送中…"
                        countdown > 0 -> "${countdown}s"
                        else -> "获取验证码"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (sending || countdown > 0) Ink.muted else Ink.accent,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    modifier = Modifier
                        .pressScale(codeSource, pressedScale = 0.92f, enabled = !sending && countdown == 0)
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(
                            interactionSource = codeSource,
                            enabled = !sending && countdown == 0,
                        ) { sendCode() }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }

            hint?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = Ink.muted, fontSize = 12.sp)
            }
            error?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = Ink.error, fontSize = 12.sp)
            }

            Spacer(Modifier.height(16.dp))
            val loginSource = remember { MutableInteractionSource() }
            Text(
                if (loggingIn) "正在登录…" else "登录",
                style = MaterialTheme.typography.bodyMedium,
                color = Ink.onInk,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .pressScale(loginSource, pressedScale = 0.97f, enabled = !loggingIn)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (loggingIn) Ink.muted else Ink.ink)
                    .clickable(interactionSource = loginSource, enabled = !loggingIn) { login() }
                    .padding(vertical = 13.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

/**
 * 页面加载后先尝试自动点开头像 →「立即登录」，然后持续读 localStorage。
 * 自动点不开时用户可以自己点头像，下面的「我已登录」也能手动收。
 */
private const val KURO_WEB_JS = """
(function(){
  if (window.__hxKuroTimer) clearInterval(window.__hxKuroTimer);
  if (window.__hxKuroDialogTimer) clearInterval(window.__hxKuroDialogTimer);
  function send(){
    try {
      var t = localStorage.getItem('auth_token') || '';
      if (!t) return;
      HxKuro.onAuth(JSON.stringify({
        token: t,
        auth: localStorage.getItem('auth') || '',
        dc: localStorage.getItem('dc') || '',
        distinct_id: localStorage.getItem('distinct_id') || ''
      }));
    } catch(e) {}
  }
  function openLogin(){
    try {
      var avatar = document.querySelector('.kr-avatar.cursor-pointer') ||
                   document.querySelector('.main-avatar.pointer');
      if (avatar && avatar.getBoundingClientRect().width > 0) {
        avatar.dispatchEvent(new MouseEvent('click', {bubbles: true}));
      }
      setTimeout(function(){
        var btn = document.querySelector('.personal-popover.un-login .btn');
        if (btn) btn.dispatchEvent(new MouseEvent('click', {bubbles: true}));
      }, 500);
    } catch(e) {}
  }
  function watchDialog(){
    try {
      var d = document.querySelector('.login-dialog');
      var open = !!(d && (d.offsetWidth > 0 || d.offsetHeight > 0));
      HxKuro.onDialog(open ? '1' : '0');
    } catch(e) {}
  }
  send();
  window.__hxKuroTimer = setInterval(send, 1500);
  window.__hxKuroDialogTimer = setInterval(watchDialog, 800);
  setTimeout(openLogin, 1200);
  setTimeout(openLogin, 3500);
})();
"""

/** 返回键先关网页登录弹窗。 */
private const val KURO_CLOSE_JS = """
(function(){
  try {
    var btn = document.querySelector('.login-dialog .close-btn') ||
              document.querySelector('.login-dialog .el-dialog__close');
    if (btn) btn.dispatchEvent(new MouseEvent('click', {bubbles: true}));
  } catch(e) {}
})();
"""

private const val KURO_READ_JS = """
(function(){
  try {
    var t = localStorage.getItem('auth_token') || '';
    if (!t) return '';
    return JSON.stringify({
      token: t,
      auth: localStorage.getItem('auth') || '',
      dc: localStorage.getItem('dc') || '',
      distinct_id: localStorage.getItem('distinct_id') || ''
    });
  } catch(e) { return ''; }
})();
"""