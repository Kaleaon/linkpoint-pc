/* linkpoint-xinput — the JNI bridge for the U-55 XInput gamepad adapter.
 *
 * The Kotlin side (app/linkpoint/pc/GameControl.kt, XInputGamepadPoller)
 * declares two native methods; this file implements them against the
 * system XInput DLL. It is built ON WINDOWS ONLY (MSVC):
 *
 *   cl.exe /LD /I "%JAVA_HOME%\include" /I "%JAVA_HOME%\include\win32"
 *       xinput-bridge.c /Fe:linkpoint-xinput.dll
 *
 * and the resulting linkpoint-xinput.dll sits next to the bridge app
 * (java.library.path / the app folder). No link-time dependency on
 * xinput.lib: the DLL is loaded at runtime (xinput1_4.dll, then
 * xinput1_3.dll, then xinput9_1_0.dll) so a machine without XInput
 * still runs the app — the Kotlin poller reports unavailable and the
 * adapter idles. UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 *
 * JNI surface (must match the Kotlin declarations exactly):
 * - pollStateNative(out, lastPacket): int status code:
 *     0 = no controller connected on port 0 (or XInput unavailable)
 *     1 = dwPacketNumber unchanged (lastPacket >= 0 && dwPacketNumber == lastPacket)
 *     2 = updated; out[0..7] populated with { lx, ly, rx, ry, lt, rt, buttons, packet }
 * - setVibrationNative(left, right): boolean, false when no controller.
 *
 * Only controller 0 (the first XInput device) is polled — the viewer
 * tracks one active controller; multi-controller selection is a WinUI
 * follow-up (winui/mirror56-windows-followup.md §4).
 */

#include <windows.h>
#include <jni.h>
#include <stdint.h>
#include <string.h>

#ifndef LOAD_LIBRARY_SEARCH_SYSTEM32
#define LOAD_LIBRARY_SEARCH_SYSTEM32 0x00000800
#endif

typedef DWORD (WINAPI *XInputGetState_t)(DWORD, void *);
typedef DWORD (WINAPI *XInputSetState_t)(DWORD, void *);

/* XINPUT_GAMEPAD / XINPUT_STATE / XINPUT_VIBRATION, verbatim layout
 * (XInput.h) — declared here so no SDK header beyond windows.h is
 * needed. */
typedef struct {
    WORD  wButtons;
    BYTE  bLeftTrigger;
    BYTE  bRightTrigger;
    SHORT sThumbLX;
    SHORT sThumbLY;
    SHORT sThumbRX;
    SHORT sThumbRY;
} XINPUT_GAMEPAD_LL;

typedef struct {
    DWORD dwPacketNumber;
    XINPUT_GAMEPAD_LL Gamepad;
} XINPUT_STATE_LL;

typedef struct {
    WORD wLeftMotorSpeed;
    WORD wRightMotorSpeed;
} XINPUT_VIBRATION_LL;

static HMODULE g_xinput = NULL;
static XInputGetState_t g_getState = NULL;
static XInputSetState_t g_setState = NULL;

/* Loads an XInput DLL exclusively from System32 to prevent DLL search-order
 * hijacking from the application or working directory. */
static HMODULE load_system_xinput(const char *name) {
    HMODULE mod = LoadLibraryExA(name, NULL, LOAD_LIBRARY_SEARCH_SYSTEM32);
    if (mod != NULL) {
        return mod;
    }
    if (GetLastError() != ERROR_INVALID_PARAMETER) {
        return NULL;
    }
    /* Fallback for unpatched legacy Windows hosts without KB2533623 where
     * LOAD_LIBRARY_SEARCH_SYSTEM32 is rejected with ERROR_INVALID_PARAMETER. */
    char fullPath[MAX_PATH];
    UINT sysLen = GetSystemDirectoryA(fullPath, (UINT)sizeof(fullPath));
    if (sysLen == 0 || sysLen >= (UINT)sizeof(fullPath)) {
        return NULL;
    }
    size_t nameLen = strlen(name);
    int needsSep = (fullPath[sysLen - 1] != '\\' && fullPath[sysLen - 1] != '/');
    size_t totalLen = (size_t)sysLen + (size_t)needsSep + nameLen;
    if (totalLen >= sizeof(fullPath)) {
        return NULL;
    }
    if (needsSep) {
        fullPath[sysLen++] = '\\';
    }
    memcpy(fullPath + sysLen, name, nameLen + 1);
    return LoadLibraryExA(fullPath, NULL, LOAD_WITH_ALTERED_SEARCH_PATH);
}

/* Loads the newest XInput DLL present from System32; once per process. */
static int ensure_xinput(void) {
    static int tried = 0;
    if (tried) return g_getState != NULL;
    tried = 1;
    static const char *names[] = {
        "xinput1_4.dll", "xinput1_3.dll", "xinput9_1_0.dll", NULL
    };
    for (int i = 0; names[i] != NULL; i++) {
        g_xinput = load_system_xinput(names[i]);
        if (g_xinput == NULL) continue;
        g_getState = (XInputGetState_t)(void *)GetProcAddress(g_xinput, "XInputGetState");
        g_setState = (XInputSetState_t)(void *)GetProcAddress(g_xinput, "XInputSetState");
        if (g_getState != NULL && g_setState != NULL) return 1;
        FreeLibrary(g_xinput);
        g_xinput = NULL;
        g_getState = NULL;
        g_setState = NULL;
    }
    return 0;
}

/*
 * Class:     app_linkpoint_pc_XInputGamepadPoller
 * Method:    pollStateNative
 * Signature: ([IJ)I
 */
JNIEXPORT jint JNICALL
Java_app_linkpoint_pc_XInputGamepadPoller_pollStateNative(
    JNIEnv *env, jobject thiz, jintArray out, jlong lastPacket
) {
    (void)thiz;
    XINPUT_STATE_LL st;
    if (out == NULL || (*env)->GetArrayLength(env, out) < 8) return 0;
    if (!ensure_xinput()) return 0;
    if (g_getState(0, &st) != ERROR_SUCCESS) return 0;
    if (lastPacket >= 0 && (jlong)(uint64_t)st.dwPacketNumber == lastPacket) {
        return 1;
    }
    jint buf[8];
    buf[0] = st.Gamepad.sThumbLX;
    buf[1] = st.Gamepad.sThumbLY;
    buf[2] = st.Gamepad.sThumbRX;
    buf[3] = st.Gamepad.sThumbRY;
    buf[4] = st.Gamepad.bLeftTrigger;
    buf[5] = st.Gamepad.bRightTrigger;
    buf[6] = st.Gamepad.wButtons;
    buf[7] = (jint)st.dwPacketNumber;
    (*env)->SetIntArrayRegion(env, out, 0, 8, buf);
    return 2;
}

/*
 * Class:     app_linkpoint_pc_XInputGamepadPoller
 * Method:    setVibrationNative
 * Signature: (II)Z
 */
JNIEXPORT jboolean JNICALL
Java_app_linkpoint_pc_XInputGamepadPoller_setVibrationNative(JNIEnv *env, jobject thiz, jint left, jint right) {
    (void)env;
    (void)thiz;
    XINPUT_VIBRATION_LL vib;
    if (!ensure_xinput()) return JNI_FALSE;
    vib.wLeftMotorSpeed = (WORD)(left & 0xFFFF);
    vib.wRightMotorSpeed = (WORD)(right & 0xFFFF);
    return g_setState(0, &vib) == ERROR_SUCCESS ? JNI_TRUE : JNI_FALSE;
}
