// Exact production wire serializer and SDP gate, without opening native sockets.
#define LC_CONTROL_TELEMETRY_TEST
#include "../../main/jni/moonlight-core/moonlight-common-c/src/ControlStream.c"
#undef assert
#define assert(c) do { if (!(c)) { fprintf(stderr, "%s:%d: %s\n", __FILE__, __LINE__, #c); abort(); } } while (0)

CONNECTION_LISTENER_CALLBACKS ListenerCallbacks;
unsigned int StreamGammaVersion;
unsigned int HostSbsStrengthVersion;
static int sends;
static uint8_t request[8];

bool LiTestControlSend(short type, short length, const void* payload,
                      uint8_t channel, uint32_t flags, bool moreData) {
    assert(type == 0x300E && length == 8 && channel == CTRL_CHANNEL_SERVERCTL);
    assert(flags == ENET_PACKET_FLAG_RELIABLE && !moreData);
    memcpy(request, payload, 8);
    sends++;
    return true;
}

static void expectRequest(uint8_t source, float strength, const uint8_t* expected) {
    int before = sends;
    memset(request, 0xAA, sizeof(request));
    assert(LiSendHostSbsStrength(source, strength) == 1);
    assert(sends == before + 1);
    assert(memcmp(request, expected, 8) == 0);
}

static void checkDepthPad(void) {
    assert(LiIsHostSbsStrengthSupported());
    assert(LiIsHostSbsDepthPadSupported());
    // V2 carries a signed hundredth in byte 2. Check every possible wire byte.
    for (int source = 0; source <= 1; source++) {
        for (int step = -128; step <= 127; step++) {
            int before = sends;
            int result = LiSendHostSbsDepthPad(source, 3.5f, step);
            if (step < -20 || step > 80) {
                assert(result == -1 && sends == before);
                continue;
            }
            const uint8_t expected[] = {2, (uint8_t)source, (uint8_t)step, 0, 0, 0, 0x60, 0x40};
            assert(result == 1 && sends == before + 1);
            assert(memcmp(request, expected, sizeof(expected)) == 0);
        }
    }
    const uint8_t neutral[] = {2, 0, 0, 0, 0, 0, 0, 0x40};
    expectRequest(HOST_SBS_STRENGTH_SOURCE_HOST_AI, 2.0f, neutral);
}

static void checkVolume(void) {
    assert(LiIsHostSbsStrengthSupported() && LiIsHostSbsDepthPadSupported() && LiIsHostSbsVolumeSupported());
    for (int source = 0; source <= 1; source++) {
        for (int percent = -1; percent <= 351; percent++) {
            const int before = sends;
            const int step = source ? 80 : -20;
            const int result = LiSendHostSbsVolume(source, 3.5f, step, percent);
            if (percent < 0 || percent > 350 || percent % 5 != 0) {
                assert(result == -1 && sends == before);
                continue;
            }
            const uint8_t expected[] = {3, (uint8_t)source, (uint8_t)step, (uint8_t)(percent / 5), 0, 0, 0x60, 0x40};
            assert(result == 1 && sends == before + 1);
            assert(memcmp(request, expected, sizeof(expected)) == 0);
        }
    }
}

int main(void) {
    assert(supportsHostSbsVolumeSdp("a=x-ss-video.hostSbsVolumeVersion:1\r\n"));
    assert(!supportsHostSbsVolumeSdp("a=x-ss-video.hostSbsVolumeVersion:1junk\r\n"));
    assert(!supportsHostSbsVolumeSdp("a=x-ss-video.hostSbsVolumeVersion:1\r\na=x-ss-video.hostSbsVolumeVersion:1\r\n"));
    assert(supportsHostSbsStrengthV1Sdp("a=x-ss-video.hostSbsStrengthVersion:1\r\n"));
    assert(supportsHostSbsStrengthV1Sdp("a=x-ss-video.hostSbsStrengthVersion:1\n"));
    assert(supportsHostSbsStrengthV1Sdp(
        "a=x-ss-video.streamGammaVersion:1\r\na=x-ss-video.hostSbsStrengthVersion:1\r\n"));
    assert(!supportsHostSbsStrengthV1Sdp("a=x-ss-video.hostSbsStrengthVersion:0\r\n"));
    assert(!supportsHostSbsStrengthV1Sdp("a=x-ss-video.hostSbsStrengthVersion:2\r\n"));
    assert(!supportsHostSbsStrengthV1Sdp("a=x-ss-video.hostSbsStrengthVersion:1junk\r\n"));
    assert(!supportsHostSbsStrengthV1Sdp("a=x-ss-video.hostSbsStrengthVersion:01\r\n"));
    assert(!supportsHostSbsStrengthV1Sdp(
        "a=x-ss-video.hostSbsStrengthVersion:1\r\na=x-ss-video.hostSbsStrengthVersion:1\r\n"));
    // The pad is advertised separately from the base strength attribute.
    const char padSdp[] = "a=x-ss-video.hostSbsDepthPadVersion:1\r\n"
                          "a=x-ss-video.hostSbsStrengthVersion:1\r\n";
    assert(supportsHostSbsStrengthV1Sdp(padSdp) && supportsHostSbsDepthPadSdp(padSdp));
    assert(!supportsHostSbsDepthPadSdp("a=x-ss-video.hostSbsStrengthVersion:1\r\n"));
    assert(!supportsHostSbsStrengthV1Sdp("a=x-ss-video.hostSbsDepthPadVersion:1\r\n"));
    assert(!supportsHostSbsDepthPadSdp("a=x-ss-video.hostSbsDepthPadVersion:2\r\n"));
    assert(!supportsHostSbsDepthPadSdp("a=x-ss-video.hostSbsDepthPadVersion:1junk\r\n"));
    assert(!supportsHostSbsDepthPadSdp(
        "a=x-ss-video.hostSbsDepthPadVersion:1\r\na=x-ss-video.hostSbsDepthPadVersion:1\r\n"));
    // Neither attribute stands in for the other.
    assert(!supportsHostSbsStrengthV1Sdp("a=x-ss-video.streamGammaVersion:1\r\n"));
    assert(!supportsStreamGammaV1Sdp("a=x-ss-video.hostSbsStrengthVersion:1\r\n"));
    assert(supportsStreamGammaV1Sdp(
        "a=x-ss-video.hostSbsStrengthVersion:1\r\na=x-ss-video.streamGammaVersion:1\r\n"));

    // Not advertised: nothing is sent, on any control stream.
    packetTypes = (short*)packetTypesGen7Enc;
    assert(!LiIsHostSbsStrengthSupported());
    assert(LiSendHostSbsStrength(HOST_SBS_STRENGTH_SOURCE_HOST_AI, 1.75f) == -1);
    assert(sends == 0);
    StreamGammaVersion = 1;
    assert(!LiIsHostSbsStrengthSupported());
    assert(LiSendHostSbsStrength(HOST_SBS_STRENGTH_SOURCE_GAME, 1.75f) == -1 && sends == 0);
    StreamGammaVersion = 0;

    // Advertised, but only the encrypted control stream may carry it.
    HostSbsStrengthVersion = 1;
    packetTypes = (short*)packetTypesGen7;
    assert(!LiIsHostSbsStrengthSupported());
    assert(LiSendHostSbsStrength(HOST_SBS_STRENGTH_SOURCE_HOST_AI, 1.75f) == -1 && sends == 0);
    HostSbsStrengthVersion = 2;
    assert(!LiIsHostSbsDepthPadSupported());
    assert(LiSendHostSbsDepthPad(HOST_SBS_STRENGTH_SOURCE_GAME, 2.0f, 80) == -1 && sends == 0);
    HostSbsStrengthVersion = 3;
    assert(!LiIsHostSbsVolumeSupported());
    assert(LiSendHostSbsVolume(HOST_SBS_STRENGTH_SOURCE_GAME, 2.0f, 80, 350) == -1 && sends == 0);
    packetTypes = (short*)packetTypesGen7Enc;
    HostSbsStrengthVersion = 4;
    assert(!LiIsHostSbsStrengthSupported());
    assert(LiSendHostSbsStrength(HOST_SBS_STRENGTH_SOURCE_HOST_AI, 1.75f) == -1 && sends == 0);
    HostSbsStrengthVersion = 1;
    assert(LiIsHostSbsStrengthSupported() && !LiIsHostSbsDepthPadSupported());
    assert(LiSendHostSbsDepthPad(HOST_SBS_STRENGTH_SOURCE_GAME, 2.0f, 1) == -1 && sends == 0);

    // Body: u8 version = 1, u8 source, u16 reserved = 0, float32 little-endian strength.
    const uint8_t hostDefault[] = {1, 0, 0, 0, 0x00, 0x00, 0x00, 0x40};  // 2.0
    const uint8_t gameDefault[] = {1, 1, 0, 0, 0x00, 0x00, 0x00, 0x40};  // 2.0
    const uint8_t hostMinimum[] = {1, 0, 0, 0, 0x00, 0x00, 0xC0, 0x3F};  // 1.5
    const uint8_t gameMaximum[] = {1, 1, 0, 0, 0x00, 0x00, 0x60, 0x40};  // 3.5
    const uint8_t gameStep[] = {1, 1, 0, 0, 0x66, 0x66, 0xE6, 0x3F};     // 1.8f
    assert(HOST_SBS_STRENGTH_SOURCE_HOST_AI == 0 && HOST_SBS_STRENGTH_SOURCE_GAME == 1);
    expectRequest(HOST_SBS_STRENGTH_SOURCE_HOST_AI, 2.0f, hostDefault);
    expectRequest(HOST_SBS_STRENGTH_SOURCE_GAME, 2.0f, gameDefault);
    expectRequest(HOST_SBS_STRENGTH_SOURCE_HOST_AI, HOST_SBS_STRENGTH_MIN, hostMinimum);
    expectRequest(HOST_SBS_STRENGTH_SOURCE_GAME, HOST_SBS_STRENGTH_MAX, gameMaximum);
    expectRequest(HOST_SBS_STRENGTH_SOURCE_GAME, 1.8f, gameStep);

    // Refused: an unknown source, and a strength that is not finite or outside 1.5..3.5.
    int before = sends;
    assert(LiSendHostSbsStrength(2, 1.75f) == -1);
    assert(LiSendHostSbsStrength(255, 1.75f) == -1);
    const float refused[] = {NAN, INFINITY, -INFINITY, 0.0f, -1.75f,
                             1.4999999f, 3.5000002f, 100.0f};
    for (size_t i = 0; i < sizeof(refused) / sizeof(refused[0]); i++) {
        assert(LiSendHostSbsStrength(HOST_SBS_STRENGTH_SOURCE_HOST_AI, refused[i]) == -1);
        assert(LiSendHostSbsStrength(HOST_SBS_STRENGTH_SOURCE_GAME, refused[i]) == -1);
    }
    assert(sends == before);
    HostSbsStrengthVersion = 2;
    checkDepthPad();
    before = sends;
    assert(!LiIsHostSbsVolumeSupported());
    assert(LiSendHostSbsVolume(HOST_SBS_STRENGTH_SOURCE_HOST_AI, 2.0f, 0, 100) == -1 && sends == before);
    HostSbsStrengthVersion = 3;
    checkVolume();
    puts("Host SBS strength, depth pad and Volume native control contracts passed");
    return 0;
}
