/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * Eta headless virtual terminal core backed by upstream libghostty-vt.
 * Pure C header shared by the Android JNI bridge and host C unit tests.
 */
#ifndef ETA_GHOSTTY_VT_H
#define ETA_GHOSTTY_VT_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct EtaVtSession EtaVtSession;

/* Limits */
#define ETA_VT_MIN_DIM 1
#define ETA_VT_MAX_DIM 1000
#define ETA_VT_MAX_OVERSCAN 64
#define ETA_VT_META_LEN 24
#define ETA_VT_STATE_LEN 10
#define ETA_VT_CELL_STRIDE 6

/* Coordinate spaces matching GhosttyPointTag */
enum {
    ETA_VT_COORD_ACTIVE = 0,
    ETA_VT_COORD_VIEWPORT = 1,
    ETA_VT_COORD_SCREEN = 2,
};

/* Bitmask returned by eta_vt_write / nativeWrite */
enum {
    ETA_VT_WRITE_PTY_REPLY_PENDING = 1u << 0,
    ETA_VT_WRITE_CLIPBOARD_PENDING = 1u << 1,
    ETA_VT_WRITE_BELL_PENDING = 1u << 2,
    ETA_VT_WRITE_TITLE_CHANGED = 1u << 3,
    ETA_VT_WRITE_PWD_CHANGED = 1u << 4,
    ETA_VT_WRITE_SYNC_OUTPUT = 1u << 5,
    ETA_VT_WRITE_ALT_SCREEN = 1u << 6,
};

/* Meta array indices (length ETA_VT_META_LEN = 24) */
enum {
    ETA_VT_META_DIRTY = 0,
    ETA_VT_META_COLS = 1,
    ETA_VT_META_VIEWPORT_ROWS = 2,
    ETA_VT_META_CAPTURED_ROWS = 3,
    ETA_VT_META_OVERSCAN_ABOVE = 4,
    ETA_VT_META_OVERSCAN_BELOW = 5,
    ETA_VT_META_TOTAL_ROWS = 6,
    ETA_VT_META_VIEWPORT_TOP_ROW = 7,
    ETA_VT_META_FIRST_CAPTURED_ABS_ROW = 8,
    ETA_VT_META_CURSOR_VIEWPORT_COL = 9,
    ETA_VT_META_CURSOR_VIEWPORT_ROW = 10,
    ETA_VT_META_CURSOR_ACTIVE_COL = 11,
    ETA_VT_META_CURSOR_ACTIVE_ROW = 12,
    ETA_VT_META_CURSOR_STYLE = 13,
    ETA_VT_META_FLAGS = 14,
    ETA_VT_META_MOUSE_TRACKING_MODE = 15,
    ETA_VT_META_KITTY_KEYBOARD_FLAGS = 16,
    ETA_VT_META_DEFAULT_FG_ARGB = 17,
    ETA_VT_META_DEFAULT_BG_ARGB = 18,
    ETA_VT_META_CURSOR_ARGB = 19,
    ETA_VT_META_HYPERLINK_COUNT = 20,
    ETA_VT_META_TEXT_BYTES_LEN = 21,
    ETA_VT_META_HYPERLINKS_BYTES_LEN = 22,
    ETA_VT_META_GENERATION = 23,
};

/* Terminal / cursor flags packed in meta[ETA_VT_META_FLAGS] */
enum {
    ETA_VT_FLAG_CURSOR_VISIBLE = 1u << 0,
    ETA_VT_FLAG_CURSOR_BLINKING = 1u << 1,
    ETA_VT_FLAG_CURSOR_WIDE_TAIL = 1u << 2,
    ETA_VT_FLAG_CURSOR_PASSWORD_INPUT = 1u << 3,
    ETA_VT_FLAG_ALT_SCREEN = 1u << 4,
    ETA_VT_FLAG_VIEWPORT_ACTIVE = 1u << 5,
    ETA_VT_FLAG_BRACKETED_PASTE = 1u << 6,
    ETA_VT_FLAG_SYNC_OUTPUT = 1u << 7,
    ETA_VT_FLAG_APP_CURSOR_KEYS = 1u << 8,
    ETA_VT_FLAG_FOCUS_REPORTING = 1u << 9,
    ETA_VT_FLAG_ALT_SCROLL = 1u << 10,
    ETA_VT_FLAG_SGR_MOUSE = 1u << 11,
    ETA_VT_FLAG_SGR_PIXELS_MOUSE = 1u << 12,
    ETA_VT_FLAG_MOUSE_ANY_TRACKING = 1u << 13,
    ETA_VT_FLAG_REVERSE_VIDEO = 1u << 14,
    ETA_VT_FLAG_HAS_CURSOR_COLOR = 1u << 15,
    ETA_VT_FLAG_COLOR_SCHEME_REPORT = 1u << 16,
    ETA_VT_FLAG_IN_BAND_SIZE_REPORT = 1u << 17,
    ETA_VT_FLAG_MODIFY_OTHER_KEYS_2 = 1u << 18,
    ETA_VT_FLAG_BELL_PENDING = 1u << 19,
    ETA_VT_FLAG_TITLE_CHANGED = 1u << 20,
    ETA_VT_FLAG_PWD_CHANGED = 1u << 21,
    ETA_VT_FLAG_CLIPBOARD_PENDING = 1u << 22,
    ETA_VT_FLAG_PTY_REPLY_PENDING = 1u << 23,
};

/* Row flags packed in rowMeta[r * 2 + 0] */
enum {
    ETA_VT_ROW_FLAG_DIRTY = 1u << 0,
    ETA_VT_ROW_FLAG_WRAPPED = 1u << 1,
    ETA_VT_ROW_FLAG_WRAP_CONTINUATION = 1u << 2,
    ETA_VT_ROW_FLAG_HAS_HYPERLINK = 1u << 3,
    ETA_VT_ROW_FLAG_HAS_GRAPHEME = 1u << 4,
    ETA_VT_ROW_SEMANTIC_SHIFT = 8,
    ETA_VT_ROW_SEMANTIC_MASK = 0x3u << 8,
};

/* Cell attribute bits packed in cells[base + 3] */
enum {
    ETA_VT_CELL_BOLD = 1u << 0,
    ETA_VT_CELL_ITALIC = 1u << 1,
    ETA_VT_CELL_FAINT = 1u << 2,
    ETA_VT_CELL_BLINK = 1u << 3,
    ETA_VT_CELL_INVERSE = 1u << 4,
    ETA_VT_CELL_INVISIBLE = 1u << 5,
    ETA_VT_CELL_STRIKETHROUGH = 1u << 6,
    ETA_VT_CELL_OVERLINE = 1u << 7,
    ETA_VT_CELL_UNDERLINE_SHIFT = 8,
    ETA_VT_CELL_UNDERLINE_MASK = 0x7u << 8,
    ETA_VT_CELL_WIDE_SHIFT = 11,
    ETA_VT_CELL_WIDE_MASK = 0x3u << 11,
    ETA_VT_CELL_HAS_TEXT = 1u << 13,
    ETA_VT_CELL_SELECTED = 1u << 14,
    ETA_VT_CELL_GRAPHEME = 1u << 15,
    ETA_VT_CELL_HYPERLINK_SHIFT = 16,
};

/* Lightweight terminal state indices (length ETA_VT_STATE_LEN = 10) */
enum {
    ETA_VT_STATE_COLS = 0,
    ETA_VT_STATE_ROWS = 1,
    ETA_VT_STATE_TOTAL_ROWS = 2,
    ETA_VT_STATE_VIEWPORT_TOP_ROW = 3,
    ETA_VT_STATE_CURSOR_ACTIVE_COL = 4,
    ETA_VT_STATE_CURSOR_ACTIVE_ROW = 5,
    ETA_VT_STATE_CURSOR_STYLE = 6,
    ETA_VT_STATE_FLAGS = 7,
    ETA_VT_STATE_MOUSE_TRACKING_MODE = 8,
    ETA_VT_STATE_KITTY_KEYBOARD_FLAGS = 9,
};

/* Flat frame snapshot owned by caller and freed with eta_vt_frame_free(). */
typedef struct EtaVtFrame {
    int32_t meta[ETA_VT_META_LEN];
    int64_t *row_ids;            /* captured_rows * 2 */
    size_t row_ids_len;
    int32_t *row_meta;           /* captured_rows * 2 */
    size_t row_meta_len;
    int32_t *cells;              /* captured_rows * cols * ETA_VT_CELL_STRIDE */
    size_t cells_len;
    uint8_t *text_utf8;          /* multi-codepoint grapheme UTF-8 bytes */
    size_t text_utf8_len;
    int32_t *hyperlink_offsets;  /* hyperlink_count + 1 */
    size_t hyperlink_offsets_len;
    uint8_t *hyperlinks_utf8;    /* concatenated unique hyperlink URI bytes */
    size_t hyperlinks_utf8_len;
} EtaVtFrame;

typedef struct EtaVtBytes {
    uint8_t *ptr;
    size_t len;
} EtaVtBytes;

typedef struct EtaVtClipboardBatch {
    EtaVtBytes *items;
    size_t count;
} EtaVtClipboardBatch;

/* Version */
const char *eta_vt_library_version(void);

/* Lifecycle */
EtaVtSession *eta_vt_create(int32_t cols, int32_t rows, int32_t max_scrollback_lines);
void eta_vt_destroy(EtaVtSession *session);
void eta_vt_reset(EtaVtSession *session);

/* Stream and geometry */
uint32_t eta_vt_write(EtaVtSession *session, const uint8_t *data, size_t len);
bool eta_vt_resize(EtaVtSession *session,
                   int32_t cols,
                   int32_t rows,
                   int32_t cell_width_px,
                   int32_t cell_height_px);

/* Viewport scrolling */
void eta_vt_scroll_viewport_delta(EtaVtSession *session, int32_t delta_rows);
void eta_vt_scroll_viewport_top(EtaVtSession *session);
void eta_vt_scroll_viewport_bottom(EtaVtSession *session);
void eta_vt_scroll_viewport_row(EtaVtSession *session, int32_t row);

/* Theme colors; returns true if a Mode 2031 color scheme report was queued */
bool eta_vt_set_theme_colors(EtaVtSession *session,
                             uint32_t fg_argb,
                             uint32_t bg_argb,
                             uint32_t cursor_argb,
                             const uint32_t *palette_rgb,
                             size_t palette_len,
                             bool is_dark);

/* Side-effect drains */
bool eta_vt_drain_pty_responses(EtaVtSession *session, EtaVtBytes *out);
bool eta_vt_drain_clipboard_writes(EtaVtSession *session, EtaVtClipboardBatch *out);
int32_t eta_vt_consume_bell_count(EtaVtSession *session);
bool eta_vt_get_title(EtaVtSession *session, EtaVtBytes *out);
bool eta_vt_get_pwd(EtaVtSession *session, EtaVtBytes *out);

void eta_vt_bytes_free(EtaVtBytes *bytes);
void eta_vt_clipboard_batch_free(EtaVtClipboardBatch *batch);

/* Frame snapshot & lightweight state */
/* Returns: 1 = frame captured, 0 = skipped (not dirty), -1 = error */
int eta_vt_snapshot_frame(EtaVtSession *session,
                          int32_t overscan_above,
                          int32_t overscan_below,
                          bool only_if_dirty,
                          EtaVtFrame *out_frame);
void eta_vt_frame_free(EtaVtFrame *frame);
bool eta_vt_get_terminal_state(EtaVtSession *session, int32_t out_state[ETA_VT_STATE_LEN]);

/* Input encoding */
bool eta_vt_encode_key(EtaVtSession *session,
                       int32_t ghostty_key,
                       int32_t action,
                       int32_t mods,
                       int32_t consumed_mods,
                       uint32_t unshifted_codepoint,
                       const uint8_t *utf8_ptr,
                       size_t utf8_len,
                       bool composing,
                       EtaVtBytes *out);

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
                         EtaVtBytes *out);

bool eta_vt_encode_mouse_cell(EtaVtSession *session,
                              int32_t button,
                              int32_t action,
                              int32_t mods,
                              int32_t col_1based,
                              int32_t row_1based,
                              bool any_button_pressed,
                              EtaVtBytes *out);

bool eta_vt_encode_paste(EtaVtSession *session,
                         const uint8_t *utf8_ptr,
                         size_t utf8_len,
                         EtaVtBytes *out);

bool eta_vt_is_paste_safe(const uint8_t *utf8_ptr, size_t utf8_len);

bool eta_vt_encode_focus(EtaVtSession *session, bool focused, EtaVtBytes *out);

/* Hyperlinks, selection & plain text extraction */
bool eta_vt_get_hyperlink_at(EtaVtSession *session,
                             int32_t coord_space,
                             int32_t row,
                             int32_t col,
                             EtaVtBytes *out);

bool eta_vt_extract_selection_text(EtaVtSession *session,
                                   int32_t coord_space,
                                   int32_t start_row,
                                   int32_t start_col,
                                   int32_t end_row,
                                   int32_t end_col,
                                   bool rectangle,
                                   EtaVtBytes *out);

bool eta_vt_select_word_at(EtaVtSession *session,
                           int32_t coord_space,
                           int32_t row,
                           int32_t col,
                           int32_t out_bounds[4]);

bool eta_vt_get_tail_plain_text(EtaVtSession *session,
                                int32_t max_lines,
                                int32_t max_chars,
                                EtaVtBytes *out);

/* UTF-8 <-> UTF-16 conversion helpers (also unit-tested on host) */
size_t eta_utf8_to_utf16(const uint8_t *src, size_t src_len, uint16_t *dst, size_t dst_cap);
size_t eta_utf16_to_utf8(const uint16_t *src, size_t src_len, uint8_t *dst, size_t dst_cap);

#ifdef __cplusplus
}
#endif

#endif /* ETA_GHOSTTY_VT_H */
