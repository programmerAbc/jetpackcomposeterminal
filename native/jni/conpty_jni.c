#define UNICODE
#define _UNICODE
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <jni.h>
#include <stdlib.h>
#include <stdint.h>

typedef HRESULT (WINAPI *PFN_CreatePseudoConsole)(COORD, HANDLE, HANDLE, DWORD, HPCON*);
typedef HRESULT (WINAPI *PFN_ResizePseudoConsole)(HPCON, COORD);
typedef VOID    (WINAPI *PFN_ClosePseudoConsole)(HPCON);

static INIT_ONCE g_conptyInitOnce = INIT_ONCE_STATIC_INIT;
static PFN_CreatePseudoConsole g_pfnCreatePseudoConsole = NULL;
static PFN_ResizePseudoConsole g_pfnResizePseudoConsole = NULL;
static PFN_ClosePseudoConsole  g_pfnClosePseudoConsole  = NULL;

static BOOL CALLBACK initConPtyApis(PINIT_ONCE initOnce, PVOID param, PVOID* ctx) {
    (void)initOnce; (void)param; (void)ctx;
    /* 优先使用 NativeLoader 预加载的微软官方 conpty.dll（自带新版 OpenConsole.exe 直通引擎） */
    HMODULE hConPty = GetModuleHandleW(L"conpty.dll");
    if (hConPty) {
        PFN_CreatePseudoConsole pCreate = (PFN_CreatePseudoConsole)GetProcAddress(hConPty, "ConptyCreatePseudoConsole");
        PFN_ResizePseudoConsole pResize = (PFN_ResizePseudoConsole)GetProcAddress(hConPty, "ConptyResizePseudoConsole");
        PFN_ClosePseudoConsole  pClose  = (PFN_ClosePseudoConsole)GetProcAddress(hConPty, "ConptyClosePseudoConsole");
        if (!pCreate) pCreate = (PFN_CreatePseudoConsole)GetProcAddress(hConPty, "CreatePseudoConsole");
        if (!pResize) pResize = (PFN_ResizePseudoConsole)GetProcAddress(hConPty, "ResizePseudoConsole");
        if (!pClose)  pClose  = (PFN_ClosePseudoConsole)GetProcAddress(hConPty, "ClosePseudoConsole");
        if (pCreate && pResize && pClose) {
            g_pfnCreatePseudoConsole = pCreate;
            g_pfnResizePseudoConsole = pResize;
            g_pfnClosePseudoConsole  = pClose;
            return TRUE;
        }
    }
    /* 回退到系统 kernel32 */
    g_pfnCreatePseudoConsole = CreatePseudoConsole;
    g_pfnResizePseudoConsole = ResizePseudoConsole;
    g_pfnClosePseudoConsole  = ClosePseudoConsole;
    return TRUE;
}

static void ensureConPtyApis(void) {
    InitOnceExecuteOnce(&g_conptyInitOnce, initConPtyApis, NULL, NULL);
}

typedef struct {
    HPCON hPC;
    HANDLE hPipeInWrite;
    HANDLE hPipeOutRead;
    HANDLE hProcess;
    HANDLE hThread;
    HANDLE hJob;
    LPPROC_THREAD_ATTRIBUTE_LIST attrList;
    volatile LONG ptyClosed;
} ConPtyCtx;

static void throwIOException(JNIEnv* env, const char* msg) {
    jclass cls = (*env)->FindClass(env, "java/io/IOException");
    if (cls) {
        (*env)->ThrowNew(env, cls, msg);
    }
}

static void closeHandleSafe(HANDLE* h) {
    if (h && *h && *h != INVALID_HANDLE_VALUE) {
        CloseHandle(*h);
        *h = NULL;
    }
}

static wchar_t* jstringToWchar(JNIEnv* env, jstring jstr) {
    if (!jstr) return NULL;
    jsize len = (*env)->GetStringLength(env, jstr);
    const jchar* chars = (*env)->GetStringChars(env, jstr, NULL);
    if (!chars) return NULL;
    wchar_t* out = (wchar_t*)malloc((size_t)(len + 1) * sizeof(wchar_t));
    if (out) {
        memcpy(out, chars, (size_t)len * sizeof(wchar_t));
        out[len] = L'\0';
    }
    (*env)->ReleaseStringChars(env, jstr, chars);
    return out;
}

JNIEXPORT jlong JNICALL Java_com_winterm_pty_ConPtyNative_nativeStart(
    JNIEnv* env, jclass clazz,
    jstring jCmdLine, jstring jWorkDir, jint cols, jint rows
) {
    (void)clazz;
    HANDLE hPipeInRead = NULL, hPipeInWrite = NULL;
    HANDLE hPipeOutRead = NULL, hPipeOutWrite = NULL;

    if (!CreatePipe(&hPipeInRead, &hPipeInWrite, NULL, 64 * 1024)) {
        throwIOException(env, "CreatePipe (stdin) failed");
        return 0;
    }
    if (!CreatePipe(&hPipeOutRead, &hPipeOutWrite, NULL, 256 * 1024)) {
        closeHandleSafe(&hPipeInRead);
        closeHandleSafe(&hPipeInWrite);
        throwIOException(env, "CreatePipe (stdout) failed");
        return 0;
    }

    ConPtyCtx* ctx = (ConPtyCtx*)calloc(1, sizeof(ConPtyCtx));
    if (!ctx) {
        closeHandleSafe(&hPipeInRead);
        closeHandleSafe(&hPipeInWrite);
        closeHandleSafe(&hPipeOutRead);
        closeHandleSafe(&hPipeOutWrite);
        throwIOException(env, "Out of memory allocating ConPtyCtx");
        return 0;
    }

    COORD size;
    size.X = (SHORT)(cols < 1 ? 1 : (cols > 32767 ? 32767 : cols));
    size.Y = (SHORT)(rows < 1 ? 1 : (rows > 32767 ? 32767 : rows));

    ensureConPtyApis();
    HRESULT hr = g_pfnCreatePseudoConsole(size, hPipeInRead, hPipeOutWrite, 0, &ctx->hPC);
    if (FAILED(hr)) {
        closeHandleSafe(&hPipeInRead);
        closeHandleSafe(&hPipeInWrite);
        closeHandleSafe(&hPipeOutRead);
        closeHandleSafe(&hPipeOutWrite);
        free(ctx);
        throwIOException(env, "CreatePseudoConsole failed");
        return 0;
    }

    ctx->hPipeInWrite = hPipeInWrite;
    ctx->hPipeOutRead = hPipeOutRead;

    SIZE_T attrSize = 0;
    InitializeProcThreadAttributeList(NULL, 1, 0, &attrSize);
    ctx->attrList = (LPPROC_THREAD_ATTRIBUTE_LIST)malloc(attrSize);
    if (!ctx->attrList || !InitializeProcThreadAttributeList(ctx->attrList, 1, 0, &attrSize)) {
        closeHandleSafe(&hPipeInRead);
        closeHandleSafe(&hPipeOutWrite);
        g_pfnClosePseudoConsole(ctx->hPC);
        closeHandleSafe(&ctx->hPipeInWrite);
        closeHandleSafe(&ctx->hPipeOutRead);
        free(ctx->attrList);
        free(ctx);
        throwIOException(env, "InitializeProcThreadAttributeList failed");
        return 0;
    }

    if (!UpdateProcThreadAttribute(
            ctx->attrList, 0, PROC_THREAD_ATTRIBUTE_PSEUDOCONSOLE,
            ctx->hPC, sizeof(HPCON), NULL, NULL)) {
        DeleteProcThreadAttributeList(ctx->attrList);
        free(ctx->attrList);
        closeHandleSafe(&hPipeInRead);
        closeHandleSafe(&hPipeOutWrite);
        g_pfnClosePseudoConsole(ctx->hPC);
        closeHandleSafe(&ctx->hPipeInWrite);
        closeHandleSafe(&ctx->hPipeOutRead);
        free(ctx);
        throwIOException(env, "UpdateProcThreadAttribute(PSEUDOCONSOLE) failed");
        return 0;
    }

    // Create Job Object so child process tree is killed on handle close / JVM crash
    HANDLE hJob = CreateJobObjectW(NULL, NULL);
    if (hJob) {
        JOBOBJECT_EXTENDED_LIMIT_INFORMATION jeli;
        ZeroMemory(&jeli, sizeof(jeli));
        jeli.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
        if (SetInformationJobObject(hJob, JobObjectExtendedLimitInformation, &jeli, sizeof(jeli))) {
            ctx->hJob = hJob;
        } else {
            CloseHandle(hJob);
        }
    }

    STARTUPINFOEXW siEx;
    ZeroMemory(&siEx, sizeof(siEx));
    siEx.StartupInfo.cb = sizeof(STARTUPINFOEXW);
    siEx.StartupInfo.dwFlags = STARTF_USESTDHANDLES;
    siEx.lpAttributeList = ctx->attrList;

    wchar_t* cmdBuf = jstringToWchar(env, jCmdLine);
    wchar_t* workDir = jstringToWchar(env, jWorkDir);
    PROCESS_INFORMATION pi;
    ZeroMemory(&pi, sizeof(pi));

    BOOL ok = CreateProcessW(
        NULL, cmdBuf, NULL, NULL, FALSE,
        EXTENDED_STARTUPINFO_PRESENT,
        NULL, workDir, &siEx.StartupInfo, &pi
    );

    free(cmdBuf);
    free(workDir);
    closeHandleSafe(&hPipeInRead);
    closeHandleSafe(&hPipeOutWrite);

    if (!ok) {
        DeleteProcThreadAttributeList(ctx->attrList);
        free(ctx->attrList);
        g_pfnClosePseudoConsole(ctx->hPC);
        closeHandleSafe(&ctx->hPipeInWrite);
        closeHandleSafe(&ctx->hPipeOutRead);
        closeHandleSafe(&ctx->hJob);
        free(ctx);
        throwIOException(env, "CreateProcessW failed");
        return 0;
    }

    ctx->hProcess = pi.hProcess;
    ctx->hThread = pi.hThread;
    if (ctx->hJob) {
        AssignProcessToJobObject(ctx->hJob, ctx->hProcess);
    }

    return (jlong)(intptr_t)ctx;
}

JNIEXPORT jint JNICALL Java_com_winterm_pty_ConPtyNative_nativeReadDirect(
    JNIEnv* env, jclass clazz, jlong handle, jobject directBuf, jint maxLen
) {
    (void)clazz;
    ConPtyCtx* ctx = (ConPtyCtx*)(intptr_t)handle;
    if (!ctx || !ctx->hPipeOutRead || !directBuf || maxLen <= 0) return -1;
    void* addr = (*env)->GetDirectBufferAddress(env, directBuf);
    if (!addr) return -1;

    DWORD bytesRead = 0;
    BOOL ok = ReadFile(ctx->hPipeOutRead, addr, (DWORD)maxLen, &bytesRead, NULL);
    if (!ok || bytesRead == 0) return -1;
    return (jint)bytesRead;
}

JNIEXPORT jint JNICALL Java_com_winterm_pty_ConPtyNative_nativeRead(
    JNIEnv* env, jclass clazz, jlong handle, jbyteArray buffer, jint maxLen
) {
    (void)clazz;
    ConPtyCtx* ctx = (ConPtyCtx*)(intptr_t)handle;
    if (!ctx || !ctx->hPipeOutRead || maxLen <= 0) return -1;

    jbyte stackBuf[16384];
    jbyte* buf = (maxLen <= (jint)sizeof(stackBuf)) ? stackBuf : (jbyte*)malloc((size_t)maxLen);
    if (!buf) return -1;

    DWORD bytesRead = 0;
    BOOL ok = ReadFile(ctx->hPipeOutRead, buf, (DWORD)maxLen, &bytesRead, NULL);
    if (!ok || bytesRead == 0) {
        if (buf != stackBuf) free(buf);
        return -1;
    }

    (*env)->SetByteArrayRegion(env, buffer, 0, (jsize)bytesRead, buf);
    if (buf != stackBuf) free(buf);
    return (jint)bytesRead;
}

JNIEXPORT jint JNICALL Java_com_winterm_pty_ConPtyNative_nativeWrite(
    JNIEnv* env, jclass clazz, jlong handle, jbyteArray data, jint offset, jint length
) {
    (void)clazz;
    ConPtyCtx* ctx = (ConPtyCtx*)(intptr_t)handle;
    if (!ctx || !ctx->hPipeInWrite || length <= 0) return 0;

    jbyte stackBuf[4096];
    jbyte* tmp = (length <= (jint)sizeof(stackBuf)) ? stackBuf : (jbyte*)malloc((size_t)length);
    if (!tmp) return 0;
    (*env)->GetByteArrayRegion(env, data, offset, length, tmp);

    DWORD total = 0;
    while ((jint)total < length) {
        DWORD written = 0;
        if (!WriteFile(ctx->hPipeInWrite, tmp + total, (DWORD)(length - (jint)total), &written, NULL) || written == 0) {
            break;
        }
        total += written;
    }
    if (tmp != stackBuf) free(tmp);
    return (jint)total;
}

JNIEXPORT void JNICALL Java_com_winterm_pty_ConPtyNative_nativeResize(
    JNIEnv* env, jclass clazz, jlong handle, jint cols, jint rows
) {
    (void)env; (void)clazz;
    ConPtyCtx* ctx = (ConPtyCtx*)(intptr_t)handle;
    if (!ctx || !ctx->hPC || ctx->ptyClosed) return;
    COORD size;
    size.X = (SHORT)(cols < 1 ? 1 : (cols > 32767 ? 32767 : cols));
    size.Y = (SHORT)(rows < 1 ? 1 : (rows > 32767 ? 32767 : rows));
    g_pfnResizePseudoConsole(ctx->hPC, size);
}

JNIEXPORT jint JNICALL Java_com_winterm_pty_ConPtyNative_nativeWaitForExit(
    JNIEnv* env, jclass clazz, jlong handle
) {
    (void)env; (void)clazz;
    ConPtyCtx* ctx = (ConPtyCtx*)(intptr_t)handle;
    if (!ctx || !ctx->hProcess) return -1;
    WaitForSingleObject(ctx->hProcess, INFINITE);
    DWORD exitCode = 0;
    GetExitCodeProcess(ctx->hProcess, &exitCode);
    return (jint)exitCode;
}

JNIEXPORT jboolean JNICALL Java_com_winterm_pty_ConPtyNative_nativeIsAlive(
    JNIEnv* env, jclass clazz, jlong handle
) {
    (void)env; (void)clazz;
    ConPtyCtx* ctx = (ConPtyCtx*)(intptr_t)handle;
    if (!ctx || !ctx->hProcess) return JNI_FALSE;
    DWORD exitCode = 0;
    return (GetExitCodeProcess(ctx->hProcess, &exitCode) && exitCode == STILL_ACTIVE) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_winterm_pty_ConPtyNative_nativeClosePseudoConsole(
    JNIEnv* env, jclass clazz, jlong handle
) {
    (void)env; (void)clazz;
    ConPtyCtx* ctx = (ConPtyCtx*)(intptr_t)handle;
    if (!ctx) return;
    if (InterlockedCompareExchange(&ctx->ptyClosed, 1, 0) != 0) return;
    closeHandleSafe(&ctx->hPipeInWrite);
    if (ctx->hPC) {
        g_pfnClosePseudoConsole(ctx->hPC);
        ctx->hPC = NULL;
    }
}

JNIEXPORT void JNICALL Java_com_winterm_pty_ConPtyNative_nativeFree(
    JNIEnv* env, jclass clazz, jlong handle
) {
    (void)env; (void)clazz;
    ConPtyCtx* ctx = (ConPtyCtx*)(intptr_t)handle;
    if (!ctx) return;
    closeHandleSafe(&ctx->hPipeInWrite);
    if (ctx->hPC) {
        g_pfnClosePseudoConsole(ctx->hPC);
        ctx->hPC = NULL;
    }
    closeHandleSafe(&ctx->hPipeOutRead);
    closeHandleSafe(&ctx->hJob);
    if (ctx->hProcess) {
        DWORD code = 0;
        if (GetExitCodeProcess(ctx->hProcess, &code) && code == STILL_ACTIVE) {
            TerminateProcess(ctx->hProcess, 1);
        }
        closeHandleSafe(&ctx->hProcess);
    }
    closeHandleSafe(&ctx->hThread);
    if (ctx->attrList) {
        DeleteProcThreadAttributeList(ctx->attrList);
        free(ctx->attrList);
        ctx->attrList = NULL;
    }
    free(ctx);
}
