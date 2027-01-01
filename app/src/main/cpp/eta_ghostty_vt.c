/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * Eta headless VT engine and JNI bridge backed by official upstream libghostty-vt.
 *
 * Threading model:
 * - Every EtaVtSession owns a pthread_mutex_t serializing all libghostty-vt calls.
 * - Callbacks installed on GhosttyTerminal execute synchronously on the calling
 *   thread during ghostty_terminal_vt_write() / resize() / reset() while the mutex
 *   is already held; callbacks never re-acquire the mutex or re-enter libghostty-vt.
 * - Callers must not invoke other methods concurrently with eta_vt_destroy().
 *
 * Rendering contract:
 * - Zero per-cell JNI calls: nativeSnapshotFrame packs all visible + overscan rows
 *   into a compact 7-element flat array bundle in a single JNI crossing.
 */
#define GHOSTTY_STATIC 1
#include "eta_ghostty_vt.h"

#include <ghostty/vt.h>
#include <limits.h>
#include <math.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>

#ifndef ETA_GHOSTTY_VT_NO_JNI
#include <jni.h>
#endif

/* Compile-time verification that packed cell style bits match libghostty-vt headers. */
_Static_assert(GHOSTTY_STYLE_FLAG_BOLD == ETA_VT_CELL_BOLD, "BOLD flag mismatch");
_Static_assert(GHOSTTY_STYLE_FLAG_ITALIC == ETA_VT_CELL_ITALIC, "ITALIC flag mismatch");
_Static_assert(GHOSTTY_STYLE_FLAG_FAINT == ETA_VT_CELL_FAINT, "FAINT flag mismatch");
_Static_assert(GHOSTTY_STYLE_FLAG_BLINK == ETA_VT_CELL_BLINK, "BLINK flag mismatch");
_Static_assert(GHOSTTY_STYLE_FLAG_INVERSE == ETA_VT_CELL_INVERSE, "INVERSE flag mismatch");
_Static_assert(GHOSTTY_STYLE_FLAG_INVISIBLE == ETA_VT_CELL_INVISIBLE, "INVISIBLE flag mismatch");
_Static_assert(GHOSTTY_STYLE_FLAG_STRIKETHROUGH == ETA_VT_CELL_STRIKETHROUGH, "STRIKETHROUGH flag mismatch");
_Static_assert(GHOSTTY_STYLE_FLAG_OVERLINE == ETA_VT_CELL_OVERLINE, "OVERLINE flag mismatch");
_Static_assert(GHOSTTY_STYLE_UNDERLINE_SHIFT == ETA_VT_CELL_UNDERLINE_SHIFT, "UNDERLINE shift mismatch");
_Static_assert(GHOSTTY_STYLE_UNDERLINE_MASK == ETA_VT_CELL_UNDERLINE_MASK, "UNDERLINE mask mismatch");
_Static_assert((GHOSTTY_STYLE_UNDERLINE_MASK | 0xFFu) == 0x07FFu, "GhosttyStyleFlags low 11-bit mask mismatch");

/* Safety caps to prevent untrusted terminal input from causing unbounded allocations. */
#define ETA_MAX_PTY_REPLY_BYTES (256u * 1024u)
#define ETA_MAX_CLIPBOARD_ITEM_BYTES (256u * 1024u)
#define ETA_MAX_CLIPBOARD_QUEUE 16u
#define ETA_MAX_TITLE_BYTES 4096u
#define ETA_MAX_PWD_BYTES 4096u
#define ETA_MAX_FRAME_TEXT_BYTES (16u * 1024u * 1024u)
#define ETA_MAX_FRAME_HYPERLINKS_BYTES (4u * 1024u * 1024u)
#define ETA_MAX_FRAME_HYPERLINKS 65535u
#define ETA_SCROLLBACK_BYTE_CEILING (64u * 1024u * 1024u)
#define ETA_DEFAULT_CELL_W_PX 16u
#define ETA_DEFAULT_CELL_H_PX 32u
#define ETA_MAX_CELL_PX 4096u
#define ETA_MAX_SCREEN_PX ((uint32_t)(ETA_VT_MAX_DIM * ETA_MAX_CELL_PX))
#define ETA_MAX_MOUSE_COORD_PX 10000000.0f

typedef struct EtaByteBuf {
    uint8_t *data;
    size_t len;
    size_t cap;
} EtaByteBuf;

typedef struct EtaClipboardQueue {
    EtaVtBytes items[ETA_MAX_CLIPBOARD_QUEUE];
    size_t head;
    size_t count;
} EtaClipboardQueue;

struct EtaVtSession {
    pthread_mutex_t lock;
    bool lock_initialized;

    GhosttyTerminal terminal;
    GhosttyRenderState render_state;
    GhosttyRenderStateRowIterator row_iter;
    GhosttyRenderStateRowCells row_cells;
    GhosttyKeyEncoder key_encoder;
    GhosttyKeyEvent key_event;
    GhosttyMouseEncoder mouse_encoder;
    GhosttyMouseEvent mouse_event;
    GhosttyFormatter formatter;

    uint16_t cols;
    uint16_t rows;
    uint32_t cell_width_px;
    uint32_t cell_height_px;
    bool is_dark;
    bool theme_initialized;
    bool sync_output_held;
    bool force_full_dirty;
    uint32_t generation;

    bool has_last_snapshot;
    uint16_t last_cols;
    uint16_t last_viewport_rows;
    int32_t last_cursor_vp_x;
    int32_t last_cursor_vp_y;
    uint16_t last_active_cx;
    uint16_t last_active_cy;
    int32_t last_cursor_style;
    uint32_t last_visual_flags;
    int32_t last_mouse_mode;
    GhosttyKittyKeyFlags last_kitty_flags;
    uint32_t last_default_fg_argb;
    uint32_t last_default_bg_argb;
    uint32_t last_cursor_argb;
    uint64_t last_sb_offset;
    uint64_t last_sb_total;

    EtaByteBuf pty_reply;
    EtaClipboardQueue clipboard;
    int32_t bell_count;

    uint8_t *title;
    size_t title_len;
    bool title_dirty;

    uint8_t *pwd;
    size_t pwd_len;
    bool pwd_dirty;
};

/* ---- Safe buffer & math helpers ---- */

static bool eta_size_mul(size_t a, size_t b, size_t *out) {
    if (a != 0 && b > SIZE_MAX / a) return false;
    *out = a * b;
    return true;
}

static bool eta_size_add(size_t a, size_t b, size_t *out) {
    if (b > SIZE_MAX - a) return false;
    *out = a + b;
    return true;
}

static void eta_bytebuf_free(EtaByteBuf *buf) {
    free(buf->data);
    buf->data = NULL;
    buf->len = 0;
    buf->cap = 0;
}

static bool eta_bytebuf_reserve(EtaByteBuf *buf, size_t extra, size_t max_bytes) {
    size_t needed = 0;
    if (!eta_size_add(buf->len, extra, &needed)) return false;
    if (needed > max_bytes) return false;
    if (needed <= buf->cap) return true;

    size_t new_cap = buf->cap == 0 ? 256u : buf->cap;
    while (new_cap < needed) {
        if (new_cap > max_bytes / 2u) {
            new_cap = max_bytes;
            break;
        }
        new_cap *= 2u;
    }
    uint8_t *grown = (uint8_t *)realloc(buf->data, new_cap);
    if (grown == NULL) return false;
    buf->data = grown;
    buf->cap = new_cap;
    return true;
}

static bool eta_bytebuf_append(EtaByteBuf *buf, const uint8_t *src, size_t len, size_t max_bytes) {
    if (len == 0) return true;
    if (src == NULL) return false;
    if (!eta_bytebuf_reserve(buf, len, max_bytes)) return false;
    memcpy(buf->data + buf->len, src, len);
    buf->len += len;
    return true;
}

static int32_t eta_clamp_i32_from_u64(uint64_t v) {
    return v > (uint64_t)INT32_MAX ? INT32_MAX : (int32_t)v;
}

static int32_t eta_clamp_i32_from_size(size_t v) {
    return v > (size_t)INT32_MAX ? INT32_MAX : (int32_t)v;
}

static uint32_t eta_rgb_to_argb(GhosttyColorRgb rgb) {
    return 0xFF000000u |
           ((uint32_t)rgb.r << 16) |
           ((uint32_t)rgb.g << 8) |
           (uint32_t)rgb.b;
}

static GhosttyColorRgb eta_argb_to_rgb(uint32_t argb) {
    GhosttyColorRgb c;
    c.r = (uint8_t)((argb >> 16) & 0xFFu);
    c.g = (uint8_t)((argb >> 8) & 0xFFu);
    c.b = (uint8_t)(argb & 0xFFu);
    return c;
}

static uint32_t eta_resolve_style_color(const GhosttyStyleColor *sc,
                                        const GhosttyColorRgb palette[256]) {
    switch (sc->tag) {
        case GHOSTTY_STYLE_COLOR_PALETTE:
            return eta_rgb_to_argb(palette[sc->value.palette]);
        case GHOSTTY_STYLE_COLOR_RGB:
            return eta_rgb_to_argb(sc->value.rgb);
        case GHOSTTY_STYLE_COLOR_NONE:
        default:
            return 0u;
    }
}

static void eta_clipboard_queue_clear(EtaClipboardQueue *q) {
    for (size_t i = 0; i < q->count; ++i) {
        size_t idx = (q->head + i) % ETA_MAX_CLIPBOARD_QUEUE;
        free(q->items[idx].ptr);
        q->items[idx].ptr = NULL;
        q->items[idx].len = 0;
    }
    q->head = 0;
    q->count = 0;
}

static void eta_clipboard_queue_push(EtaClipboardQueue *q, const uint8_t *data, size_t len) {
    uint8_t *copy = NULL;
    if (len > 0) {
        copy = (uint8_t *)malloc(len);
        if (copy == NULL) return;
        memcpy(copy, data, len);
    }
    if (q->count == ETA_MAX_CLIPBOARD_QUEUE) {
        free(q->items[q->head].ptr);
        q->items[q->head].ptr = NULL;
        q->items[q->head].len = 0;
        q->head = (q->head + 1u) % ETA_MAX_CLIPBOARD_QUEUE;
        q->count--;
    }
    size_t tail = (q->head + q->count) % ETA_MAX_CLIPBOARD_QUEUE;
    q->items[tail].ptr = copy;
    q->items[tail].len = len;
    q->count++;
}

static bool eta_string_has_ci_prefix(const uint8_t *ptr, size_t len, const char *prefix) {
    size_t plen = strlen(prefix);
    if (len < plen) return false;
    for (size_t i = 0; i < plen; ++i) {
        uint8_t a = ptr[i];
        uint8_t b = (uint8_t)prefix[i];
        if (a >= 'A' && a <= 'Z') a = (uint8_t)(a - 'A' + 'a');
        if (b >= 'A' && b <= 'Z') b = (uint8_t)(b - 'A' + 'a');
        if (a != b) return false;
    }
    return true;
}

static bool eta_is_text_plain_mime(GhosttyString mime) {
    if (mime.ptr == NULL || mime.len < 10u) return false;
    if (!eta_string_has_ci_prefix(mime.ptr, mime.len, "text/plain")) return false;
    return mime.len == 10u || mime.ptr[10] == ';';
}

/* ---- UTF-8 <-> UTF-16 strict converters (RFC 3629) ---- */

size_t eta_utf8_to_utf16(const uint8_t *src, size_t src_len, uint16_t *dst, size_t dst_cap) {
    if (src == NULL || src_len == 0) return 0;
    size_t out_len = 0;
    size_t i = 0;

    while (i < src_len) {
        uint32_t cp = 0xFFFDu;
        uint8_t b0 = src[i];
        if (b0 < 0x80u) {
            cp = b0;
            i += 1u;
        } else if ((b0 & 0xE0u) == 0xC0u) {
            if (i + 1u < src_len && (src[i + 1u] & 0xC0u) == 0x80u) {
                uint32_t v = ((uint32_t)(b0 & 0x1Fu) << 6) | (uint32_t)(src[i + 1u] & 0x3Fu);
                if (v >= 0x80u) {
                    cp = v;
                    i += 2u;
                } else {
                    i += 1u;
                }
            } else {
                i += 1u;
            }
        } else if ((b0 & 0xF0u) == 0xE0u) {
            if (i + 2u < src_len &&
                (src[i + 1u] & 0xC0u) == 0x80u &&
                (src[i + 2u] & 0xC0u) == 0x80u) {
                uint32_t v = ((uint32_t)(b0 & 0x0Fu) << 12) |
                             ((uint32_t)(src[i + 1u] & 0x3Fu) << 6) |
                             (uint32_t)(src[i + 2u] & 0x3Fu);
                if (v >= 0x800u && !(v >= 0xD800u && v <= 0xDFFFu)) {
                    cp = v;
                    i += 3u;
                } else {
                    i += 1u;
                }
            } else {
                i += 1u;
            }
        } else if ((b0 & 0xF8u) == 0xF0u) {
            if (i + 3u < src_len &&
                (src[i + 1u] & 0xC0u) == 0x80u &&
                (src[i + 2u] & 0xC0u) == 0x80u &&
                (src[i + 3u] & 0xC0u) == 0x80u) {
                uint32_t v = ((uint32_t)(b0 & 0x07u) << 18) |
                             ((uint32_t)(src[i + 1u] & 0x3Fu) << 12) |
                             ((uint32_t)(src[i + 2u] & 0x3Fu) << 6) |
                             (uint32_t)(src[i + 3u] & 0x3Fu);
                if (v >= 0x10000u && v <= 0x10FFFFu) {
                    cp = v;
                    i += 4u;
                } else {
                    i += 1u;
                }
            } else {
                i += 1u;
            }
        } else {
            i += 1u;
        }

        if (cp <= 0xFFFFu) {
            if (dst != NULL && out_len < dst_cap) {
                dst[out_len] = (uint16_t)cp;
            }
            out_len += 1u;
        } else {
            uint32_t adj = cp - 0x10000u;
            if (dst != NULL && out_len + 1u < dst_cap) {
                dst[out_len] = (uint16_t)(0xD800u + (adj >> 10));
                dst[out_len + 1u] = (uint16_t)(0xDC00u + (adj & 0x3FFu));
            }
            out_len += 2u;
        }
    }
    return out_len;
}

size_t eta_utf16_to_utf8(const uint16_t *src, size_t src_len, uint8_t *dst, size_t dst_cap) {
    if (src == NULL || src_len == 0) return 0;
    size_t out_len = 0;
    size_t i = 0;

    while (i < src_len) {
        uint32_t cp = src[i++];
        if (cp >= 0xD800u && cp <= 0xDBFFu) {
            if (i < src_len && src[i] >= 0xDC00u && src[i] <= 0xDFFFu) {
                uint32_t low = src[i++];
                cp = 0x10000u + (((cp - 0xD800u) << 10) | (low - 0xDC00u));
            } else {
                cp = 0xFFFDu;
            }
        } else if (cp >= 0xDC00u && cp <= 0xDFFFu) {
            cp = 0xFFFDu;
        }

        if (cp < 0x80u) {
            if (dst != NULL && out_len < dst_cap) dst[out_len] = (uint8_t)cp;
            out_len += 1u;
        } else if (cp < 0x800u) {
            if (dst != NULL && out_len + 1u < dst_cap) {
                dst[out_len] = (uint8_t)(0xC0u | (cp >> 6));
                dst[out_len + 1u] = (uint8_t)(0x80u | (cp & 0x3Fu));
            }
            out_len += 2u;
        } else if (cp < 0x10000u) {
            if (dst != NULL && out_len + 2u < dst_cap) {
                dst[out_len] = (uint8_t)(0xE0u | (cp >> 12));
                dst[out_len + 1u] = (uint8_t)(0x80u | ((cp >> 6) & 0x3Fu));
                dst[out_len + 2u] = (uint8_t)(0x80u | (cp & 0x3Fu));
            }
            out_len += 3u;
        } else {
            if (dst != NULL && out_len + 3u < dst_cap) {
                dst[out_len] = (uint8_t)(0xF0u | (cp >> 18));
                dst[out_len + 1u] = (uint8_t)(0x80u | ((cp >> 12) & 0x3Fu));
                dst[out_len + 2u] = (uint8_t)(0x80u | ((cp >> 6) & 0x3Fu));
                dst[out_len + 3u] = (uint8_t)(0x80u | (cp & 0x3Fu));
            }
            out_len += 4u;
        }
    }
    return out_len;
}

/* ---- Ghostty terminal callbacks (called under session->lock) ---- */

static void on_write_pty(GhosttyTerminal terminal, void *userdata, const uint8_t *data, size_t len) {
    (void)terminal;
    EtaVtSession *s = (EtaVtSession *)userdata;
    if (s == NULL || data == NULL || len == 0) return;
    (void)eta_bytebuf_append(&s->pty_reply, data, len, ETA_MAX_PTY_REPLY_BYTES);
}

static void on_bell(GhosttyTerminal terminal, void *userdata) {
    (void)terminal;
    EtaVtSession *s = (EtaVtSession *)userdata;
    if (s == NULL) return;
    if (s->bell_count < INT32_MAX) {
        s->bell_count++;
    }
}

static void store_bounded_string(uint8_t **dst, size_t *dst_len, GhosttyString src, size_t max_len) {
    size_t copy_len = src.len > max_len ? max_len : src.len;
    if (copy_len == 0 || src.ptr == NULL) {
        free(*dst);
        *dst = NULL;
        *dst_len = 0;
        return;
    }
    uint8_t *copy = (uint8_t *)malloc(copy_len);
    if (copy == NULL) return;
    memcpy(copy, src.ptr, copy_len);
    free(*dst);
    *dst = copy;
    *dst_len = copy_len;
}

static void on_title_changed(GhosttyTerminal terminal, void *userdata) {
    EtaVtSession *s = (EtaVtSession *)userdata;
    if (s == NULL) return;
    GhosttyString title = {0};
    if (ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_TITLE, &title) == GHOSTTY_SUCCESS) {
        store_bounded_string(&s->title, &s->title_len, title, ETA_MAX_TITLE_BYTES);
        s->title_dirty = true;
    }
}

static void on_pwd_changed(GhosttyTerminal terminal, void *userdata) {
    EtaVtSession *s = (EtaVtSession *)userdata;
    if (s == NULL) return;
    GhosttyString pwd = {0};
    if (ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_PWD, &pwd) == GHOSTTY_SUCCESS) {
        store_bounded_string(&s->pwd, &s->pwd_len, pwd, ETA_MAX_PWD_BYTES);
        s->pwd_dirty = true;
    }
}

static void on_clipboard_write(GhosttyTerminal terminal,
                               void *userdata,
                               const GhosttyClipboardWrite *write) {
    (void)terminal;
    EtaVtSession *s = (EtaVtSession *)userdata;
    if (write == NULL) return;

    GhosttyClipboardWriteReply reply = GHOSTTY_INIT_SIZED(GhosttyClipboardWriteReply);
    reply.result = GHOSTTY_CLIPBOARD_WRITE_RESULT_DENIED;
    reply.remember = false;

    if (s == NULL) {
        if (write->reply != NULL) write->reply(write, &reply);
        return;
    }

    if (write->contents_len == 0 || write->contents == NULL) {
        /* Explicit clear request: acknowledge without emitting text copy. */
        reply.result = GHOSTTY_CLIPBOARD_WRITE_RESULT_SUCCESS;
        if (write->reply != NULL) write->reply(write, &reply);
        return;
    }

    const GhosttyClipboardContent *chosen = NULL;
    for (size_t i = 0; i < write->contents_len; ++i) {
        if (eta_is_text_plain_mime(write->contents[i].mime)) {
            chosen = &write->contents[i];
            break;
        }
    }
    if (chosen == NULL) {
        for (size_t i = 0; i < write->contents_len; ++i) {
            if (write->contents[i].mime.ptr != NULL &&
                eta_string_has_ci_prefix(write->contents[i].mime.ptr,
                                         write->contents[i].mime.len,
                                         "text/")) {
                chosen = &write->contents[i];
                break;
            }
        }
    }

    if (chosen == NULL) {
        reply.result = GHOSTTY_CLIPBOARD_WRITE_RESULT_UNSUPPORTED;
    } else if (chosen->data.len > ETA_MAX_CLIPBOARD_ITEM_BYTES) {
        reply.result = GHOSTTY_CLIPBOARD_WRITE_RESULT_INVALID_DATA;
    } else {
        if (chosen->data.len > 0 && chosen->data.ptr != NULL) {
            eta_clipboard_queue_push(&s->clipboard, chosen->data.ptr, chosen->data.len);
        }
        reply.result = GHOSTTY_CLIPBOARD_WRITE_RESULT_SUCCESS;
    }

    if (write->reply != NULL) {
        write->reply(write, &reply);
    }
}

static bool on_color_scheme(GhosttyTerminal terminal,
                            void *userdata,
                            GhosttyColorScheme *out_scheme) {
    (void)terminal;
    EtaVtSession *s = (EtaVtSession *)userdata;
    if (s == NULL || out_scheme == NULL) return false;
    *out_scheme = s->is_dark ? GHOSTTY_COLOR_SCHEME_DARK : GHOSTTY_COLOR_SCHEME_LIGHT;
    return true;
}

static bool on_size(GhosttyTerminal terminal,
                    void *userdata,
                    GhosttySizeReportSize *out_size) {
    (void)terminal;
    EtaVtSession *s = (EtaVtSession *)userdata;
    if (s == NULL || out_size == NULL) return false;
    out_size->rows = s->rows;
    out_size->columns = s->cols;
    out_size->cell_width = s->cell_width_px;
    out_size->cell_height = s->cell_height_px;
    return true;
}

static bool on_device_attributes(GhosttyTerminal terminal,
                                 void *userdata,
                                 GhosttyDeviceAttributes *out_attrs) {
    (void)terminal;
    (void)userdata;
    if (out_attrs == NULL) return false;
    out_attrs->primary.conformance_level = GHOSTTY_DA_CONFORMANCE_VT220;
    out_attrs->primary.features[0] = GHOSTTY_DA_FEATURE_ANSI_COLOR;
    out_attrs->primary.features[1] = GHOSTTY_DA_FEATURE_CLIPBOARD;
    out_attrs->primary.num_features = 2;
    out_attrs->secondary.device_type = GHOSTTY_DA_DEVICE_TYPE_VT220;
    out_attrs->secondary.firmware_version = 10;
    out_attrs->secondary.rom_cartridge = 0;
    out_attrs->tertiary.unit_id = 0;
    return true;
}

static GhosttyString on_xtversion(GhosttyTerminal terminal, void *userdata) {
    (void)terminal;
    (void)userdata;
    static const uint8_t version[] = "Eta";
    GhosttyString s = { .ptr = version, .len = sizeof(version) - 1u };
    return s;
}

static void on_render_hold(GhosttyTerminal terminal, void *userdata, bool held) {
    (void)terminal;
    EtaVtSession *s = (EtaVtSession *)userdata;
    if (s == NULL) return;
    s->sync_output_held = held;
}

static void on_reset(GhosttyTerminal terminal, void *userdata) {
    (void)terminal;
    EtaVtSession *s = (EtaVtSession *)userdata;
    if (s == NULL) return;
    free(s->title);
    s->title = NULL;
    s->title_len = 0;
    s->title_dirty = true;
    free(s->pwd);
    s->pwd = NULL;
    s->pwd_len = 0;
    s->pwd_dirty = true;
    s->sync_output_held = false;
    s->force_full_dirty = true;
    s->has_last_snapshot = false;
}

/* ---- Mode query helpers (caller holds session->lock) ---- */

static bool query_mode_locked(GhosttyTerminal term, GhosttyMode mode) {
    GhosttyTerminalModeConfig cfg = { .mode = mode, .value = false };
    if (ghostty_terminal_get(term, GHOSTTY_TERMINAL_DATA_MODE, &cfg) != GHOSTTY_SUCCESS) {
        return false;
    }
    return cfg.value;
}

static int32_t query_mouse_tracking_mode_locked(GhosttyTerminal term) {
    if (query_mode_locked(term, GHOSTTY_MODE_MOUSE_EVENT_ANY)) return 4;
    if (query_mode_locked(term, GHOSTTY_MODE_MOUSE_EVENT_BUTTON)) return 3;
    if (query_mode_locked(term, GHOSTTY_MODE_MOUSE_EVENT_NORMAL)) return 2;
    if (query_mode_locked(term, GHOSTTY_MODE_MOUSE_EVENT_X10)) return 1;
    return 0;
}

static uint32_t collect_flags_locked(EtaVtSession *s,
                                     const GhosttyRenderStateCursor *cursor,
                                     bool has_cursor_color) {
    uint32_t flags = 0u;
    GhosttyTerminal term = s->terminal;

    if (cursor != NULL) {
        if (cursor->visible) flags |= ETA_VT_FLAG_CURSOR_VISIBLE;
        if (cursor->blinking) flags |= ETA_VT_FLAG_CURSOR_BLINKING;
        if (cursor->viewport_has_value && cursor->wide_tail) flags |= ETA_VT_FLAG_CURSOR_WIDE_TAIL;
        if (cursor->password_input) flags |= ETA_VT_FLAG_CURSOR_PASSWORD_INPUT;
    } else {
        bool visible = false;
        if (ghostty_terminal_get(term, GHOSTTY_TERMINAL_DATA_CURSOR_VISIBLE, &visible) == GHOSTTY_SUCCESS && visible) {
            flags |= ETA_VT_FLAG_CURSOR_VISIBLE;
        }
        if (query_mode_locked(term, GHOSTTY_MODE_CURSOR_BLINKING)) {
            flags |= ETA_VT_FLAG_CURSOR_BLINKING;
        }
    }

    GhosttyTerminalScreen screen = GHOSTTY_TERMINAL_SCREEN_PRIMARY;
    if (ghostty_terminal_get(term, GHOSTTY_TERMINAL_DATA_ACTIVE_SCREEN, &screen) == GHOSTTY_SUCCESS &&
        screen == GHOSTTY_TERMINAL_SCREEN_ALTERNATE) {
        flags |= ETA_VT_FLAG_ALT_SCREEN;
    }

    bool viewport_active = true;
    if (ghostty_terminal_get(term, GHOSTTY_TERMINAL_DATA_VIEWPORT_ACTIVE, &viewport_active) == GHOSTTY_SUCCESS &&
        viewport_active) {
        flags |= ETA_VT_FLAG_VIEWPORT_ACTIVE;
    }

    if (query_mode_locked(term, GHOSTTY_MODE_BRACKETED_PASTE)) flags |= ETA_VT_FLAG_BRACKETED_PASTE;
    if (s->sync_output_held || query_mode_locked(term, GHOSTTY_MODE_SYNCHRONIZED_OUTPUT)) {
        flags |= ETA_VT_FLAG_SYNC_OUTPUT;
    }
    if (query_mode_locked(term, GHOSTTY_MODE_CURSOR_KEYS)) flags |= ETA_VT_FLAG_APP_CURSOR_KEYS;
    if (query_mode_locked(term, GHOSTTY_MODE_FOCUS_EVENT)) flags |= ETA_VT_FLAG_FOCUS_REPORTING;
    if (query_mode_locked(term, GHOSTTY_MODE_MOUSE_ALTERNATE_SCROLL)) flags |= ETA_VT_FLAG_ALT_SCROLL;
    if (query_mode_locked(term, GHOSTTY_MODE_MOUSE_FORMAT_SGR)) flags |= ETA_VT_FLAG_SGR_MOUSE;
    if (query_mode_locked(term, GHOSTTY_MODE_MOUSE_FORMAT_SGR_PIXELS)) flags |= ETA_VT_FLAG_SGR_PIXELS_MOUSE;

    bool any_mouse = false;
    if (ghostty_terminal_get(term, GHOSTTY_TERMINAL_DATA_MOUSE_TRACKING, &any_mouse) == GHOSTTY_SUCCESS && any_mouse) {
        flags |= ETA_VT_FLAG_MOUSE_ANY_TRACKING;
    }

    if (query_mode_locked(term, GHOSTTY_MODE_REVERSE_COLORS)) flags |= ETA_VT_FLAG_REVERSE_VIDEO;
    if (has_cursor_color) flags |= ETA_VT_FLAG_HAS_CURSOR_COLOR;
    if (query_mode_locked(term, GHOSTTY_MODE_REPORT_COLOR_SCHEME)) flags |= ETA_VT_FLAG_COLOR_SCHEME_REPORT;
    if (query_mode_locked(term, GHOSTTY_MODE_IN_BAND_SIZE_REPORTS)) flags |= ETA_VT_FLAG_IN_BAND_SIZE_REPORT;

    bool mok2 = false;
    if (ghostty_terminal_get(term, GHOSTTY_TERMINAL_DATA_MODIFY_OTHER_KEYS_STATE_2, &mok2) == GHOSTTY_SUCCESS && mok2) {
        flags |= ETA_VT_FLAG_MODIFY_OTHER_KEYS_2;
    }

    if (s->bell_count > 0) flags |= ETA_VT_FLAG_BELL_PENDING;
    if (s->title_dirty) flags |= ETA_VT_FLAG_TITLE_CHANGED;
    if (s->pwd_dirty) flags |= ETA_VT_FLAG_PWD_CHANGED;
    if (s->clipboard.count > 0) flags |= ETA_VT_FLAG_CLIPBOARD_PENDING;
    if (s->pty_reply.len > 0) flags |= ETA_VT_FLAG_PTY_REPLY_PENDING;

    return flags;
}

static uint32_t collect_write_status_locked(EtaVtSession *s) {
    uint32_t mask = 0u;
    if (s->pty_reply.len > 0) mask |= ETA_VT_WRITE_PTY_REPLY_PENDING;
    if (s->clipboard.count > 0) mask |= ETA_VT_WRITE_CLIPBOARD_PENDING;
    if (s->bell_count > 0) mask |= ETA_VT_WRITE_BELL_PENDING;
    if (s->title_dirty) mask |= ETA_VT_WRITE_TITLE_CHANGED;
    if (s->pwd_dirty) mask |= ETA_VT_WRITE_PWD_CHANGED;
    if (s->sync_output_held || query_mode_locked(s->terminal, GHOSTTY_MODE_SYNCHRONIZED_OUTPUT)) {
        mask |= ETA_VT_WRITE_SYNC_OUTPUT;
    }
    GhosttyTerminalScreen screen = GHOSTTY_TERMINAL_SCREEN_PRIMARY;
    if (ghostty_terminal_get(s->terminal, GHOSTTY_TERMINAL_DATA_ACTIVE_SCREEN, &screen) == GHOSTTY_SUCCESS &&
        screen == GHOSTTY_TERMINAL_SCREEN_ALTERNATE) {
        mask |= ETA_VT_WRITE_ALT_SCREEN;
    }
    return mask;
}

static bool coord_space_to_tag(int32_t coord_space, GhosttyPointTag *out_tag) {
    switch (coord_space) {
        case ETA_VT_COORD_ACTIVE:
            *out_tag = GHOSTTY_POINT_TAG_ACTIVE;
            return true;
        case ETA_VT_COORD_VIEWPORT:
            *out_tag = GHOSTTY_POINT_TAG_VIEWPORT;
            return true;
        case ETA_VT_COORD_SCREEN:
            *out_tag = GHOSTTY_POINT_TAG_SCREEN;
            return true;
        default:
            return false;
    }
}

/* ---- Hyperlink deduplication table per frame ---- */

typedef struct EtaLinkTable {
    EtaByteBuf bytes;
    int32_t *offsets; /* length = count + 1 */
    size_t count;
    size_t offsets_cap;
} EtaLinkTable;

static void eta_link_table_free(EtaLinkTable *t) {
    eta_bytebuf_free(&t->bytes);
    free(t->offsets);
    t->offsets = NULL;
    t->count = 0;
    t->offsets_cap = 0;
}

static bool eta_link_table_init(EtaLinkTable *t) {
    memset(t, 0, sizeof(*t));
    t->offsets_cap = 16u;
    t->offsets = (int32_t *)malloc(t->offsets_cap * sizeof(int32_t));
    if (t->offsets == NULL) return false;
    t->offsets[0] = 0;
    return true;
}

/* Returns 1-based hyperlink ID, or 0 if empty/failed. */
static uint16_t eta_link_table_intern(EtaLinkTable *t, const uint8_t *uri, size_t len) {
    if (uri == NULL || len == 0) return 0u;
    for (size_t i = 0; i < t->count; ++i) {
        size_t off = (size_t)t->offsets[i];
        size_t cur_len = (size_t)(t->offsets[i + 1u] - t->offsets[i]);
        if (cur_len == len && memcmp(t->bytes.data + off, uri, len) == 0) {
            return (uint16_t)(i + 1u);
        }
    }
    if (t->count >= ETA_MAX_FRAME_HYPERLINKS) return 0u;

    size_t needed_offsets = t->count + 2u;
    if (needed_offsets > t->offsets_cap) {
        size_t new_cap = t->offsets_cap * 2u;
        if (new_cap < needed_offsets) new_cap = needed_offsets;
        if (new_cap > ETA_MAX_FRAME_HYPERLINKS + 1u) new_cap = ETA_MAX_FRAME_HYPERLINKS + 1u;
        int32_t *grown = (int32_t *)realloc(t->offsets, new_cap * sizeof(int32_t));
        if (grown == NULL) return 0u;
        t->offsets = grown;
        t->offsets_cap = new_cap;
    }

    if (!eta_bytebuf_append(&t->bytes, uri, len, ETA_MAX_FRAME_HYPERLINKS_BYTES)) {
        return 0u;
    }
    t->count++;
    t->offsets[t->count] = (int32_t)t->bytes.len;
    return (uint16_t)t->count;
}

/* ---- Core C API ---- */

const char *eta_vt_library_version(void) {
    const char *v = ghostty_version();
    return v != NULL ? v : "unknown";
}

EtaVtSession *eta_vt_create(int32_t cols, int32_t rows, int32_t max_scrollback_lines) {
    if (cols < ETA_VT_MIN_DIM || cols > ETA_VT_MAX_DIM ||
        rows < ETA_VT_MIN_DIM || rows > ETA_VT_MAX_DIM ||
        max_scrollback_lines < 0) {
        return NULL;
    }

    EtaVtSession *s = (EtaVtSession *)calloc(1u, sizeof(EtaVtSession));
    if (s == NULL) return NULL;

    if (pthread_mutex_init(&s->lock, NULL) != 0) {
        free(s);
        return NULL;
    }
    s->lock_initialized = true;
    s->cols = (uint16_t)cols;
    s->rows = (uint16_t)rows;
    s->cell_width_px = ETA_DEFAULT_CELL_W_PX;
    s->cell_height_px = ETA_DEFAULT_CELL_H_PX;
    s->force_full_dirty = true;

    if (ghostty_terminal_new(NULL, &s->terminal, s->cols, s->rows) != GHOSTTY_SUCCESS) {
        eta_vt_destroy(s);
        return NULL;
    }

    /* Configure scrollback bounds. Ghostty's default byte limit is 10KB (~1 page),
     * so we must raise SCROLLBACK_MAX_BYTES alongside SCROLLBACK_MAX_LINES. */
    size_t sb_lines = (size_t)max_scrollback_lines;
    size_t sb_bytes = max_scrollback_lines == 0 ? 0u : ETA_SCROLLBACK_BYTE_CEILING;
    (void)ghostty_terminal_set(s->terminal, GHOSTTY_TERMINAL_OPT_SCROLLBACK_MAX_BYTES, &sb_bytes);
    (void)ghostty_terminal_set(s->terminal, GHOSTTY_TERMINAL_OPT_SCROLLBACK_MAX_LINES, &sb_lines);

    /* Bound OSC 5522 multi-chunk clipboard write buffering to the same 256 KiB cap. */
    size_t max_cb_bytes = ETA_MAX_CLIPBOARD_ITEM_BYTES;
    (void)ghostty_terminal_set(s->terminal, GHOSTTY_TERMINAL_OPT_CLIPBOARD_WRITE_MAX_BYTES, &max_cb_bytes);

    /* Enable Unicode grapheme cluster mode (2027) by default so Emoji ZWJ & combining
     * clusters render accurately in single cells out of the box. */
    GhosttyTerminalModeConfig grapheme_mode = {
        .mode = GHOSTTY_MODE_GRAPHEME_CLUSTER,
        .value = true,
    };
    (void)ghostty_terminal_set(s->terminal, GHOSTTY_TERMINAL_OPT_MODE_DEFAULT, &grapheme_mode);

    static const uint8_t term_name[] = "xterm-256color";
    GhosttyString terminfo = { .ptr = term_name, .len = sizeof(term_name) - 1u };
    (void)ghostty_terminal_set(s->terminal, GHOSTTY_TERMINAL_OPT_TERMINFO_NAME, &terminfo);

    /* Initial default theme colors (updated immediately by UI setThemeColors). */
    GhosttyColorRgb init_fg = { .r = 0x00, .g = 0x00, .b = 0x00 };
    GhosttyColorRgb init_bg = { .r = 0xFF, .g = 0xFF, .b = 0xFF };
    (void)ghostty_terminal_set(s->terminal, GHOSTTY_TERMINAL_OPT_COLOR_FOREGROUND, &init_fg);
    (void)ghostty_terminal_set(s->terminal, GHOSTTY_TERMINAL_OPT_COLOR_BACKGROUND, &init_bg);

    /* Establish non-zero pixel dimensions for size reports. */
    (void)ghostty_terminal_resize(s->terminal, s->cols, s->rows, s->cell_width_px, s->cell_height_px);

    /* Install callbacks (clipboard read & title report intentionally left disabled). */
    (void)ghostty_terminal_set(s->terminal, GHOSTTY_TERMINAL_OPT_USERDATA, s);
    (void)ghostty_terminal_set(s->terminal, GHOSTTY_TERMINAL_OPT_WRITE_PTY, (const void *)(uintptr_t)on_write_pty);
    (void)ghostty_terminal_set(s->terminal, GHOSTTY_TERMINAL_OPT_BELL, (const void *)(uintptr_t)on_bell);
    (void)ghostty_terminal_set(s->terminal, GHOSTTY_TERMINAL_OPT_TITLE_CHANGED, (const void *)(uintptr_t)on_title_changed);
    (void)ghostty_terminal_set(s->terminal, GHOSTTY_TERMINAL_OPT_PWD_CHANGED, (const void *)(uintptr_t)on_pwd_changed);
    (void)ghostty_terminal_set(s->terminal, GHOSTTY_TERMINAL_OPT_CLIPBOARD_WRITE, (const void *)(uintptr_t)on_clipboard_write);
    (void)ghostty_terminal_set(s->terminal, GHOSTTY_TERMINAL_OPT_COLOR_SCHEME, (const void *)(uintptr_t)on_color_scheme);
    (void)ghostty_terminal_set(s->terminal, GHOSTTY_TERMINAL_OPT_SIZE, (const void *)(uintptr_t)on_size);
    (void)ghostty_terminal_set(s->terminal, GHOSTTY_TERMINAL_OPT_DEVICE_ATTRIBUTES, (const void *)(uintptr_t)on_device_attributes);
    (void)ghostty_terminal_set(s->terminal, GHOSTTY_TERMINAL_OPT_XTVERSION, (const void *)(uintptr_t)on_xtversion);
    (void)ghostty_terminal_set(s->terminal, GHOSTTY_TERMINAL_OPT_RENDER_HOLD, (const void *)(uintptr_t)on_render_hold);
    (void)ghostty_terminal_set(s->terminal, GHOSTTY_TERMINAL_OPT_RESET, (const void *)(uintptr_t)on_reset);

    /* Pre-allocate reusable helper objects. */
    if (ghostty_render_state_new(NULL, &s->render_state) != GHOSTTY_SUCCESS ||
        ghostty_render_state_row_iterator_new(NULL, &s->row_iter) != GHOSTTY_SUCCESS ||
        ghostty_render_state_row_cells_new(NULL, &s->row_cells) != GHOSTTY_SUCCESS ||
        ghostty_key_encoder_new(NULL, &s->key_encoder) != GHOSTTY_SUCCESS ||
        ghostty_key_event_new(NULL, &s->key_event) != GHOSTTY_SUCCESS ||
        ghostty_mouse_encoder_new(NULL, &s->mouse_encoder) != GHOSTTY_SUCCESS ||
        ghostty_mouse_event_new(NULL, &s->mouse_event) != GHOSTTY_SUCCESS ||
        ghostty_formatter_terminal_new(NULL, &s->formatter, s->terminal) != GHOSTTY_SUCCESS) {
        eta_vt_destroy(s);
        return NULL;
    }

    bool track_last_cell = true;
    (void)ghostty_mouse_encoder_set(s->mouse_encoder,
                                    GHOSTTY_MOUSE_ENCODER_OPT_TRACK_LAST_CELL,
                                    &track_last_cell);
    return s;
}

void eta_vt_destroy(EtaVtSession *session) {
    if (session == NULL) return;
    if (session->formatter != NULL) ghostty_formatter_free(session->formatter);
    if (session->mouse_event != NULL) ghostty_mouse_event_free(session->mouse_event);
    if (session->mouse_encoder != NULL) ghostty_mouse_encoder_free(session->mouse_encoder);
    if (session->key_event != NULL) ghostty_key_event_free(session->key_event);
    if (session->key_encoder != NULL) ghostty_key_encoder_free(session->key_encoder);
    if (session->row_cells != NULL) ghostty_render_state_row_cells_free(session->row_cells);
    if (session->row_iter != NULL) ghostty_render_state_row_iterator_free(session->row_iter);
    if (session->render_state != NULL) ghostty_render_state_free(session->render_state);
    if (session->terminal != NULL) ghostty_terminal_free(session->terminal);

    eta_bytebuf_free(&session->pty_reply);
    eta_clipboard_queue_clear(&session->clipboard);
    free(session->title);
    free(session->pwd);

    if (session->lock_initialized) {
        pthread_mutex_destroy(&session->lock);
    }
    free(session);
}

void eta_vt_reset(EtaVtSession *session) {
    if (session == NULL) return;
    pthread_mutex_lock(&session->lock);
    ghostty_terminal_reset(session->terminal);
    (void)ghostty_mouse_encoder_reset(session->mouse_encoder);
    session->pty_reply.len = 0;
    eta_clipboard_queue_clear(&session->clipboard);
    session->bell_count = 0;
    free(session->title);
    session->title = NULL;
    session->title_len = 0;
    session->title_dirty = true;
    free(session->pwd);
    session->pwd = NULL;
    session->pwd_len = 0;
    session->pwd_dirty = true;
    session->sync_output_held = false;
    session->force_full_dirty = true;
    session->has_last_snapshot = false;
    session->generation++;
    pthread_mutex_unlock(&session->lock);
}

uint32_t eta_vt_write(EtaVtSession *session, const uint8_t *data, size_t len) {
    if (session == NULL) return 0u;
    pthread_mutex_lock(&session->lock);
    if (data != NULL && len > 0) {
        ghostty_terminal_vt_write(session->terminal, data, len);
        session->generation++;
    }
    uint32_t status = collect_write_status_locked(session);
    pthread_mutex_unlock(&session->lock);
    return status;
}

bool eta_vt_resize(EtaVtSession *session,
                   int32_t cols,
                   int32_t rows,
                   int32_t cell_width_px,
                   int32_t cell_height_px) {
    if (session == NULL ||
        cols < ETA_VT_MIN_DIM || cols > ETA_VT_MAX_DIM ||
        rows < ETA_VT_MIN_DIM || rows > ETA_VT_MAX_DIM) {
        return false;
    }
    uint32_t cw = cell_width_px <= 0 ? ETA_DEFAULT_CELL_W_PX :
                  ((uint32_t)cell_width_px > ETA_MAX_CELL_PX ? ETA_MAX_CELL_PX : (uint32_t)cell_width_px);
    uint32_t ch = cell_height_px <= 0 ? ETA_DEFAULT_CELL_H_PX :
                  ((uint32_t)cell_height_px > ETA_MAX_CELL_PX ? ETA_MAX_CELL_PX : (uint32_t)cell_height_px);

    pthread_mutex_lock(&session->lock);
    GhosttyResult res = ghostty_terminal_resize(session->terminal,
                                                (uint16_t)cols,
                                                (uint16_t)rows,
                                                cw,
                                                ch);
    if (res == GHOSTTY_SUCCESS) {
        session->cols = (uint16_t)cols;
        session->rows = (uint16_t)rows;
        session->cell_width_px = cw;
        session->cell_height_px = ch;
        session->sync_output_held = false;
        session->force_full_dirty = true;
        session->generation++;
    }
    pthread_mutex_unlock(&session->lock);
    return res == GHOSTTY_SUCCESS;
}

static void scroll_viewport_locked(EtaVtSession *session, GhosttyTerminalScrollViewport op) {
    GhosttyTerminalScrollbar before = {0};
    GhosttyTerminalScrollbar after = {0};
    bool before_active = true;
    bool after_active = true;

    (void)ghostty_terminal_get(session->terminal, GHOSTTY_TERMINAL_DATA_SCROLLBAR, &before);
    (void)ghostty_terminal_get(session->terminal, GHOSTTY_TERMINAL_DATA_VIEWPORT_ACTIVE, &before_active);
    (void)ghostty_terminal_scroll_viewport(session->terminal, op);
    (void)ghostty_terminal_get(session->terminal, GHOSTTY_TERMINAL_DATA_SCROLLBAR, &after);
    (void)ghostty_terminal_get(session->terminal, GHOSTTY_TERMINAL_DATA_VIEWPORT_ACTIVE, &after_active);

    if (after.offset != before.offset || after_active != before_active) {
        session->force_full_dirty = true;
        session->generation++;
    }
}

void eta_vt_scroll_viewport_delta(EtaVtSession *session, int32_t delta_rows) {
    if (session == NULL || delta_rows == 0) return;
    pthread_mutex_lock(&session->lock);
    GhosttyTerminalScrollViewport op = {
        .tag = GHOSTTY_TERMINAL_SCROLL_VIEWPORT_DELTA,
        .value = { .delta = (intptr_t)delta_rows },
    };
    scroll_viewport_locked(session, op);
    pthread_mutex_unlock(&session->lock);
}

void eta_vt_scroll_viewport_top(EtaVtSession *session) {
    if (session == NULL) return;
    pthread_mutex_lock(&session->lock);
    GhosttyTerminalScrollViewport op = {
        .tag = GHOSTTY_TERMINAL_SCROLL_VIEWPORT_TOP,
        .value = { .delta = 0 },
    };
    scroll_viewport_locked(session, op);
    pthread_mutex_unlock(&session->lock);
}

void eta_vt_scroll_viewport_bottom(EtaVtSession *session) {
    if (session == NULL) return;
    pthread_mutex_lock(&session->lock);
    GhosttyTerminalScrollViewport op = {
        .tag = GHOSTTY_TERMINAL_SCROLL_VIEWPORT_BOTTOM,
        .value = { .delta = 0 },
    };
    scroll_viewport_locked(session, op);
    pthread_mutex_unlock(&session->lock);
}

void eta_vt_scroll_viewport_row(EtaVtSession *session, int32_t row) {
    if (session == NULL) return;
    size_t target = row < 0 ? 0u : (size_t)row;
    pthread_mutex_lock(&session->lock);
    GhosttyTerminalScrollViewport op = {
        .tag = GHOSTTY_TERMINAL_SCROLL_VIEWPORT_ROW,
        .value = { .row = target },
    };
    scroll_viewport_locked(session, op);
    pthread_mutex_unlock(&session->lock);
}

bool eta_vt_set_theme_colors(EtaVtSession *session,
                             uint32_t fg_argb,
                             uint32_t bg_argb,
                             uint32_t cursor_argb,
                             const uint32_t *palette_rgb,
                             size_t palette_len,
                             bool is_dark) {
    if (session == NULL) return false;
    bool report_queued = false;

    pthread_mutex_lock(&session->lock);
    GhosttyColorRgb fg = eta_argb_to_rgb(fg_argb);
    GhosttyColorRgb bg = eta_argb_to_rgb(bg_argb);
    (void)ghostty_terminal_set(session->terminal, GHOSTTY_TERMINAL_OPT_COLOR_FOREGROUND, &fg);
    (void)ghostty_terminal_set(session->terminal, GHOSTTY_TERMINAL_OPT_COLOR_BACKGROUND, &bg);
    if (cursor_argb == 0u) {
        (void)ghostty_terminal_set(session->terminal, GHOSTTY_TERMINAL_OPT_COLOR_CURSOR, NULL);
    } else {
        GhosttyColorRgb cur = eta_argb_to_rgb(cursor_argb);
        (void)ghostty_terminal_set(session->terminal, GHOSTTY_TERMINAL_OPT_COLOR_CURSOR, &cur);
    }

    if (palette_rgb != NULL && palette_len >= 16u) {
        GhosttyColorRgb pal[256];
        ghostty_color_palette_default(pal);
        size_t count = palette_len > 256u ? 256u : palette_len;
        for (size_t i = 0; i < count; ++i) {
            pal[i] = eta_argb_to_rgb(palette_rgb[i]);
        }
        (void)ghostty_terminal_set(session->terminal, GHOSTTY_TERMINAL_OPT_COLOR_PALETTE, &pal);
    }

    bool scheme_changed = session->theme_initialized && (session->is_dark != is_dark);
    session->is_dark = is_dark;
    session->theme_initialized = true;

    if (scheme_changed && query_mode_locked(session->terminal, GHOSTTY_MODE_REPORT_COLOR_SCHEME)) {
        uint8_t report[32];
        size_t written = 0;
        GhosttyColorScheme scheme = is_dark ? GHOSTTY_COLOR_SCHEME_DARK : GHOSTTY_COLOR_SCHEME_LIGHT;
        if (ghostty_color_scheme_report_encode(scheme, report, sizeof(report), &written) == GHOSTTY_SUCCESS &&
            written > 0) {
            report_queued = eta_bytebuf_append(&session->pty_reply, report, written, ETA_MAX_PTY_REPLY_BYTES);
        }
    }

    session->force_full_dirty = true;
    session->generation++;
    pthread_mutex_unlock(&session->lock);
    return report_queued;
}

bool eta_vt_drain_pty_responses(EtaVtSession *session, EtaVtBytes *out) {
    if (out != NULL) {
        out->ptr = NULL;
        out->len = 0;
    }
    if (session == NULL || out == NULL) return false;
    pthread_mutex_lock(&session->lock);
    if (session->pty_reply.len == 0) {
        pthread_mutex_unlock(&session->lock);
        return true;
    }
    uint8_t *copy = (uint8_t *)malloc(session->pty_reply.len);
    if (copy == NULL) {
        pthread_mutex_unlock(&session->lock);
        return false;
    }
    memcpy(copy, session->pty_reply.data, session->pty_reply.len);
    out->ptr = copy;
    out->len = session->pty_reply.len;
    session->pty_reply.len = 0;
    pthread_mutex_unlock(&session->lock);
    return true;
}

bool eta_vt_drain_clipboard_writes(EtaVtSession *session, EtaVtClipboardBatch *out) {
    if (out != NULL) {
        out->items = NULL;
        out->count = 0;
    }
    if (session == NULL || out == NULL) return false;
    pthread_mutex_lock(&session->lock);
    size_t count = session->clipboard.count;
    if (count == 0) {
        pthread_mutex_unlock(&session->lock);
        return true;
    }
    EtaVtBytes *items = (EtaVtBytes *)calloc(count, sizeof(EtaVtBytes));
    if (items == NULL) {
        pthread_mutex_unlock(&session->lock);
        return false;
    }
    for (size_t i = 0; i < count; ++i) {
        size_t idx = (session->clipboard.head + i) % ETA_MAX_CLIPBOARD_QUEUE;
        items[i] = session->clipboard.items[idx];
        session->clipboard.items[idx].ptr = NULL;
        session->clipboard.items[idx].len = 0;
    }
    session->clipboard.head = 0;
    session->clipboard.count = 0;
    pthread_mutex_unlock(&session->lock);

    out->items = items;
    out->count = count;
    return true;
}

int32_t eta_vt_consume_bell_count(EtaVtSession *session) {
    if (session == NULL) return 0;
    pthread_mutex_lock(&session->lock);
    int32_t count = session->bell_count;
    session->bell_count = 0;
    pthread_mutex_unlock(&session->lock);
    return count;
}

bool eta_vt_get_title(EtaVtSession *session, EtaVtBytes *out) {
    if (out != NULL) {
        out->ptr = NULL;
        out->len = 0;
    }
    if (session == NULL || out == NULL) return false;
    pthread_mutex_lock(&session->lock);
    session->title_dirty = false;
    if (session->title_len > 0 && session->title != NULL) {
        uint8_t *copy = (uint8_t *)malloc(session->title_len);
        if (copy == NULL) {
            pthread_mutex_unlock(&session->lock);
            return false;
        }
        memcpy(copy, session->title, session->title_len);
        out->ptr = copy;
        out->len = session->title_len;
    }
    pthread_mutex_unlock(&session->lock);
    return true;
}

bool eta_vt_get_pwd(EtaVtSession *session, EtaVtBytes *out) {
    if (out != NULL) {
        out->ptr = NULL;
        out->len = 0;
    }
    if (session == NULL || out == NULL) return false;
    pthread_mutex_lock(&session->lock);
    session->pwd_dirty = false;
    if (session->pwd_len > 0 && session->pwd != NULL) {
        uint8_t *copy = (uint8_t *)malloc(session->pwd_len);
        if (copy == NULL) {
            pthread_mutex_unlock(&session->lock);
            return false;
        }
        memcpy(copy, session->pwd, session->pwd_len);
        out->ptr = copy;
        out->len = session->pwd_len;
    }
    pthread_mutex_unlock(&session->lock);
    return true;
}

void eta_vt_bytes_free(EtaVtBytes *bytes) {
    if (bytes == NULL) return;
    free(bytes->ptr);
    bytes->ptr = NULL;
    bytes->len = 0;
}

void eta_vt_clipboard_batch_free(EtaVtClipboardBatch *batch) {
    if (batch == NULL) return;
    if (batch->items != NULL) {
        for (size_t i = 0; i < batch->count; ++i) {
            free(batch->items[i].ptr);
        }
        free(batch->items);
    }
    batch->items = NULL;
    batch->count = 0;
}

void eta_vt_frame_free(EtaVtFrame *frame) {
    if (frame == NULL) return;
    free(frame->row_ids);
    free(frame->row_meta);
    free(frame->cells);
    free(frame->text_utf8);
    free(frame->hyperlink_offsets);
    free(frame->hyperlinks_utf8);
    memset(frame, 0, sizeof(*frame));
}

int eta_vt_snapshot_frame(EtaVtSession *session,
                          int32_t overscan_above,
                          int32_t overscan_below,
                          bool only_if_dirty,
                          EtaVtFrame *out_frame) {
    if (out_frame != NULL) memset(out_frame, 0, sizeof(*out_frame));
    if (session == NULL || out_frame == NULL) return -1;

    uint16_t req_above = overscan_above <= 0 ? 0u :
                         (overscan_above > ETA_VT_MAX_OVERSCAN ? ETA_VT_MAX_OVERSCAN : (uint16_t)overscan_above);
    uint16_t req_below = overscan_below <= 0 ? 0u :
                         (overscan_below > ETA_VT_MAX_OVERSCAN ? ETA_VT_MAX_OVERSCAN : (uint16_t)overscan_below);

    pthread_mutex_lock(&session->lock);

    GhosttyRenderStateOverscan req_overscan = { .above = req_above, .below = req_below };
    (void)ghostty_render_state_set(session->render_state, GHOSTTY_RENDER_STATE_OPT_OVERSCAN, &req_overscan);

    if (ghostty_render_state_update(session->render_state, session->terminal) != GHOSTTY_SUCCESS) {
        pthread_mutex_unlock(&session->lock);
        return -1;
    }

    GhosttyRenderStateDirty dirty = GHOSTTY_RENDER_STATE_DIRTY_FULL;
    (void)ghostty_render_state_get(session->render_state, GHOSTTY_RENDER_STATE_DATA_DIRTY, &dirty);
    if (session->force_full_dirty) {
        dirty = GHOSTTY_RENDER_STATE_DIRTY_FULL;
    }

    uint16_t cols = 0;
    uint16_t viewport_rows = 0;
    GhosttyRenderStateOverscan actual_overscan = {0};
    GhosttyRenderStateCursor cursor = GHOSTTY_INIT_SIZED(GhosttyRenderStateCursor);
    GhosttyRenderStateColors colors = GHOSTTY_INIT_SIZED(GhosttyRenderStateColors);
    GhosttyTerminalScrollbar sb = {0};
    uint16_t active_cx = 0;
    uint16_t active_cy = 0;
    GhosttyKittyKeyFlags kitty_flags = 0;

    (void)ghostty_render_state_get(session->render_state, GHOSTTY_RENDER_STATE_DATA_COLS, &cols);
    (void)ghostty_render_state_get(session->render_state, GHOSTTY_RENDER_STATE_DATA_ROWS, &viewport_rows);
    (void)ghostty_render_state_get(session->render_state, GHOSTTY_RENDER_STATE_DATA_OVERSCAN, &actual_overscan);
    (void)ghostty_render_state_get(session->render_state, GHOSTTY_RENDER_STATE_DATA_CURSOR, &cursor);
    (void)ghostty_render_state_get(session->render_state, GHOSTTY_RENDER_STATE_DATA_COLORS, &colors);
    (void)ghostty_terminal_get(session->terminal, GHOSTTY_TERMINAL_DATA_SCROLLBAR, &sb);
    (void)ghostty_terminal_get(session->terminal, GHOSTTY_TERMINAL_DATA_CURSOR_X, &active_cx);
    (void)ghostty_terminal_get(session->terminal, GHOSTTY_TERMINAL_DATA_CURSOR_Y, &active_cy);
    (void)ghostty_terminal_get(session->terminal, GHOSTTY_TERMINAL_DATA_KITTY_KEYBOARD_FLAGS, &kitty_flags);

    int32_t cursor_vp_x = cursor.viewport_has_value ? (int32_t)cursor.viewport_x : -1;
    int32_t cursor_vp_y = cursor.viewport_has_value ? (int32_t)cursor.viewport_y : -1;
    int32_t cursor_style = (int32_t)cursor.visual_style;
    uint32_t flags = collect_flags_locked(session, &cursor, colors.cursor_has_value);
    const uint32_t pending_effect_mask =
        ETA_VT_FLAG_BELL_PENDING |
        ETA_VT_FLAG_TITLE_CHANGED |
        ETA_VT_FLAG_PWD_CHANGED |
        ETA_VT_FLAG_CLIPBOARD_PENDING |
        ETA_VT_FLAG_PTY_REPLY_PENDING;
    uint32_t visual_flags = flags & ~pending_effect_mask;
    int32_t mouse_mode = query_mouse_tracking_mode_locked(session->terminal);
    uint32_t default_fg_argb = eta_rgb_to_argb(colors.foreground);
    uint32_t default_bg_argb = eta_rgb_to_argb(colors.background);
    uint32_t cursor_argb = colors.cursor_has_value ? eta_rgb_to_argb(colors.cursor) : 0u;

    /*
     * libghostty-vt 的 render_state dirty 仅跟踪网格单元变化；纯光标移动（例如 bash 回显退格/左右方向键）、
     * 光标显隐/形态切换（DECSCUSR/?25）或模式标志变化不会把网格标脏，此处显式比对快照元数据并提升为 PARTIAL，
     * 既保证 UI 即时重绘光标，又允许行级缓存复用未改动行。
     */
    bool meta_changed =
        !session->has_last_snapshot ||
        session->last_cols != cols ||
        session->last_viewport_rows != viewport_rows ||
        session->last_cursor_vp_x != cursor_vp_x ||
        session->last_cursor_vp_y != cursor_vp_y ||
        session->last_active_cx != active_cx ||
        session->last_active_cy != active_cy ||
        session->last_cursor_style != cursor_style ||
        session->last_visual_flags != visual_flags ||
        session->last_mouse_mode != mouse_mode ||
        session->last_kitty_flags != kitty_flags ||
        session->last_default_fg_argb != default_fg_argb ||
        session->last_default_bg_argb != default_bg_argb ||
        session->last_cursor_argb != cursor_argb ||
        session->last_sb_offset != sb.offset ||
        session->last_sb_total != sb.total;
    if (dirty == GHOSTTY_RENDER_STATE_DIRTY_FALSE && meta_changed) {
        dirty = GHOSTTY_RENDER_STATE_DIRTY_PARTIAL;
    }
    if (only_if_dirty && dirty == GHOSTTY_RENDER_STATE_DIRTY_FALSE) {
        pthread_mutex_unlock(&session->lock);
        return 0;
    }

    size_t captured_rows = (size_t)actual_overscan.above + (size_t)viewport_rows + (size_t)actual_overscan.below;
    size_t row_ids_len = 0;
    size_t row_meta_len = 0;
    size_t cell_count = 0;
    size_t cells_len = 0;

    if (!eta_size_mul(captured_rows, 2u, &row_ids_len) ||
        !eta_size_mul(captured_rows, 2u, &row_meta_len) ||
        !eta_size_mul(captured_rows, (size_t)cols, &cell_count) ||
        !eta_size_mul(cell_count, ETA_VT_CELL_STRIDE, &cells_len)) {
        pthread_mutex_unlock(&session->lock);
        return -1;
    }

    int64_t *row_ids = row_ids_len > 0 ? (int64_t *)calloc(row_ids_len, sizeof(int64_t)) : NULL;
    int32_t *row_meta = row_meta_len > 0 ? (int32_t *)calloc(row_meta_len, sizeof(int32_t)) : NULL;
    int32_t *cells = cells_len > 0 ? (int32_t *)calloc(cells_len, sizeof(int32_t)) : NULL;
    EtaByteBuf text_buf = {0};
    EtaLinkTable links;

    if ((row_ids_len > 0 && row_ids == NULL) ||
        (row_meta_len > 0 && row_meta == NULL) ||
        (cells_len > 0 && cells == NULL) ||
        !eta_link_table_init(&links)) {
        free(row_ids);
        free(row_meta);
        free(cells);
        eta_link_table_free(&links);
        pthread_mutex_unlock(&session->lock);
        return -1;
    }

    if (ghostty_render_state_get(session->render_state,
                                 GHOSTTY_RENDER_STATE_DATA_ROW_ITERATOR,
                                 &session->row_iter) != GHOSTTY_SUCCESS) {
        free(row_ids);
        free(row_meta);
        free(cells);
        eta_link_table_free(&links);
        pthread_mutex_unlock(&session->lock);
        return -1;
    }

    uint8_t link_stack[512];
    uint8_t grapheme_stack[128];
    size_t r = 0;

    while (r < captured_rows && ghostty_render_state_row_iterator_next(session->row_iter)) {
        GhosttyRenderStateRowId rid = {0};
        int32_t viewport_y = 0;
        bool row_dirty = false;
        GhosttyRow raw_row = 0;

        (void)ghostty_render_state_row_get(session->row_iter, GHOSTTY_RENDER_STATE_ROW_DATA_ID, &rid);
        (void)ghostty_render_state_row_get(session->row_iter, GHOSTTY_RENDER_STATE_ROW_DATA_VIEWPORT_Y, &viewport_y);
        (void)ghostty_render_state_row_get(session->row_iter, GHOSTTY_RENDER_STATE_ROW_DATA_DIRTY, &row_dirty);
        (void)ghostty_render_state_row_get(session->row_iter, GHOSTTY_RENDER_STATE_ROW_DATA_RAW, &raw_row);

        bool wrapped = false;
        bool wrap_cont = false;
        bool row_has_hyperlink = false;
        bool row_has_grapheme = false;
        GhosttyRowSemanticPrompt semantic = GHOSTTY_ROW_SEMANTIC_NONE;
        (void)ghostty_row_get(raw_row, GHOSTTY_ROW_DATA_WRAP, &wrapped);
        (void)ghostty_row_get(raw_row, GHOSTTY_ROW_DATA_WRAP_CONTINUATION, &wrap_cont);
        (void)ghostty_row_get(raw_row, GHOSTTY_ROW_DATA_HYPERLINK, &row_has_hyperlink);
        (void)ghostty_row_get(raw_row, GHOSTTY_ROW_DATA_GRAPHEME, &row_has_grapheme);
        (void)ghostty_row_get(raw_row, GHOSTTY_ROW_DATA_SEMANTIC_PROMPT, &semantic);

        uint32_t rflags = 0u;
        if (row_dirty || dirty == GHOSTTY_RENDER_STATE_DIRTY_FULL) rflags |= ETA_VT_ROW_FLAG_DIRTY;
        if (wrapped) rflags |= ETA_VT_ROW_FLAG_WRAPPED;
        if (wrap_cont) rflags |= ETA_VT_ROW_FLAG_WRAP_CONTINUATION;
        if (row_has_hyperlink) rflags |= ETA_VT_ROW_FLAG_HAS_HYPERLINK;
        if (row_has_grapheme) rflags |= ETA_VT_ROW_FLAG_HAS_GRAPHEME;
        rflags |= (((uint32_t)semantic & 0x3u) << ETA_VT_ROW_SEMANTIC_SHIFT);

        row_ids[r * 2u] = (int64_t)rid.bits[0];
        row_ids[r * 2u + 1u] = (int64_t)rid.bits[1];
        row_meta[r * 2u] = (int32_t)rflags;
        row_meta[r * 2u + 1u] = viewport_y;

        if (ghostty_render_state_row_get(session->row_iter,
                                         GHOSTTY_RENDER_STATE_ROW_DATA_CELLS,
                                         &session->row_cells) == GHOSTTY_SUCCESS) {
            uint16_t c = 0;
            while (c < cols && ghostty_render_state_row_cells_next(session->row_cells)) {
                GhosttyCell raw_cell = 0;
                (void)ghostty_render_state_row_cells_get(session->row_cells,
                                                         GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_RAW,
                                                         &raw_cell);

                GhosttyCellContentTag content_tag = GHOSTTY_CELL_CONTENT_CODEPOINT;
                GhosttyCellWide wide = GHOSTTY_CELL_WIDE_NARROW;
                uint32_t codepoint = 0;
                bool has_styling = false;
                bool cell_has_hyperlink = false;
                bool selected = false;

                (void)ghostty_cell_get(raw_cell, GHOSTTY_CELL_DATA_CONTENT_TAG, &content_tag);
                (void)ghostty_cell_get(raw_cell, GHOSTTY_CELL_DATA_WIDE, &wide);
                (void)ghostty_cell_get(raw_cell, GHOSTTY_CELL_DATA_CODEPOINT, &codepoint);
                (void)ghostty_cell_get(raw_cell, GHOSTTY_CELL_DATA_HAS_STYLING, &has_styling);
                if (row_has_hyperlink) {
                    (void)ghostty_cell_get(raw_cell, GHOSTTY_CELL_DATA_HAS_HYPERLINK, &cell_has_hyperlink);
                }
                (void)ghostty_render_state_row_cells_get(session->row_cells,
                                                         GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_SELECTED,
                                                         &selected);

                uint32_t fg_argb = 0u;
                uint32_t bg_argb = 0u;
                uint32_t ul_argb = 0u;
                uint32_t attr = 0u;

                if (has_styling) {
                    GhosttyStyle style;
                    ghostty_style_default(&style);
                    if (ghostty_render_state_row_cells_get(session->row_cells,
                                                           GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_STYLE,
                                                           &style) == GHOSTTY_SUCCESS) {
                        fg_argb = eta_resolve_style_color(&style.fg_color, colors.palette);
                        bg_argb = eta_resolve_style_color(&style.bg_color, colors.palette);
                        ul_argb = eta_resolve_style_color(&style.underline_color, colors.palette);
                        /* Low 11 bits of GhosttyStyleFlags match ETA_VT_CELL_* bits 0..10. */
                        attr |= (uint32_t)(style.flags & 0x07FFu);
                    }
                }

                if (content_tag == GHOSTTY_CELL_CONTENT_BG_COLOR_PALETTE ||
                    content_tag == GHOSTTY_CELL_CONTENT_BG_COLOR_RGB) {
                    GhosttyColorRgb bg_rgb = {0};
                    if (ghostty_render_state_row_cells_get(session->row_cells,
                                                           GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_BG_COLOR,
                                                           &bg_rgb) == GHOSTTY_SUCCESS) {
                        bg_argb = eta_rgb_to_argb(bg_rgb);
                    }
                }

                attr |= (((uint32_t)wide & 0x3u) << ETA_VT_CELL_WIDE_SHIFT);
                if (selected) attr |= ETA_VT_CELL_SELECTED;

                int32_t glyph_val = 0;
                int32_t glyph_len = 0;

                if (wide != GHOSTTY_CELL_WIDE_SPACER_TAIL && wide != GHOSTTY_CELL_WIDE_SPACER_HEAD) {
                    if (content_tag == GHOSTTY_CELL_CONTENT_CODEPOINT) {
                        if (codepoint != 0u) {
                            glyph_val = (int32_t)codepoint;
                            attr |= ETA_VT_CELL_HAS_TEXT;
                        }
                    } else if (content_tag == GHOSTTY_CELL_CONTENT_CODEPOINT_GRAPHEME) {
                        GhosttyBuffer gbuf = {
                            .ptr = grapheme_stack,
                            .cap = sizeof(grapheme_stack),
                            .len = 0,
                        };
                        GhosttyResult gres = ghostty_render_state_row_cells_get(
                            session->row_cells,
                            GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_GRAPHEMES_UTF8,
                            &gbuf);
                        const uint8_t *gptr = NULL;
                        uint8_t *heap_g = NULL;
                        size_t glen = 0;

                        if (gres == GHOSTTY_SUCCESS && gbuf.len > 0) {
                            gptr = grapheme_stack;
                            glen = gbuf.len;
                        } else if (gres == GHOSTTY_OUT_OF_SPACE && gbuf.len > 0 && gbuf.len <= 4096u) {
                            heap_g = (uint8_t *)malloc(gbuf.len);
                            if (heap_g != NULL) {
                                GhosttyBuffer hbuf = { .ptr = heap_g, .cap = gbuf.len, .len = 0 };
                                if (ghostty_render_state_row_cells_get(
                                        session->row_cells,
                                        GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_GRAPHEMES_UTF8,
                                        &hbuf) == GHOSTTY_SUCCESS) {
                                    gptr = heap_g;
                                    glen = hbuf.len;
                                }
                            }
                        }

                        if (gptr != NULL && glen > 0 && glen <= (size_t)INT32_MAX) {
                            size_t off = text_buf.len;
                            if (off <= (size_t)INT32_MAX &&
                                eta_bytebuf_append(&text_buf, gptr, glen, ETA_MAX_FRAME_TEXT_BYTES)) {
                                glyph_val = (int32_t)off;
                                glyph_len = (int32_t)glen;
                                attr |= ETA_VT_CELL_HAS_TEXT | ETA_VT_CELL_GRAPHEME;
                            }
                        } else if (codepoint != 0u) {
                            glyph_val = (int32_t)codepoint;
                            attr |= ETA_VT_CELL_HAS_TEXT;
                        }
                        free(heap_g);
                    }
                }

                if (cell_has_hyperlink) {
                    GhosttyPoint pt;
                    bool pt_valid = false;
                    if (viewport_y >= 0 && (uint32_t)viewport_y < viewport_rows) {
                        pt.tag = GHOSTTY_POINT_TAG_VIEWPORT;
                        pt.value.coordinate.x = c;
                        pt.value.coordinate.y = (uint32_t)viewport_y;
                        pt_valid = true;
                    } else {
                        int64_t abs_y = (int64_t)sb.offset + (int64_t)viewport_y;
                        if (abs_y >= 0 && (uint64_t)abs_y < sb.total && abs_y <= (int64_t)UINT32_MAX) {
                            pt.tag = GHOSTTY_POINT_TAG_SCREEN;
                            pt.value.coordinate.x = c;
                            pt.value.coordinate.y = (uint32_t)abs_y;
                            pt_valid = true;
                        }
                    }

                    if (pt_valid) {
                        GhosttyGridRef ref = {0};
                        if (ghostty_terminal_grid_ref(session->terminal, pt, &ref) == GHOSTTY_SUCCESS) {
                            size_t uri_len = 0;
                            GhosttyResult ures = ghostty_grid_ref_hyperlink_uri(
                                &ref, link_stack, sizeof(link_stack), &uri_len);
                            if (ures == GHOSTTY_SUCCESS && uri_len > 0) {
                                uint16_t lid = eta_link_table_intern(&links, link_stack, uri_len);
                                attr |= ((uint32_t)lid << ETA_VT_CELL_HYPERLINK_SHIFT);
                            } else if (ures == GHOSTTY_OUT_OF_SPACE && uri_len > 0 && uri_len <= 8192u) {
                                uint8_t *heap_uri = (uint8_t *)malloc(uri_len);
                                if (heap_uri != NULL) {
                                    size_t actual = 0;
                                    if (ghostty_grid_ref_hyperlink_uri(&ref, heap_uri, uri_len, &actual) == GHOSTTY_SUCCESS &&
                                        actual > 0) {
                                        uint16_t lid = eta_link_table_intern(&links, heap_uri, actual);
                                        attr |= ((uint32_t)lid << ETA_VT_CELL_HYPERLINK_SHIFT);
                                    }
                                    free(heap_uri);
                                }
                            }
                        }
                    }
                }

                size_t base = (r * (size_t)cols + (size_t)c) * ETA_VT_CELL_STRIDE;
                cells[base + 0] = (int32_t)fg_argb;
                cells[base + 1] = (int32_t)bg_argb;
                cells[base + 2] = (int32_t)ul_argb;
                cells[base + 3] = (int32_t)attr;
                cells[base + 4] = glyph_val;
                cells[base + 5] = glyph_len;
                c++;
            }
        }
        r++;
    }

    int64_t first_abs_row = (int64_t)sb.offset - (int64_t)actual_overscan.above;
    if (first_abs_row < 0) first_abs_row = 0;

    out_frame->meta[ETA_VT_META_DIRTY] = (int32_t)dirty;
    out_frame->meta[ETA_VT_META_COLS] = (int32_t)cols;
    out_frame->meta[ETA_VT_META_VIEWPORT_ROWS] = (int32_t)viewport_rows;
    out_frame->meta[ETA_VT_META_CAPTURED_ROWS] = (int32_t)r;
    out_frame->meta[ETA_VT_META_OVERSCAN_ABOVE] = (int32_t)actual_overscan.above;
    out_frame->meta[ETA_VT_META_OVERSCAN_BELOW] = (int32_t)actual_overscan.below;
    out_frame->meta[ETA_VT_META_TOTAL_ROWS] = eta_clamp_i32_from_u64(sb.total);
    out_frame->meta[ETA_VT_META_VIEWPORT_TOP_ROW] = eta_clamp_i32_from_u64(sb.offset);
    out_frame->meta[ETA_VT_META_FIRST_CAPTURED_ABS_ROW] = eta_clamp_i32_from_u64((uint64_t)first_abs_row);
    out_frame->meta[ETA_VT_META_CURSOR_VIEWPORT_COL] = cursor_vp_x;
    out_frame->meta[ETA_VT_META_CURSOR_VIEWPORT_ROW] = cursor_vp_y;
    out_frame->meta[ETA_VT_META_CURSOR_ACTIVE_COL] = (int32_t)active_cx;
    out_frame->meta[ETA_VT_META_CURSOR_ACTIVE_ROW] = (int32_t)active_cy;
    out_frame->meta[ETA_VT_META_CURSOR_STYLE] = cursor_style;
    out_frame->meta[ETA_VT_META_FLAGS] = (int32_t)flags;
    out_frame->meta[ETA_VT_META_MOUSE_TRACKING_MODE] = mouse_mode;
    out_frame->meta[ETA_VT_META_KITTY_KEYBOARD_FLAGS] = (int32_t)kitty_flags;
    out_frame->meta[ETA_VT_META_DEFAULT_FG_ARGB] = (int32_t)default_fg_argb;
    out_frame->meta[ETA_VT_META_DEFAULT_BG_ARGB] = (int32_t)default_bg_argb;
    out_frame->meta[ETA_VT_META_CURSOR_ARGB] = (int32_t)cursor_argb;
    out_frame->meta[ETA_VT_META_HYPERLINK_COUNT] = eta_clamp_i32_from_size(links.count);
    out_frame->meta[ETA_VT_META_TEXT_BYTES_LEN] = eta_clamp_i32_from_size(text_buf.len);
    out_frame->meta[ETA_VT_META_HYPERLINKS_BYTES_LEN] = eta_clamp_i32_from_size(links.bytes.len);
    out_frame->meta[ETA_VT_META_GENERATION] = (int32_t)session->generation;

    out_frame->row_ids = row_ids;
    out_frame->row_ids_len = r * 2u;
    out_frame->row_meta = row_meta;
    out_frame->row_meta_len = r * 2u;
    out_frame->cells = cells;
    out_frame->cells_len = r * (size_t)cols * ETA_VT_CELL_STRIDE;
    out_frame->text_utf8 = text_buf.data;
    out_frame->text_utf8_len = text_buf.len;
    out_frame->hyperlink_offsets = links.offsets;
    out_frame->hyperlink_offsets_len = links.count + 1u;
    out_frame->hyperlinks_utf8 = links.bytes.data;
    out_frame->hyperlinks_utf8_len = links.bytes.len;

    session->has_last_snapshot = true;
    session->last_cols = cols;
    session->last_viewport_rows = viewport_rows;
    session->last_cursor_vp_x = cursor_vp_x;
    session->last_cursor_vp_y = cursor_vp_y;
    session->last_active_cx = active_cx;
    session->last_active_cy = active_cy;
    session->last_cursor_style = cursor_style;
    session->last_visual_flags = visual_flags;
    session->last_mouse_mode = mouse_mode;
    session->last_kitty_flags = kitty_flags;
    session->last_default_fg_argb = default_fg_argb;
    session->last_default_bg_argb = default_bg_argb;
    session->last_cursor_argb = cursor_argb;
    session->last_sb_offset = sb.offset;
    session->last_sb_total = sb.total;
    session->force_full_dirty = false;
    (void)ghostty_render_state_clean(session->render_state);
    pthread_mutex_unlock(&session->lock);
    return 1;
}

bool eta_vt_get_terminal_state(EtaVtSession *session, int32_t out_state[ETA_VT_STATE_LEN]) {
    if (session == NULL || out_state == NULL) return false;
    pthread_mutex_lock(&session->lock);

    uint16_t cols = 0;
    uint16_t rows = 0;
    uint16_t cx = 0;
    uint16_t cy = 0;
    GhosttyTerminalScrollbar sb = {0};
    GhosttyKittyKeyFlags kitty_flags = 0;
    GhosttyCursorStyle cursor_style = GHOSTTY_CURSOR_STYLE_BLOCK;
    bool has_cursor_color = false;
    GhosttyColorRgb cur_rgb = {0};

    (void)ghostty_terminal_get(session->terminal, GHOSTTY_TERMINAL_DATA_COLS, &cols);
    (void)ghostty_terminal_get(session->terminal, GHOSTTY_TERMINAL_DATA_ROWS, &rows);
    (void)ghostty_terminal_get(session->terminal, GHOSTTY_TERMINAL_DATA_CURSOR_X, &cx);
    (void)ghostty_terminal_get(session->terminal, GHOSTTY_TERMINAL_DATA_CURSOR_Y, &cy);
    (void)ghostty_terminal_get(session->terminal, GHOSTTY_TERMINAL_DATA_SCROLLBAR, &sb);
    (void)ghostty_terminal_get(session->terminal, GHOSTTY_TERMINAL_DATA_KITTY_KEYBOARD_FLAGS, &kitty_flags);
    if (ghostty_terminal_get(session->terminal, GHOSTTY_TERMINAL_DATA_COLOR_CURSOR, &cur_rgb) == GHOSTTY_SUCCESS) {
        has_cursor_color = true;
    }
    /* Read cursor style from last render_state if available, without mutating dirty state. */
    (void)ghostty_render_state_get(session->render_state,
                                   GHOSTTY_RENDER_STATE_DATA_CURSOR_VISUAL_STYLE,
                                   &cursor_style);

    uint32_t flags = collect_flags_locked(session, NULL, has_cursor_color);
    int32_t mouse_mode = query_mouse_tracking_mode_locked(session->terminal);

    out_state[ETA_VT_STATE_COLS] = (int32_t)cols;
    out_state[ETA_VT_STATE_ROWS] = (int32_t)rows;
    out_state[ETA_VT_STATE_TOTAL_ROWS] = eta_clamp_i32_from_u64(sb.total);
    out_state[ETA_VT_STATE_VIEWPORT_TOP_ROW] = eta_clamp_i32_from_u64(sb.offset);
    out_state[ETA_VT_STATE_CURSOR_ACTIVE_COL] = (int32_t)cx;
    out_state[ETA_VT_STATE_CURSOR_ACTIVE_ROW] = (int32_t)cy;
    out_state[ETA_VT_STATE_CURSOR_STYLE] = (int32_t)cursor_style;
    out_state[ETA_VT_STATE_FLAGS] = (int32_t)flags;
    out_state[ETA_VT_STATE_MOUSE_TRACKING_MODE] = mouse_mode;
    out_state[ETA_VT_STATE_KITTY_KEYBOARD_FLAGS] = (int32_t)kitty_flags;

    pthread_mutex_unlock(&session->lock);
    return true;
}

bool eta_vt_encode_key(EtaVtSession *session,
                       int32_t ghostty_key,
                       int32_t action,
                       int32_t mods,
                       int32_t consumed_mods,
                       uint32_t unshifted_codepoint,
                       const uint8_t *utf8_ptr,
                       size_t utf8_len,
                       bool composing,
                       EtaVtBytes *out) {
    if (out != NULL) {
        out->ptr = NULL;
        out->len = 0;
    }
    if (session == NULL || out == NULL) return false;
    if (action < 0 || action > (int32_t)GHOSTTY_KEY_ACTION_REPEAT) return false;
    if (ghostty_key < 0) return false;

    pthread_mutex_lock(&session->lock);
    if (ghostty_key_encoder_set_from_terminal(session->key_encoder, session->terminal) != GHOSTTY_SUCCESS) {
        pthread_mutex_unlock(&session->lock);
        return false;
    }

    GhosttyResult r = GHOSTTY_SUCCESS;
    r = ghostty_key_event_set_action(session->key_event, (GhosttyKeyAction)action);
    if (r == GHOSTTY_SUCCESS) r = ghostty_key_event_set_key(session->key_event, (GhosttyKey)ghostty_key);
    if (r == GHOSTTY_SUCCESS) r = ghostty_key_event_set_mods(session->key_event, (GhosttyMods)(mods & 0xFFFF));
    if (r == GHOSTTY_SUCCESS) r = ghostty_key_event_set_consumed_mods(session->key_event, (GhosttyMods)(consumed_mods & 0xFFFF));
    if (r == GHOSTTY_SUCCESS) r = ghostty_key_event_set_composing(session->key_event, composing);
    if (r == GHOSTTY_SUCCESS) r = ghostty_key_event_set_unshifted_codepoint(session->key_event, unshifted_codepoint);
    if (r == GHOSTTY_SUCCESS) {
        GhosttyString text = {
            .ptr = (utf8_len > 0 && utf8_ptr != NULL) ? utf8_ptr : NULL,
            .len = (utf8_len > 0 && utf8_ptr != NULL) ? utf8_len : 0u,
        };
        r = ghostty_key_event_set_utf8(session->key_event, text);
    }

    bool ok = false;
    if (r == GHOSTTY_SUCCESS) {
        uint8_t stack[128];
        size_t written = 0;
        GhosttyResult eres = ghostty_key_encoder_encode(
            session->key_encoder, session->key_event, stack, sizeof(stack), &written);
        if (eres == GHOSTTY_SUCCESS) {
            if (written > 0) {
                uint8_t *copy = (uint8_t *)malloc(written);
                if (copy != NULL) {
                    memcpy(copy, stack, written);
                    out->ptr = copy;
                    out->len = written;
                    ok = true;
                }
            } else {
                ok = true;
            }
        } else if (eres == GHOSTTY_OUT_OF_SPACE && written > 0 && written <= 4096u) {
            uint8_t *heap = (uint8_t *)malloc(written);
            if (heap != NULL) {
                size_t actual = 0;
                if (ghostty_key_encoder_encode(
                        session->key_encoder, session->key_event, heap, written, &actual) == GHOSTTY_SUCCESS) {
                    out->ptr = heap;
                    out->len = actual;
                    ok = true;
                } else {
                    free(heap);
                }
            }
        }
    }

    /* Always clear borrowed utf8 pointer before unlocking. */
    (void)ghostty_key_event_set_utf8(session->key_event, (GhosttyString){0});
    pthread_mutex_unlock(&session->lock);
    return ok;
}

static bool encode_mouse_locked(EtaVtSession *session,
                                int32_t button,
                                int32_t action,
                                int32_t mods,
                                float pos_x,
                                float pos_y,
                                uint32_t screen_w,
                                uint32_t screen_h,
                                uint32_t cell_w,
                                uint32_t cell_h,
                                uint32_t pad_left,
                                uint32_t pad_top,
                                bool any_button_pressed,
                                EtaVtBytes *out) {
    if (action < 0 || action > (int32_t)GHOSTTY_MOUSE_ACTION_MOTION) return false;
    if (button < 0 || button > (int32_t)GHOSTTY_MOUSE_BUTTON_ELEVEN) return false;
    if (!isfinite(pos_x) || !isfinite(pos_y) ||
        fabsf(pos_x) > ETA_MAX_MOUSE_COORD_PX || fabsf(pos_y) > ETA_MAX_MOUSE_COORD_PX) {
        return false;
    }
    if (screen_w == 0u || screen_h == 0u ||
        screen_w > ETA_MAX_SCREEN_PX || screen_h > ETA_MAX_SCREEN_PX ||
        cell_w == 0u || cell_h == 0u ||
        cell_w > ETA_MAX_CELL_PX || cell_h > ETA_MAX_CELL_PX ||
        pad_left > ETA_MAX_SCREEN_PX || pad_top > ETA_MAX_SCREEN_PX) {
        return false;
    }

    /* Wheel buttons (4=up, 5=down) are press-only in terminal mouse protocols. */
    if ((button == GHOSTTY_MOUSE_BUTTON_FOUR || button == GHOSTTY_MOUSE_BUTTON_FIVE) &&
        action != GHOSTTY_MOUSE_ACTION_PRESS) {
        return true;
    }

    if (ghostty_mouse_encoder_set_from_terminal(session->mouse_encoder, session->terminal) != GHOSTTY_SUCCESS) {
        return false;
    }

    GhosttyMouseEncoderSize size = GHOSTTY_INIT_SIZED(GhosttyMouseEncoderSize);
    size.screen_width = screen_w;
    size.screen_height = screen_h;
    size.cell_width = cell_w;
    size.cell_height = cell_h;
    size.padding_left = pad_left;
    size.padding_top = pad_top;
    size.padding_right = 0u;
    size.padding_bottom = 0u;

    bool any_pressed = any_button_pressed || (action == GHOSTTY_MOUSE_ACTION_PRESS);
    if (ghostty_mouse_encoder_set(session->mouse_encoder, GHOSTTY_MOUSE_ENCODER_OPT_SIZE, &size) != GHOSTTY_SUCCESS ||
        ghostty_mouse_encoder_set(session->mouse_encoder,
                                  GHOSTTY_MOUSE_ENCODER_OPT_ANY_BUTTON_PRESSED,
                                  &any_pressed) != GHOSTTY_SUCCESS) {
        return false;
    }

    if (ghostty_mouse_event_set_action(session->mouse_event, (GhosttyMouseAction)action) != GHOSTTY_SUCCESS) {
        return false;
    }
    if (button == GHOSTTY_MOUSE_BUTTON_UNKNOWN) {
        if (ghostty_mouse_event_clear_button(session->mouse_event) != GHOSTTY_SUCCESS) return false;
    } else {
        if (ghostty_mouse_event_set_button(session->mouse_event, (GhosttyMouseButton)button) != GHOSTTY_SUCCESS) {
            return false;
        }
    }
    if (ghostty_mouse_event_set_mods(session->mouse_event, (GhosttyMods)(mods & 0xFFFF)) != GHOSTTY_SUCCESS) {
        return false;
    }
    GhosttyMousePosition pos = { .x = pos_x, .y = pos_y };
    if (ghostty_mouse_event_set_position(session->mouse_event, pos) != GHOSTTY_SUCCESS) {
        return false;
    }

    uint8_t stack[128];
    size_t written = 0;
    GhosttyResult res = ghostty_mouse_encoder_encode(
        session->mouse_encoder, session->mouse_event, stack, sizeof(stack), &written);
    if (res != GHOSTTY_SUCCESS) return false;
    if (written == 0) return true;

    uint8_t *copy = (uint8_t *)malloc(written);
    if (copy == NULL) return false;
    memcpy(copy, stack, written);
    out->ptr = copy;
    out->len = written;
    return true;
}

bool eta_vt_encode_mouse(EtaVtSession *session,
                         int32_t button,
                         int32_t action,
                         int32_t mods,
                         float pos_x,
                         float pos_y,
                         int32_t screen_width_px,
                         int32_t screen_height_px,
                         int32_t cell_width_px,
                         int32_t cell_height_px,
                         int32_t padding_left_px,
                         int32_t padding_top_px,
                         bool any_button_pressed,
                         EtaVtBytes *out) {
    if (out != NULL) {
        out->ptr = NULL;
        out->len = 0;
    }
    if (session == NULL || out == NULL ||
        screen_width_px <= 0 || screen_height_px <= 0 ||
        cell_width_px <= 0 || cell_height_px <= 0 ||
        padding_left_px < 0 || padding_top_px < 0) {
        return false;
    }
    pthread_mutex_lock(&session->lock);
    bool ok = encode_mouse_locked(session,
                                  button,
                                  action,
                                  mods,
                                  pos_x,
                                  pos_y,
                                  (uint32_t)screen_width_px,
                                  (uint32_t)screen_height_px,
                                  (uint32_t)cell_width_px,
                                  (uint32_t)cell_height_px,
                                  (uint32_t)padding_left_px,
                                  (uint32_t)padding_top_px,
                                  any_button_pressed,
                                  out);
    pthread_mutex_unlock(&session->lock);
    return ok;
}

bool eta_vt_encode_mouse_cell(EtaVtSession *session,
                              int32_t button,
                              int32_t action,
                              int32_t mods,
                              int32_t col_1based,
                              int32_t row_1based,
                              bool any_button_pressed,
                              EtaVtBytes *out) {
    if (out != NULL) {
        out->ptr = NULL;
        out->len = 0;
    }
    if (session == NULL || out == NULL) return false;

    pthread_mutex_lock(&session->lock);
    uint32_t cols = session->cols > 0 ? (uint32_t)session->cols : 1u;
    uint32_t rows = session->rows > 0 ? (uint32_t)session->rows : 1u;
    uint32_t cw = (session->cell_width_px > 0 && session->cell_width_px <= ETA_MAX_CELL_PX)
                  ? session->cell_width_px : ETA_DEFAULT_CELL_W_PX;
    uint32_t ch = (session->cell_height_px > 0 && session->cell_height_px <= ETA_MAX_CELL_PX)
                  ? session->cell_height_px : ETA_DEFAULT_CELL_H_PX;

    uint32_t c0 = col_1based <= 1 ? 0u : (uint32_t)(col_1based - 1);
    uint32_t r0 = row_1based <= 1 ? 0u : (uint32_t)(row_1based - 1);
    if (c0 >= cols) c0 = cols - 1u;
    if (r0 >= rows) r0 = rows - 1u;

    float px = (float)(c0 * cw) + ((float)cw * 0.5f);
    float py = (float)(r0 * ch) + ((float)ch * 0.5f);
    bool ok = encode_mouse_locked(session,
                                  button,
                                  action,
                                  mods,
                                  px,
                                  py,
                                  cols * cw,
                                  rows * ch,
                                  cw,
                                  ch,
                                  0u,
                                  0u,
                                  any_button_pressed,
                                  out);
    pthread_mutex_unlock(&session->lock);
    return ok;
}

bool eta_vt_encode_paste(EtaVtSession *session,
                         const uint8_t *utf8_ptr,
                         size_t utf8_len,
                         EtaVtBytes *out) {
    if (out != NULL) {
        out->ptr = NULL;
        out->len = 0;
    }
    if (session == NULL || out == NULL) return false;
    if (utf8_len == 0 || utf8_ptr == NULL) return true;

    pthread_mutex_lock(&session->lock);
    bool bracketed = query_mode_locked(session->terminal, GHOSTTY_MODE_BRACKETED_PASTE);
    pthread_mutex_unlock(&session->lock);

    char *mutable_in = (char *)malloc(utf8_len);
    if (mutable_in == NULL) return false;
    memcpy(mutable_in, utf8_ptr, utf8_len);

    size_t needed = 0;
    GhosttyResult res = ghostty_paste_encode(mutable_in, utf8_len, bracketed, NULL, 0u, &needed);
    if (res == GHOSTTY_SUCCESS && needed == 0) {
        free(mutable_in);
        return true;
    }
    if (res != GHOSTTY_OUT_OF_SPACE || needed == 0) {
        free(mutable_in);
        return false;
    }

    uint8_t *encoded = (uint8_t *)malloc(needed);
    if (encoded == NULL) {
        free(mutable_in);
        return false;
    }
    size_t written = 0;
    res = ghostty_paste_encode(mutable_in, utf8_len, bracketed, encoded, needed, &written);
    free(mutable_in);
    if (res != GHOSTTY_SUCCESS) {
        free(encoded);
        return false;
    }
    out->ptr = encoded;
    out->len = written;
    return true;
}

bool eta_vt_is_paste_safe(const uint8_t *utf8_ptr, size_t utf8_len) {
    if (utf8_ptr == NULL || utf8_len == 0) return true;
    return ghostty_paste_is_safe((const char *)utf8_ptr, utf8_len);
}

bool eta_vt_encode_focus(EtaVtSession *session, bool focused, EtaVtBytes *out) {
    if (out != NULL) {
        out->ptr = NULL;
        out->len = 0;
    }
    if (session == NULL || out == NULL) return false;

    pthread_mutex_lock(&session->lock);
    bool enabled = query_mode_locked(session->terminal, GHOSTTY_MODE_FOCUS_EVENT);
    pthread_mutex_unlock(&session->lock);
    if (!enabled) return true;

    uint8_t stack[16];
    size_t written = 0;
    GhosttyFocusEvent ev = focused ? GHOSTTY_FOCUS_GAINED : GHOSTTY_FOCUS_LOST;
    if (ghostty_focus_encode(ev, stack, sizeof(stack), &written) != GHOSTTY_SUCCESS) {
        return false;
    }
    if (written == 0) return true;

    uint8_t *copy = (uint8_t *)malloc(written);
    if (copy == NULL) return false;
    memcpy(copy, stack, written);
    out->ptr = copy;
    out->len = written;
    return true;
}

bool eta_vt_get_hyperlink_at(EtaVtSession *session,
                             int32_t coord_space,
                             int32_t row,
                             int32_t col,
                             EtaVtBytes *out) {
    if (out != NULL) {
        out->ptr = NULL;
        out->len = 0;
    }
    GhosttyPointTag tag;
    if (session == NULL || out == NULL || row < 0 || col < 0 || !coord_space_to_tag(coord_space, &tag)) {
        return false;
    }

    pthread_mutex_lock(&session->lock);
    if (col >= (int32_t)session->cols) {
        pthread_mutex_unlock(&session->lock);
        return true;
    }
    GhosttyPoint pt = {
        .tag = tag,
        .value = { .coordinate = { .x = (uint16_t)col, .y = (uint32_t)row } },
    };
    GhosttyGridRef ref = {0};
    if (ghostty_terminal_grid_ref(session->terminal, pt, &ref) != GHOSTTY_SUCCESS) {
        pthread_mutex_unlock(&session->lock);
        return true;
    }
    size_t needed = 0;
    GhosttyResult res = ghostty_grid_ref_hyperlink_uri(&ref, NULL, 0u, &needed);
    if (res == GHOSTTY_SUCCESS || needed == 0) {
        pthread_mutex_unlock(&session->lock);
        return true;
    }
    if (res != GHOSTTY_OUT_OF_SPACE || needed > 65536u) {
        pthread_mutex_unlock(&session->lock);
        return false;
    }
    uint8_t *buf = (uint8_t *)malloc(needed);
    if (buf == NULL) {
        pthread_mutex_unlock(&session->lock);
        return false;
    }
    size_t written = 0;
    res = ghostty_grid_ref_hyperlink_uri(&ref, buf, needed, &written);
    pthread_mutex_unlock(&session->lock);
    if (res != GHOSTTY_SUCCESS) {
        free(buf);
        return false;
    }
    out->ptr = buf;
    out->len = written;
    return true;
}

static bool format_selection_locked(EtaVtSession *session,
                                    const GhosttySelection *sel,
                                    bool unwrap,
                                    bool trim,
                                    EtaVtBytes *out) {
    GhosttyFormatterFormat fmt = GHOSTTY_FORMATTER_FORMAT_PLAIN;
    if (ghostty_formatter_set(session->formatter, GHOSTTY_FORMATTER_OPT_EMIT, &fmt) != GHOSTTY_SUCCESS ||
        ghostty_formatter_set(session->formatter, GHOSTTY_FORMATTER_OPT_UNWRAP, &unwrap) != GHOSTTY_SUCCESS ||
        ghostty_formatter_set(session->formatter, GHOSTTY_FORMATTER_OPT_TRIM, &trim) != GHOSTTY_SUCCESS ||
        ghostty_formatter_set(session->formatter, GHOSTTY_FORMATTER_OPT_SELECTION, sel) != GHOSTTY_SUCCESS) {
        (void)ghostty_formatter_set(session->formatter, GHOSTTY_FORMATTER_OPT_SELECTION, NULL);
        return false;
    }

    uint8_t *raw = NULL;
    size_t raw_len = 0;
    GhosttyResult res = ghostty_formatter_format_alloc(session->formatter, NULL, &raw, &raw_len);
    (void)ghostty_formatter_set(session->formatter, GHOSTTY_FORMATTER_OPT_SELECTION, NULL);
    if (res != GHOSTTY_SUCCESS) {
        return false;
    }
    if (raw == NULL || raw_len == 0) {
        ghostty_free(NULL, raw, raw_len);
        return true;
    }

    uint8_t *copy = (uint8_t *)malloc(raw_len);
    if (copy == NULL) {
        ghostty_free(NULL, raw, raw_len);
        return false;
    }
    memcpy(copy, raw, raw_len);
    ghostty_free(NULL, raw, raw_len);
    out->ptr = copy;
    out->len = raw_len;
    return true;
}

static uint32_t max_row_for_coord_space_locked(EtaVtSession *s, GhosttyPointTag tag) {
    if (tag == GHOSTTY_POINT_TAG_SCREEN) {
        size_t total = 0;
        if (ghostty_terminal_get(s->terminal, GHOSTTY_TERMINAL_DATA_TOTAL_ROWS, &total) == GHOSTTY_SUCCESS &&
            total > 0) {
            return total > (size_t)UINT32_MAX ? UINT32_MAX : (uint32_t)(total - 1u);
        }
        return 0u;
    }
    return s->rows > 0 ? (uint32_t)(s->rows - 1u) : 0u;
}

bool eta_vt_extract_selection_text(EtaVtSession *session,
                                   int32_t coord_space,
                                   int32_t start_row,
                                   int32_t start_col,
                                   int32_t end_row,
                                   int32_t end_col,
                                   bool rectangle,
                                   EtaVtBytes *out) {
    if (out != NULL) {
        out->ptr = NULL;
        out->len = 0;
    }
    GhosttyPointTag tag;
    if (session == NULL || out == NULL || !coord_space_to_tag(coord_space, &tag)) {
        return false;
    }

    pthread_mutex_lock(&session->lock);
    uint32_t max_row = max_row_for_coord_space_locked(session, tag);
    uint16_t max_col = session->cols > 0 ? (uint16_t)(session->cols - 1u) : 0u;

    uint32_t r0 = start_row < 0 ? 0u : ((uint32_t)start_row > max_row ? max_row : (uint32_t)start_row);
    uint32_t r1 = end_row < 0 ? 0u : ((uint32_t)end_row > max_row ? max_row : (uint32_t)end_row);
    uint16_t c0 = start_col < 0 ? 0u : ((uint32_t)start_col > max_col ? max_col : (uint16_t)start_col);
    uint16_t c1 = end_col < 0 ? 0u : ((uint32_t)end_col > max_col ? max_col : (uint16_t)end_col);

    GhosttyPoint p0 = { .tag = tag, .value = { .coordinate = { .x = c0, .y = r0 } } };
    GhosttyPoint p1 = { .tag = tag, .value = { .coordinate = { .x = c1, .y = r1 } } };
    GhosttySelection sel = {0};
    sel.rectangle = rectangle;

    if (ghostty_terminal_grid_ref(session->terminal, p0, &sel.start) != GHOSTTY_SUCCESS ||
        ghostty_terminal_grid_ref(session->terminal, p1, &sel.end) != GHOSTTY_SUCCESS) {
        pthread_mutex_unlock(&session->lock);
        return false;
    }

    GhosttySelection ordered = sel;
    (void)ghostty_terminal_selection_ordered(
        session->terminal, &sel, GHOSTTY_SELECTION_ORDER_FORWARD, &ordered);

    bool ok = format_selection_locked(session, &ordered, true, true, out);
    pthread_mutex_unlock(&session->lock);
    return ok;
}

bool eta_vt_select_word_at(EtaVtSession *session,
                           int32_t coord_space,
                           int32_t row,
                           int32_t col,
                           int32_t out_bounds[4]) {
    GhosttyPointTag tag;
    if (session == NULL || out_bounds == NULL || row < 0 || col < 0 || !coord_space_to_tag(coord_space, &tag)) {
        return false;
    }

    pthread_mutex_lock(&session->lock);
    if (col >= (int32_t)session->cols) {
        pthread_mutex_unlock(&session->lock);
        return false;
    }
    GhosttyPoint pt = {
        .tag = tag,
        .value = { .coordinate = { .x = (uint16_t)col, .y = (uint32_t)row } },
    };
    GhosttyTerminalSelectWordOptions opts = GHOSTTY_INIT_SIZED(GhosttyTerminalSelectWordOptions);
    if (ghostty_terminal_grid_ref(session->terminal, pt, &opts.ref) != GHOSTTY_SUCCESS) {
        pthread_mutex_unlock(&session->lock);
        return false;
    }

    GhosttySelection sel = {0};
    if (ghostty_terminal_select_word(session->terminal, &opts, &sel) != GHOSTTY_SUCCESS) {
        pthread_mutex_unlock(&session->lock);
        return false;
    }

    GhosttySelection ordered = sel;
    (void)ghostty_terminal_selection_ordered(
        session->terminal, &sel, GHOSTTY_SELECTION_ORDER_FORWARD, &ordered);

    GhosttyPointCoordinate start_coord = {0};
    GhosttyPointCoordinate end_coord = {0};
    bool ok = ghostty_terminal_point_from_grid_ref(session->terminal, &ordered.start, tag, &start_coord) == GHOSTTY_SUCCESS &&
              ghostty_terminal_point_from_grid_ref(session->terminal, &ordered.end, tag, &end_coord) == GHOSTTY_SUCCESS;
    pthread_mutex_unlock(&session->lock);

    if (!ok) return false;
    out_bounds[0] = eta_clamp_i32_from_u64(start_coord.y);
    out_bounds[1] = (int32_t)start_coord.x;
    out_bounds[2] = eta_clamp_i32_from_u64(end_coord.y);
    out_bounds[3] = (int32_t)end_coord.x;
    return true;
}

bool eta_vt_get_tail_plain_text(EtaVtSession *session,
                                int32_t max_lines,
                                int32_t max_chars,
                                EtaVtBytes *out) {
    if (out != NULL) {
        out->ptr = NULL;
        out->len = 0;
    }
    if (session == NULL || out == NULL) return false;

    pthread_mutex_lock(&session->lock);
    size_t total_rows = 0;
    if (ghostty_terminal_get(session->terminal, GHOSTTY_TERMINAL_DATA_TOTAL_ROWS, &total_rows) != GHOSTTY_SUCCESS ||
        total_rows == 0 || session->cols == 0) {
        pthread_mutex_unlock(&session->lock);
        return true;
    }

    size_t start_y = 0;
    if (max_lines > 0 && (size_t)max_lines < total_rows) {
        start_y = total_rows - (size_t)max_lines;
    }
    size_t end_y = total_rows - 1u;
    if (start_y > (size_t)UINT32_MAX) start_y = (size_t)UINT32_MAX;
    if (end_y > (size_t)UINT32_MAX) end_y = (size_t)UINT32_MAX;

    GhosttyPoint p0 = {
        .tag = GHOSTTY_POINT_TAG_SCREEN,
        .value = { .coordinate = { .x = 0u, .y = (uint32_t)start_y } },
    };
    GhosttyPoint p1 = {
        .tag = GHOSTTY_POINT_TAG_SCREEN,
        .value = { .coordinate = { .x = (uint16_t)(session->cols - 1u), .y = (uint32_t)end_y } },
    };
    GhosttySelection sel = {0};
    bool ok = false;
    if (ghostty_terminal_grid_ref(session->terminal, p0, &sel.start) == GHOSTTY_SUCCESS &&
        ghostty_terminal_grid_ref(session->terminal, p1, &sel.end) == GHOSTTY_SUCCESS) {
        ok = format_selection_locked(session, &sel, true, true, out);
    }
    pthread_mutex_unlock(&session->lock);

    if (!ok || out->ptr == NULL || out->len == 0 || max_chars <= 0) {
        return ok;
    }

    /* Trim to at most max_chars Unicode codepoints from the tail on UTF-8 boundary. */
    size_t limit = (size_t)max_chars;
    size_t cp_count = 0;
    size_t cut = out->len;
    while (cut > 0 && cp_count < limit) {
        cut--;
        if ((out->ptr[cut] & 0xC0u) != 0x80u) {
            cp_count++;
        }
    }
    if (cut > 0) {
        size_t keep = out->len - cut;
        memmove(out->ptr, out->ptr + cut, keep);
        out->len = keep;
    }
    return true;
}

/* ---- Thin JNI bridge (excluded on host unit test builds) ---- */
#ifndef ETA_GHOSTTY_VT_NO_JNI

#define ETA_JNI_FN(ret, name) \
    JNIEXPORT ret JNICALL Java_io_github_mangi_eta_agent_terminal_GhosttyVtBridge_##name

static EtaVtSession *session_from_handle(jlong handle) {
    if (handle == 0) return NULL;
    return (EtaVtSession *)(uintptr_t)handle;
}

/* Safe standard UTF-8 -> Java String (avoids NewStringUTF Modified-UTF-8 emoji abort). */
static jstring jni_new_string_from_utf8(JNIEnv *env, const uint8_t *bytes, size_t len) {
    if (bytes == NULL || len == 0) {
        jchar empty = 0;
        return (*env)->NewString(env, &empty, 0);
    }
    size_t u16_len = eta_utf8_to_utf16(bytes, len, NULL, 0u);
    if (u16_len > (size_t)INT32_MAX) return NULL;

    jchar stack[256];
    jchar *buf = stack;
    if (u16_len > sizeof(stack) / sizeof(stack[0])) {
        buf = (jchar *)malloc(u16_len * sizeof(jchar));
        if (buf == NULL) return NULL;
    }
    (void)eta_utf8_to_utf16(bytes, len, (uint16_t *)buf, u16_len);
    jstring result = (*env)->NewString(env, buf, (jsize)u16_len);
    if (buf != stack) free(buf);
    return result;
}

/* Safe Java String -> standard UTF-8 bytes (caller frees *out_ptr). */
static bool jni_string_to_utf8(JNIEnv *env, jstring jstr, uint8_t **out_ptr, size_t *out_len) {
    *out_ptr = NULL;
    *out_len = 0;
    if (jstr == NULL) return true;

    jsize jlen = (*env)->GetStringLength(env, jstr);
    if (jlen <= 0) return true;

    const jchar *chars = (*env)->GetStringChars(env, jstr, NULL);
    if (chars == NULL) return false;

    size_t u8_len = eta_utf16_to_utf8((const uint16_t *)chars, (size_t)jlen, NULL, 0u);
    uint8_t *buf = NULL;
    if (u8_len > 0) {
        buf = (uint8_t *)malloc(u8_len);
        if (buf == NULL) {
            (*env)->ReleaseStringChars(env, jstr, chars);
            return false;
        }
        (void)eta_utf16_to_utf8((const uint16_t *)chars, (size_t)jlen, buf, u8_len);
    }
    (*env)->ReleaseStringChars(env, jstr, chars);
    *out_ptr = buf;
    *out_len = u8_len;
    return true;
}

static jbyteArray jni_new_byte_array(JNIEnv *env, const uint8_t *data, size_t len) {
    if (len > (size_t)INT32_MAX || (*env)->ExceptionCheck(env)) return NULL;
    jbyteArray arr = (*env)->NewByteArray(env, (jsize)len);
    if (arr == NULL || (*env)->ExceptionCheck(env)) {
        if (arr != NULL) (*env)->DeleteLocalRef(env, arr);
        return NULL;
    }
    if (len > 0 && data != NULL) {
        (*env)->SetByteArrayRegion(env, arr, 0, (jsize)len, (const jbyte *)data);
        if ((*env)->ExceptionCheck(env)) {
            (*env)->DeleteLocalRef(env, arr);
            return NULL;
        }
    }
    return arr;
}

static jintArray jni_new_int_array(JNIEnv *env, const int32_t *data, size_t len) {
    if (len > (size_t)INT32_MAX || (*env)->ExceptionCheck(env)) return NULL;
    jintArray arr = (*env)->NewIntArray(env, (jsize)len);
    if (arr == NULL || (*env)->ExceptionCheck(env)) {
        if (arr != NULL) (*env)->DeleteLocalRef(env, arr);
        return NULL;
    }
    if (len > 0 && data != NULL) {
        (*env)->SetIntArrayRegion(env, arr, 0, (jsize)len, (const jint *)data);
        if ((*env)->ExceptionCheck(env)) {
            (*env)->DeleteLocalRef(env, arr);
            return NULL;
        }
    }
    return arr;
}

static jlongArray jni_new_long_array(JNIEnv *env, const int64_t *data, size_t len) {
    if (len > (size_t)INT32_MAX || (*env)->ExceptionCheck(env)) return NULL;
    jlongArray arr = (*env)->NewLongArray(env, (jsize)len);
    if (arr == NULL || (*env)->ExceptionCheck(env)) {
        if (arr != NULL) (*env)->DeleteLocalRef(env, arr);
        return NULL;
    }
    if (len > 0 && data != NULL) {
        (*env)->SetLongArrayRegion(env, arr, 0, (jsize)len, (const jlong *)data);
        if ((*env)->ExceptionCheck(env)) {
            (*env)->DeleteLocalRef(env, arr);
            return NULL;
        }
    }
    return arr;
}

static bool jni_put_bundle_elem(JNIEnv *env, jobjectArray bundle, jsize idx, jobject elem) {
    if (elem == NULL) return false;
    if ((*env)->ExceptionCheck(env)) {
        (*env)->DeleteLocalRef(env, elem);
        return false;
    }
    (*env)->SetObjectArrayElement(env, bundle, idx, elem);
    (*env)->DeleteLocalRef(env, elem);
    return !(*env)->ExceptionCheck(env);
}

ETA_JNI_FN(jstring, nativeLibraryVersion)(JNIEnv *env, jclass cls) {
    (void)cls;
    const char *v = eta_vt_library_version();
    return jni_new_string_from_utf8(env, (const uint8_t *)v, strlen(v));
}

ETA_JNI_FN(jlong, nativeCreate)(JNIEnv *env, jclass cls, jint cols, jint rows, jint maxScrollbackLines) {
    (void)env;
    (void)cls;
    EtaVtSession *s = eta_vt_create((int32_t)cols, (int32_t)rows, (int32_t)maxScrollbackLines);
    return (jlong)(uintptr_t)s;
}

ETA_JNI_FN(void, nativeDestroy)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    eta_vt_destroy(session_from_handle(handle));
}

ETA_JNI_FN(void, nativeReset)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    eta_vt_reset(session_from_handle(handle));
}

ETA_JNI_FN(jint, nativeWrite)(JNIEnv *env, jclass cls, jlong handle, jbyteArray data, jint offset, jint length) {
    (void)cls;
    EtaVtSession *s = session_from_handle(handle);
    if (s == NULL || data == NULL || offset < 0 || length < 0) return 0;

    jsize arr_len = (*env)->GetArrayLength(env, data);
    if (offset > arr_len || length > arr_len - offset) return 0;
    if (length == 0) {
        return (jint)eta_vt_write(s, NULL, 0u);
    }

    uint8_t stack[4096];
    if ((size_t)length <= sizeof(stack)) {
        (*env)->GetByteArrayRegion(env, data, offset, length, (jbyte *)stack);
        if ((*env)->ExceptionCheck(env)) return 0;
        return (jint)eta_vt_write(s, stack, (size_t)length);
    }

    jbyte *elems = (*env)->GetByteArrayElements(env, data, NULL);
    if (elems == NULL) return 0;
    uint32_t res = eta_vt_write(s, (const uint8_t *)(elems + offset), (size_t)length);
    (*env)->ReleaseByteArrayElements(env, data, elems, JNI_ABORT);
    return (jint)res;
}

ETA_JNI_FN(jboolean, nativeResize)(JNIEnv *env,
                                   jclass cls,
                                   jlong handle,
                                   jint cols,
                                   jint rows,
                                   jint cellWidthPx,
                                   jint cellHeightPx) {
    (void)env;
    (void)cls;
    return eta_vt_resize(session_from_handle(handle),
                         (int32_t)cols,
                         (int32_t)rows,
                         (int32_t)cellWidthPx,
                         (int32_t)cellHeightPx) ? JNI_TRUE : JNI_FALSE;
}

ETA_JNI_FN(void, nativeScrollViewportDelta)(JNIEnv *env, jclass cls, jlong handle, jint deltaRows) {
    (void)env;
    (void)cls;
    eta_vt_scroll_viewport_delta(session_from_handle(handle), (int32_t)deltaRows);
}

ETA_JNI_FN(void, nativeScrollViewportToTop)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    eta_vt_scroll_viewport_top(session_from_handle(handle));
}

ETA_JNI_FN(void, nativeScrollViewportToBottom)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    eta_vt_scroll_viewport_bottom(session_from_handle(handle));
}

ETA_JNI_FN(void, nativeScrollViewportToRow)(JNIEnv *env, jclass cls, jlong handle, jint row) {
    (void)env;
    (void)cls;
    eta_vt_scroll_viewport_row(session_from_handle(handle), (int32_t)row);
}

ETA_JNI_FN(jboolean, nativeSetThemeColors)(JNIEnv *env,
                                           jclass cls,
                                           jlong handle,
                                           jint fgArgb,
                                           jint bgArgb,
                                           jint cursorArgb,
                                           jintArray paletteRgb,
                                           jboolean isDark) {
    (void)cls;
    EtaVtSession *s = session_from_handle(handle);
    if (s == NULL) return JNI_FALSE;

    uint32_t pal_buf[256];
    const uint32_t *pal_ptr = NULL;
    size_t pal_len = 0;

    if (paletteRgb != NULL) {
        jsize len = (*env)->GetArrayLength(env, paletteRgb);
        if (len >= 16) {
            pal_len = len > 256 ? 256u : (size_t)len;
            (*env)->GetIntArrayRegion(env, paletteRgb, 0, (jsize)pal_len, (jint *)pal_buf);
            if ((*env)->ExceptionCheck(env)) return JNI_FALSE;
            pal_ptr = pal_buf;
        }
    }

    bool queued = eta_vt_set_theme_colors(s,
                                          (uint32_t)fgArgb,
                                          (uint32_t)bgArgb,
                                          (uint32_t)cursorArgb,
                                          pal_ptr,
                                          pal_len,
                                          isDark == JNI_TRUE);
    return queued ? JNI_TRUE : JNI_FALSE;
}

ETA_JNI_FN(jbyteArray, nativeDrainPtyResponses)(JNIEnv *env, jclass cls, jlong handle) {
    (void)cls;
    EtaVtBytes out = {0};
    if (!eta_vt_drain_pty_responses(session_from_handle(handle), &out) || out.len == 0) {
        eta_vt_bytes_free(&out);
        return NULL;
    }
    jbyteArray arr = jni_new_byte_array(env, out.ptr, out.len);
    eta_vt_bytes_free(&out);
    return arr;
}

ETA_JNI_FN(jobjectArray, nativeDrainClipboardWrites)(JNIEnv *env, jclass cls, jlong handle) {
    (void)cls;
    EtaVtClipboardBatch batch = {0};
    if (!eta_vt_drain_clipboard_writes(session_from_handle(handle), &batch) || batch.count == 0) {
        eta_vt_clipboard_batch_free(&batch);
        return NULL;
    }

    jclass string_cls = (*env)->FindClass(env, "java/lang/String");
    if (string_cls == NULL) {
        eta_vt_clipboard_batch_free(&batch);
        return NULL;
    }
    jobjectArray result = (*env)->NewObjectArray(env, (jsize)batch.count, string_cls, NULL);
    (*env)->DeleteLocalRef(env, string_cls);
    if (result == NULL) {
        eta_vt_clipboard_batch_free(&batch);
        return NULL;
    }

    for (size_t i = 0; i < batch.count; ++i) {
        jstring item = jni_new_string_from_utf8(env, batch.items[i].ptr, batch.items[i].len);
        if (item == NULL || (*env)->ExceptionCheck(env)) {
            if (item != NULL) (*env)->DeleteLocalRef(env, item);
            eta_vt_clipboard_batch_free(&batch);
            (*env)->DeleteLocalRef(env, result);
            return NULL;
        }
        (*env)->SetObjectArrayElement(env, result, (jsize)i, item);
        (*env)->DeleteLocalRef(env, item);
        if ((*env)->ExceptionCheck(env)) {
            eta_vt_clipboard_batch_free(&batch);
            (*env)->DeleteLocalRef(env, result);
            return NULL;
        }
    }

    eta_vt_clipboard_batch_free(&batch);
    return result;
}

ETA_JNI_FN(jint, nativeConsumeBellCount)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    return (jint)eta_vt_consume_bell_count(session_from_handle(handle));
}

ETA_JNI_FN(jstring, nativeGetTitle)(JNIEnv *env, jclass cls, jlong handle) {
    (void)cls;
    EtaVtBytes out = {0};
    if (!eta_vt_get_title(session_from_handle(handle), &out)) {
        return jni_new_string_from_utf8(env, NULL, 0u);
    }
    jstring str = jni_new_string_from_utf8(env, out.ptr, out.len);
    eta_vt_bytes_free(&out);
    return str;
}

ETA_JNI_FN(jstring, nativeGetPwd)(JNIEnv *env, jclass cls, jlong handle) {
    (void)cls;
    EtaVtBytes out = {0};
    if (!eta_vt_get_pwd(session_from_handle(handle), &out)) {
        return jni_new_string_from_utf8(env, NULL, 0u);
    }
    jstring str = jni_new_string_from_utf8(env, out.ptr, out.len);
    eta_vt_bytes_free(&out);
    return str;
}

ETA_JNI_FN(jobjectArray, nativeSnapshotFrame)(JNIEnv *env,
                                              jclass cls,
                                              jlong handle,
                                              jint overscanAbove,
                                              jint overscanBelow,
                                              jboolean onlyIfDirty) {
    (void)cls;
    EtaVtFrame frame = {0};
    int status = eta_vt_snapshot_frame(session_from_handle(handle),
                                       (int32_t)overscanAbove,
                                       (int32_t)overscanBelow,
                                       onlyIfDirty == JNI_TRUE,
                                       &frame);
    if (status <= 0) {
        eta_vt_frame_free(&frame);
        return NULL;
    }

    jclass obj_cls = (*env)->FindClass(env, "java/lang/Object");
    if (obj_cls == NULL) {
        eta_vt_frame_free(&frame);
        return NULL;
    }
    jobjectArray bundle = (*env)->NewObjectArray(env, 7, obj_cls, NULL);
    (*env)->DeleteLocalRef(env, obj_cls);
    if (bundle == NULL) {
        eta_vt_frame_free(&frame);
        return NULL;
    }

    bool ok =
        jni_put_bundle_elem(env, bundle, 0, jni_new_int_array(env, frame.meta, ETA_VT_META_LEN)) &&
        jni_put_bundle_elem(env, bundle, 1, jni_new_long_array(env, frame.row_ids, frame.row_ids_len)) &&
        jni_put_bundle_elem(env, bundle, 2, jni_new_int_array(env, frame.row_meta, frame.row_meta_len)) &&
        jni_put_bundle_elem(env, bundle, 3, jni_new_int_array(env, frame.cells, frame.cells_len)) &&
        jni_put_bundle_elem(env, bundle, 4, jni_new_byte_array(env, frame.text_utf8, frame.text_utf8_len)) &&
        jni_put_bundle_elem(env, bundle, 5, jni_new_int_array(env, frame.hyperlink_offsets, frame.hyperlink_offsets_len)) &&
        jni_put_bundle_elem(env, bundle, 6, jni_new_byte_array(env, frame.hyperlinks_utf8, frame.hyperlinks_utf8_len));

    eta_vt_frame_free(&frame);

    if (!ok) {
        (*env)->DeleteLocalRef(env, bundle);
        return NULL;
    }

    return bundle;
}

ETA_JNI_FN(jintArray, nativeGetTerminalState)(JNIEnv *env, jclass cls, jlong handle) {
    (void)cls;
    int32_t state[ETA_VT_STATE_LEN];
    if (!eta_vt_get_terminal_state(session_from_handle(handle), state)) {
        return NULL;
    }
    return jni_new_int_array(env, state, ETA_VT_STATE_LEN);
}

ETA_JNI_FN(jbyteArray, nativeEncodeKey)(JNIEnv *env,
                                        jclass cls,
                                        jlong handle,
                                        jint ghosttyKey,
                                        jint action,
                                        jint mods,
                                        jint consumedMods,
                                        jint unshiftedCodepoint,
                                        jstring utf8Text,
                                        jboolean composing) {
    (void)cls;
    uint8_t *utf8_ptr = NULL;
    size_t utf8_len = 0;
    if (!jni_string_to_utf8(env, utf8Text, &utf8_ptr, &utf8_len)) {
        return NULL;
    }

    EtaVtBytes out = {0};
    bool ok = eta_vt_encode_key(session_from_handle(handle),
                                (int32_t)ghosttyKey,
                                (int32_t)action,
                                (int32_t)mods,
                                (int32_t)consumedMods,
                                (uint32_t)unshiftedCodepoint,
                                utf8_ptr,
                                utf8_len,
                                composing == JNI_TRUE,
                                &out);
    free(utf8_ptr);
    if (!ok || out.len == 0) {
        eta_vt_bytes_free(&out);
        return NULL;
    }
    jbyteArray arr = jni_new_byte_array(env, out.ptr, out.len);
    eta_vt_bytes_free(&out);
    return arr;
}

ETA_JNI_FN(jbyteArray, nativeEncodeMouse)(JNIEnv *env,
                                          jclass cls,
                                          jlong handle,
                                          jint button,
                                          jint action,
                                          jint mods,
                                          jfloat posX,
                                          jfloat posY,
                                          jint screenWidthPx,
                                          jint screenHeightPx,
                                          jint cellWidthPx,
                                          jint cellHeightPx,
                                          jint paddingLeftPx,
                                          jint paddingTopPx,
                                          jboolean anyButtonPressed) {
    (void)cls;
    EtaVtBytes out = {0};
    bool ok = eta_vt_encode_mouse(session_from_handle(handle),
                                  (int32_t)button,
                                  (int32_t)action,
                                  (int32_t)mods,
                                  (float)posX,
                                  (float)posY,
                                  (int32_t)screenWidthPx,
                                  (int32_t)screenHeightPx,
                                  (int32_t)cellWidthPx,
                                  (int32_t)cellHeightPx,
                                  (int32_t)paddingLeftPx,
                                  (int32_t)paddingTopPx,
                                  anyButtonPressed == JNI_TRUE,
                                  &out);
    if (!ok || out.len == 0) {
        eta_vt_bytes_free(&out);
        return NULL;
    }
    jbyteArray arr = jni_new_byte_array(env, out.ptr, out.len);
    eta_vt_bytes_free(&out);
    return arr;
}

ETA_JNI_FN(jbyteArray, nativeEncodeMouseCell)(JNIEnv *env,
                                              jclass cls,
                                              jlong handle,
                                              jint button,
                                              jint action,
                                              jint mods,
                                              jint col1Based,
                                              jint row1Based,
                                              jboolean anyButtonPressed) {
    (void)cls;
    EtaVtBytes out = {0};
    bool ok = eta_vt_encode_mouse_cell(session_from_handle(handle),
                                       (int32_t)button,
                                       (int32_t)action,
                                       (int32_t)mods,
                                       (int32_t)col1Based,
                                       (int32_t)row1Based,
                                       anyButtonPressed == JNI_TRUE,
                                       &out);
    if (!ok || out.len == 0) {
        eta_vt_bytes_free(&out);
        return NULL;
    }
    jbyteArray arr = jni_new_byte_array(env, out.ptr, out.len);
    eta_vt_bytes_free(&out);
    return arr;
}

ETA_JNI_FN(jbyteArray, nativeEncodePaste)(JNIEnv *env, jclass cls, jlong handle, jstring text) {
    (void)cls;
    uint8_t *utf8_ptr = NULL;
    size_t utf8_len = 0;
    if (!jni_string_to_utf8(env, text, &utf8_ptr, &utf8_len)) {
        return NULL;
    }
    EtaVtBytes out = {0};
    bool ok = eta_vt_encode_paste(session_from_handle(handle), utf8_ptr, utf8_len, &out);
    free(utf8_ptr);
    if (!ok || out.len == 0) {
        eta_vt_bytes_free(&out);
        return NULL;
    }
    jbyteArray arr = jni_new_byte_array(env, out.ptr, out.len);
    eta_vt_bytes_free(&out);
    return arr;
}

ETA_JNI_FN(jboolean, nativeIsPasteSafe)(JNIEnv *env, jclass cls, jstring text) {
    (void)cls;
    uint8_t *utf8_ptr = NULL;
    size_t utf8_len = 0;
    if (!jni_string_to_utf8(env, text, &utf8_ptr, &utf8_len)) {
        return JNI_FALSE;
    }
    bool safe = eta_vt_is_paste_safe(utf8_ptr, utf8_len);
    free(utf8_ptr);
    return safe ? JNI_TRUE : JNI_FALSE;
}

ETA_JNI_FN(jbyteArray, nativeEncodeFocus)(JNIEnv *env, jclass cls, jlong handle, jboolean focused) {
    (void)cls;
    EtaVtBytes out = {0};
    if (!eta_vt_encode_focus(session_from_handle(handle), focused == JNI_TRUE, &out) || out.len == 0) {
        eta_vt_bytes_free(&out);
        return NULL;
    }
    jbyteArray arr = jni_new_byte_array(env, out.ptr, out.len);
    eta_vt_bytes_free(&out);
    return arr;
}

ETA_JNI_FN(jstring, nativeGetHyperlinkAt)(JNIEnv *env,
                                          jclass cls,
                                          jlong handle,
                                          jint coordSpace,
                                          jint row,
                                          jint col) {
    (void)cls;
    EtaVtBytes out = {0};
    if (!eta_vt_get_hyperlink_at(session_from_handle(handle),
                                 (int32_t)coordSpace,
                                 (int32_t)row,
                                 (int32_t)col,
                                 &out) ||
        out.len == 0) {
        eta_vt_bytes_free(&out);
        return NULL;
    }
    jstring str = jni_new_string_from_utf8(env, out.ptr, out.len);
    eta_vt_bytes_free(&out);
    return str;
}

ETA_JNI_FN(jstring, nativeExtractSelectionText)(JNIEnv *env,
                                                jclass cls,
                                                jlong handle,
                                                jint coordSpace,
                                                jint startRow,
                                                jint startCol,
                                                jint endRow,
                                                jint endCol,
                                                jboolean rectangle) {
    (void)cls;
    EtaVtBytes out = {0};
    if (!eta_vt_extract_selection_text(session_from_handle(handle),
                                       (int32_t)coordSpace,
                                       (int32_t)startRow,
                                       (int32_t)startCol,
                                       (int32_t)endRow,
                                       (int32_t)endCol,
                                       rectangle == JNI_TRUE,
                                       &out)) {
        eta_vt_bytes_free(&out);
        return jni_new_string_from_utf8(env, NULL, 0u);
    }
    jstring str = jni_new_string_from_utf8(env, out.ptr, out.len);
    eta_vt_bytes_free(&out);
    return str;
}

ETA_JNI_FN(jintArray, nativeSelectWordAt)(JNIEnv *env,
                                          jclass cls,
                                          jlong handle,
                                          jint coordSpace,
                                          jint row,
                                          jint col) {
    (void)cls;
    int32_t bounds[4];
    if (!eta_vt_select_word_at(session_from_handle(handle),
                               (int32_t)coordSpace,
                               (int32_t)row,
                               (int32_t)col,
                               bounds)) {
        return NULL;
    }
    return jni_new_int_array(env, bounds, 4u);
}

ETA_JNI_FN(jstring, nativeGetTailPlainText)(JNIEnv *env,
                                            jclass cls,
                                            jlong handle,
                                            jint maxLines,
                                            jint maxChars) {
    (void)cls;
    EtaVtBytes out = {0};
    if (!eta_vt_get_tail_plain_text(session_from_handle(handle),
                                    (int32_t)maxLines,
                                    (int32_t)maxChars,
                                    &out)) {
        eta_vt_bytes_free(&out);
        return jni_new_string_from_utf8(env, NULL, 0u);
    }
    jstring str = jni_new_string_from_utf8(env, out.ptr, out.len);
    eta_vt_bytes_free(&out);
    return str;
}

#endif /* !ETA_GHOSTTY_VT_NO_JNI */
