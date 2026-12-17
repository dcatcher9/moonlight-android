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

int main(void) {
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
    packetTypes = (short*)packetTypesGen7Enc;
    assert(LiIsHostSbsStrengthSupported());
    HostSbsStrengthVersion = 2;
    assert(!LiIsHostSbsStrengthSupported());
    assert(LiSendHostSbsStrength(HOST_SBS_STRENGTH_SOURCE_HOST_AI, 1.75f) == -1 && sends == 0);
    HostSbsStrengthVersion = 1;

    // Body: u8 version = 1, u8 source, u16 reserved = 0, float32 little-endian strength.
    const uint8_t hostDefault[] = {1, 0, 0, 0, 0x00, 0x00, 0xE0, 0x3F};  // 1.75
    const uint8_t gameDefault[] = {1, 1, 0, 0, 0x00, 0x00, 0xE0, 0x3F};  // 1.75
    const uint8_t hostMinimum[] = {1, 0, 0, 0, 0x00, 0x00, 0xC0, 0x3F};  // 1.5
    const uint8_t gameMaximum[] = {1, 1, 0, 0, 0x00, 0x00, 0x20, 0x40};  // 2.5
    const uint8_t gameStep[] = {1, 1, 0, 0, 0x66, 0x66, 0xE6, 0x3F};     // 1.8f
    assert(HOST_SBS_STRENGTH_SOURCE_HOST_AI == 0 && HOST_SBS_STRENGTH_SOURCE_GAME == 1);
    expectRequest(HOST_SBS_STRENGTH_SOURCE_HOST_AI, 1.75f, hostDefault);
    expectRequest(HOST_SBS_STRENGTH_SOURCE_GAME, 1.75f, gameDefault);
    expectRequest(HOST_SBS_STRENGTH_SOURCE_HOST_AI, HOST_SBS_STRENGTH_MIN, hostMinimum);
    expectRequest(HOST_SBS_STRENGTH_SOURCE_GAME, HOST_SBS_STRENGTH_MAX, gameMaximum);
    expectRequest(HOST_SBS_STRENGTH_SOURCE_GAME, 1.8f, gameStep);

    // Refused: an unknown source, and a strength that is not finite or outside 1.5..2.5.
    int before = sends;
    assert(LiSendHostSbsStrength(2, 1.75f) == -1);
    assert(LiSendHostSbsStrength(255, 1.75f) == -1);
    const float refused[] = {NAN, INFINITY, -INFINITY, 0.0f, -1.75f,
                             1.4999999f, 2.5000002f, 100.0f};
    for (size_t i = 0; i < sizeof(refused) / sizeof(refused[0]); i++) {
        assert(LiSendHostSbsStrength(HOST_SBS_STRENGTH_SOURCE_HOST_AI, refused[i]) == -1);
        assert(LiSendHostSbsStrength(HOST_SBS_STRENGTH_SOURCE_GAME, refused[i]) == -1);
    }
    assert(sends == before);
    puts("Host SBS strength native control contracts passed");
    return 0;
}
