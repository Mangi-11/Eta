/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * Host native unit tests for Eta's libghostty-vt C core (eta_ghostty_vt.c).
 * Built and executed via: scripts/build-ghostty-vt.sh --host-test
 */
#include "eta_ghostty_vt.h"

#include <assert.h>
#include <ghostty/vt/key/event.h>
#include <ghostty/vt/mouse/event.h>
#include <ghostty/vt/sgr.h>
#include <ghostty/vt/types.h>
#include <limits.h>
#include <math.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static int g_tests_run = 0;

#define FAIL(msg, ...)                                                      \
    do {                                                                    \
        fprintf(stderr, "FAIL [%s:%d]: " msg "\n", __func__, __LINE__, ##__VA_ARGS__); \
        exit(1);                                                            \
    } while (0)

#define CHECK(cond)                                                         \
    do {                                                                    \
        if (!(cond)) FAIL("assertion failed: %s", #cond);                   \
    } while (0)

#define CHECK_EQ_INT(actual, expected)                                      \
    do {                                                                    \
        long long _a = (long long)(actual);                                 \
        long long _e = (long long)(expected);                               \
        if (_a != _e) FAIL("%s == %lld, expected %lld", #actual, _a, _e);   \
    } while (0)

#define CHECK_EQ_U32(actual, expected)                                      \
    do {                                                                    \
        uint32_t _a = (uint32_t)(actual);                                   \
        uint32_t _e = (uint32_t)(expected);                                 \
        if (_a != _e) FAIL("%s == 0x%08X, expected 0x%08X", #actual, _a, _e); \
    } while (0)

#define CHECK_BYTES_EQ(actual_ptr, actual_len, expected_lit)                \
    do {                                                                    \
        size_t _elen = sizeof(expected_lit) - 1u;                           \
        if ((actual_len) != _elen ||                                        \
            (_elen > 0 && memcmp((actual_ptr), (expected_lit), _elen) != 0)) { \
            FAIL("bytes mismatch: got len=%zu '%.*s', expected len=%zu '%s'", \
                 (size_t)(actual_len),                                      \
                 (int)(actual_len),                                         \
                 (actual_ptr) ? (const char *)(actual_ptr) : "",            \
                 _elen,                                                     \
                 (expected_lit));                                           \
        }                                                                   \
    } while (0)

static void write_str(EtaVtSession *s, const char *str) {
    (void)eta_vt_write(s, (const uint8_t *)str, strlen(str));
}

static size_t cell_base(const EtaVtFrame *f, int32_t row, int32_t col) {
    int32_t cols = f->meta[ETA_VT_META_COLS];
    return ((size_t)row * (size_t)cols + (size_t)col) * ETA_VT_CELL_STRIDE;
}

static uint32_t cell_fg(const EtaVtFrame *f, int32_t row, int32_t col) {
    return (uint32_t)f->cells[cell_base(f, row, col) + 0];
}

static uint32_t cell_bg(const EtaVtFrame *f, int32_t row, int32_t col) {
    return (uint32_t)f->cells[cell_base(f, row, col) + 1];
}

static uint32_t cell_ul(const EtaVtFrame *f, int32_t row, int32_t col) {
    return (uint32_t)f->cells[cell_base(f, row, col) + 2];
}

static uint32_t cell_attr(const EtaVtFrame *f, int32_t row, int32_t col) {
    return (uint32_t)f->cells[cell_base(f, row, col) + 3];
}

static int32_t cell_glyph(const EtaVtFrame *f, int32_t row, int32_t col) {
    return f->cells[cell_base(f, row, col) + 4];
}

static int32_t cell_glyph_len(const EtaVtFrame *f, int32_t row, int32_t col) {
    return f->cells[cell_base(f, row, col) + 5];
}

/* 1. Version & UTF-8 <-> UTF-16 conversion */
static void test_version_and_utf_codecs(void) {
    const char *ver = eta_vt_library_version();
    CHECK(ver != NULL);
    CHECK(strcmp(ver, "1.1.0") == 0);

    /* ASCII + CJK + 4-byte emoji + ZWJ family + NUL */
    const uint8_t sample[] = "Hi\x00中🚀👨\xE2\x80\x8D👩\xE2\x80\x8D👧\xE2\x80\x8D👦";
    size_t sample_len = sizeof(sample) - 1u;
    size_t u16_need = eta_utf8_to_utf16(sample, sample_len, NULL, 0u);
    CHECK(u16_need > 0);
    uint16_t u16[64];
    CHECK(u16_need <= 64);
    size_t u16_got = eta_utf8_to_utf16(sample, sample_len, u16, 64u);
    CHECK_EQ_INT(u16_got, u16_need);

    size_t u8_need = eta_utf16_to_utf8(u16, u16_got, NULL, 0u);
    CHECK_EQ_INT(u8_need, sample_len);
    uint8_t roundtrip[128];
    size_t u8_got = eta_utf16_to_utf8(u16, u16_got, roundtrip, sizeof(roundtrip));
    CHECK_EQ_INT(u8_got, sample_len);
    CHECK(memcmp(roundtrip, sample, sample_len) == 0);

    /* Malformed UTF-8 (overlong / lone continuation / surrogate) -> U+FFFD */
    const uint8_t bad[] = { 0xC0, 0xAF, 0x80, 0xED, 0xA0, 0x80, 'A' };
    uint16_t bad_u16[16];
    size_t bad_len = eta_utf8_to_utf16(bad, sizeof(bad), bad_u16, 16u);
    CHECK(bad_len >= 2);
    CHECK_EQ_INT(bad_u16[0], 0xFFFD);
    CHECK_EQ_INT(bad_u16[bad_len - 1u], 'A');
}

/* 2. UTF-8 split chunks, CJK wide chars, combining marks, Emoji ZWJ clusters */
static void test_utf8_cjk_and_emoji_zwj(void) {
    EtaVtSession *s = eta_vt_create(20, 4, 100);
    CHECK(s != NULL);

    /* Split UTF-8 bytes of "中文" across writes */
    const uint8_t cjk[] = "中文";
    eta_vt_write(s, cjk, 2);
    eta_vt_write(s, cjk + 2, 2);
    eta_vt_write(s, cjk + 4, (sizeof(cjk) - 1u) - 4u);

    /* Combining mark e + U+0301 and Emoji ZWJ family 👨‍👩‍👧‍👦 + ASCII 'Z' */
    write_str(s, "e\xCC\x81" "👨\xE2\x80\x8D👩\xE2\x80\x8D👧\xE2\x80\x8D👦Z");

    EtaVtFrame frame;
    CHECK_EQ_INT(eta_vt_snapshot_frame(s, 0, 0, false, &frame), 1);
    CHECK_EQ_INT(frame.meta[ETA_VT_META_COLS], 20);
    CHECK_EQ_INT(frame.meta[ETA_VT_META_VIEWPORT_ROWS], 4);

    /* col 0: '中' (WIDE), col 1: SPACER_TAIL */
    CHECK_EQ_INT(cell_glyph(&frame, 0, 0), 0x4E2D);
    CHECK_EQ_U32((cell_attr(&frame, 0, 0) & ETA_VT_CELL_WIDE_MASK) >> ETA_VT_CELL_WIDE_SHIFT, 1u);
    CHECK_EQ_U32((cell_attr(&frame, 0, 1) & ETA_VT_CELL_WIDE_MASK) >> ETA_VT_CELL_WIDE_SHIFT, 2u);

    /* col 2: '文' (WIDE), col 3: SPACER_TAIL */
    CHECK_EQ_INT(cell_glyph(&frame, 0, 2), 0x6587);
    CHECK_EQ_U32((cell_attr(&frame, 0, 2) & ETA_VT_CELL_WIDE_MASK) >> ETA_VT_CELL_WIDE_SHIFT, 1u);
    CHECK_EQ_U32((cell_attr(&frame, 0, 3) & ETA_VT_CELL_WIDE_MASK) >> ETA_VT_CELL_WIDE_SHIFT, 2u);

    /* col 4: e + U+0301 grapheme */
    CHECK((cell_attr(&frame, 0, 4) & ETA_VT_CELL_GRAPHEME) != 0);
    {
        int32_t off = cell_glyph(&frame, 0, 4);
        int32_t len = cell_glyph_len(&frame, 0, 4);
        CHECK(off >= 0 && len > 0 && (size_t)(off + len) <= frame.text_utf8_len);
        CHECK_BYTES_EQ(frame.text_utf8 + off, (size_t)len, "e\xCC\x81");
    }

    /* col 5: ZWJ emoji 👨‍👩‍👧‍👦 (WIDE + GRAPHEME), col 6: SPACER_TAIL, col 7: 'Z' */
    CHECK((cell_attr(&frame, 0, 5) & ETA_VT_CELL_GRAPHEME) != 0);
    CHECK_EQ_U32((cell_attr(&frame, 0, 5) & ETA_VT_CELL_WIDE_MASK) >> ETA_VT_CELL_WIDE_SHIFT, 1u);
    {
        int32_t off = cell_glyph(&frame, 0, 5);
        int32_t len = cell_glyph_len(&frame, 0, 5);
        CHECK(off >= 0 && len > 0 && (size_t)(off + len) <= frame.text_utf8_len);
        CHECK_BYTES_EQ(frame.text_utf8 + off, (size_t)len, "👨\xE2\x80\x8D👩\xE2\x80\x8D👧\xE2\x80\x8D👦");
    }
    CHECK_EQ_U32((cell_attr(&frame, 0, 6) & ETA_VT_CELL_WIDE_MASK) >> ETA_VT_CELL_WIDE_SHIFT, 2u);
    CHECK_EQ_INT(cell_glyph(&frame, 0, 7), 'Z');

    /* Clean dirty check: onlyIfDirty=true returns 0 when nothing changed */
    EtaVtFrame skipped;
    CHECK_EQ_INT(eta_vt_snapshot_frame(s, 0, 0, true, &skipped), 0);

    eta_vt_frame_free(&frame);
    eta_vt_destroy(s);
}

/* 3. Resize reflow (narrowing + widening + wide char wrap) */
static void test_resize_reflow(void) {
    EtaVtSession *s = eta_vt_create(10, 4, 200);
    CHECK(s != NULL);
    write_str(s, "abcdefghij\r\n12345");

    /* Narrow from 10 cols to 5 cols: "abcdefghij" wraps into "abcde" + "fghij" */
    CHECK(eta_vt_resize(s, 5, 4, 10, 20));
    EtaVtFrame f1;
    CHECK_EQ_INT(eta_vt_snapshot_frame(s, 0, 0, false, &f1), 1);
    CHECK_EQ_INT(f1.meta[ETA_VT_META_COLS], 5);
    CHECK_EQ_INT(cell_glyph(&f1, 0, 0), 'a');
    CHECK_EQ_INT(cell_glyph(&f1, 0, 4), 'e');
    CHECK((f1.row_meta[0] & (int32_t)ETA_VT_ROW_FLAG_WRAPPED) != 0);
    CHECK_EQ_INT(cell_glyph(&f1, 1, 0), 'f');
    CHECK_EQ_INT(cell_glyph(&f1, 1, 4), 'j');
    CHECK((f1.row_meta[2] & (int32_t)ETA_VT_ROW_FLAG_WRAPPED) == 0);
    CHECK_EQ_INT(cell_glyph(&f1, 2, 0), '1');
    eta_vt_frame_free(&f1);

    /* Widen back to 10 cols: rejoins cleanly */
    CHECK(eta_vt_resize(s, 10, 4, 10, 20));
    EtaVtFrame f2;
    CHECK_EQ_INT(eta_vt_snapshot_frame(s, 0, 0, false, &f2), 1);
    CHECK_EQ_INT(cell_glyph(&f2, 0, 0), 'a');
    CHECK_EQ_INT(cell_glyph(&f2, 0, 9), 'j');
    CHECK((f2.row_meta[0] & (int32_t)ETA_VT_ROW_FLAG_WRAPPED) == 0);
    CHECK_EQ_INT(cell_glyph(&f2, 1, 0), '1');
    eta_vt_frame_free(&f2);

    eta_vt_destroy(s);
}

/* 4. 24-bit TrueColor, 256-color, 16-color, SGR attributes + curly underline + underline color */
static void test_truecolor_256_and_sgr_styles(void) {
    EtaVtSession *s = eta_vt_create(30, 3, 50);
    CHECK(s != NULL);

    /* Custom palette[1] = #CC1122 */
    uint32_t pal16[16];
    for (int i = 0; i < 16; ++i) pal16[i] = 0xFF102030u;
    pal16[1] = 0xFFCC1122u;
    eta_vt_set_theme_colors(s, 0xFFEEEEEEu, 0xFF111111u, 0xFF00AAFFu, pal16, 16u, true);

    /* Cell 0: TrueColor fg + TrueColor bg + bold + italic + curly underline + underline color */
    write_str(s, "\x1b[1;3;4:3;38;2;18;52;86;48;2;171;205;239;58:2::255:0:128mA\x1b[0m");
    /* Cell 1: 16-color red (palette[1]) + faint + strikethrough + inverse */
    write_str(s, "\x1b[31;2;7;9mB\x1b[0m");
    /* Cell 2: 256-color index 196 (0xFF0000 in standard cube) + invisible + overline */
    write_str(s, "\x1b[38;5;196;8;53mC\x1b[0m");
    /* Cell 3: plain default */
    write_str(s, "D");

    EtaVtFrame f;
    CHECK_EQ_INT(eta_vt_snapshot_frame(s, 0, 0, false, &f), 1);

    CHECK_EQ_U32((uint32_t)f.meta[ETA_VT_META_DEFAULT_FG_ARGB], 0xFFEEEEEEu);
    CHECK_EQ_U32((uint32_t)f.meta[ETA_VT_META_DEFAULT_BG_ARGB], 0xFF111111u);
    CHECK_EQ_U32((uint32_t)f.meta[ETA_VT_META_CURSOR_ARGB], 0xFF00AAFFu);
    CHECK(((uint32_t)f.meta[ETA_VT_META_FLAGS] & ETA_VT_FLAG_HAS_CURSOR_COLOR) != 0);

    /* Cell 0 ('A') */
    CHECK_EQ_U32(cell_fg(&f, 0, 0), 0xFF123456u);
    CHECK_EQ_U32(cell_bg(&f, 0, 0), 0xFFABCDEFu);
    CHECK_EQ_U32(cell_ul(&f, 0, 0), 0xFFFF0080u);
    {
        uint32_t a = cell_attr(&f, 0, 0);
        CHECK((a & ETA_VT_CELL_BOLD) != 0);
        CHECK((a & ETA_VT_CELL_ITALIC) != 0);
        CHECK_EQ_U32((a & ETA_VT_CELL_UNDERLINE_MASK) >> ETA_VT_CELL_UNDERLINE_SHIFT,
                     (uint32_t)GHOSTTY_SGR_UNDERLINE_CURLY);
    }

    /* Cell 1 ('B') */
    CHECK_EQ_U32(cell_fg(&f, 0, 1), 0xFFCC1122u);
    CHECK_EQ_U32(cell_bg(&f, 0, 1), 0u);
    {
        uint32_t a = cell_attr(&f, 0, 1);
        CHECK((a & ETA_VT_CELL_FAINT) != 0);
        CHECK((a & ETA_VT_CELL_INVERSE) != 0);
        CHECK((a & ETA_VT_CELL_STRIKETHROUGH) != 0);
    }

    /* Cell 2 ('C') */
    CHECK_EQ_U32(cell_fg(&f, 0, 2), 0xFFFF0000u);
    {
        uint32_t a = cell_attr(&f, 0, 2);
        CHECK((a & ETA_VT_CELL_INVISIBLE) != 0);
        CHECK((a & ETA_VT_CELL_OVERLINE) != 0);
    }

    /* Cell 3 ('D'): default fg/bg = 0 */
    CHECK_EQ_U32(cell_fg(&f, 0, 3), 0u);
    CHECK_EQ_U32(cell_bg(&f, 0, 3), 0u);

    eta_vt_frame_free(&f);
    eta_vt_destroy(s);
}

/* 5. Alternate screen switch and restore */
static void test_alternate_screen(void) {
    EtaVtSession *s = eta_vt_create(20, 4, 100);
    CHECK(s != NULL);
    write_str(s, "primary-line");

    uint32_t st = eta_vt_write(s, (const uint8_t *)"\x1b[?1049h\x1b[HALT", 14);
    CHECK((st & ETA_VT_WRITE_ALT_SCREEN) != 0);

    EtaVtFrame f_alt;
    CHECK_EQ_INT(eta_vt_snapshot_frame(s, 0, 0, false, &f_alt), 1);
    CHECK(((uint32_t)f_alt.meta[ETA_VT_META_FLAGS] & ETA_VT_FLAG_ALT_SCREEN) != 0);
    CHECK_EQ_INT(cell_glyph(&f_alt, 0, 0), 'A');
    CHECK_EQ_INT(cell_glyph(&f_alt, 0, 1), 'L');
    CHECK_EQ_INT(cell_glyph(&f_alt, 0, 2), 'T');
    eta_vt_frame_free(&f_alt);

    st = eta_vt_write(s, (const uint8_t *)"\x1b[?1049l", 8);
    CHECK((st & ETA_VT_WRITE_ALT_SCREEN) == 0);

    EtaVtFrame f_main;
    CHECK_EQ_INT(eta_vt_snapshot_frame(s, 0, 0, false, &f_main), 1);
    CHECK(((uint32_t)f_main.meta[ETA_VT_META_FLAGS] & ETA_VT_FLAG_ALT_SCREEN) == 0);
    CHECK_EQ_INT(cell_glyph(&f_main, 0, 0), 'p');
    CHECK_EQ_INT(cell_glyph(&f_main, 0, 7), '-');
    eta_vt_frame_free(&f_main);

    eta_vt_destroy(s);
}

/* 6. Scrollback, viewport scrolling, overscan, and stable row IDs */
static void test_scrollback_and_viewport_slicing(void) {
    EtaVtSession *s = eta_vt_create(20, 4, 500);
    CHECK(s != NULL);

    char line[32];
    for (int i = 0; i < 40; ++i) {
        int n = snprintf(line, sizeof(line), "L%03d%s", i, (i < 39) ? "\r\n" : "");
        eta_vt_write(s, (const uint8_t *)line, (size_t)n);
    }

    EtaVtFrame f_bot;
    CHECK_EQ_INT(eta_vt_snapshot_frame(s, 1, 1, false, &f_bot), 1);
    CHECK_EQ_INT(f_bot.meta[ETA_VT_META_TOTAL_ROWS], 40);
    CHECK_EQ_INT(f_bot.meta[ETA_VT_META_VIEWPORT_ROWS], 4);
    CHECK_EQ_INT(f_bot.meta[ETA_VT_META_VIEWPORT_TOP_ROW], 36);
    CHECK_EQ_INT(f_bot.meta[ETA_VT_META_OVERSCAN_ABOVE], 1);
    CHECK_EQ_INT(f_bot.meta[ETA_VT_META_OVERSCAN_BELOW], 0);
    CHECK_EQ_INT(f_bot.meta[ETA_VT_META_CAPTURED_ROWS], 5);
    CHECK_EQ_INT(f_bot.meta[ETA_VT_META_FIRST_CAPTURED_ABS_ROW], 35);
    CHECK(((uint32_t)f_bot.meta[ETA_VT_META_FLAGS] & ETA_VT_FLAG_VIEWPORT_ACTIVE) != 0);
    /* Overscan above row (r=0) should be L035 (viewportY = -1) */
    CHECK_EQ_INT(f_bot.row_meta[1], -1);
    CHECK_EQ_INT(cell_glyph(&f_bot, 0, 2), '3');
    CHECK_EQ_INT(cell_glyph(&f_bot, 0, 3), '5');
    /* First viewport row (r=1) is L036 */
    CHECK_EQ_INT(f_bot.row_meta[3], 0);
    CHECK_EQ_INT(cell_glyph(&f_bot, 1, 2), '3');
    CHECK_EQ_INT(cell_glyph(&f_bot, 1, 3), '6');
    int64_t row36_id0 = f_bot.row_ids[2];
    int64_t row36_id1 = f_bot.row_ids[3];
    int32_t gen_bot = f_bot.meta[ETA_VT_META_GENERATION];
    CHECK(row36_id0 != 0 || row36_id1 != 0);
    eta_vt_frame_free(&f_bot);

    /* No-op scroll at bottom must not bump generation or dirty state */
    eta_vt_scroll_viewport_bottom(s);
    EtaVtFrame f_noop;
    CHECK_EQ_INT(eta_vt_snapshot_frame(s, 1, 1, true, &f_noop), 0);

    /* Scroll to top -> generation increments */
    eta_vt_scroll_viewport_top(s);
    EtaVtFrame f_top;
    CHECK_EQ_INT(eta_vt_snapshot_frame(s, 0, 1, true, &f_top), 1);
    CHECK(f_top.meta[ETA_VT_META_GENERATION] > gen_bot);
    int32_t gen_top = f_top.meta[ETA_VT_META_GENERATION];
    CHECK_EQ_INT(f_top.meta[ETA_VT_META_VIEWPORT_TOP_ROW], 0);
    CHECK(((uint32_t)f_top.meta[ETA_VT_META_FLAGS] & ETA_VT_FLAG_VIEWPORT_ACTIVE) == 0);
    CHECK_EQ_INT(cell_glyph(&f_top, 0, 2), '0');
    CHECK_EQ_INT(cell_glyph(&f_top, 0, 3), '0');
    CHECK_EQ_INT(f_top.meta[ETA_VT_META_OVERSCAN_BELOW], 1);
    CHECK_EQ_INT(cell_glyph(&f_top, 4, 3), '4');
    eta_vt_frame_free(&f_top);

    /* Scroll to exact row 34 with overscan below 2 -> generation increments and row 36 keeps same ID */
    eta_vt_scroll_viewport_row(s, 34);
    EtaVtFrame f_row;
    CHECK_EQ_INT(eta_vt_snapshot_frame(s, 0, 2, true, &f_row), 1);
    CHECK(f_row.meta[ETA_VT_META_GENERATION] > gen_top);
    int32_t gen_row = f_row.meta[ETA_VT_META_GENERATION];
    CHECK_EQ_INT(f_row.meta[ETA_VT_META_VIEWPORT_TOP_ROW], 34);
    CHECK_EQ_INT(cell_glyph(&f_row, 2, 2), '3');
    CHECK_EQ_INT(cell_glyph(&f_row, 2, 3), '6');
    CHECK(f_row.row_ids[4] == row36_id0 && f_row.row_ids[5] == row36_id1);
    eta_vt_frame_free(&f_row);

    /* Delta scroll +1 -> row 35 & generation increments; scroll bottom -> active & generation increments */
    eta_vt_scroll_viewport_delta(s, 1);
    EtaVtFrame f_delta;
    CHECK_EQ_INT(eta_vt_snapshot_frame(s, 0, 0, true, &f_delta), 1);
    CHECK(f_delta.meta[ETA_VT_META_GENERATION] > gen_row);
    int32_t gen_delta = f_delta.meta[ETA_VT_META_GENERATION];
    CHECK_EQ_INT(f_delta.meta[ETA_VT_META_VIEWPORT_TOP_ROW], 35);
    eta_vt_frame_free(&f_delta);

    eta_vt_scroll_viewport_bottom(s);
    EtaVtFrame f_back;
    CHECK_EQ_INT(eta_vt_snapshot_frame(s, 0, 0, true, &f_back), 1);
    CHECK(f_back.meta[ETA_VT_META_GENERATION] > gen_delta);
    CHECK_EQ_INT(f_back.meta[ETA_VT_META_VIEWPORT_TOP_ROW], 36);
    CHECK(((uint32_t)f_back.meta[ETA_VT_META_FLAGS] & ETA_VT_FLAG_VIEWPORT_ACTIVE) != 0);
    eta_vt_frame_free(&f_back);

    eta_vt_destroy(s);
}

/* 7. DECSCUSR cursor styles and visibility */
static void test_cursor_styles_and_visibility(void) {
    EtaVtSession *s = eta_vt_create(20, 4, 50);
    CHECK(s != NULL);

    write_str(s, "\x1b[3 q"); /* blinking underline */
    EtaVtFrame f;
    CHECK_EQ_INT(eta_vt_snapshot_frame(s, 0, 0, false, &f), 1);
    CHECK_EQ_INT(f.meta[ETA_VT_META_CURSOR_STYLE], (int32_t)GHOSTTY_CURSOR_STYLE_UNDERLINE);
    CHECK(((uint32_t)f.meta[ETA_VT_META_FLAGS] & ETA_VT_FLAG_CURSOR_VISIBLE) != 0);
    CHECK(((uint32_t)f.meta[ETA_VT_META_FLAGS] & ETA_VT_FLAG_CURSOR_BLINKING) != 0);
    eta_vt_frame_free(&f);

    write_str(s, "\x1b[6 q\x1b[?25l"); /* steady bar, hidden */
    CHECK_EQ_INT(eta_vt_snapshot_frame(s, 0, 0, false, &f), 1);
    CHECK_EQ_INT(f.meta[ETA_VT_META_CURSOR_STYLE], (int32_t)GHOSTTY_CURSOR_STYLE_BAR);
    CHECK(((uint32_t)f.meta[ETA_VT_META_FLAGS] & ETA_VT_FLAG_CURSOR_VISIBLE) == 0);
    CHECK(((uint32_t)f.meta[ETA_VT_META_FLAGS] & ETA_VT_FLAG_CURSOR_BLINKING) == 0);
    eta_vt_frame_free(&f);

    write_str(s, "\x1b[2 q\x1b[?25h"); /* steady block, visible */
    CHECK_EQ_INT(eta_vt_snapshot_frame(s, 0, 0, false, &f), 1);
    CHECK_EQ_INT(f.meta[ETA_VT_META_CURSOR_STYLE], (int32_t)GHOSTTY_CURSOR_STYLE_BLOCK);
    CHECK(((uint32_t)f.meta[ETA_VT_META_FLAGS] & ETA_VT_FLAG_CURSOR_VISIBLE) != 0);
    eta_vt_frame_free(&f);

    eta_vt_destroy(s);
}

/* 8. OSC 8 hyperlinks (dedup in snapshot + direct query) */
static void test_osc8_hyperlinks(void) {
    EtaVtSession *s = eta_vt_create(40, 4, 50);
    CHECK(s != NULL);

    write_str(s, "\x1b]8;id=1;https://eta.dev/docs\x07" "Click\x1b]8;;\x07 "
                 "\x1b]8;;https://ghostty.org\x1b\\VT\x1b]8;;\x1b\\ "
                 "\x1b]8;;https://eta.dev/docs\x07" "Again\x1b]8;;\x07");

    EtaVtFrame f;
    CHECK_EQ_INT(eta_vt_snapshot_frame(s, 0, 0, false, &f), 1);
    /* Two unique URLs despite three linked spans */
    CHECK_EQ_INT(f.meta[ETA_VT_META_HYPERLINK_COUNT], 2);

    uint32_t id_click = cell_attr(&f, 0, 0) >> ETA_VT_CELL_HYPERLINK_SHIFT;
    uint32_t id_space = cell_attr(&f, 0, 5) >> ETA_VT_CELL_HYPERLINK_SHIFT;
    uint32_t id_vt = cell_attr(&f, 0, 6) >> ETA_VT_CELL_HYPERLINK_SHIFT;
    uint32_t id_again = cell_attr(&f, 0, 9) >> ETA_VT_CELL_HYPERLINK_SHIFT;

    CHECK_EQ_U32(id_click, 1u);
    CHECK_EQ_U32(id_space, 0u);
    CHECK_EQ_U32(id_vt, 2u);
    CHECK_EQ_U32(id_again, 1u);

    {
        int32_t off1 = f.hyperlink_offsets[0];
        int32_t len1 = f.hyperlink_offsets[1] - off1;
        CHECK_BYTES_EQ(f.hyperlinks_utf8 + off1, (size_t)len1, "https://eta.dev/docs");

        int32_t off2 = f.hyperlink_offsets[1];
        int32_t len2 = f.hyperlink_offsets[2] - off2;
        CHECK_BYTES_EQ(f.hyperlinks_utf8 + off2, (size_t)len2, "https://ghostty.org");
    }

    EtaVtBytes queried = {0};
    CHECK(eta_vt_get_hyperlink_at(s, ETA_VT_COORD_ACTIVE, 0, 6, &queried));
    CHECK_BYTES_EQ(queried.ptr, queried.len, "https://ghostty.org");
    eta_vt_bytes_free(&queried);

    CHECK(eta_vt_get_hyperlink_at(s, ETA_VT_COORD_ACTIVE, 0, 5, &queried));
    CHECK_EQ_INT(queried.len, 0);
    eta_vt_bytes_free(&queried);

    eta_vt_frame_free(&f);

    /* Push hyperlink row into scrollback and verify overscanAbove captures its link ID */
    write_str(s, "\r\nline1\r\nline2\r\nline3\r\nline4");
    EtaVtFrame f_ov;
    CHECK_EQ_INT(eta_vt_snapshot_frame(s, 1, 0, false, &f_ov), 1);
    CHECK_EQ_INT(f_ov.meta[ETA_VT_META_OVERSCAN_ABOVE], 1);
    CHECK_EQ_INT(f_ov.meta[ETA_VT_META_HYPERLINK_COUNT], 2);
    CHECK_EQ_U32(cell_attr(&f_ov, 0, 0) >> ETA_VT_CELL_HYPERLINK_SHIFT, 1u);
    CHECK_EQ_U32(cell_attr(&f_ov, 0, 6) >> ETA_VT_CELL_HYPERLINK_SHIFT, 2u);
    eta_vt_frame_free(&f_ov);

    eta_vt_destroy(s);
}

/* 9. OSC 52 clipboard write, read-query rejection, bell, title, pwd */
static void test_effects_clipboard_bell_title_pwd(void) {
    EtaVtSession *s = eta_vt_create(40, 4, 50);
    CHECK(s != NULL);

    /* "hello 🚀" base64 = aGVsbG8g8J+agA== */
    uint32_t st = eta_vt_write(
        s,
        (const uint8_t *)"\x1b]52;c;aGVsbG8g8J+agA==\x07\x1b]52;c;?\x07\x07\x07\x1b]2;Eta Shell\x07\x1b]7;file://host/work\x1b\\",
        strlen("\x1b]52;c;aGVsbG8g8J+agA==\x07\x1b]52;c;?\x07\x07\x07\x1b]2;Eta Shell\x07\x1b]7;file://host/work\x1b\\"));

    CHECK((st & ETA_VT_WRITE_CLIPBOARD_PENDING) != 0);
    CHECK((st & ETA_VT_WRITE_BELL_PENDING) != 0);
    CHECK((st & ETA_VT_WRITE_TITLE_CHANGED) != 0);
    CHECK((st & ETA_VT_WRITE_PWD_CHANGED) != 0);
    /* OSC 52 "?" read query must NOT generate a PTY reply */
    CHECK((st & ETA_VT_WRITE_PTY_REPLY_PENDING) == 0);

    EtaVtClipboardBatch cb = {0};
    CHECK(eta_vt_drain_clipboard_writes(s, &cb));
    CHECK_EQ_INT(cb.count, 1);
    CHECK_BYTES_EQ(cb.items[0].ptr, cb.items[0].len, "hello 🚀");
    eta_vt_clipboard_batch_free(&cb);

    CHECK(eta_vt_drain_clipboard_writes(s, &cb));
    CHECK_EQ_INT(cb.count, 0);

    CHECK_EQ_INT(eta_vt_consume_bell_count(s), 2);
    CHECK_EQ_INT(eta_vt_consume_bell_count(s), 0);

    EtaVtBytes title = {0};
    CHECK(eta_vt_get_title(s, &title));
    CHECK_BYTES_EQ(title.ptr, title.len, "Eta Shell");
    eta_vt_bytes_free(&title);

    EtaVtBytes pwd = {0};
    CHECK(eta_vt_get_pwd(s, &pwd));
    CHECK_BYTES_EQ(pwd.ptr, pwd.len, "file://host/work");
    eta_vt_bytes_free(&pwd);

    /* Queue overflow (> 16 writes) drops oldest without leaking */
    for (int i = 0; i < 20; ++i) {
        /* "YQ==" = "a", "Yg==" = "b" */
        write_str(s, (i == 19) ? "\x1b]52;c;Yg==\x07" : "\x1b]52;c;YQ==\x07");
    }
    CHECK(eta_vt_drain_clipboard_writes(s, &cb));
    CHECK_EQ_INT(cb.count, 16);
    CHECK_BYTES_EQ(cb.items[15].ptr, cb.items[15].len, "b");
    eta_vt_clipboard_batch_free(&cb);

    /* Oversized (> 256 KiB decoded) OSC 52 write must be rejected */
    {
        size_t b64_len = 360000; /* ~270 KiB decoded */
        char *huge = (char *)malloc(b64_len + 16);
        CHECK(huge != NULL);
        memcpy(huge, "\x1b]52;c;", 7);
        memset(huge + 7, 'A', b64_len);
        huge[7 + b64_len] = '\x07';
        eta_vt_write(s, (const uint8_t *)huge, 8 + b64_len);
        free(huge);
        CHECK(eta_vt_drain_clipboard_writes(s, &cb));
        CHECK_EQ_INT(cb.count, 0);
    }

    eta_vt_destroy(s);
}

/* 10. PTY replies: DA1, DA2, DSR/CPR, OSC 10/11, Mode 2031 color scheme, XTWINOPS 18t */
static void test_pty_replies_and_color_scheme(void) {
    EtaVtSession *s = eta_vt_create(80, 24, 50);
    CHECK(s != NULL);
    eta_vt_set_theme_colors(s, 0xFF1A2B3Cu, 0xFFFAFAFAu, 0u, NULL, 0u, false);

    uint32_t st = eta_vt_write(
        s,
        (const uint8_t *)"\x1b[3;7H\x1b[6n\x1b[c\x1b[>c\x1b[5n\x1b[18t\x1b]10;?\x07\x1b]11;?\x1b\\\x1b[?996n",
        strlen("\x1b[3;7H\x1b[6n\x1b[c\x1b[>c\x1b[5n\x1b[18t\x1b]10;?\x07\x1b]11;?\x1b\\\x1b[?996n"));
    CHECK((st & ETA_VT_WRITE_PTY_REPLY_PENDING) != 0);

    EtaVtBytes reply = {0};
    CHECK(eta_vt_drain_pty_responses(s, &reply));
    CHECK(reply.ptr != NULL && reply.len > 0);
    /* Verify all expected response fragments are present in order */
    char *rstr = (char *)malloc(reply.len + 1u);
    CHECK(rstr != NULL);
    memcpy(rstr, reply.ptr, reply.len);
    rstr[reply.len] = '\0';
    CHECK(strstr(rstr, "\x1b[3;7R") != NULL);
    CHECK(strstr(rstr, "\x1b[?62;22;52c") != NULL);
    CHECK(strstr(rstr, "\x1b[>1;10;0c") != NULL);
    CHECK(strstr(rstr, "\x1b[0n") != NULL);
    CHECK(strstr(rstr, "\x1b[8;24;80t") != NULL);
    CHECK(strstr(rstr, "\x1b]10;rgb:1a1a/2b2b/3c3c\x07") != NULL);
    CHECK(strstr(rstr, "\x1b]11;rgb:fafa/fafa/fafa\x1b\\") != NULL);
    CHECK(strstr(rstr, "\x1b[?997;2n") != NULL);
    free(rstr);
    eta_vt_bytes_free(&reply);

    /* Enable Mode 2031 and switch to dark theme -> unsolicited CSI ? 997 ; 1 n */
    write_str(s, "\x1b[?2031h");
    CHECK(eta_vt_set_theme_colors(s, 0xFFE5E5E5u, 0xFF101010u, 0u, NULL, 0u, true));
    CHECK(eta_vt_drain_pty_responses(s, &reply));
    CHECK_BYTES_EQ(reply.ptr, reply.len, "\x1b[?997;1n");
    eta_vt_bytes_free(&reply);

    eta_vt_destroy(s);
}

/* 11. Key encoding: legacy, DECCKM, Kitty Keyboard Protocol, Paste, Focus */
static void test_key_paste_focus_encoding(void) {
    EtaVtSession *s = eta_vt_create(80, 24, 50);
    CHECK(s != NULL);

    EtaVtBytes out = {0};

    /* Normal cursor up -> CSI A */
    CHECK(eta_vt_encode_key(s, GHOSTTY_KEY_ARROW_UP, GHOSTTY_KEY_ACTION_PRESS, 0, 0, 0, NULL, 0, false, &out));
    CHECK_BYTES_EQ(out.ptr, out.len, "\x1b[A");
    eta_vt_bytes_free(&out);

    /* Enable DECCKM (?1h) -> SS3 A */
    write_str(s, "\x1b[?1h");
    CHECK(eta_vt_encode_key(s, GHOSTTY_KEY_ARROW_UP, GHOSTTY_KEY_ACTION_PRESS, 0, 0, 0, NULL, 0, false, &out));
    CHECK_BYTES_EQ(out.ptr, out.len, "\x1bOA");
    eta_vt_bytes_free(&out);

    /* Ctrl+C in legacy mode -> 0x03 */
    CHECK(eta_vt_encode_key(s, GHOSTTY_KEY_C, GHOSTTY_KEY_ACTION_PRESS, GHOSTTY_MODS_CTRL, 0, 'c',
                            (const uint8_t *)"c", 1, false, &out));
    CHECK_BYTES_EQ(out.ptr, out.len, "\x03");
    eta_vt_bytes_free(&out);

    /* Enable Kitty Keyboard Protocol disambiguate (CSI > 1 u) -> Ctrl+C becomes CSI 99;5u */
    write_str(s, "\x1b[>1u");
    int32_t state[ETA_VT_STATE_LEN];
    CHECK(eta_vt_get_terminal_state(s, state));
    CHECK_EQ_INT(state[ETA_VT_STATE_KITTY_KEYBOARD_FLAGS], 1);

    CHECK(eta_vt_encode_key(s, GHOSTTY_KEY_C, GHOSTTY_KEY_ACTION_PRESS, GHOSTTY_MODS_CTRL, 0, 'c',
                            (const uint8_t *)"c", 1, false, &out));
    CHECK_BYTES_EQ(out.ptr, out.len, "\x1b[99;5u");
    eta_vt_bytes_free(&out);

    /* Bracketed paste off vs on + paste safety */
    CHECK(eta_vt_is_paste_safe((const uint8_t *)"hello", 5));
    CHECK(!eta_vt_is_paste_safe((const uint8_t *)"rm -rf /\n", 9));
    CHECK(!eta_vt_is_paste_safe((const uint8_t *)"abc\x1b[201~cmd", 12));

    CHECK(eta_vt_encode_paste(s, (const uint8_t *)"a\nb", 3, &out));
    CHECK_BYTES_EQ(out.ptr, out.len, "a\rb");
    eta_vt_bytes_free(&out);

    write_str(s, "\x1b[?2004h");
    CHECK(eta_vt_encode_paste(s, (const uint8_t *)"a\x1b[201~b", 8, &out));
    CHECK(out.len > 12);
    CHECK(memcmp(out.ptr, "\x1b[200~", 6) == 0);
    CHECK(memcmp(out.ptr + out.len - 6, "\x1b[201~", 6) == 0);
    /* Embedded ESC[201~ must have been neutralized (no inner ESC before suffix) */
    for (size_t i = 6; i + 6 < out.len; ++i) {
        CHECK(out.ptr[i] != 0x1B);
    }
    eta_vt_bytes_free(&out);

    /* Focus reporting off vs on (?1004h) */
    CHECK(eta_vt_encode_focus(s, true, &out));
    CHECK_EQ_INT(out.len, 0);
    write_str(s, "\x1b[?1004h");
    CHECK(eta_vt_encode_focus(s, true, &out));
    CHECK_BYTES_EQ(out.ptr, out.len, "\x1b[I");
    eta_vt_bytes_free(&out);
    CHECK(eta_vt_encode_focus(s, false, &out));
    CHECK_BYTES_EQ(out.ptr, out.len, "\x1b[O");
    eta_vt_bytes_free(&out);

    eta_vt_destroy(s);
}

/* 12. SGR & X10 Mouse encoding + wheel + drag */
static void test_mouse_encoding(void) {
    EtaVtSession *s = eta_vt_create(80, 24, 50);
    CHECK(s != NULL);
    EtaVtBytes out = {0};

    /* Disabled by default */
    CHECK(eta_vt_encode_mouse_cell(s, GHOSTTY_MOUSE_BUTTON_LEFT, GHOSTTY_MOUSE_ACTION_PRESS, 0, 5, 3, true, &out));
    CHECK_EQ_INT(out.len, 0);

    /* SGR Button-event mode (?1002h + ?1006h) */
    write_str(s, "\x1b[?1002;1006h");
    CHECK(eta_vt_encode_mouse_cell(s, GHOSTTY_MOUSE_BUTTON_LEFT, GHOSTTY_MOUSE_ACTION_PRESS, 0, 5, 3, true, &out));
    CHECK_BYTES_EQ(out.ptr, out.len, "\x1b[<0;5;3M");
    eta_vt_bytes_free(&out);

    /* Motion to same cell (5,3) is deduplicated; moving to (6,3) emits motion bit 32 */
    CHECK(eta_vt_encode_mouse_cell(s, GHOSTTY_MOUSE_BUTTON_LEFT, GHOSTTY_MOUSE_ACTION_MOTION, 0, 5, 3, true, &out));
    CHECK_EQ_INT(out.len, 0);
    CHECK(eta_vt_encode_mouse_cell(s, GHOSTTY_MOUSE_BUTTON_LEFT, GHOSTTY_MOUSE_ACTION_MOTION, 0, 6, 3, true, &out));
    CHECK_BYTES_EQ(out.ptr, out.len, "\x1b[<32;6;3M");
    eta_vt_bytes_free(&out);

    /* Release emits lowercase 'm' */
    CHECK(eta_vt_encode_mouse_cell(s, GHOSTTY_MOUSE_BUTTON_LEFT, GHOSTTY_MOUSE_ACTION_RELEASE, 0, 6, 3, false, &out));
    CHECK_BYTES_EQ(out.ptr, out.len, "\x1b[<0;6;3m");
    eta_vt_bytes_free(&out);

    /* Wheel up (button 4 -> code 64) & wheel down (button 5 -> code 65) */
    CHECK(eta_vt_encode_mouse_cell(s, GHOSTTY_MOUSE_BUTTON_FOUR, GHOSTTY_MOUSE_ACTION_PRESS, 0, 10, 12, false, &out));
    CHECK_BYTES_EQ(out.ptr, out.len, "\x1b[<64;10;12M");
    eta_vt_bytes_free(&out);

    CHECK(eta_vt_encode_mouse_cell(s, GHOSTTY_MOUSE_BUTTON_FIVE, GHOSTTY_MOUSE_ACTION_PRESS, GHOSTTY_MODS_CTRL, 10, 12, false, &out));
    CHECK_BYTES_EQ(out.ptr, out.len, "\x1b[<81;10;12M");
    eta_vt_bytes_free(&out);

    /* Wheel release produces nothing */
    CHECK(eta_vt_encode_mouse_cell(s, GHOSTTY_MOUSE_BUTTON_FOUR, GHOSTTY_MOUSE_ACTION_RELEASE, 0, 10, 12, false, &out));
    CHECK_EQ_INT(out.len, 0);

    /* Pixel API with padding */
    CHECK(eta_vt_encode_mouse(s, GHOSTTY_MOUSE_BUTTON_RIGHT, GHOSTTY_MOUSE_ACTION_PRESS, 0,
                              25.0f, 35.0f, 800, 480, 10, 20, 5, 15, true, &out));
    /* (25 - 5)/10 = col 2 -> 1-based 3; (35 - 15)/20 = row 1 -> 1-based 2; right button = 2 */
    CHECK_BYTES_EQ(out.ptr, out.len, "\x1b[<2;3;2M");
    eta_vt_bytes_free(&out);

    /* X10 format (?1006l + ?1000h) */
    write_str(s, "\x1b[?1006l\x1b[?1000h");
    CHECK(eta_vt_encode_mouse_cell(s, GHOSTTY_MOUSE_BUTTON_LEFT, GHOSTTY_MOUSE_ACTION_PRESS, 0, 1, 1, true, &out));
    CHECK_BYTES_EQ(out.ptr, out.len, "\x1b[M !!");
    eta_vt_bytes_free(&out);

    /* Extreme boundary safety: INT32_MIN / INT32_MAX cell coords, NaN/Inf/huge floats, extreme cell_px */
    write_str(s, "\x1b[?1006h");
    CHECK(eta_vt_resize(s, 80, 24, INT32_MAX, INT32_MAX));
    CHECK(eta_vt_encode_mouse_cell(s, GHOSTTY_MOUSE_BUTTON_LEFT, GHOSTTY_MOUSE_ACTION_PRESS, 0,
                                   INT32_MIN, INT32_MIN, true, &out));
    CHECK_BYTES_EQ(out.ptr, out.len, "\x1b[<0;1;1M");
    eta_vt_bytes_free(&out);

    CHECK(eta_vt_encode_mouse_cell(s, GHOSTTY_MOUSE_BUTTON_LEFT, GHOSTTY_MOUSE_ACTION_PRESS, 0,
                                   INT32_MAX, INT32_MAX, true, &out));
    CHECK_BYTES_EQ(out.ptr, out.len, "\x1b[<0;80;24M");
    eta_vt_bytes_free(&out);

    CHECK(!eta_vt_encode_mouse(s, GHOSTTY_MOUSE_BUTTON_LEFT, GHOSTTY_MOUSE_ACTION_PRESS, 0,
                               NAN, 10.0f, 800, 480, 10, 20, 0, 0, true, &out));
    CHECK(!eta_vt_encode_mouse(s, GHOSTTY_MOUSE_BUTTON_LEFT, GHOSTTY_MOUSE_ACTION_PRESS, 0,
                               10.0f, INFINITY, 800, 480, 10, 20, 0, 0, true, &out));
    CHECK(!eta_vt_encode_mouse(s, GHOSTTY_MOUSE_BUTTON_LEFT, GHOSTTY_MOUSE_ACTION_PRESS, 0,
                               -INFINITY, 0.0f, 800, 480, 10, 20, 0, 0, true, &out));
    CHECK(!eta_vt_encode_mouse(s, GHOSTTY_MOUSE_BUTTON_LEFT, GHOSTTY_MOUSE_ACTION_PRESS, 0,
                               1e30f, 0.0f, 800, 480, 10, 20, 0, 0, true, &out));
    CHECK(!eta_vt_encode_mouse(s, GHOSTTY_MOUSE_BUTTON_LEFT, GHOSTTY_MOUSE_ACTION_PRESS, 0,
                               0.0f, -1e30f, 800, 480, 10, 20, 0, 0, true, &out));

    eta_vt_destroy(s);
}

/* 13. Mode 2026 Synchronized Output */
static void test_synchronized_output(void) {
    EtaVtSession *s = eta_vt_create(40, 4, 50);
    CHECK(s != NULL);

    uint32_t st = eta_vt_write(s, (const uint8_t *)"\x1b[?2026hframe-in-progress", 25);
    CHECK((st & ETA_VT_WRITE_SYNC_OUTPUT) != 0);

    int32_t state[ETA_VT_STATE_LEN];
    CHECK(eta_vt_get_terminal_state(s, state));
    CHECK(((uint32_t)state[ETA_VT_STATE_FLAGS] & ETA_VT_FLAG_SYNC_OUTPUT) != 0);

    st = eta_vt_write(s, (const uint8_t *)"\x1b[?2026l", 8);
    CHECK((st & ETA_VT_WRITE_SYNC_OUTPUT) == 0);
    CHECK(eta_vt_get_terminal_state(s, state));
    CHECK(((uint32_t)state[ETA_VT_STATE_FLAGS] & ETA_VT_FLAG_SYNC_OUTPUT) == 0);

    eta_vt_destroy(s);
}

/* 14. Selection extraction (including soft-wrap unwrap & reversed coords), word boundary, tail text */
static void test_selection_word_and_tail_text(void) {
    EtaVtSession *s = eta_vt_create(10, 4, 100);
    CHECK(s != NULL);

    /* "hello_world_123" wraps across row 0 and row 1 */
    write_str(s, "hello_world_123\r\nfoo bar baz\r\nlast line");

    /* Reversed coordinates from (1, 4) back to (0, 0) should unwrap to "hello_world_123" */
    EtaVtBytes sel = {0};
    CHECK(eta_vt_extract_selection_text(s, ETA_VT_COORD_SCREEN, 1, 4, 0, 0, false, &sel));
    CHECK_BYTES_EQ(sel.ptr, sel.len, "hello_world_123");
    eta_vt_bytes_free(&sel);

    /* Word selection at row 2 col 5 ("bar" in "foo bar baz") */
    int32_t bounds[4] = {0};
    CHECK(eta_vt_select_word_at(s, ETA_VT_COORD_SCREEN, 2, 5, bounds));
    CHECK_EQ_INT(bounds[0], 2);
    CHECK_EQ_INT(bounds[1], 4);
    CHECK_EQ_INT(bounds[2], 2);
    CHECK_EQ_INT(bounds[3], 6);

    /* Tail plain text with maxLines=2 and maxChars=9 -> "last line" */
    EtaVtBytes tail = {0};
    CHECK(eta_vt_get_tail_plain_text(s, 2, 9, &tail));
    CHECK_BYTES_EQ(tail.ptr, tail.len, "last line");
    eta_vt_bytes_free(&tail);

    eta_vt_destroy(s);
}

/* 15. Defensive null/invalid input checks + create/destroy & concurrency stress test */
typedef struct StressArg {
    EtaVtSession *session;
    int iterations;
} StressArg;

static void *writer_thread(void *arg) {
    StressArg *a = (StressArg *)arg;
    const char *payload = "\x1b[38;2;10;200;50mhello 中文 🚀\x1b[0m\r\n";
    size_t len = strlen(payload);
    for (int i = 0; i < a->iterations; ++i) {
        eta_vt_write(a->session, (const uint8_t *)payload, len);
    }
    return NULL;
}

static void *reader_thread(void *arg) {
    StressArg *a = (StressArg *)arg;
    for (int i = 0; i < a->iterations; ++i) {
        EtaVtFrame f;
        int rc = eta_vt_snapshot_frame(a->session, 1, 1, false, &f);
        CHECK(rc == 1);
        eta_vt_frame_free(&f);
    }
    return NULL;
}

static void test_safety_and_stress(void) {
    /* Invalid dimensions and NULL handles must never crash */
    CHECK(eta_vt_create(0, 24, 100) == NULL);
    CHECK(eta_vt_create(80, 0, 100) == NULL);
    CHECK(eta_vt_create(1001, 24, 100) == NULL);
    CHECK(eta_vt_create(80, 24, -1) == NULL);
    eta_vt_destroy(NULL);
    eta_vt_reset(NULL);
    CHECK_EQ_U32(eta_vt_write(NULL, (const uint8_t *)"x", 1), 0u);
    CHECK(!eta_vt_resize(NULL, 80, 24, 10, 20));

    /* Create/write/snapshot/reset/destroy loop */
    for (int i = 0; i < 40; ++i) {
        EtaVtSession *s = eta_vt_create(40, 12, 200);
        CHECK(s != NULL);
        write_str(s, "\x1b[1;32mstress\x1b[0m \x1b]8;;https://example.com\x07link\x1b]8;;\x07\r\n");
        EtaVtFrame f;
        CHECK_EQ_INT(eta_vt_snapshot_frame(s, 0, 0, false, &f), 1);
        eta_vt_frame_free(&f);
        eta_vt_reset(s);
        eta_vt_destroy(s);
    }

    /* Concurrent writer + snapshot reader stress */
    EtaVtSession *shared = eta_vt_create(80, 24, 500);
    CHECK(shared != NULL);
    StressArg arg = { .session = shared, .iterations = 150 };
    pthread_t tw, tr;
    CHECK(pthread_create(&tw, NULL, writer_thread, &arg) == 0);
    CHECK(pthread_create(&tr, NULL, reader_thread, &arg) == 0);
    CHECK(pthread_join(tw, NULL) == 0);
    CHECK(pthread_join(tr, NULL) == 0);
    eta_vt_destroy(shared);
}

/* 16. Cursor-only movement, style & visibility changes must emit snapshots when only_if_dirty=true */
static void test_cursor_only_moves_trigger_dirty_snapshot(void) {
    EtaVtSession *s = eta_vt_create(40, 4, 50);
    CHECK(s != NULL);

    write_str(s, "opencode");
    EtaVtFrame f;
    CHECK_EQ_INT(eta_vt_snapshot_frame(s, 0, 0, true, &f), 1);
    CHECK_EQ_INT(f.meta[ETA_VT_META_CURSOR_VIEWPORT_COL], 8);
    eta_vt_frame_free(&f);

    /* Unchanged state must still be skipped when only_if_dirty=true */
    CHECK_EQ_INT(eta_vt_snapshot_frame(s, 0, 0, true, &f), 0);

    /* Pure cursor left via BS (0x08), as echoed by bash on Left arrow */
    write_str(s, "\b");
    CHECK_EQ_INT(eta_vt_snapshot_frame(s, 0, 0, true, &f), 1);
    CHECK_EQ_INT(f.meta[ETA_VT_META_CURSOR_VIEWPORT_COL], 7);
    CHECK_EQ_INT(f.meta[ETA_VT_META_DIRTY], 1); /* GHOSTTY_RENDER_STATE_DIRTY_PARTIAL */
    eta_vt_frame_free(&f);

    /* Pure cursor left/right via CSI D / CSI C */
    write_str(s, "\x1b[3D");
    CHECK_EQ_INT(eta_vt_snapshot_frame(s, 0, 0, true, &f), 1);
    CHECK_EQ_INT(f.meta[ETA_VT_META_CURSOR_VIEWPORT_COL], 4);
    eta_vt_frame_free(&f);

    write_str(s, "\x1b[2C");
    CHECK_EQ_INT(eta_vt_snapshot_frame(s, 0, 0, true, &f), 1);
    CHECK_EQ_INT(f.meta[ETA_VT_META_CURSOR_VIEWPORT_COL], 6);
    eta_vt_frame_free(&f);

    /* No-op snapshot right after cursor move must return 0 */
    CHECK_EQ_INT(eta_vt_snapshot_frame(s, 0, 0, true, &f), 0);

    /* Cursor style change without cell edits */
    write_str(s, "\x1b[5 q");
    CHECK_EQ_INT(eta_vt_snapshot_frame(s, 0, 0, true, &f), 1);
    CHECK_EQ_INT(f.meta[ETA_VT_META_CURSOR_STYLE], 0); /* BAR */
    eta_vt_frame_free(&f);

    /* Cursor hide/show without cell edits */
    write_str(s, "\x1b[?25l");
    CHECK_EQ_INT(eta_vt_snapshot_frame(s, 0, 0, true, &f), 1);
    CHECK(((uint32_t)f.meta[ETA_VT_META_FLAGS] & ETA_VT_FLAG_CURSOR_VISIBLE) == 0);
    eta_vt_frame_free(&f);

    eta_vt_destroy(s);
}

#define RUN_TEST(fn)                                    \
    do {                                                \
        fn();                                           \
        g_tests_run++;                                  \
        printf("PASS: %s\n", #fn);                      \
    } while (0)

int main(void) {
    RUN_TEST(test_version_and_utf_codecs);
    RUN_TEST(test_utf8_cjk_and_emoji_zwj);
    RUN_TEST(test_resize_reflow);
    RUN_TEST(test_truecolor_256_and_sgr_styles);
    RUN_TEST(test_alternate_screen);
    RUN_TEST(test_scrollback_and_viewport_slicing);
    RUN_TEST(test_cursor_styles_and_visibility);
    RUN_TEST(test_osc8_hyperlinks);
    RUN_TEST(test_effects_clipboard_bell_title_pwd);
    RUN_TEST(test_pty_replies_and_color_scheme);
    RUN_TEST(test_key_paste_focus_encoding);
    RUN_TEST(test_mouse_encoding);
    RUN_TEST(test_synchronized_output);
    RUN_TEST(test_selection_word_and_tail_text);
    RUN_TEST(test_safety_and_stress);
    RUN_TEST(test_cursor_only_moves_trigger_dirty_snapshot);
    printf("ALL %d NATIVE GHOSTTY-VT TESTS PASSED.\n", g_tests_run);
    return 0;
}
