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
 * - pollStateNative(): int[] { lx, ly, rx, ry, lt, rt, buttons, packet }
 *   or null when no controller is connected on port 0.
 * - setVibrationNative(left, right): boolean, false when no controller.
 *
 * Only controller 0 (the first XInput device) is polled — the viewer
 * tracks one active controller; multi-controller selection is a WinUI
 * follow-up (winui/mirror56-windows-followup.md §4).
 */

#include <windows.h>
#include <jni.h>
#include <stdint.h>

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

/* Loads the newest XInput DLL present; once per process. */
static int ensure_xinput(void) {
    static int tried = 0;
    if (tried) return g_getState != NULL;
    tried = 1;
    static const char *names[] = {
        "xinput1_4.dll", "xinput1_3.dll", "xinput9_1_0.dll", NULL
    };
    for (int i = 0; names[i] != NULL; i++) {
        g_xinput = LoadLibraryA(names[i]);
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
 * Signature: ()[I
 */
JNIEXPORT jintArray JNICALL
Java_app_linkpoint_pc_XInputGamepadPoller_pollStateNative(JNIEnv *env, jobject thiz) {
    (void)thiz;
    XINPUT_STATE_LL st;
    if (!ensure_xinput()) return NULL;
    if (g_getState(0, &st) != ERROR_SUCCESS) return NULL;
    jint out[8];
    out[0] = st.Gamepad.sThumbLX;
    out[1] = st.Gamepad.sThumbLY;
    out[2] = st.Gamepad.sThumbRX;
    out[3] = st.Gamepad.sThumbRY;
    out[4] = st.Gamepad.bLeftTrigger;
    out[5] = st.Gamepad.bRightTrigger;
    out[6] = st.Gamepad.wButtons;
    out[7] = (jint)st.dwPacketNumber;
    jintArray arr = (*env)->NewIntArray(env, 8);
    if (arr == NULL) return NULL;
    (*env)->SetIntArrayRegion(env, arr, 0, 8, out);
    return arr;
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
