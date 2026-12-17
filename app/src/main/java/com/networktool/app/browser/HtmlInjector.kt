package com.networktool.app.browser

import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset

/**
 * 「强制桌面宽度」的唯一可靠实现：拦截主框架 HTML，注入
 *   <meta name="viewport" content="width=1280, user-scalable=yes">
 * 让 Blink 的布局视口宽度 = 桌面宽度（媒体查询也会按桌面宽度命中），再等比缩到屏幕。
 *
 * 为什么不用 WebView#setInitialScale：Chromium 150 上是空实现（实测仍按设备宽度排版）；
 * 为什么不用自定义密度 Context：Chromium 的 dsf 取自 Display，不读 Context 的 Resources。
 *
 * 限制（都选择「交还给 Chromium 原生处理」，不硬来）：
 *  - 只处理主框架、GET、200、text/html、< 3MB；
 *  - 路径不变的重定向（http→https、加 www）自己跟随，否则交还 Chromium；
 *  - 4xx/5xx、POST、非 HTML 一律返回 null，避免相对路径、表单、下载出问题；
 *  - 自己转发 Cookie 并把 Set-Cookie 写回 CookieManager，登录态不受影响。
 *  - 万一注入没走到（缓存、路径变化的重定向），MainActivity 会在 onPageFinished
 *    排版宽度会退回 Chromium 默认的 980px（只记日志，不再用 JS 兜底）。
 */
object HtmlInjector {

    private const val MAX_BYTES = 3 * 1024 * 1024
    private const val MAX_REDIRECTS = 8
    private val SKIP_HEADERS = setOf(
        "accept-encoding", "connection", "host", "content-length", "cookie", "te",
        "upgrade-insecure-requests",
        // 关键：必须去掉条件请求头，否则服务器回 304、我们只能返回 null，
        // Chromium 用缓存里的原始 HTML（没有我们的 viewport），排版退回 980px
        "if-none-match", "if-modified-since", "if-range"
    )
    private val VIEWPORT_META = Regex(
        "<meta[^>]+name\\s*=\\s*[\"']?viewport[\"']?[^>]*>",
        RegexOption.IGNORE_CASE
    )
    private val HEAD_TAG = Regex("<head[^>]*>", RegexOption.IGNORE_CASE)
    private val BASE_TAG = Regex("<base[^>]*>", RegexOption.IGNORE_CASE)
    private val CHARSET_IN_HTML = Regex(
        "charset\\s*=\\s*[\"']?([a-zA-Z0-9_\\-]+)",
        RegexOption.IGNORE_CASE
    )

    fun intercept(
        request: WebResourceRequest,
        viewportWidth: Int,
        dark: Boolean = false,
        /** 桌面模式（强制缩放 + 桌面 UA）：连 Client Hints 和触摸指纹一起伪装 */
        desktop: Boolean = false,
        /** 虚拟桌面窗口高度（CSS px） */
        viewportHeight: Int = 0,
        /** 设置里开了「忽略 HTTPS 证书错误」：自签名站点也照样抓取并注入 */
        ignoreSsl: Boolean = false,
        /** 设备型号模拟：0=电脑 1=手机 2=平板（决定 Client Hints） */
        deviceModel: Int = 0
    ): WebResourceResponse? {
        if (!request.isForMainFrame) return null
        if (!request.method.equals("GET", ignoreCase = true)) return null
        val originUrl = request.url.toString()
        if (!originUrl.startsWith("http://") && !originUrl.startsWith("https://")) return null

        val firstUrl = originUrl
        var url = originUrl
        var finalUrl = originUrl
        var hops = 0
        /** 已经做过一次「清 Cookie 回到桌面地址重试」 */
        var cleanRetry = false
        var skipCookies = false
        var conn: HttpURLConnection? = null
        // JS 跳转（location.replace('https://m.xxx.com')）或从搜索结果直接点进手机版地址时，
        // 这里看到的就已经是 m.* / /mobile 了，不会走下面的 302 分支 —— 先就地改回桌面版。
        // 同一站点 10 秒内只纠正一次：站点若又跳回手机版，就按它来，避免来回死循环。
        if (desktop) {
            rewriteMobileUrl(url)?.let { desk ->
                BrowserLog.w("Inject", "直接请求了手机版地址，改回桌面版 $url -> $desk")
                url = desk
                finalUrl = desk
            }
        }
        try {
            // 自己跟随「路径不变」的重定向（baidu.com → www.baidu.com 这种）：
            // 交给 Chromium 跟的话，目标请求不会再进 shouldInterceptRequest，
            // 页面就只能用 Chromium 默认的 980px 排版。
            while (true) {
                conn = openConnection(url, request, desktop, skipCookies, ignoreSsl, deviceModel)
                val code = conn.responseCode
                if (code in 300..399) {
                    val next = conn.getHeaderField("Location")
                        ?.let { loc -> runCatching { URL(URL(url), loc).toString() }.getOrNull() }
                    if (next == null || hops >= MAX_REDIRECTS) {
                        BrowserLog.d("Inject", "跳过：$code 无法跟随 $url")
                        return null
                    }
                    // 路径变化的跳转交还 Chromium：地址栏要跟着变，否则 SPA 按 location.pathname
                    // 路由（hao123 的 /hao-ai/、很多单页应用）会渲染空白。
                    // Chromium 跟随后会用新地址再次进 shouldInterceptRequest，照样注入。
                    if (pathOf(next) != pathOf(url) && canMetaJump(url)) {
                        // 路径变化：不能自己跟随（否则地址栏停在旧路径，SPA 按 pathname 路由会空白），
                        // 也不能 return null（Chromium 跟随后不会再进 shouldInterceptRequest，
                        // 注入就丢了）。这里回一个 meta refresh 让浏览器重新导航一次：
                        // 地址栏更新、新地址也会重新走注入。
                        BrowserLog.i("Inject", "路径变化，meta 跳转 $url -> $next")
                        // 这个 302 上的 Set-Cookie 也要写回，否则会话 Cookie 会丢
                        storeCookies(url, conn)
                        val jump = "<!doctype html><meta charset=\"utf-8\">" +
                            "<meta http-equiv=\"refresh\" content=\"0;url=" +
                            next.replace("\"", "%22") + "\"><title>跳转中…</title>"
                        return WebResourceResponse(
                            "text/html", "utf-8",
                            ByteArrayInputStream(jump.toByteArray(Charsets.UTF_8))
                        )
                    }
                    // 站点把桌面请求判成手机版（302 到 m.* / /mobile）：清掉该站点的 Cookie，
                    // 回到**最初的桌面地址**重试一次（不带 Cookie）。
                    // 不做站点名判断：任何「桌面地址 → 手机地址」的跳转都走这条通用路径。
                    if (desktop && isMobileUrl(next) && !cleanRetry) {
                        cleanRetry = true
                        clearCookiesFor(firstUrl)
                        skipCookies = true
                        BrowserLog.w(
                            "Inject",
                            "被判定为手机版，清 Cookie 重试桌面地址 $next -> $firstUrl"
                        )
                        storeCookies(url, conn)
                        runCatching { conn.disconnect() }
                        conn = null
                        url = firstUrl
                        hops++
                        continue
                    }
                    storeCookies(url, conn)
                    BrowserLog.d("Inject", "跟随 $code -> $next")
                    runCatching { conn.disconnect() }
                    conn = null
                    url = next
                    finalUrl = next
                    hops++
                    continue
                }
                break
            }

            val finalConn = conn!!
            if (desktop && isMobileUrl(url)) {
                // 链尾落在 m.*：不要把手机版 HTML 当成桌面版返回（否则地址是 www、内容是手机版）
                BrowserLog.w("Inject", "重定向落到手机版，放弃注入 $url")
                return null
            }
            if (finalConn.responseCode != 200) {
                BrowserLog.i("Inject", "跳过注入：HTTP ${finalConn.responseCode} $url")
                return null
            }
            val contentType = finalConn.contentType
            if (contentType == null) {
                BrowserLog.i("Inject", "跳过注入：无 Content-Type $url")
                return null
            }
            if (!contentType.contains("text/html", ignoreCase = true)) {
                BrowserLog.i("Inject", "跳过注入：类型 $contentType $url")
                return null
            }
            if (finalConn.contentLengthLong > MAX_BYTES) {
                BrowserLog.i("Inject", "跳过注入：体积 ${finalConn.contentLengthLong} $url")
                return null
            }

            storeCookies(url, finalConn)

            val raw = finalConn.inputStream.use { readAtMost(it, MAX_BYTES) }
            if (raw == null) {
                BrowserLog.d("Inject", "跳过：读取超过 ${MAX_BYTES}B $url")
                return null
            }
            val charset = charsetOf(contentType, raw)
            val html = String(raw, charset)
            val injected = injectViewport(
                html, viewportWidth, dark, desktop, finalUrl, originUrl, viewportHeight,
                deviceModel
            )
                .toByteArray(charset)
            BrowserLog.d(
                "Inject",
                "注入 width=$viewportWidth ${html.length}->${injected.size}B $url" +
                    if (finalUrl != originUrl) " (base=$finalUrl)" else ""
            )
            return WebResourceResponse(
                contentType.substringBefore(';').trim(),
                charset.name(),
                ByteArrayInputStream(injected)
            ).apply {
                // 注入过的 HTML 不进 Chromium 缓存：否则之后命中缓存时拿到的是未注入版本，
                // 排版会退回 device-width（SPA 还会按 location.pathname 渲染空白）
                setResponseHeaders(mapOf("Cache-Control" to "no-store"))
            }
        } catch (t: Throwable) {
            BrowserLog.w("Inject", "注入异常 ${t.javaClass.simpleName}: ${t.message} $url")
            return null
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    /** 忽略证书错误时用：接受任意证书（只在设置打开时生效） */
    private val trustAllContext: javax.net.ssl.SSLContext by lazy {
        javax.net.ssl.SSLContext.getInstance("TLS").apply {
            init(
                null,
                arrayOf(object : javax.net.ssl.X509TrustManager {
                    override fun checkClientTrusted(
                        chain: Array<out java.security.cert.X509Certificate>?,
                        authType: String?
                    ) = Unit

                    override fun checkServerTrusted(
                        chain: Array<out java.security.cert.X509Certificate>?,
                        authType: String?
                    ) = Unit

                    override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> =
                        emptyArray()
                }),
                java.security.SecureRandom()
            )
        }
    }

    private fun openConnection(
        url: String,
        request: WebResourceRequest,
        desktop: Boolean = false,
        skipCookies: Boolean = false,
        ignoreSsl: Boolean = false,
        deviceModel: Int = 0
    ): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            if (ignoreSsl && this is javax.net.ssl.HttpsURLConnection) {
                runCatching {
                    sslSocketFactory = trustAllContext.socketFactory
                    setHostnameVerifier { _, _ -> true }
                }
            }
            instanceFollowRedirects = false
            connectTimeout = 12000
            readTimeout = 12000
            requestMethod = "GET"
            request.requestHeaders.forEach { (name, value) ->
                val lower = name.lowercase()
                if (lower in SKIP_HEADERS) return@forEach
                // 桌面模式下 sec-ch-ua* 全部丢掉，下面统一覆盖成桌面值：
                // 真机会带上 model/arch/platform-version 这些字段，站点一眼看出是手机
                if (desktop && lower.startsWith("sec-ch-ua")) return@forEach
                runCatching { setRequestProperty(name, value) }
            }
            // WebView 会按真机发 Client Hints（sec-ch-ua-mobile: ?1 / platform: "Android"），
            // 站点（百度地图、hao123 等）据此直接回手机版页面 —— 光改 UA 字符串没用。
            // 桌面模式把这些头覆盖成桌面值（纯请求头，不改页面）。
            if (desktop) runCatching { applyClientHints(this, deviceModel) }
            if (!skipCookies) {
                CookieManager.getInstance().getCookie(url)?.let { setRequestProperty("Cookie", it) }
            }
            connect()
        }

    /**
     * 按「设备型号模拟」发 Client Hints（纯请求头，不改页面）：
     *  - 电脑：mobile=?0 / platform=Windows / model="" / arch=x86 / bitness=64 / pv=10.0.0
     *  - 手机：mobile=?1 / platform=Android / model=SM-G991B / pv=13.0.0
     *  - 平板：mobile=?0 / platform=Android / model=SM-T870 / pv=13.0.0
     * WebView 自带的 sec-ch-ua-*（含真机型号）在 openConnection 里已被丢弃，这里统一覆盖。
     */
    private fun applyClientHints(conn: HttpURLConnection, deviceModel: Int) {
        val phone = deviceModel == Prefs.DEVICE_PHONE
        val tablet = deviceModel == Prefs.DEVICE_TABLET
        val mobileOs = phone || tablet
        conn.setRequestProperty("sec-ch-ua-mobile", if (phone) "?1" else "?0")
        conn.setRequestProperty("sec-ch-ua-platform", if (mobileOs) "\"Android\"" else "\"Windows\"")
        conn.setRequestProperty(
            "sec-ch-ua",
            "\"Chromium\";v=\"131\", \"Google Chrome\";v=\"131\", \"Not_A Brand\";v=\"24\""
        )
        conn.setRequestProperty(
            "sec-ch-ua-model",
            when {
                phone -> "\"SM-G991B\""
                tablet -> "\"SM-T870\""
                else -> "\"\""
            }
        )
        conn.setRequestProperty(
            "sec-ch-ua-platform-version",
            if (mobileOs) "\"13.0.0\"" else "\"10.0.0\""
        )
        if (!mobileOs) {
            conn.setRequestProperty("sec-ch-ua-arch", "\"x86\"")
            conn.setRequestProperty("sec-ch-ua-bitness", "\"64\"")
            conn.setRequestProperty("sec-ch-ua-wow64", "?0")
        }
        conn.setRequestProperty(
            "sec-ch-ua-full-version-list",
            "\"Chromium\";v=\"131.0.0.0\", \"Google Chrome\";v=\"131.0.0.0\", " +
                "\"Not_A Brand\";v=\"24.0.0.0\""
        )
        conn.setRequestProperty("device-memory", if (mobileOs) "4" else "8")
    }

    private fun storeCookies(url: String, conn: HttpURLConnection) {
        conn.headerFields["Set-Cookie"]?.forEach { cookie ->
            runCatching { CookieManager.getInstance().setCookie(url, cookie) }
        }
    }

    private fun pathOf(url: String): String = runCatching { URL(url).path ?: "" }.getOrDefault("")

    /**
     * 清掉某站点自己的 Cookie。
     * 站点常把「你是手机」写进 Cookie（hao123 就是这样），清了它才会重新按 UA 判定。
     */
    private fun clearCookiesFor(url: String) {
        runCatching {
            val cm = CookieManager.getInstance()
            val cookies = cm.getCookie(url).orEmpty()
            if (cookies.isBlank()) return@runCatching
            val host = URL(url).host.orEmpty()
            val domain = "." + host.removePrefix("www.")
            cookies.split(';').forEach { part ->
                val name = part.substringBefore('=').trim()
                if (name.isEmpty()) return@forEach
                cm.setCookie(url, "$name=; Max-Age=0; Path=/")
                cm.setCookie(url, "$name=; Max-Age=0; Path=/; Domain=$domain")
            }
            cm.flush()
            BrowserLog.i("Inject", "已清除 $host 的 Cookie，重新按桌面版请求")
        }
    }

    /**
     * 手机版地址 → 桌面地址（带频率守卫）。返回 null 表示不该改（不是手机版 / 刚改过）。
     * MainActivity 的 shouldOverrideUrlLoading 和 intercept 共用这一份判断。
     */
    fun rewriteMobileUrl(url: String): String? {
        if (!isMobileUrl(url)) return null
        if (!canFixMobile(hostOf(url))) return null
        return desktopEquivalent(url)?.takeIf { it != url }
    }

    /** 同一个站点 10 秒内只纠正一次，防止「跳回手机版 → 再改回」来回死循环 */
    private val mobileFixAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun canFixMobile(host: String): Boolean {
        val now = System.currentTimeMillis()
        val last = mobileFixAt[host] ?: 0L
        if (now - last < 10_000L) return false
        mobileFixAt[host] = now
        return true
    }

    /** 同一地址 8 秒内只做一次 meta 跳转：A→B→A 这种互跳不会把标签页刷成死循环 */
    private val metaJumpAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun canMetaJump(url: String): Boolean {
        val now = System.currentTimeMillis()
        val last = metaJumpAt[url] ?: 0L
        if (now - last < 8_000L) return false
        metaJumpAt[url] = now
        return true
    }

    private fun hostOf(url: String): String = runCatching { URL(url).host.orEmpty() }.getOrDefault("")

    /** 明显是手机版地址：m.xxx.com、/mobile/ 路径 */
    private fun isMobileUrl(url: String): Boolean = runCatching {
        val u = URL(url)
        val host = u.host.orEmpty()
        host.startsWith("m.") || u.path.orEmpty().contains("/mobile", ignoreCase = true)
    }.getOrDefault(false)

    /** 手机版地址对应的桌面地址：m.hao123.com → www.hao123.com/；…/mobile/… → 站点根 */
    private fun desktopEquivalent(url: String): String? = runCatching {
        val u = URL(url)
        val host = u.host.orEmpty()
        if (host.startsWith("m.")) {
            URL(u.protocol, "www." + host.removePrefix("m."), u.port, "/").toString()
        } else {
            URL(u.protocol, host, u.port, "/").toString()
        }
    }.getOrNull()

    /** 去掉原有 viewport meta，插入我们的；同时强制允许捏合缩放 */
    fun injectViewport(
        html: String,
        width: Int,
        dark: Boolean = false,
        desktop: Boolean = false,
        finalUrl: String = "",
        originUrl: String = "",
        height: Int = 0,
        /** 设备型号模拟：0=电脑（注入桌面指纹） */
        deviceModel: Int = 0
    ): String {
        // 电脑模式禁止网页自己缩放（user-scalable=no）；手机模式保留捏合
        val meta = "<meta name=\"viewport\" content=\"width=$width, user-scalable=" +
            (if (desktop) "no" else "yes") + "\">"
        val cleaned = VIEWPORT_META.replace(html, "")
        // 跟随重定向后文档 URL 仍是原始地址：补 <base> 让相对路径按最终地址解析
        val base = if (finalUrl.isNotEmpty() && finalUrl != originUrl && !BASE_TAG.containsMatchIn(cleaned)) {
            "<base href=\"" + finalUrl.replace("\"", "%22") + "\">"
        } else {
            ""
        }
        // 只插 viewport meta（和重定向后的 base）+（桌面型号时）设备指纹脚本；
        // 不注入任何 CSS、不改页面内容。
        val shim = if (desktop && deviceModel == 0) deviceShim(width, height) else ""
        val head = meta + base + shim
        val headEnd = HEAD_TAG.find(cleaned)?.range?.last?.plus(1)
        return if (headEnd != null && headEnd > 0) {
            cleaned.substring(0, headEnd) + head + cleaned.substring(headEnd)
        } else {
            head + cleaned
        }
    }

    /**
     * 桌面设备指纹（只读，不改页面内容/样式）。
     *
     * UA / Client Hints 是桌面，但 JS 里 maxTouchPoints=5、screen=386×837、pointer: coarse
     * 一眼就是手机 —— 百度贴吧这类风控会因此弹「安全验证」，验证完还按手机版给你。
     * 这里把 JS 侧的关键指纹也对齐成 Windows 桌面，前后一致。
     */
    fun deviceShim(width: Int = 1920, height: Int = 1080): String {
        val w = width.coerceAtLeast(320)
        val h = if (height > 0) height else (w * 9 / 16).coerceAtLeast(720)
        return "<script>" + DEVICE_SHIM_JS
            .replace("__SCREEN_W__", w.toString())
            .replace("__SCREEN_H__", h.toString()) + "</script>"
    }

    private const val DEVICE_SHIM_JS = """
(function(){try{
var d=function(o,k,v){try{Object.defineProperty(o,k,{get:function(){return v},configurable:true})}catch(e){}};
d(navigator,'maxTouchPoints',0);
['ontouchstart','ontouchmove','ontouchend','ontouchcancel'].forEach(function(k){
  var o=window;while(o){try{delete o[k]}catch(e){}o=Object.getPrototypeOf(o)}});
d(navigator,'platform','Win32');
try{
  d(screen,'width',__SCREEN_W__);d(screen,'height',__SCREEN_H__);
  d(screen,'availWidth',__SCREEN_W__);d(screen,'availHeight',__SCREEN_H__);
  d(screen,'colorDepth',24);d(screen,'pixelDepth',24);
  d(screen,'orientation',{type:'landscape-primary',angle:90,onchange:null,
    lock:function(){return Promise.reject()},unlock:function(){}});
}catch(e){}
try{d(window,'outerWidth',__SCREEN_W__);d(window,'outerHeight',__SCREEN_H__)}catch(e){}
try{d(window,'devicePixelRatio',1)}catch(e){}
try{d(window,'orientation',undefined)}catch(e){}
try{
  var mm=window.matchMedia&&window.matchMedia.bind(window);
  if(mm){window.matchMedia=function(q){var s=String(q);
    if(/pointer\s*:\s*coarse|hover\s*:\s*none/i.test(s)){
      return{media:q,matches:false,onchange:null,addListener:function(){},removeListener:function(){},
      addEventListener:function(){},removeEventListener:function(){},dispatchEvent:function(){return false}};}
    if(/pointer\s*:\s*fine|hover\s*:\s*hover/i.test(s)){
      return{media:q,matches:true,onchange:null,addListener:function(){},removeListener:function(){},
      addEventListener:function(){},removeEventListener:function(){},dispatchEvent:function(){return false}};}
    return mm(q);};}
}catch(e){}
try{d(navigator,'plugins',[{name:'PDF Viewer'},{name:'Chrome PDF Viewer'},
  {name:'Chromium PDF Viewer'},{name:'Microsoft Edge PDF Viewer'},{name:'WebKit built-in PDF'}])}catch(e){}
try{d(navigator,'deviceMemory',8)}catch(e){}
try{d(navigator,'hardwareConcurrency',8)}catch(e){}
try{d(navigator,'connection',{effectiveType:'4g',rtt:50,downlink:10,saveData:false,type:'wifi'})}catch(e){}
// WebView 95 没有 navigator.userAgentData，而 UA 报的是 Chrome 131 —— 缺少这个对象
// 本身就是「不是真 Chrome 131」的强信号（百度风控会因此弹验证），这里补一个完整的假对象。
try{
  var brands=[{brand:'Chromium',version:'131'},{brand:'Google Chrome',version:'131'},
    {brand:'Not_A Brand',version:'24'}];
  var hev=function(){return Promise.resolve({architecture:'x86',bitness:'64',brands:brands,
    fullVersionList:[{brand:'Chromium',version:'131.0.0.0'},{brand:'Google Chrome',version:'131.0.0.0'},
      {brand:'Not_A Brand',version:'24.0.0.0'}],
    mobile:false,model:'',platform:'Windows',platformVersion:'10.0.0',uaFullVersion:'131.0.0.0'});};
  var fake={brands:brands,mobile:false,platform:'Windows',getHighEntropyValues:hev,
    toJSON:function(){return {brands:brands,mobile:false,platform:'Windows'}}};
  // WebView 150 的 userAgentData 属性不可配置，直接改 mobile/platform 会静默失败
  // （日志里出现 uaData=true/Android）；这里替换整个 Navigator.prototype getter。
  try{Object.defineProperty(Navigator.prototype,'userAgentData',
    {get:function(){return fake},configurable:true});}catch(e){}
  try{d(navigator,'userAgentData',fake);}catch(e){}
}catch(e){}
}catch(e){}})();
"""

    private fun readAtMost(stream: java.io.InputStream, limit: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = stream.read(buffer)
            if (n < 0) break
            total += n
            if (total > limit) return null
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private fun charsetOf(contentType: String, bytes: ByteArray): Charset {
        val fromHeader = Regex("charset\\s*=\\s*[\"']?([a-zA-Z0-9_\\-]+)", RegexOption.IGNORE_CASE)
            .find(contentType)?.groupValues?.getOrNull(1)
        val fromHtml = CHARSET_IN_HTML.find(
            String(bytes, 0, minOf(bytes.size, 2048), Charsets.ISO_8859_1)
        )?.groupValues?.getOrNull(1)
        val name = fromHeader ?: fromHtml
        if (name != null) {
            runCatching { return Charset.forName(name) }
        }
        return Charsets.UTF_8
    }
}
