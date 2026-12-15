package io.github.mangi.eta.agent.browser

import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * Browser 2.0 语义快照、9 点遮挡检测、视觉周边探测、表单控件交互与增量回执脚本。
 *
 * 与 [BrowserDomScripts] 保持职责分离：
 * - [BrowserDomScripts] 保留原有正文提取与基础兼容脚本合同；
 * - 本文件提供穿透 open Shadow DOM + 同源 iframe 的短 Ref 快照与精准交互脚本。
 */
internal object BrowserSnapshotScript {

    /**
     * 抓取结构化语义快照，并在页面内存中登记 `snapshotId -> Map<ref, Element>`，不污染真实 DOM。
     */
    fun captureSnapshot(
        snapshotId: String,
        scope: String = "viewport",
        filterRole: String? = null,
        filterText: String? = null,
        offset: Int = 0,
        limit: Int = 90,
    ): String {
        val idLit = JSONObject.quote(snapshotId)
        val scopeLit = JSONObject.quote(scope)
        val roleLit = filterRole?.let(JSONObject::quote) ?: "null"
        val textLit = filterText?.let(JSONObject::quote) ?: "null"
        val safeOffset = offset.coerceAtLeast(0)
        val safeLimit = limit.coerceIn(1, 200)
        return """
        (function() {
          var SNAPSHOT_ID = $idLit;
          var SCOPE = $scopeLit;
          var FILTER_ROLE = $roleLit;
          var FILTER_TEXT = $textLit;
          var OFFSET = $safeOffset;
          var LIMIT = $safeLimit;
          var SENSITIVE = ['current-password','new-password','one-time-code','cc-number','cc-csc'];
          var SELECTOR = 'a[href],button,input:not([type="hidden"]),select,textarea,summary,[role],[contenteditable="true"],[contenteditable=""],[tabindex],[onclick]';

          function clean(val, max) {
            return String(val == null ? '' : val).replace(/[\t\r\n ]+/g, ' ').trim().slice(0, max || 140);
          }
          function isSensitive(el) {
            if (!el || !el.getAttribute) return false;
            var ac = (el.getAttribute('autocomplete') || '').toLowerCase().split(/\s+/);
            for (var i = 0; i < ac.length; i++) if (SENSITIVE.indexOf(ac[i]) >= 0) return true;
            return el.tagName === 'INPUT' && (el.getAttribute('type') || 'text').toLowerCase() === 'password';
          }
          function parentOf(node) {
            if (!node) return null;
            if (node.parentElement) return node.parentElement;
            var root = node.getRootNode && node.getRootNode();
            return root && root.host ? root.host : null;
          }
          function isRendered(el) {
            var cur = el;
            var depth = 0;
            while (cur && depth < 32) {
              if (cur.hidden || cur.hasAttribute('inert') || cur.getAttribute('aria-hidden') === 'true') return false;
              var style = getComputedStyle(cur);
              if (style.display === 'none' || style.visibility === 'hidden' || style.visibility === 'collapse' || Number(style.opacity || 1) <= 0) return false;
              cur = parentOf(cur);
              depth++;
            }
            var rect = el.getBoundingClientRect();
            return rect.width > 0 && rect.height > 0 && el.getClientRects().length > 0;
          }
          function roleOf(el) {
            var explicit = el.getAttribute('role');
            if (explicit) return clean(explicit, 40).toLowerCase();
            var tag = (el.tagName || '').toLowerCase();
            if (tag === 'a') return 'link';
            if (tag === 'button') return 'button';
            if (tag === 'select') return 'combobox';
            if (tag === 'textarea') return 'textbox';
            if (tag === 'summary') return 'button';
            if (/^h[1-6]$/.test(tag)) return 'heading';
            if (tag === 'input') {
              var t = (el.getAttribute('type') || 'text').toLowerCase();
              if (t === 'checkbox' || t === 'radio') return t;
              if (t === 'button' || t === 'submit' || t === 'reset') return 'button';
              if (t === 'search') return el.list ? 'combobox' : 'searchbox';
              if (t === 'range') return 'slider';
              if (t === 'number') return 'spinbutton';
              return 'textbox';
            }
            return el.isContentEditable ? 'textbox' : 'generic';
          }
          function nameOf(el, doc) {
            var lb = el.getAttribute('aria-labelledby');
            if (lb && doc) {
              var parts = lb.split(/\s+/).map(function(id) {
                var ref = doc.getElementById(id);
                return ref ? clean(ref.textContent, 80) : '';
              }).filter(Boolean);
              if (parts.length) return clean(parts.join(' '), 140);
            }
            var direct = el.getAttribute('aria-label') || el.getAttribute('alt') || el.getAttribute('title');
            if (direct) return clean(direct, 140);
            if (el.labels && el.labels.length) {
              var lbl = Array.from(el.labels).map(function(l) { return clean(l.textContent, 80); }).filter(Boolean).join(' ');
              if (lbl) return clean(lbl, 140);
            }
            var ph = el.getAttribute('placeholder');
            if (ph) return clean(ph, 140);
            if (isSensitive(el)) return '';
            return clean(el.textContent, 140);
          }

          var vw = window.innerWidth || (window.visualViewport && window.visualViewport.width) || 1;
          var vh = window.innerHeight || (window.visualViewport && window.visualViewport.height) || 1;
          var deadline = Date.now() + 450;
          var scanned = 0;
          var scanTruncated = false;
          var seen = new Set();
          var rawCandidates = [];
          var iframes = [];

          function traverse(root, doc, ox, oy) {
            var stack = [root];
            while (stack.length && !scanTruncated) {
              var currentRoot = stack.pop();
              var walker = doc.createTreeWalker(currentRoot, NodeFilter.SHOW_ELEMENT);
              var node;
              while ((node = walker.nextNode())) {
                if (++scanned > 8000 || (scanned % 64 === 0 && Date.now() > deadline)) {
                  scanTruncated = true;
                  break;
                }
                if (node.tagName === 'IFRAME') {
                  var ir = node.getBoundingClientRect();
                  if (ir.width > 4 && ir.height > 4) {
                    var sameDoc = null;
                    try { sameDoc = node.contentDocument; } catch (_) { sameDoc = null; }
                    if (sameDoc && sameDoc.body) {
                      traverse(sameDoc.body, sameDoc, ox + ir.left, oy + ir.top);
                    } else {
                      var src = clean(node.getAttribute('src') || '', 320);
                      var origin = '';
                      try { origin = src ? new URL(src, doc.baseURI).origin : ''; } catch (_) {}
                      iframes.push({ src: src, origin: origin, x: ox + ir.left, y: oy + ir.top, width: ir.width, height: ir.height });
                    }
                  }
                  continue;
                }
                if (node.shadowRoot) stack.push(node.shadowRoot);
                var matched = false;
                try { matched = node.matches(SELECTOR); } catch (_) { matched = false; }
                if (!matched && node.children.length === 0) {
                  var st = getComputedStyle(node);
                  if (st.cursor === 'pointer') matched = true;
                }
                if (matched && !seen.has(node)) {
                  seen.add(node);
                  rawCandidates.push({ el: node, doc: doc, ox: ox, oy: oy });
                }
              }
            }
          }

          if (document.body) traverse(document.body, document, 0, 0);

          var items = [];
          var map = new Map();
          var refCounter = 0;
          var filterRoleLower = FILTER_ROLE ? String(FILTER_ROLE).toLowerCase() : null;
          var filterTextLower = FILTER_TEXT ? String(FILTER_TEXT).toLowerCase() : null;

          for (var i = 0; i < rawCandidates.length; i++) {
            if (Date.now() > deadline) { scanTruncated = true; break; }
            var entry = rawCandidates[i];
            var el = entry.el;
            if (!isRendered(el)) continue;
            var rect = el.getBoundingClientRect();
            var ax = rect.left + entry.ox;
            var ay = rect.top + entry.oy;
            var inVp = (ay + rect.height) > 0 && (ax + rect.width) > 0 && ay < vh && ax < vw;
            if (SCOPE === 'viewport' && !inVp) continue;
            var role = roleOf(el);
            if (filterRoleLower && role !== filterRoleLower) continue;
            var sensitive = isSensitive(el);
            var name = nameOf(el, entry.doc);
            var text = sensitive ? '' : clean(el.textContent, 120);
            if (filterTextLower && name.toLowerCase().indexOf(filterTextLower) < 0 && text.toLowerCase().indexOf(filterTextLower) < 0) continue;
            var ref = 'e' + (++refCounter);
            map.set(ref, { el: el, ox: entry.ox, oy: entry.oy, doc: entry.doc });
            var item = {
              ref: ref,
              role: role,
              name: name,
              text: text !== name ? text : '',
              sensitive: sensitive,
              in_viewport: inVp,
              disabled: Boolean(el.disabled) || el.getAttribute('aria-disabled') === 'true',
              x: Math.round(ax),
              y: Math.round(ay),
              width: Math.round(rect.width),
              height: Math.round(rect.height)
            };
            if (!sensitive && typeof el.value === 'string' && el.value.length > 0 && (el.tagName === 'INPUT' || el.tagName === 'TEXTAREA' || el.tagName === 'SELECT')) {
              item.value = clean(el.value, 120);
            }
            if ('checked' in el && el.tagName === 'INPUT' && (el.type === 'checkbox' || el.type === 'radio')) {
              item.checked = Boolean(el.checked);
            }
            if (el.getAttribute('aria-selected') !== null) {
              item.selected = el.getAttribute('aria-selected') === 'true';
            }
            if (el.getAttribute('aria-expanded') !== null) {
              item.expanded = el.getAttribute('aria-expanded') === 'true';
            }
            items.push(item);
          }

          // 视口优先排序，确保屏幕内可点控件始终排在前面
          items.sort(function(a, b) {
            if (a.in_viewport !== b.in_viewport) return a.in_viewport ? -1 : 1;
            if (Math.abs(a.y - b.y) > 12) return a.y - b.y;
            return a.x - b.x;
          });

          globalThis.__etaBrowserSnapshot = {
            snapshotId: SNAPSHOT_ID,
            elements: map,
            viewport: { width: vw, height: vh }
          };

          var total = items.length;
          var start = Math.min(OFFSET, total);
          var end = Math.min(start + LIMIT, total);
          var pageHeight = Math.max(document.body ? document.body.scrollHeight : 0, document.documentElement.scrollHeight || 0);
          return JSON.stringify({
            ok: true,
            value: {
              snapshot_id: SNAPSHOT_ID,
              viewport_width: Math.round(vw),
              viewport_height: Math.round(vh),
              scroll_x: Math.round(window.scrollX || 0),
              scroll_y: Math.round(window.scrollY || 0),
              scroll_height: Math.round(pageHeight),
              total: total,
              offset: start,
              next_offset: end < total ? end : null,
              truncated: end < total || scanTruncated,
              elements: items.slice(start, end),
              iframes: iframes
            }
          });
        })();
        """.trimIndent()
    }

    /**
     * 9 点采样遮挡检测 + 交互坐标准备。
     *
     * 若元素完全被弹窗/吸顶栏遮挡，返回遮挡物描述与可关闭按钮提示。
     */
    fun prepareTarget(
        ref: String?,
        snapshotId: String?,
        selector: String?,
        x: Int?,
        y: Int?,
        requireEditable: Boolean = false,
    ): String {
        val refLit = ref?.let(JSONObject::quote) ?: "null"
        val snapLit = snapshotId?.let(JSONObject::quote) ?: "null"
        val selLit = selector?.let(JSONObject::quote) ?: "null"
        val xLit = x?.toString() ?: "null"
        val yLit = y?.toString() ?: "null"
        return """
        (function() {
          var REF = $refLit;
          var SNAP = $snapLit;
          var SEL = $selLit;
          var CX = $xLit;
          var CY = $yLit;
          var REQUIRE_EDITABLE = $requireEditable;
          var SENSITIVE = ['current-password','new-password','one-time-code','cc-number','cc-csc'];

          function clean(val, max) {
            return String(val == null ? '' : val).replace(/[\t\r\n ]+/g, ' ').trim().slice(0, max || 80);
          }
          function isSensitive(el) {
            if (!el || !el.getAttribute) return false;
            var ac = (el.getAttribute('autocomplete') || '').toLowerCase().split(/\s+/);
            for (var i = 0; i < ac.length; i++) if (SENSITIVE.indexOf(ac[i]) >= 0) return true;
            return el.tagName === 'INPUT' && (el.getAttribute('type') || 'text').toLowerCase() === 'password';
          }
          function parentOf(node) {
            return node ? (node.parentElement || (node.getRootNode && node.getRootNode().host) || null) : null;
          }
          function belongsTo(node, target) {
            var cur = node;
            while (cur) {
              if (cur === target) return true;
              cur = parentOf(cur);
            }
            return false;
          }
          function deepHit(doc, px, py) {
            var hit = doc.elementFromPoint(px, py);
            while (hit && hit.shadowRoot) {
              var inner = hit.shadowRoot.elementFromPoint(px, py);
              if (!inner || inner === hit) break;
              hit = inner;
            }
            return hit;
          }
          function describeNode(node) {
            if (!node || !node.tagName) return 'unknown';
            var parts = [node.tagName.toLowerCase()];
            if (node.id) parts.push('#' + clean(node.id, 30));
            var cls = typeof node.className === 'string' ? clean(node.className, 40) : '';
            if (cls) parts.push('.' + cls.split(' ').slice(0, 2).join('.'));
            var label = isSensitive(node) ? '' : clean(node.getAttribute('aria-label') || node.textContent, 36);
            return '<' + parts.join('') + '>' + (label ? ' "' + label + '"' : '');
          }
          function labelOf(el) {
            if (!el) return '';
            var direct = el.getAttribute('aria-label') || el.getAttribute('placeholder') || el.getAttribute('title');
            if (direct) return clean(direct, 60);
            if (isSensitive(el)) return '密码/验证码输入框';
            return clean(el.textContent, 60);
          }

          var target = null;
          var doc = document;
          var ox = 0;
          var oy = 0;

          if (REF) {
            var state = globalThis.__etaBrowserSnapshot;
            if (!state || (SNAP && state.snapshotId !== SNAP)) {
              return JSON.stringify({ ok: false, code: 'STALE_SNAPSHOT', message: '元素快照已过期，请先重新调用 snapshot' });
            }
            var entry = state.elements && state.elements.get(REF);
            if (!entry || !entry.el || !entry.el.isConnected) {
              return JSON.stringify({ ok: false, code: 'STALE_ELEMENT', message: '目标元素已从页面移除，请重新 snapshot' });
            }
            target = entry.el;
            doc = entry.doc || document;
            ox = entry.ox || 0;
            oy = entry.oy || 0;
          } else if (SEL) {
            target = document.querySelector(SEL);
            if (!target) return JSON.stringify({ ok: false, code: 'TARGET_NOT_FOUND', message: '未找到匹配的网页元素' });
          } else if (CX !== null && CY !== null) {
            target = deepHit(document, CX, CY);
            if (!target) return JSON.stringify({ ok: false, code: 'TARGET_NOT_FOUND', message: '指定坐标处没有网页元素' });
          }

          if (!target) return JSON.stringify({ ok: false, code: 'TARGET_NOT_FOUND', message: '未找到目标网页元素' });
          if (target.disabled || target.getAttribute('aria-disabled') === 'true') {
            return JSON.stringify({ ok: false, code: 'TARGET_DISABLED', message: '目标网页元素当前处于禁用状态' });
          }
          if (REQUIRE_EDITABLE) {
            var tag = (target.tagName || '').toLowerCase();
            var isEditable = target.isContentEditable || tag === 'textarea' ||
              (tag === 'input' && ['hidden','file','button','submit','reset','image','checkbox','radio'].indexOf((target.type || 'text').toLowerCase()) < 0);
            if (!isEditable || target.readOnly) {
              return JSON.stringify({ ok: false, code: 'TARGET_NOT_EDITABLE', message: '目标网页元素不可输入' });
            }
          }

          if (REF || SEL) {
            target.scrollIntoView({ block: 'center', inline: 'center', behavior: 'instant' });
          }

          var rect = target.getBoundingClientRect();
          var vw = window.innerWidth || (window.visualViewport && window.visualViewport.width) || 1;
          var vh = window.innerHeight || (window.visualViewport && window.visualViewport.height) || 1;
          var left = Math.max(0, rect.left);
          var right = Math.min(doc.defaultView ? doc.defaultView.innerWidth : vw, rect.right);
          var top = Math.max(0, rect.top);
          var bottom = Math.min(doc.defaultView ? doc.defaultView.innerHeight : vh, rect.bottom);

          var chosen = null;
          var occluder = null;
          if (CX !== null && CY !== null && !REF && !SEL) {
            chosen = { x: CX, y: CY };
          } else if (right > left && bottom > top) {
            var fractions = [
              [0.5, 0.5], [0.5, 0.2], [0.5, 0.8],
              [0.2, 0.5], [0.8, 0.5], [0.2, 0.2],
              [0.8, 0.2], [0.2, 0.8], [0.8, 0.8]
            ];
            for (var i = 0; i < fractions.length; i++) {
              var px = left + (right - left) * fractions[i][0];
              var py = top + (bottom - top) * fractions[i][1];
              var hit = deepHit(doc, px, py);
              if (belongsTo(hit, target)) {
                chosen = { x: px + ox, y: py + oy };
                break;
              }
              if (!occluder && hit) occluder = hit;
            }
          }

          if (!chosen) {
            return JSON.stringify({
              ok: false,
              code: 'TARGET_OCCLUDED',
              message: occluder
                ? ('目标元素被 ' + describeNode(occluder) + ' 遮挡，请先关闭遮罩或滚动页面')
                : '目标元素不在可见视口范围内',
              occluder: occluder ? describeNode(occluder) : null
            });
          }

          var scale = (window.visualViewport && window.visualViewport.scale) || 1;
          var navAnchor = target.closest ? target.closest('a[href]') : null;
          var navHref = navAnchor ? String(navAnchor.getAttribute('href') || '').trim() : '';
          var navTag = (target.tagName || '').toLowerCase();
          var navType = String(target.getAttribute ? (target.getAttribute('type') || '') : '').toLowerCase();
          var mayNavigate = !!(
            (navHref && navHref !== '#' && !/^javascript:/i.test(navHref)) ||
            (navTag === 'button' && (!navType || navType === 'submit') && target.form) ||
            (navTag === 'input' && (navType === 'submit' || navType === 'image'))
          );
          return JSON.stringify({
            ok: true,
            value: {
              css_x: chosen.x,
              css_y: chosen.y,
              viewport_width: vw,
              viewport_height: vh,
              visual_scale: scale,
              dpr: window.devicePixelRatio || 1,
              rect: {
                x: rect.left + ox,
                y: rect.top + oy,
                width: rect.width,
                height: rect.height
              },
              label: labelOf(target),
              tag: navTag,
              may_navigate: mayNavigate,
              sensitive: isSensitive(target)
            }
          });
        })();
        """.trimIndent()
    }

    /**
     * 坐标点击前的周边可交互探测：若落点不是可交互控件，扫描周边 radius 像素内的候选元素避免盲点。
     */
    fun probeVisualPoint(x: Int, y: Int, radius: Int = 48): String =
        """
        (function() {
          var PX = $x;
          var PY = $y;
          var R = ${radius.coerceIn(12, 128)};
          var INTERACTIVE = 'a[href],button,input:not([type="hidden"]),select,textarea,summary,[role="button"],[role="link"],[role="checkbox"],[role="radio"],[role="tab"],[role="menuitem"],[role="switch"],[contenteditable="true"],[onclick]';
          function clean(v, m) { return String(v == null ? '' : v).replace(/\s+/g, ' ').trim().slice(0, m || 80); }
          function parentOf(n) { return n ? (n.parentElement || (n.getRootNode && n.getRootNode().host) || null) : null; }
          function deepHit(px, py) {
            var h = document.elementFromPoint(px, py);
            while (h && h.shadowRoot) {
              var i = h.shadowRoot.elementFromPoint(px, py);
              if (!i || i === h) break;
              h = i;
            }
            return h;
          }
          function interactiveOwner(node) {
            var cur = node;
            while (cur && cur !== document.body && cur !== document.documentElement) {
              if (/^(CANVAS|IFRAME|VIDEO)$/.test(cur.tagName)) return cur;
              try { if (cur.matches(INTERACTIVE)) return cur; } catch (_) {}
              if (getComputedStyle(cur).cursor === 'pointer') return cur;
              cur = parentOf(cur);
            }
            return null;
          }
          var hit = deepHit(PX, PY);
          var owner = hit ? interactiveOwner(hit) : null;
          if (owner) {
            var r = owner.getBoundingClientRect();
            return JSON.stringify({
              ok: true,
              value: {
                interactive: true,
                tag: (owner.tagName || '').toLowerCase(),
                label: clean(owner.getAttribute('aria-label') || owner.textContent, 60),
                rect: { x: r.left, y: r.top, width: r.width, height: r.height }
              }
            });
          }
          var nearby = [];
          var all = document.querySelectorAll(INTERACTIVE);
          for (var i = 0; i < all.length && nearby.length < 6; i++) {
            var el = all[i];
            var rect = el.getBoundingClientRect();
            if (rect.width <= 0 || rect.height <= 0) continue;
            var dx = Math.max(rect.left - PX, 0, PX - rect.right);
            var dy = Math.max(rect.top - PY, 0, PY - rect.bottom);
            var dist = Math.hypot(dx, dy);
            if (dist <= R) {
              nearby.push({
                tag: (el.tagName || '').toLowerCase(),
                label: clean(el.getAttribute('aria-label') || el.textContent, 60),
                distance: Math.round(dist),
                center_x: Math.round(rect.left + rect.width / 2),
                center_y: Math.round(rect.top + rect.height / 2)
              });
            }
          }
          nearby.sort(function(a, b) { return a.distance - b.distance; });
          return JSON.stringify({
            ok: true,
            value: { interactive: false, nearby: nearby }
          });
        })();
        """.trimIndent()

    /**
     * 增强版 JS 输入脚本：同时兼容 React/Vue 受控表单与 contentEditable 富文本编辑器（支持 fill / type）。
     */
    fun fillOrType(
        ref: String?,
        snapshotId: String?,
        selector: String?,
        x: Int?,
        y: Int?,
        text: String,
        replace: Boolean,
        submit: Boolean,
    ): String {
        val refLit = ref?.let(JSONObject::quote) ?: "null"
        val snapLit = snapshotId?.let(JSONObject::quote) ?: "null"
        val selLit = selector?.let(JSONObject::quote) ?: "null"
        val xLit = x?.toString() ?: "null"
        val yLit = y?.toString() ?: "null"
        val textLit = JSONObject.quote(text)
        return """
        (function() {
          var REF = $refLit;
          var SNAP = $snapLit;
          var SEL = $selLit;
          var CX = $xLit;
          var CY = $yLit;
          var TEXT = $textLit;
          var REPLACE = $replace;
          var SUBMIT = $submit;

          var target = null;
          if (REF) {
            var st = globalThis.__etaBrowserSnapshot;
            if (!st || (SNAP && st.snapshotId !== SNAP)) return JSON.stringify({ ok: false, code: 'STALE_SNAPSHOT', message: '元素快照已过期，请先重新 snapshot' });
            var entry = st.elements && st.elements.get(REF);
            target = entry && entry.el && entry.el.isConnected ? entry.el : null;
          } else if (SEL) {
            target = document.querySelector(SEL);
          } else if (CX !== null && CY !== null) {
            target = document.elementFromPoint(CX, CY);
          }
          if (!target) return JSON.stringify({ ok: false, code: 'TARGET_NOT_FOUND', message: '未找到目标输入框' });
          target.scrollIntoView({ block: 'center', inline: 'center', behavior: 'instant' });
          target.focus({ preventScroll: true });

          if (target.isContentEditable) {
            if (REPLACE) {
              var sel = window.getSelection && window.getSelection();
              if (sel) {
                var range = document.createRange();
                range.selectNodeContents(target);
                sel.removeAllRanges();
                sel.addRange(range);
              }
            }
            var inserted = false;
            try { inserted = document.execCommand && document.execCommand('insertText', false, TEXT); } catch (_) {}
            if (!inserted) {
              target.textContent = REPLACE ? TEXT : (String(target.textContent || '') + TEXT);
              target.dispatchEvent(new InputEvent('input', { bubbles: true, composed: true, inputType: 'insertText', data: TEXT }));
            }
          } else {
            var nextVal = REPLACE ? TEXT : (String(target.value || '') + TEXT);
            var proto = target.tagName.toLowerCase() === 'textarea' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
            var desc = Object.getOwnPropertyDescriptor(proto, 'value');
            if (desc && desc.set) desc.set.call(target, nextVal); else target.value = nextVal;
            target.dispatchEvent(new InputEvent('beforeinput', { bubbles: true, cancelable: true, composed: true, inputType: 'insertText', data: TEXT }));
            target.dispatchEvent(new InputEvent('input', { bubbles: true, composed: true, inputType: 'insertText', data: TEXT }));
            target.dispatchEvent(new Event('change', { bubbles: true, composed: true }));
          }

          if (SUBMIT) {
            var form = target.form || (target.closest && target.closest('form'));
            if (form && form.requestSubmit) form.requestSubmit();
            else {
              target.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, bubbles: true, cancelable: true }));
              target.dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', code: 'Enter', keyCode: 13, bubbles: true }));
            }
          }
          return JSON.stringify({
            ok: true,
            value: {
              typed_chars: TEXT.length,
              replaced: REPLACE,
              submitted: SUBMIT
            }
          });
        })();
        """.trimIndent()
    }

    /** 增强版 JS 点击兜底（补全 PointerEvent + MouseEvent 链）。 */
    fun clickFallback(ref: String?, snapshotId: String?, selector: String?, x: Int?, y: Int?, doubleClick: Boolean = false): String {
        val refLit = ref?.let(JSONObject::quote) ?: "null"
        val snapLit = snapshotId?.let(JSONObject::quote) ?: "null"
        val selLit = selector?.let(JSONObject::quote) ?: "null"
        val xLit = x?.toString() ?: "null"
        val yLit = y?.toString() ?: "null"
        return """
        (function() {
          var REF = $refLit;
          var SNAP = $snapLit;
          var SEL = $selLit;
          var CX = $xLit;
          var CY = $yLit;
          var target = null;
          if (REF) {
            var st = globalThis.__etaBrowserSnapshot;
            if (!st || (SNAP && st.snapshotId !== SNAP)) return JSON.stringify({ ok: false, code: 'STALE_SNAPSHOT', message: '元素快照已过期，请重新 snapshot' });
            var entry = st.elements && st.elements.get(REF);
            target = entry && entry.el && entry.el.isConnected ? entry.el : null;
          } else if (SEL) {
            target = document.querySelector(SEL);
          } else if (CX !== null && CY !== null) {
            target = document.elementFromPoint(CX, CY);
          }
          if (!target) return JSON.stringify({ ok: false, code: 'TARGET_NOT_FOUND', message: '未找到目标元素' });
          target.scrollIntoView({ block: 'center', inline: 'center', behavior: 'instant' });
          var r = target.getBoundingClientRect();
          var px = r.left + r.width / 2;
          var py = r.top + r.height / 2;
          var opts = { bubbles: true, cancelable: true, composed: true, clientX: px, clientY: py, pointerId: 1, pointerType: 'touch', isPrimary: true };
          if (typeof PointerEvent === 'function') {
            ['pointerover','pointerenter','pointerdown','pointerup'].forEach(function(k) {
              target.dispatchEvent(new PointerEvent(k, opts));
            });
          }
          ['mouseover','mousedown','mouseup'].forEach(function(k) {
            target.dispatchEvent(new MouseEvent(k, opts));
          });
          if (typeof target.click === 'function') target.click();
          if ($doubleClick) {
            target.dispatchEvent(new MouseEvent('dblclick', opts));
          }
          return JSON.stringify({ ok: true, value: { clicked: true, double_click: $doubleClick } });
        })();
        """.trimIndent()
    }

    /** 下拉选择控件并验证选中值未被页面回弹。 */
    fun selectOption(
        ref: String?,
        snapshotId: String?,
        selector: String?,
        value: String?,
        label: String?,
        index: Int?,
    ): String {
        val refLit = ref?.let(JSONObject::quote) ?: "null"
        val snapLit = snapshotId?.let(JSONObject::quote) ?: "null"
        val selLit = selector?.let(JSONObject::quote) ?: "null"
        val valLit = value?.let(JSONObject::quote) ?: "null"
        val lblLit = label?.let(JSONObject::quote) ?: "null"
        val idxLit = index?.toString() ?: "null"
        return """
        (function() {
          var target = null;
          var REF = $refLit;
          var SNAP = $snapLit;
          var SEL = $selLit;
          if (REF) {
            var st = globalThis.__etaBrowserSnapshot;
            if (!st || (SNAP && st.snapshotId !== SNAP)) return JSON.stringify({ ok: false, code: 'STALE_SNAPSHOT', message: '元素快照已过期，请重新 snapshot' });
            var entry = st.elements && st.elements.get(REF);
            target = entry && entry.el && entry.el.isConnected ? entry.el : null;
          } else if (SEL) {
            target = document.querySelector(SEL);
          }
          if (!target) return JSON.stringify({ ok: false, code: 'TARGET_NOT_FOUND', message: '未找到下拉选择框' });
          if (target.tagName !== 'SELECT') return JSON.stringify({ ok: false, code: 'UNSUPPORTED_ELEMENT', message: '目标不是 select 下拉框' });
          var opts = Array.from(target.options || []);
          var wantVal = $valLit;
          var wantLbl = $lblLit;
          var wantIdx = $idxLit;
          var chosen = null;
          if (wantVal !== null) chosen = opts.find(function(o) { return o.value === wantVal; });
          else if (wantLbl !== null) chosen = opts.find(function(o) { return o.label === wantLbl || o.text === wantLbl; });
          else if (wantIdx !== null) chosen = target.options.item(wantIdx);
          if (!chosen) return JSON.stringify({ ok: false, code: 'ELEMENT_NOT_FOUND', message: '未找到匹配的下拉选项' });
          if (chosen.disabled) return JSON.stringify({ ok: false, code: 'TARGET_DISABLED', message: '目标选项处于禁用状态' });
          target.scrollIntoView({ block: 'center', inline: 'center', behavior: 'instant' });
          target.selectedIndex = chosen.index;
          target.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
          target.dispatchEvent(new Event('change', { bubbles: true, composed: true }));
          var cur = target.options[target.selectedIndex];
          var kept = cur === chosen;
          if (!kept) return JSON.stringify({ ok: false, code: 'SELECTION_REVERTED', message: '页面重置了所选下拉项' });
          return JSON.stringify({
            ok: true,
            value: { selected_index: chosen.index, selected_value: chosen.value, selected_label: chosen.label || chosen.text }
          });
        })();
        """.trimIndent()
    }

    /** 复选框 / 单选框状态设置并校验最终状态。 */
    fun setChecked(ref: String?, snapshotId: String?, selector: String?, checked: Boolean): String {
        val refLit = ref?.let(JSONObject::quote) ?: "null"
        val snapLit = snapshotId?.let(JSONObject::quote) ?: "null"
        val selLit = selector?.let(JSONObject::quote) ?: "null"
        return """
        (function() {
          var target = null;
          var REF = $refLit;
          var SNAP = $snapLit;
          var SEL = $selLit;
          if (REF) {
            var st = globalThis.__etaBrowserSnapshot;
            if (!st || (SNAP && st.snapshotId !== SNAP)) return JSON.stringify({ ok: false, code: 'STALE_SNAPSHOT', message: '元素快照已过期，请重新 snapshot' });
            var entry = st.elements && st.elements.get(REF);
            target = entry && entry.el && entry.el.isConnected ? entry.el : null;
          } else if (SEL) {
            target = document.querySelector(SEL);
          }
          if (!target) return JSON.stringify({ ok: false, code: 'TARGET_NOT_FOUND', message: '未找到目标勾选控件' });
          var role = (target.getAttribute('role') || '').toLowerCase();
          var isNative = target.tagName === 'INPUT' && (target.type === 'checkbox' || target.type === 'radio');
          var isAria = role === 'checkbox' || role === 'radio' || role === 'switch';
          if (!isNative && !isAria) return JSON.stringify({ ok: false, code: 'UNSUPPORTED_ELEMENT', message: '目标不是复选框、单选框或开关' });
          target.scrollIntoView({ block: 'center', inline: 'center', behavior: 'instant' });
          var current = isNative ? Boolean(target.checked) : (target.getAttribute('aria-checked') === 'true');
          if (current !== $checked) target.click();
          var after = isNative ? Boolean(target.checked) : (target.getAttribute('aria-checked') === 'true');
          if (after !== $checked) return JSON.stringify({ ok: false, code: 'STATE_UNCHANGED', message: '控件未能切换到预期勾选状态' });
          return JSON.stringify({ ok: true, value: { checked: after } });
        })();
        """.trimIndent()
    }

    /** 键盘快捷键 JS 兜底。 */
    fun pressKeyFallback(key: String): String {
        val keyLit = JSONObject.quote(key)
        return """
        (function() {
          var k = $keyLit;
          var el = document.activeElement || document.body || document.documentElement;
          while (el && el.shadowRoot && el.shadowRoot.activeElement) el = el.shadowRoot.activeElement;
          var codeMap = { Enter: 13, Tab: 9, Escape: 27, Backspace: 8, ArrowDown: 40, ArrowUp: 38, ArrowLeft: 37, ArrowRight: 39, ' ': 32 };
          var kc = codeMap[k] || 0;
          el.dispatchEvent(new KeyboardEvent('keydown', { key: k, code: k === ' ' ? 'Space' : k, keyCode: kc, bubbles: true, cancelable: true, composed: true }));
          if (k === 'Enter' && el.form && el.form.requestSubmit) {
            try { el.form.requestSubmit(); } catch (_) {}
          }
          el.dispatchEvent(new KeyboardEvent('keyup', { key: k, code: k === ' ' ? 'Space' : k, keyCode: kc, bubbles: true, composed: true }));
          return JSON.stringify({ ok: true, value: { key: k } });
        })();
        """.trimIndent()
    }

    /** 智能等待检查脚本：支持 selector / 文本出现或消失 / 语义角色+名称。 */
    fun inspectWaitCondition(
        selector: String?,
        text: String?,
        role: String?,
        name: String?,
        state: String,
    ): String {
        val selLit = selector?.let(JSONObject::quote) ?: "null"
        val txtLit = text?.let(JSONObject::quote) ?: "null"
        val roleLit = role?.let(JSONObject::quote) ?: "null"
        val nameLit = name?.let(JSONObject::quote) ?: "null"
        val stateLit = JSONObject.quote(state)
        return """
        (function() {
          var SEL = $selLit;
          var TXT = $txtLit;
          var ROLE = $roleLit;
          var NAME = $nameLit;
          var STATE = $stateLit;

          function clean(v) { return String(v == null ? '' : v).replace(/\s+/g, ' ').trim(); }
          function visible(el) {
            if (!el) return false;
            var s = getComputedStyle(el);
            if (s.display === 'none' || s.visibility === 'hidden' || s.visibility === 'collapse' || Number(s.opacity || 1) <= 0) return false;
            var r = el.getBoundingClientRect();
            return r.width > 0 && r.height > 0;
          }
          function roleOf(el) {
            var r = el.getAttribute('role');
            if (r) return r.toLowerCase();
            var t = (el.tagName || '').toLowerCase();
            if (t === 'a') return 'link';
            if (t === 'button') return 'button';
            if (t === 'select') return 'combobox';
            if (t === 'textarea') return 'textbox';
            if (t === 'input') return (el.type === 'checkbox' || el.type === 'radio') ? el.type : 'textbox';
            return 'generic';
          }

          var matched = false;
          var detail = '';
          if (SEL) {
            var el = document.querySelector(SEL);
            var isVis = el ? visible(el) : false;
            var isEn = isVis && !el.disabled && el.getAttribute('aria-disabled') !== 'true';
            matched = STATE === 'hidden' || STATE === 'absent' ? !isVis : (STATE === 'enabled' ? isEn : isVis);
            detail = el ? clean(el.textContent).slice(0, 80) : '';
          } else if (TXT) {
            var bodyText = clean(document.body ? document.body.textContent : '');
            var hasText = bodyText.indexOf(TXT) >= 0;
            matched = (STATE === 'absent' || STATE === 'hidden') ? !hasText : hasText;
            detail = hasText ? TXT : '';
          } else if (ROLE || NAME) {
            var nodes = document.querySelectorAll('a,button,input,select,textarea,[role],[contenteditable="true"],h1,h2,h3');
            var visCount = 0;
            var enCount = 0;
            for (var i = 0; i < nodes.length && i < 2000; i++) {
              var n = nodes[i];
              if (ROLE && roleOf(n) !== String(ROLE).toLowerCase()) continue;
              var label = clean(n.getAttribute('aria-label') || n.getAttribute('placeholder') || n.textContent);
              if (NAME && label.indexOf(NAME) < 0) continue;
              if (visible(n)) {
                visCount++;
                detail = label.slice(0, 80);
                if (!n.disabled && n.getAttribute('aria-disabled') !== 'true') enCount++;
              }
            }
            matched = (STATE === 'hidden' || STATE === 'absent') ? visCount === 0 : (STATE === 'enabled' ? enCount > 0 : visCount > 0);
          }
          return JSON.stringify({
            ok: true,
            value: { matched: matched, detail: detail, url: String(location.href || '').slice(0, 320), title: clean(document.title).slice(0, 120) }
          });
        })();
        """.trimIndent()
    }

    /** 动作后轻量状态回执（检测活跃焦点与新出现的可见弹窗/警告/校验提示）。 */
    fun observePostActionDelta(): String =
        """
        (function() {
          function clean(v, m) { return String(v == null ? '' : v).replace(/\s+/g, ' ').trim().slice(0, m || 140); }
          var alerts = [];
          var candidates = document.querySelectorAll('[role="alert"],[role="dialog"],[aria-live="assertive"],[aria-live="polite"],.toast,.error,.alert');
          for (var i = 0; i < candidates.length && alerts.length < 3; i++) {
            var el = candidates[i];
            var st = getComputedStyle(el);
            var r = el.getBoundingClientRect();
            if (st.display === 'none' || st.visibility === 'hidden' || r.width <= 0 || r.height <= 0) continue;
            var text = clean(el.textContent, 120);
            if (text && alerts.indexOf(text) < 0) alerts.push(text);
          }
          var active = document.activeElement;
          var activeTag = active && active !== document.body ? (active.tagName || '').toLowerCase() : null;
          return JSON.stringify({
            ok: true,
            value: {
              url: String(location.href || '').slice(0, 320),
              title: clean(document.title, 120),
              scroll_y: Math.round(window.scrollY || 0),
              active_tag: activeTag,
              notices: alerts
            }
          });
        })();
        """.trimIndent()

    /**
     * 把主帧与跨源子帧元素列表编码成超紧凑的语义树文本，大幅降低模型 Token 消耗。
     */
    fun formatCompactTree(
        url: String,
        title: String,
        mode: BrowserViewportMode,
        viewportWidth: Int,
        viewportHeight: Int,
        scrollY: Int,
        scrollHeight: Int,
        elements: List<BrowserSnapshotElement>,
        maxChars: Int = 8_500,
    ): String {
        val sb = StringBuilder()
        sb.append("[page] url=\"").append(url.take(240))
            .append("\" title=\"").append(title.replace("\"", "'").take(100))
            .append("\" mode=").append(mode.wireName)
            .append(" viewport=").append(viewportWidth).append('x').append(viewportHeight)
            .append(" scroll=").append(scrollY).append('/').append(scrollHeight)
            .append('\n')

        var currentFrameId: String? = null
        for (el in elements) {
            if (el.frameId != currentFrameId) {
                currentFrameId = el.frameId
                if (currentFrameId != null) {
                    val frameLine = "[frame $currentFrameId origin=\"${el.frameOrigin.orEmpty().take(120)}\"]\n"
                    if (sb.length + frameLine.length > maxChars) break
                    sb.append(frameLine)
                }
            }
            val indent = if (el.frameId != null) "  " else ""
            val line = buildString {
                append(indent)
                append('[').append(el.ref).append("] ")
                append(el.role)
                val label = el.name.ifBlank { el.text }.replace("\"", "'").take(96)
                if (label.isNotBlank()) append(" \"").append(label).append('"')
                if (el.sensitive) {
                    append(" [sensitive]")
                } else if (!el.value.isNullOrBlank()) {
                    append(" val=\"").append(el.value.replace("\"", "'").take(72)).append('"')
                }
                if (el.disabled) append(" [disabled]")
                if (el.checked != null) append(if (el.checked) " [checked]" else " [unchecked]")
                if (el.selected == true) append(" [selected]")
                if (el.expanded != null) append(if (el.expanded) " [expanded]" else " [collapsed]")
                if (!el.inViewport) append(" [offscreen]")
                el.normalizedRect?.let { r ->
                    val cx = (r.x + r.width / 2f).coerceIn(0f, 1f)
                    val cy = (r.y + r.height / 2f).coerceIn(0f, 1f)
                    append(String.format(Locale.US, " @(%.2f,%.2f)", cx, cy))
                }
                append('\n')
            }
            if (sb.length + line.length > maxChars) break
            sb.append(line)
        }
        return sb.toString().trimEnd()
    }

    fun parseSnapshotElements(
        array: JSONArray?,
        viewportWidth: Float,
        viewportHeight: Float,
    ): List<BrowserSnapshotElement> {
        if (array == null) return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val ref = obj.optString("ref").takeIf(String::isNotBlank) ?: continue
                val x = obj.optDouble("x", 0.0).toFloat()
                val y = obj.optDouble("y", 0.0).toFloat()
                val w = obj.optDouble("width", 0.0).toFloat().coerceAtLeast(0f)
                val h = obj.optDouble("height", 0.0).toFloat().coerceAtLeast(0f)
                val normalized = if (viewportWidth > 0f && viewportHeight > 0f && w > 0f && h > 0f) {
                    BrowserNormalizedRect(
                        x = (x / viewportWidth).coerceIn(0f, 1f),
                        y = (y / viewportHeight).coerceIn(0f, 1f),
                        width = (w / viewportWidth).coerceIn(0f, 1f),
                        height = (h / viewportHeight).coerceIn(0f, 1f),
                    )
                } else null
                add(
                    BrowserSnapshotElement(
                        ref = ref,
                        role = obj.optString("role", "generic"),
                        name = obj.optString("name", ""),
                        text = obj.optString("text", ""),
                        value = if (obj.has("value") && !obj.isNull("value")) obj.optString("value") else null,
                        disabled = obj.optBoolean("disabled", false),
                        checked = if (obj.has("checked") && !obj.isNull("checked")) obj.optBoolean("checked") else null,
                        selected = if (obj.has("selected") && !obj.isNull("selected")) obj.optBoolean("selected") else null,
                        expanded = if (obj.has("expanded") && !obj.isNull("expanded")) obj.optBoolean("expanded") else null,
                        sensitive = obj.optBoolean("sensitive", false),
                        inViewport = obj.optBoolean("in_viewport", true),
                        cssX = x,
                        cssY = y,
                        cssWidth = w,
                        cssHeight = h,
                        normalizedRect = normalized,
                    ),
                )
            }
        }
    }
}
