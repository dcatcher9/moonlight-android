// The listener is called only on the common-c authenticated control path.
// Hand off a single replaceable observation without calling Java on that thread.
#include <jni.h>
#include <stdbool.h>
#include <stdatomic.h>
#include <stdint.h>

static _Atomic uint64_t focusStatus;
static bool dispatchFocusStatus(const void* header, int length);
#include "../../../../build/generated/focus/ControlStream.inc"

static bool dispatchFocusStatus(const void* header, int length) {
    const NVCTL_ENET_PACKET_HEADER_V1* packet = header;
    if (packet->type != 0x3010 || packetTypes != packetTypesGen7Enc ||
        !(LiGetHostFeatureFlags() & 0x00400000u)) return false;
    const uint8_t* p = (const uint8_t*)(packet + 1);
    if (length != sizeof(*packet) + 9 || p[0] != 2 || p[1] > 3 || p[8] > 3) return true;
    uint32_t generation = p[4] | (p[5] << 8) | (p[6] << 16) | ((uint32_t)p[7] << 24);
    uint16_t sequence = p[2] | (p[3] << 8);
    if (generation && sequence) {
        atomic_store(&focusStatus, ((uint64_t)generation << 32) | ((uint64_t)sequence << 16) |
                                  (p[8] << 8) | p[1]);
    }
    return true;
}

JNIEXPORT jlong JNICALL
Java_com_limelight_nvstream_jni_MoonBridge_getFocusStatus(JNIEnv* env, jclass clazz) {
    return (jlong)atomic_load(&focusStatus);
}

JNIEXPORT jboolean JNICALL
Java_com_limelight_nvstream_jni_MoonBridge_sendFocus(JNIEnv* env, jclass clazz, jint mode, jint sequence) {
    if (mode < 0 || mode > 2 || sequence < 1 || sequence > 65535 ||
            !(LiGetHostFeatureFlags() & 0x00400000u) ||
            packetTypes != packetTypesGen7Enc || !LiIsHostSbsStrengthSupported()) {
        return JNI_FALSE;
    }
    const uint8_t payload[4] = {2, (uint8_t)mode, (uint8_t)sequence, (uint8_t)(sequence >> 8)};
    if (mode == 2) atomic_store(&focusStatus, 0);
    return sendMessageAndForget(0x300F, sizeof(payload), payload,
            CTRL_CHANNEL_SERVERCTL, ENET_PACKET_FLAG_RELIABLE, false) ? JNI_TRUE : JNI_FALSE;
}
