package io.github.mangi.eta.agent.browser

import android.net.Uri
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONArray
import org.json.JSONObject

/**
 * 基于 androidx.webkit DocumentStartJavaScript + WebMessageListener 的安全跨帧通信桥。
 *
 * 桥接脚本在页面任意脚本前注入到主文档与子 iframe（包括跨源 iframe）：
 * - 仅持有会话级随机 nonce，原生端拒绝一切未携带合法 nonce 或未注册协议类型的消息；
 * - 原生端不向网页暴露任何文件、Shell、配置或特权 API，仅被动聚合子帧的语义元素与执行限域动作；
 * - 主帧导航时自动失效旧子帧通道，避免过时 iframe 响应污染新页面。
 */
internal class BrowserFrameBridge {
    private data class SubFrameChannel(
        val frameId: String,
        val origin: String,
        val frameHref: String,
        val replyProxy: JavaScriptReplyProxy,
        val generation: Long,
        @Volatile var lastSeenMs: Long,
    )

    private val nonce: String = ByteArray(16).also { SecureRandom().nextBytes(it) }
        .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
    private val bridgeObjectName: String = "__etaFrameBridge_${nonce.take(8).replace('-', '_')}"
    private val frameSequence = AtomicInteger(0)
    private val requestSequence = AtomicLong(0L)
    private val generation = AtomicLong(1L)
    private val subFrames = ConcurrentHashMap<String, SubFrameChannel>()
    private val pendingRequests = ConcurrentHashMap<String, CompletableFuture<JSONObject>>()

    @Volatile
    private var attached = false

    fun attachOnMain(view: WebView) {
        if (attached) return
        val supported = runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        }.getOrDefault(false)
        if (!supported) return

        runCatching {
            WebViewCompat.addWebMessageListener(
                view,
                bridgeObjectName,
                setOf("*"),
            ) { _, message, sourceOrigin, isMainFrame, replyProxy ->
                if (!isMainFrame) {
                    handleSubFrameMessage(message.data, sourceOrigin, replyProxy)
                }
            }
            WebViewCompat.addDocumentStartJavaScript(
                view,
                buildDocumentStartScript(bridgeObjectName, nonce),
                setOf("*"),
            )
            attached = true
        }
    }

    fun onMainNavigationStarted() {
        generation.incrementAndGet()
        subFrames.clear()
        val iterator = pendingRequests.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            iterator.remove()
            entry.value.cancel(true)
        }
    }

    fun detach() {
        attached = false
        onMainNavigationStarted()
    }

    fun hasSubFrames(): Boolean = subFrames.isNotEmpty()

    /**
     * 向当前活跃的跨源子帧并行收集语义交互元素，并按主帧测得的 iframe 矩形映射到顶层视口坐标。
     */
    fun collectSubFrameElements(
        snapshotId: String,
        iframeLayouts: List<IframeViewportRect>,
        viewportWidth: Float,
        viewportHeight: Float,
        filterRole: String?,
        filterText: String?,
        timeoutMs: Long = 550L,
    ): List<BrowserSnapshotElement> {
        if (!attached || subFrames.isEmpty()) return emptyList()
        val currentGen = generation.get()
        val activeChannels = subFrames.values.filter { it.generation == currentGen }
        if (activeChannels.isEmpty()) return emptyList()

        val futures = activeChannels.mapNotNull { channel ->
            val reqId = "r${requestSequence.incrementAndGet()}"
            val future = CompletableFuture<JSONObject>()
            pendingRequests[reqId] = future
            val payload = JSONObject()
                .put("nonce", nonce)
                .put("id", reqId)
                .put("cmd", "snapshot")
                .put("snapshotId", snapshotId)
                .put("frameId", channel.frameId)
                .put("filterRole", filterRole ?: JSONObject.NULL)
                .put("filterText", filterText ?: JSONObject.NULL)
            val posted = runCatching {
                channel.replyProxy.postMessage(payload.toString())
                true
            }.getOrDefault(false)
            if (!posted) {
                pendingRequests.remove(reqId)
                subFrames.remove(channel.frameId)
                null
            } else {
                Triple(channel, reqId, future)
            }
        }

        val collected = mutableListOf<BrowserSnapshotElement>()
        val deadline = System.currentTimeMillis() + timeoutMs
        for ((channel, reqId, future) in futures) {
            val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(10L)
            val response = try {
                future.get(remaining, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
                null
            } finally {
                pendingRequests.remove(reqId)
            }
            val items = response?.optJSONArray("elements") ?: continue
            val frameRect = matchIframeRect(channel, iframeLayouts)
            val offsetX = frameRect?.left ?: 0f
            val offsetY = frameRect?.top ?: 0f
            for (index in 0 until items.length()) {
                val obj = items.optJSONObject(index) ?: continue
                val localRef = obj.optString("ref").takeIf(String::isNotBlank) ?: continue
                val cssX = obj.optDouble("x", 0.0).toFloat() + offsetX
                val cssY = obj.optDouble("y", 0.0).toFloat() + offsetY
                val cssW = obj.optDouble("width", 0.0).toFloat().coerceAtLeast(0f)
                val cssH = obj.optDouble("height", 0.0).toFloat().coerceAtLeast(0f)
                val normalized = if (viewportWidth > 0f && viewportHeight > 0f && cssW > 0f && cssH > 0f) {
                    BrowserNormalizedRect(
                        x = (cssX / viewportWidth).coerceIn(0f, 1f),
                        y = (cssY / viewportHeight).coerceIn(0f, 1f),
                        width = (cssW / viewportWidth).coerceIn(0f, 1f),
                        height = (cssH / viewportHeight).coerceIn(0f, 1f),
                    )
                } else null
                collected += BrowserSnapshotElement(
                    ref = "${channel.frameId}:$localRef",
                    role = obj.optString("role", "generic"),
                    name = obj.optString("name", ""),
                    text = obj.optString("text", ""),
                    value = if (obj.has("value") && !obj.isNull("value")) obj.optString("value") else null,
                    disabled = obj.optBoolean("disabled", false),
                    checked = if (obj.has("checked") && !obj.isNull("checked")) obj.optBoolean("checked") else null,
                    selected = if (obj.has("selected") && !obj.isNull("selected")) obj.optBoolean("selected") else null,
                    expanded = if (obj.has("expanded") && !obj.isNull("expanded")) obj.optBoolean("expanded") else null,
                    sensitive = obj.optBoolean("sensitive", false),
                    inViewport = frameRect != null || obj.optBoolean("inViewport", true),
                    cssX = cssX,
                    cssY = cssY,
                    cssWidth = cssW,
                    cssHeight = cssH,
                    normalizedRect = normalized,
                    frameId = channel.frameId,
                    frameOrigin = channel.origin,
                )
            }
        }
        return collected
    }

    /**
     * 向指定跨源子帧发送交互命令（例如 click/fill/select_option/set_checked/prepare）。
     */
    fun invokeSubFrameCommand(
        frameId: String,
        command: JSONObject,
        timeoutMs: Long = 2_500L,
    ): JSONObject? {
        val channel = subFrames[frameId] ?: return null
        if (channel.generation != generation.get()) return null
        val reqId = "r${requestSequence.incrementAndGet()}"
        val future = CompletableFuture<JSONObject>()
        pendingRequests[reqId] = future
        val envelope = JSONObject(command.toString())
            .put("nonce", nonce)
            .put("id", reqId)
        val posted = runCatching {
            channel.replyProxy.postMessage(envelope.toString())
            true
        }.getOrDefault(false)
        if (!posted) {
            pendingRequests.remove(reqId)
            subFrames.remove(frameId)
            return null
        }
        return try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
            null
        } finally {
            pendingRequests.remove(reqId)
        }
    }

    private fun handleSubFrameMessage(
        rawData: String?,
        sourceOrigin: Uri,
        replyProxy: JavaScriptReplyProxy,
    ) {
        if (rawData.isNullOrBlank() || rawData.length > MAX_BRIDGE_MESSAGE_CHARS) return
        val json = runCatching { JSONObject(rawData) }.getOrNull() ?: return
        if (json.optString("nonce") != nonce) return

        when (json.optString("type")) {
            "hello" -> {
                if (subFrames.size >= MAX_TRACKED_SUBFRAMES) return
                val existingId = json.optString("frameId").takeIf { it.isNotBlank() && subFrames.containsKey(it) }
                val frameId = existingId ?: "f${frameSequence.incrementAndGet()}"
                val origin = sourceOrigin.toString().take(160)
                val href = json.optString("href", "").take(320)
                subFrames[frameId] = SubFrameChannel(
                    frameId = frameId,
                    origin = origin,
                    frameHref = href,
                    replyProxy = replyProxy,
                    generation = generation.get(),
                    lastSeenMs = System.currentTimeMillis(),
                )
            }
            "response" -> {
                val reqId = json.optString("id")
                val pending = pendingRequests.remove(reqId) ?: return
                pending.complete(json)
            }
        }
    }

    private fun matchIframeRect(
        channel: SubFrameChannel,
        layouts: List<IframeViewportRect>,
    ): IframeViewportRect? {
        if (layouts.isEmpty()) return null
        return layouts.firstOrNull { it.src.isNotBlank() && it.src == channel.frameHref }
            ?: layouts.firstOrNull { it.origin.isNotBlank() && it.origin == channel.origin }
            ?: layouts.singleOrNull()
    }

    internal data class IframeViewportRect(
        val src: String,
        val origin: String,
        val left: Float,
        val top: Float,
        val width: Float,
        val height: Float,
    )

    internal companion object {
        private const val MAX_TRACKED_SUBFRAMES = 16
        private const val MAX_BRIDGE_MESSAGE_CHARS = 256 * 1024

        fun parseIframeLayouts(array: JSONArray?): List<IframeViewportRect> {
            if (array == null) return emptyList()
            return buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val w = obj.optDouble("width", 0.0).toFloat()
                    val h = obj.optDouble("height", 0.0).toFloat()
                    if (w <= 0f || h <= 0f) continue
                    add(
                        IframeViewportRect(
                            src = obj.optString("src", ""),
                            origin = obj.optString("origin", ""),
                            left = obj.optDouble("x", 0.0).toFloat(),
                            top = obj.optDouble("y", 0.0).toFloat(),
                            width = w,
                            height = h,
                        ),
                    )
                }
            }
        }

        /**
         * 注入到子 iframe 的最小闭包脚本：仅处理快照扫描与限域表单/点击指令，不挂全局污染变量。
         */
        internal fun buildDocumentStartScript(bridgeName: String, nonce: String): String =
            """
            (function() {
              if (window === window.top) return;
              var bridge = window[${JSONObject.quote(bridgeName)}];
              if (!bridge || typeof bridge.postMessage !== 'function') return;
              var NONCE = ${JSONObject.quote(nonce)};
              var refStore = { snapshotId: '', map: new Map() };
              var SENSITIVE = ['current-password','new-password','one-time-code','cc-number','cc-csc'];

              function isSensitive(el) {
                if (!el || !el.getAttribute) return false;
                var ac = (el.getAttribute('autocomplete') || '').toLowerCase().split(/\s+/);
                for (var i = 0; i < ac.length; i++) if (SENSITIVE.indexOf(ac[i]) >= 0) return true;
                return el.tagName === 'INPUT' && (el.getAttribute('type') || 'text').toLowerCase() === 'password';
              }
              function roleOf(el) {
                var explicit = el.getAttribute('role');
                if (explicit) return explicit;
                var tag = (el.tagName || '').toLowerCase();
                if (tag === 'a') return 'link';
                if (tag === 'button') return 'button';
                if (tag === 'select') return 'combobox';
                if (tag === 'textarea') return 'textbox';
                if (tag === 'input') {
                  var t = (el.getAttribute('type') || 'text').toLowerCase();
                  if (t === 'checkbox' || t === 'radio') return t;
                  if (t === 'button' || t === 'submit' || t === 'reset') return 'button';
                  if (t === 'search') return 'searchbox';
                  return 'textbox';
                }
                return el.isContentEditable ? 'textbox' : 'generic';
              }
              function nameOf(el) {
                var label = el.getAttribute('aria-label') || el.getAttribute('title') || el.getAttribute('placeholder') || '';
                if (!label && !isSensitive(el)) label = (el.textContent || '');
                return String(label).replace(/\s+/g, ' ').trim().slice(0, 120);
              }
              function isVisible(el) {
                if (!el || !(el instanceof Element)) return false;
                var s = getComputedStyle(el);
                if (s.display === 'none' || s.visibility === 'hidden' || s.visibility === 'collapse' || Number(s.opacity) <= 0) return false;
                var r = el.getBoundingClientRect();
                return r.width > 0 && r.height > 0 && el.getClientRects().length > 0;
              }
              function scanSnapshot(msg) {
                var sel = 'a[href],button,input:not([type="hidden"]),select,textarea,[role],[contenteditable="true"],[contenteditable=""],[tabindex],[onclick]';
                var nodes = document.querySelectorAll(sel);
                var map = new Map();
                var out = [];
                for (var i = 0; i < nodes.length && out.length < 40; i++) {
                  var el = nodes[i];
                  if (!isVisible(el)) continue;
                  var role = roleOf(el);
                  var sensitive = isSensitive(el);
                  var name = nameOf(el);
                  if (msg.filterRole && role !== msg.filterRole) continue;
                  if (msg.filterText && name.toLowerCase().indexOf(String(msg.filterText).toLowerCase()) < 0) continue;
                  var r = el.getBoundingClientRect();
                  var ref = 'e' + (out.length + 1);
                  map.set(ref, el);
                  var item = {
                    ref: ref, role: role, name: name, sensitive: sensitive,
                    disabled: Boolean(el.disabled) || el.getAttribute('aria-disabled') === 'true',
                    inViewport: r.bottom > 0 && r.right > 0 && r.top < innerHeight && r.left < innerWidth,
                    x: Math.round(r.left), y: Math.round(r.top),
                    width: Math.round(r.width), height: Math.round(r.height)
                  };
                  if (!sensitive && typeof el.value === 'string' && el.value.length > 0) item.value = el.value.slice(0, 120);
                  if ('checked' in el) item.checked = Boolean(el.checked);
                  out.push(item);
                }
                refStore = { snapshotId: String(msg.snapshotId || ''), map: map };
                return { ok: true, elements: out };
              }
              function runAction(msg) {
                var el = refStore.map.get(msg.ref);
                if (!el || !el.isConnected) return { ok: false, code: 'STALE_ELEMENT', message: '子框架元素已过期，请重新 snapshot' };
                el.scrollIntoView({ block: 'center', inline: 'center', behavior: 'instant' });
                var r = el.getBoundingClientRect();
                var sensitive = isSensitive(el);
                if (msg.cmd === 'prepare') {
                  return {
                    ok: true,
                    x: r.left + r.width / 2, y: r.top + r.height / 2,
                    rect: { x: r.left, y: r.top, width: r.width, height: r.height },
                    label: nameOf(el), sensitive: sensitive
                  };
                }
                if (msg.cmd === 'click') {
                  el.focus && el.focus();
                  el.click();
                  return { ok: true, label: nameOf(el), sensitive: sensitive };
                }
                if (msg.cmd === 'fill' || msg.cmd === 'type') {
                  el.focus();
                  var text = String(msg.text || '');
                  var nextVal = msg.cmd === 'type' ? (String(el.value || '') + text) : text;
                  if (el.isContentEditable) {
                    el.textContent = nextVal;
                  } else {
                    var proto = el.tagName.toLowerCase() === 'textarea' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
                    var desc = Object.getOwnPropertyDescriptor(proto, 'value');
                    if (desc && desc.set) desc.set.call(el, nextVal); else el.value = nextVal;
                  }
                  el.dispatchEvent(new InputEvent('input', { bubbles: true, composed: true, inputType: 'insertText', data: text }));
                  el.dispatchEvent(new Event('change', { bubbles: true, composed: true }));
                  if (msg.submit) {
                    var form = el.form || el.closest('form');
                    if (form && form.requestSubmit) form.requestSubmit();
                    else el.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', bubbles: true }));
                  }
                  return { ok: true, label: nameOf(el), sensitive: sensitive, typed_chars: text.length };
                }
                if (msg.cmd === 'set_checked') {
                  if (el.tagName !== 'INPUT' || (el.type !== 'checkbox' && el.type !== 'radio')) {
                    return { ok: false, code: 'UNSUPPORTED_ELEMENT', message: '目标不是可勾选控件' };
                  }
                  if (Boolean(el.checked) !== Boolean(msg.checked)) el.click();
                  return { ok: Boolean(el.checked) === Boolean(msg.checked), checked: Boolean(el.checked), label: nameOf(el) };
                }
                if (msg.cmd === 'select_option') {
                  if (el.tagName !== 'SELECT') return { ok: false, code: 'UNSUPPORTED_ELEMENT', message: '目标不是下拉选择框' };
                  var opt = null;
                  var opts = Array.from(el.options || []);
                  if (msg.value != null) opt = opts.find(function(o) { return o.value === msg.value; });
                  else if (msg.label != null) opt = opts.find(function(o) { return o.label === msg.label || o.text === msg.label; });
                  else if (typeof msg.index === 'number') opt = el.options.item(msg.index);
                  if (!opt) return { ok: false, code: 'ELEMENT_NOT_FOUND', message: '未找到指定下拉选项' };
                  el.selectedIndex = opt.index;
                  el.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
                  el.dispatchEvent(new Event('change', { bubbles: true, composed: true }));
                  return { ok: true, value: opt.value, label: opt.label || opt.text };
                }
                return { ok: false, code: 'INVALID_ACTION', message: '子框架不支持该命令' };
              }
              bridge.onmessage = function(ev) {
                try {
                  var msg = JSON.parse(String(ev.data || '{}'));
                  if (msg.nonce !== NONCE) return;
                  var result = msg.cmd === 'snapshot' ? scanSnapshot(msg) : runAction(msg);
                  result.type = 'response';
                  result.nonce = NONCE;
                  result.id = msg.id;
                  bridge.postMessage(JSON.stringify(result));
                } catch (e) {}
              };
              function announce() {
                try {
                  bridge.postMessage(JSON.stringify({ type: 'hello', nonce: NONCE, href: String(location.href || '').slice(0, 320) }));
                } catch (_) {}
              }
              if (document.readyState === 'loading') {
                document.addEventListener('DOMContentLoaded', announce, { once: true });
              } else {
                announce();
              }
            })();
            """.trimIndent()
    }
}
