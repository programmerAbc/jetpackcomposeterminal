#include <jni.h>
#include <ghostty/vt.h>
#include <stdlib.h>
#include <stdint.h>
#include <stdbool.h>
#include <string.h>

/* Matches com.winterm.core.model.CellAttr */
#define WINTERM_ATTR_BOLD           (1 << 0)
#define WINTERM_ATTR_DIM            (1 << 1)
#define WINTERM_ATTR_ITALIC         (1 << 2)
#define WINTERM_ATTR_UNDERLINE      (1 << 3)
#define WINTERM_ATTR_INVERSE        (1 << 4)
#define WINTERM_ATTR_HIDDEN         (1 << 5)
#define WINTERM_ATTR_STRIKETHROUGH  (1 << 6)
#define WINTERM_ATTR_CURLY_UL       (1 << 7)
#define WINTERM_ATTR_WIDE_LEAD      (1 << 8)
#define WINTERM_ATTR_WIDE_CONT      (1 << 9)
#define WINTERM_ATTR_HAS_GRAPHEME   (1 << 10)

/* Matches com.winterm.core.model.TerminalColor */
static inline jint packStyleColor(GhosttyStyleColor sc) {
    switch (sc.tag) {
        case GHOSTTY_STYLE_COLOR_PALETTE:
            return (1 << 24) | ((jint)sc.value.palette & 0xFF);
        case GHOSTTY_STYLE_COLOR_RGB:
            return (2 << 24) |
                   (((jint)sc.value.rgb.r & 0xFF) << 16) |
                   (((jint)sc.value.rgb.g & 0xFF) << 8) |
                   ((jint)sc.value.rgb.b & 0xFF);
        default:
            return 0;
    }
}

typedef struct {
    GhosttyTerminal terminal;
    GhosttyRenderState renderState;
    GhosttyRenderStateRowIterator rowIter;
    GhosttyRenderStateRowCells rowCells;
    JavaVM* jvm;
    jobject callbackTarget;
    jmethodID onResponseMid;
    jmethodID onTitleMid;
} GhosttyCtx;

static JNIEnv* getEnvForCallback(GhosttyCtx* ctx) {
    if (!ctx || !ctx->jvm) return NULL;
    JNIEnv* env = NULL;
    if ((*ctx->jvm)->GetEnv(ctx->jvm, (void**)&env, JNI_VERSION_1_8) == JNI_OK) {
        return env;
    }
    return NULL;
}

static void onWritePty(GhosttyTerminal terminal, void* userdata, const uint8_t* data, size_t len) {
    (void)terminal;
    GhosttyCtx* ctx = (GhosttyCtx*)userdata;
    if (!ctx || !ctx->callbackTarget || !ctx->onResponseMid || !data || len == 0) return;
    JNIEnv* env = getEnvForCallback(ctx);
    if (!env) return;
    jbyteArray arr = (*env)->NewByteArray(env, (jsize)len);
    if (!arr) return;
    (*env)->SetByteArrayRegion(env, arr, 0, (jsize)len, (const jbyte*)data);
    (*env)->CallVoidMethod(env, ctx->callbackTarget, ctx->onResponseMid, arr);
    (*env)->DeleteLocalRef(env, arr);
}

static void onTitleChanged(GhosttyTerminal terminal, void* userdata) {
    GhosttyCtx* ctx = (GhosttyCtx*)userdata;
    if (!ctx || !ctx->callbackTarget || !ctx->onTitleMid) return;
    JNIEnv* env = getEnvForCallback(ctx);
    if (!env) return;
    GhosttyString str = {0};
    if (ghostty_terminal_get(terminal, GHOSTTY_TERMINAL_DATA_TITLE, &str) == GHOSTTY_SUCCESS && str.ptr && str.len > 0) {
        jbyteArray arr = (*env)->NewByteArray(env, (jsize)str.len);
        if (arr) {
            (*env)->SetByteArrayRegion(env, arr, 0, (jsize)str.len, (const jbyte*)str.ptr);
            (*env)->CallVoidMethod(env, ctx->callbackTarget, ctx->onTitleMid, arr);
            (*env)->DeleteLocalRef(env, arr);
        }
    }
}

JNIEXPORT jlong JNICALL Java_com_winterm_core_ghostty_GhosttyNative_nativeCreate(
    JNIEnv* env, jclass clazz, jobject callbackTarget, jint cols, jint rows
) {
    (void)clazz;
    GhosttyCtx* ctx = (GhosttyCtx*)calloc(1, sizeof(GhosttyCtx));
    if (!ctx) return 0;

    if (ghostty_terminal_new(NULL, &ctx->terminal, (uint16_t)cols, (uint16_t)rows) != GHOSTTY_SUCCESS) {
        free(ctx);
        return 0;
    }

    if (ghostty_render_state_new(NULL, &ctx->renderState) != GHOSTTY_SUCCESS ||
        ghostty_render_state_row_iterator_new(NULL, &ctx->rowIter) != GHOSTTY_SUCCESS ||
        ghostty_render_state_row_cells_new(NULL, &ctx->rowCells) != GHOSTTY_SUCCESS) {
        ghostty_render_state_row_cells_free(ctx->rowCells);
        ghostty_render_state_row_iterator_free(ctx->rowIter);
        ghostty_render_state_free(ctx->renderState);
        ghostty_terminal_free(ctx->terminal);
        free(ctx);
        return 0;
    }

    // Windows ConPTY compatibility: do not pull scrollback on resize
    bool pullScrollback = false;
    ghostty_terminal_set(ctx->terminal, GHOSTTY_TERMINAL_OPT_RESIZE_PULL_SCROLLBACK, &pullScrollback);

    size_t maxLines = 10000;
    size_t maxBytes = 32 * 1024 * 1024;
    ghostty_terminal_set(ctx->terminal, GHOSTTY_TERMINAL_OPT_SCROLLBACK_MAX_LINES, &maxLines);
    ghostty_terminal_set(ctx->terminal, GHOSTTY_TERMINAL_OPT_SCROLLBACK_MAX_BYTES, &maxBytes);

    if (callbackTarget) {
        (*env)->GetJavaVM(env, &ctx->jvm);
        ctx->callbackTarget = (*env)->NewGlobalRef(env, callbackTarget);
        jclass targetCls = (*env)->GetObjectClass(env, callbackTarget);
        ctx->onResponseMid = (*env)->GetMethodID(env, targetCls, "onNativeResponse", "([B)V");
        ctx->onTitleMid = (*env)->GetMethodID(env, targetCls, "onNativeTitleChanged", "([B)V");
        (*env)->DeleteLocalRef(env, targetCls);

        ghostty_terminal_set(ctx->terminal, GHOSTTY_TERMINAL_OPT_USERDATA, ctx);
        ghostty_terminal_set(ctx->terminal, GHOSTTY_TERMINAL_OPT_WRITE_PTY, (const void*)onWritePty);
        ghostty_terminal_set(ctx->terminal, GHOSTTY_TERMINAL_OPT_TITLE_CHANGED, (const void*)onTitleChanged);
    }

    return (jlong)(intptr_t)ctx;
}

JNIEXPORT void JNICALL Java_com_winterm_core_ghostty_GhosttyNative_nativeDestroy(
    JNIEnv* env, jclass clazz, jlong handle
) {
    (void)clazz;
    GhosttyCtx* ctx = (GhosttyCtx*)(intptr_t)handle;
    if (!ctx) return;
    ghostty_render_state_row_cells_free(ctx->rowCells);
    ghostty_render_state_row_iterator_free(ctx->rowIter);
    ghostty_render_state_free(ctx->renderState);
    ghostty_terminal_free(ctx->terminal);
    if (ctx->callbackTarget) {
        (*env)->DeleteGlobalRef(env, ctx->callbackTarget);
    }
    free(ctx);
}

JNIEXPORT void JNICALL Java_com_winterm_core_ghostty_GhosttyNative_nativeSetDefaultColors(
    JNIEnv* env, jclass clazz, jlong handle, jint fgArgb, jint bgArgb
) {
    (void)env; (void)clazz;
    GhosttyCtx* ctx = (GhosttyCtx*)(intptr_t)handle;
    if (!ctx || !ctx->terminal) return;
    GhosttyColorRgb fg = { (uint8_t)((fgArgb >> 16) & 0xFF), (uint8_t)((fgArgb >> 8) & 0xFF), (uint8_t)(fgArgb & 0xFF) };
    GhosttyColorRgb bg = { (uint8_t)((bgArgb >> 16) & 0xFF), (uint8_t)((bgArgb >> 8) & 0xFF), (uint8_t)(bgArgb & 0xFF) };
    ghostty_terminal_set(ctx->terminal, GHOSTTY_TERMINAL_OPT_COLOR_FOREGROUND, &fg);
    ghostty_terminal_set(ctx->terminal, GHOSTTY_TERMINAL_OPT_COLOR_BACKGROUND, &bg);
}

JNIEXPORT void JNICALL Java_com_winterm_core_ghostty_GhosttyNative_nativeVtWriteDirect(
    JNIEnv* env, jclass clazz, jlong handle, jobject directBuf, jint offset, jint length
) {
    (void)clazz;
    GhosttyCtx* ctx = (GhosttyCtx*)(intptr_t)handle;
    if (!ctx || !ctx->terminal || !directBuf || length <= 0) return;
    const uint8_t* addr = (const uint8_t*)(*env)->GetDirectBufferAddress(env, directBuf);
    if (!addr) return;
    ghostty_terminal_vt_write(ctx->terminal, addr + offset, (size_t)length);
}

JNIEXPORT void JNICALL Java_com_winterm_core_ghostty_GhosttyNative_nativeVtWrite(
    JNIEnv* env, jclass clazz, jlong handle, jbyteArray data, jint offset, jint length
) {
    (void)clazz;
    GhosttyCtx* ctx = (GhosttyCtx*)(intptr_t)handle;
    if (!ctx || !ctx->terminal || !data || length <= 0) return;

    // 常见 <= 32KB 块直接走栈缓冲区零 malloc/free（兼容内部同步 JNI 回调）
    uint8_t stackBuf[32768];
    if (length <= (jint)sizeof(stackBuf)) {
        (*env)->GetByteArrayRegion(env, data, offset, length, (jbyte*)stackBuf);
        ghostty_terminal_vt_write(ctx->terminal, stackBuf, (size_t)length);
    } else {
        jbyte* elems = (*env)->GetByteArrayElements(env, data, NULL);
        if (!elems) return;
        ghostty_terminal_vt_write(ctx->terminal, (const uint8_t*)(elems + offset), (size_t)length);
        (*env)->ReleaseByteArrayElements(env, data, elems, JNI_ABORT);
    }
}

JNIEXPORT jboolean JNICALL Java_com_winterm_core_ghostty_GhosttyNative_nativeResize(
    JNIEnv* env, jclass clazz, jlong handle, jint cols, jint rows, jint cellW, jint cellH
) {
    (void)env; (void)clazz;
    GhosttyCtx* ctx = (GhosttyCtx*)(intptr_t)handle;
    if (!ctx || !ctx->terminal) return JNI_FALSE;
    GhosttyResult res = ghostty_terminal_resize(
        ctx->terminal, (uint16_t)cols, (uint16_t)rows, (uint32_t)cellW, (uint32_t)cellH
    );
    return (res == GHOSTTY_SUCCESS) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_winterm_core_ghostty_GhosttyNative_nativeQueryDecMode(
    JNIEnv* env, jclass clazz, jlong handle, jint modeNum
) {
    (void)env; (void)clazz;
    GhosttyCtx* ctx = (GhosttyCtx*)(intptr_t)handle;
    if (!ctx || !ctx->terminal) return JNI_FALSE;
    GhosttyTerminalModeConfig cfg;
    cfg.mode = ghostty_mode_new((uint16_t)modeNum, false);
    cfg.value = false;
    if (ghostty_terminal_get(ctx->terminal, GHOSTTY_TERMINAL_DATA_MODE, &cfg) != GHOSTTY_SUCCESS) {
        return JNI_FALSE;
    }
    return cfg.value ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_winterm_core_ghostty_GhosttyNative_nativeScrollDelta(
    JNIEnv* env, jclass clazz, jlong handle, jint deltaLines
) {
    (void)env; (void)clazz;
    GhosttyCtx* ctx = (GhosttyCtx*)(intptr_t)handle;
    if (!ctx || !ctx->terminal) return;
    GhosttyTerminalScrollViewport behavior;
    memset(&behavior, 0, sizeof(behavior));
    behavior.tag = GHOSTTY_TERMINAL_SCROLL_VIEWPORT_DELTA;
    behavior.value.delta = -(intptr_t)deltaLines;
    ghostty_terminal_scroll_viewport(ctx->terminal, behavior);
}

JNIEXPORT void JNICALL Java_com_winterm_core_ghostty_GhosttyNative_nativeScrollToRow(
    JNIEnv* env, jclass clazz, jlong handle, jlong rowOffset
) {
    (void)env; (void)clazz;
    GhosttyCtx* ctx = (GhosttyCtx*)(intptr_t)handle;
    if (!ctx || !ctx->terminal) return;
    GhosttyTerminalScrollViewport behavior;
    memset(&behavior, 0, sizeof(behavior));
    behavior.tag = GHOSTTY_TERMINAL_SCROLL_VIEWPORT_ROW;
    behavior.value.row = (size_t)(rowOffset < 0 ? 0 : rowOffset);
    ghostty_terminal_scroll_viewport(ctx->terminal, behavior);
}

JNIEXPORT void JNICALL Java_com_winterm_core_ghostty_GhosttyNative_nativeScrollToBottom(
    JNIEnv* env, jclass clazz, jlong handle
) {
    (void)env; (void)clazz;
    GhosttyCtx* ctx = (GhosttyCtx*)(intptr_t)handle;
    if (!ctx || !ctx->terminal) return;
    GhosttyTerminalScrollViewport behavior;
    memset(&behavior, 0, sizeof(behavior));
    behavior.tag = GHOSTTY_TERMINAL_SCROLL_VIEWPORT_BOTTOM;
    ghostty_terminal_scroll_viewport(ctx->terminal, behavior);
}

JNIEXPORT void JNICALL Java_com_winterm_core_ghostty_GhosttyNative_nativeGetScrollbar(
    JNIEnv* env, jclass clazz, jlong handle, jlongArray out3
) {
    (void)clazz;
    GhosttyCtx* ctx = (GhosttyCtx*)(intptr_t)handle;
    if (!ctx || !ctx->terminal) return;
    GhosttyTerminalScrollbar sb = {0};
    ghostty_terminal_get(ctx->terminal, GHOSTTY_TERMINAL_DATA_SCROLLBAR, &sb);
    jlong vals[3] = { (jlong)sb.total, (jlong)sb.offset, (jlong)sb.len };
    (*env)->SetLongArrayRegion(env, out3, 0, 3, vals);
}

/* Phase 1 of lock-minimized render update: runs under terminalLock */
JNIEXPORT void JNICALL Java_com_winterm_core_ghostty_GhosttyNative_nativeBeginUpdate(
    JNIEnv* env, jclass clazz, jlong handle, jlongArray outMeta4
) {
    (void)clazz;
    GhosttyCtx* ctx = (GhosttyCtx*)(intptr_t)handle;
    if (!ctx || !ctx->terminal || !ctx->renderState) return;

    ghostty_render_state_begin_update(ctx->renderState, ctx->terminal);

    GhosttyTerminalScreen screen = GHOSTTY_TERMINAL_SCREEN_PRIMARY;
    ghostty_terminal_get(ctx->terminal, GHOSTTY_TERMINAL_DATA_ACTIVE_SCREEN, &screen);

    GhosttyTerminalScrollbar sb = {0};
    ghostty_terminal_get(ctx->terminal, GHOSTTY_TERMINAL_DATA_SCROLLBAR, &sb);

    jlong meta[4] = {
        (screen == GHOSTTY_TERMINAL_SCREEN_ALTERNATE) ? 1L : 0L,
        (jlong)sb.total,
        (jlong)sb.offset,
        (jlong)sb.len
    };
    (*env)->SetLongArrayRegion(env, outMeta4, 0, 4, meta);
}

/* Phase 2: runs WITHOUT terminalLock, exports ALL dirty rows in ONE single zero-malloc JNI call via DirectByteBuffers! */
JNIEXPORT jint JNICALL Java_com_winterm_core_ghostty_GhosttyNative_nativeEndUpdateAndReadDirtyDirect(
    JNIEnv* env, jclass clazz,
    jlong handle,
    jintArray jCursorMeta6,
    jint expectedCols,
    jint expectedRows,
    jobject jDirtyRowsBuf,
    jobject jWrappedRowsBuf,
    jobject jCodePointsBuf,
    jobject jFgBuf,
    jobject jBgBuf,
    jobject jAttrsBuf,
    jobjectArray jGraphemes
) {
    (void)clazz;
    GhosttyCtx* ctx = (GhosttyCtx*)(intptr_t)handle;
    if (!ctx || !ctx->renderState) return GHOSTTY_RENDER_STATE_DIRTY_FALSE;

    ghostty_render_state_end_update(ctx->renderState);

    uint16_t rsCols = 0, rsRows = 0;
    GhosttyRenderStateDirty dirty = GHOSTTY_RENDER_STATE_DIRTY_FALSE;
    ghostty_render_state_get(ctx->renderState, GHOSTTY_RENDER_STATE_DATA_COLS, &rsCols);
    ghostty_render_state_get(ctx->renderState, GHOSTTY_RENDER_STATE_DATA_ROWS, &rsRows);
    ghostty_render_state_get(ctx->renderState, GHOSTTY_RENDER_STATE_DATA_DIRTY, &dirty);

    GhosttyRenderStateCursor cursor = GHOSTTY_INIT_SIZED(GhosttyRenderStateCursor);
    ghostty_render_state_get(ctx->renderState, GHOSTTY_RENDER_STATE_DATA_CURSOR, &cursor);

    jint meta[6] = {
        (jint)rsCols,
        (jint)rsRows,
        cursor.viewport_has_value ? (jint)cursor.viewport_x : 0,
        cursor.viewport_has_value ? (jint)cursor.viewport_y : 0,
        (cursor.visible && cursor.viewport_has_value) ? 1 : 0,
        (jint)cursor.visual_style
    };
    (*env)->SetIntArrayRegion(env, jCursorMeta6, 0, 6, meta);

    if ((jint)rsCols != expectedCols || (jint)rsRows != expectedRows) {
        return -1;
    }
    if (dirty == GHOSTTY_RENDER_STATE_DIRTY_FALSE) {
        return (jint)dirty;
    }

    uint8_t* dirtyFlags = (uint8_t*)(*env)->GetDirectBufferAddress(env, jDirtyRowsBuf);
    uint8_t* wrappedFlags = (uint8_t*)(*env)->GetDirectBufferAddress(env, jWrappedRowsBuf);
    int32_t* codePoints = (int32_t*)(*env)->GetDirectBufferAddress(env, jCodePointsBuf);
    int32_t* fgArr = (int32_t*)(*env)->GetDirectBufferAddress(env, jFgBuf);
    int32_t* bgArr = (int32_t*)(*env)->GetDirectBufferAddress(env, jBgBuf);
    int16_t* attrArr = (int16_t*)(*env)->GetDirectBufferAddress(env, jAttrsBuf);
    if (!dirtyFlags || !wrappedFlags || !codePoints || !fgArr || !bgArr || !attrArr) {
        return GHOSTTY_RENDER_STATE_DIRTY_FALSE;
    }

    bool fullRedraw = (dirty == GHOSTTY_RENDER_STATE_DIRTY_FULL);

    if (ghostty_render_state_get(ctx->renderState, GHOSTTY_RENDER_STATE_DATA_ROW_ITERATOR, &ctx->rowIter) == GHOSTTY_SUCCESS) {
        int r = 0;
        while (ghostty_render_state_row_iterator_next(ctx->rowIter) && r < (int)rsRows) {
            bool rowDirty = fullRedraw;
            if (!rowDirty) {
                ghostty_render_state_row_get(ctx->rowIter, GHOSTTY_RENDER_STATE_ROW_DATA_DIRTY, &rowDirty);
            }
            dirtyFlags[r] = rowDirty ? 1 : 0;
            if (!rowDirty) {
                r++;
                continue;
            }

            GhosttyRow rawRow = 0;
            ghostty_render_state_row_get(ctx->rowIter, GHOSTTY_RENDER_STATE_ROW_DATA_RAW, &rawRow);
            bool isWrapped = false;
            ghostty_row_get(rawRow, GHOSTTY_ROW_DATA_WRAP_CONTINUATION, &isWrapped);
            wrappedFlags[r] = isWrapped ? 1 : 0;

            int base = r * (int)rsCols;
            if (ghostty_render_state_row_get(ctx->rowIter, GHOSTTY_RENDER_STATE_ROW_DATA_CELLS, &ctx->rowCells) == GHOSTTY_SUCCESS) {
                int c = 0;
                while (ghostty_render_state_row_cells_next(ctx->rowCells) && c < (int)rsCols) {
                    int idx = base + c;
                    GhosttyCell rawCell = 0;
                    ghostty_render_state_row_cells_get(ctx->rowCells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_RAW, &rawCell);

                    uint32_t cp = 0;
                    ghostty_cell_get(rawCell, GHOSTTY_CELL_DATA_CODEPOINT, &cp);
                    codePoints[idx] = (cp == 0) ? 0x20 : (int32_t)cp;

                    GhosttyCellWide wide = GHOSTTY_CELL_WIDE_NARROW;
                    ghostty_cell_get(rawCell, GHOSTTY_CELL_DATA_WIDE, &wide);
                    int cellAttr = 0;
                    if (wide == GHOSTTY_CELL_WIDE_WIDE) cellAttr |= WINTERM_ATTR_WIDE_LEAD;
                    else if (wide == GHOSTTY_CELL_WIDE_SPACER_TAIL) cellAttr |= WINTERM_ATTR_WIDE_CONT;

                    uint32_t gLen = 0;
                    ghostty_render_state_row_cells_get(ctx->rowCells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_GRAPHEMES_LEN, &gLen);
                    if (gLen > 1) {
                        uint8_t utf8Buf[256];
                        GhosttyBuffer gBuf = { utf8Buf, sizeof(utf8Buf), 0 };
                        if (ghostty_render_state_row_cells_get(ctx->rowCells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_GRAPHEMES_UTF8, &gBuf) == GHOSTTY_SUCCESS && gBuf.len > 0) {
                            utf8Buf[gBuf.len < sizeof(utf8Buf) ? gBuf.len : sizeof(utf8Buf) - 1] = 0;
                            jstring jg = (*env)->NewStringUTF(env, (const char*)utf8Buf);
                            if (jg) {
                                (*env)->SetObjectArrayElement(env, jGraphemes, idx, jg);
                                (*env)->DeleteLocalRef(env, jg);
                                cellAttr |= WINTERM_ATTR_HAS_GRAPHEME;
                            }
                        }
                    }

                    int32_t fgPacked = 0;
                    int32_t bgPacked = 0;
                    bool hasStyling = false;
                    ghostty_render_state_row_cells_get(ctx->rowCells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_HAS_STYLING, &hasStyling);
                    if (hasStyling) {
                        GhosttyStyle style;
                        if (ghostty_render_state_row_cells_get(ctx->rowCells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_STYLE, &style) == GHOSTTY_SUCCESS) {
                            fgPacked = packStyleColor(style.fg_color);
                            bgPacked = packStyleColor(style.bg_color);
                            if (style.flags & GHOSTTY_STYLE_FLAG_BOLD) cellAttr |= WINTERM_ATTR_BOLD;
                            if (style.flags & GHOSTTY_STYLE_FLAG_ITALIC) cellAttr |= WINTERM_ATTR_ITALIC;
                            if (style.flags & GHOSTTY_STYLE_FLAG_FAINT) cellAttr |= WINTERM_ATTR_DIM;
                            if (style.flags & GHOSTTY_STYLE_FLAG_INVERSE) cellAttr |= WINTERM_ATTR_INVERSE;
                            if (style.flags & GHOSTTY_STYLE_FLAG_INVISIBLE) cellAttr |= WINTERM_ATTR_HIDDEN;
                            if (style.flags & GHOSTTY_STYLE_FLAG_STRIKETHROUGH) cellAttr |= WINTERM_ATTR_STRIKETHROUGH;
                            int ul = GHOSTTY_STYLE_UNDERLINE(style);
                            if (ul == GHOSTTY_SGR_UNDERLINE_CURLY) cellAttr |= WINTERM_ATTR_CURLY_UL;
                            else if (ul != GHOSTTY_SGR_UNDERLINE_NONE) cellAttr |= WINTERM_ATTR_UNDERLINE;
                        }
                    }

                    if (bgPacked == 0) {
                        GhosttyCellContentTag ctag = GHOSTTY_CELL_CONTENT_CODEPOINT;
                        ghostty_cell_get(rawCell, GHOSTTY_CELL_DATA_CONTENT_TAG, &ctag);
                        if (ctag == GHOSTTY_CELL_CONTENT_BG_COLOR_PALETTE || ctag == GHOSTTY_CELL_CONTENT_BG_COLOR_RGB) {
                            GhosttyColorRgb bgRgb = {0};
                            if (ghostty_render_state_row_cells_get(ctx->rowCells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_BG_COLOR, &bgRgb) == GHOSTTY_SUCCESS) {
                                bgPacked = (2 << 24) | (((int32_t)bgRgb.r & 0xFF) << 16) | (((int32_t)bgRgb.g & 0xFF) << 8) | ((int32_t)bgRgb.b & 0xFF);
                            }
                        }
                    }

                    fgArr[idx] = fgPacked;
                    bgArr[idx] = bgPacked;
                    attrArr[idx] = (int16_t)cellAttr;
                    c++;
                }
                while (c < (int)rsCols) {
                    int idx = base + c;
                    codePoints[idx] = 0x20;
                    fgArr[idx] = 0;
                    bgArr[idx] = 0;
                    attrArr[idx] = 0;
                    c++;
                }
            } else {
                for (int c = 0; c < (int)rsCols; c++) {
                    int idx = base + c;
                    codePoints[idx] = 0x20;
                    fgArr[idx] = 0;
                    bgArr[idx] = 0;
                    attrArr[idx] = 0;
                }
            }
            r++;
        }
        while (r < (int)rsRows) {
            dirtyFlags[r] = 1;
            wrappedFlags[r] = 0;
            int base = r * (int)rsCols;
            for (int c = 0; c < (int)rsCols; c++) {
                int idx = base + c;
                codePoints[idx] = 0x20;
                fgArr[idx] = 0;
                bgArr[idx] = 0;
                attrArr[idx] = 0;
            }
            r++;
        }
    }

    ghostty_render_state_clean(ctx->renderState);
    return (jint)dirty;
}
