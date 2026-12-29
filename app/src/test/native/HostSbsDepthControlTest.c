// Exact production bytes and SDP gate of the 3D depth, without opening native sockets.
// The host's test_stereo_depth.cpp reads the same bytes.
#define LC_CONTROL_TELEMETRY_TEST
#include "../../main/jni/moonlight-core/moonlight-common-c/src/ControlStream.c"
#undef assert
#define assert(c) do { if (!(c)) { fprintf(stderr, "%s:%d: %s\n", __FILE__, __LINE__, #c); abort(); } } while (0)

CONNECTION_LISTENER_CALLBACKS ListenerCallbacks;
unsigned int StreamGammaVersion;
bool HostSbsDepthNegotiated;
static int sends;
static uint8_t request[6];

bool LiTestControlSend(short type, short length, const void* payload,
                      uint8_t channel, uint32_t flags, bool moreData) {
    assert(type == 0x300E && length == 6 && channel == CTRL_CHANNEL_SERVERCTL);
    assert(flags == ENET_PACKET_FLAG_RELIABLE && !moreData);
    memcpy(request, payload, 6);
    sends++;
    return true;
}

static void checkSdp(void) {
    assert(supportsHostSbsDepthSdp("a=x-ss-video.hostSbsDepthLayoutVersion:1\r\n"));
    assert(supportsHostSbsDepthSdp("a=x-ss-video.hostSbsDepthLayoutVersion:1\n"));
    assert(supportsHostSbsDepthSdp(
        "a=x-ss-video.hostSbsStrengthVersion:1\r\na=x-ss-video.hostSbsDepthLayoutVersion:1\r\n"));
    assert(!supportsHostSbsDepthSdp("a=x-ss-video.hostSbsDepthLayoutVersion:0\r\n"));
    assert(!supportsHostSbsDepthSdp("a=x-ss-video.hostSbsDepthLayoutVersion:2\r\n"));
    assert(!supportsHostSbsDepthSdp("a=x-ss-video.hostSbsDepthLayoutVersion:01\r\n"));
    assert(!supportsHostSbsDepthSdp("a=x-ss-video.hostSbsDepthLayoutVersion:1junk\r\n"));
    assert(!supportsHostSbsDepthSdp("a=x-ss-video.hostSbsDepthLayoutVersion:1\r\n"
                                    "a=x-ss-video.hostSbsDepthLayoutVersion:1\r\n"));
    // What released hosts announce for their own strength, depth pad and Volume is not this depth.
    assert(!supportsHostSbsDepthSdp("a=x-ss-video.hostSbsStrengthVersion:1\r\n"
                                    "a=x-ss-video.hostSbsDepthPadVersion:1\r\n"
                                    "a=x-ss-video.hostSbsVolumeVersion:1\r\n"));
}

static void checkGate(void) {
    // Not negotiated, or a control stream that is not encrypted: nothing goes out.
    for (int missing = 0; missing < 2; missing++) {
        HostSbsDepthNegotiated = missing != 0;
        packetTypes = (short*)(missing != 1 ? packetTypesGen7Enc : packetTypesGen7);
        assert(!LiIsHostSbsDepthSupported() && LiSendHostSbsDepth(HOST_SBS_DEPTH_SOURCE_GAME, 50, 0) == -1 && sends == 0);
    }
    packetTypes = (short*)packetTypesGen7Enc;
    assert(LiIsHostSbsDepthSupported());
}

int main(void) {
    checkSdp();
    checkGate();

    // u8 version = 4, u8 source, then little-endian u16 in tenths of a percent: in front, behind.
    const struct { uint8_t source; uint16_t front, behind; uint8_t bytes[6]; } depths[] = {
        {HOST_SBS_DEPTH_SOURCE_HOST_AI, 50, 0, {4, 0, 50, 0, 0, 0}},
        {HOST_SBS_DEPTH_SOURCE_HOST_AI, 63, 17, {4, 0, 63, 0, 17, 0}},
        {HOST_SBS_DEPTH_SOURCE_GAME, 80, 0, {4, 1, 80, 0, 0, 0}},
        {HOST_SBS_DEPTH_SOURCE_HOST_AI, 120, 0, {4, 0, 120, 0, 0, 0}},
        {HOST_SBS_DEPTH_SOURCE_GAME, 49, 31, {4, 1, 49, 0, 31, 0}},
        {HOST_SBS_DEPTH_SOURCE_HOST_AI, 0, 0, {4, 0, 0, 0, 0, 0}},
    };
    for (int i = 0; i < (int)(sizeof(depths) / sizeof(depths[0])); i++) {
        assert(LiSendHostSbsDepth(depths[i].source, depths[i].front, depths[i].behind) == 1);
        assert(sends == i + 1 && memcmp(request, depths[i].bytes, 6) == 0);
    }

    // Every request out of range is refused.
    int before = sends;
    for (int front = 0; front <= 130; front++) {
        for (int behind = 0; behind <= 40; behind++) {
            const bool valid = behind <= 31 && front + behind <= 120;
            assert(LiSendHostSbsDepth(HOST_SBS_DEPTH_SOURCE_HOST_AI, front, behind) == (valid ? 1 : -1));
            before += valid;
        }
    }
    assert(LiSendHostSbsDepth(0, 0xFFFF, 0) == -1 && LiSendHostSbsDepth(0, 0xFFFF, 1) == -1);
    assert(LiSendHostSbsDepth(0, 0, 0xFFFF) == -1);
    assert(LiSendHostSbsDepth(2, 50, 0) == -1 && LiSendHostSbsDepth(255, 50, 0) == -1 && sends == before);
    puts("Host SBS depth native control contracts passed");
    return 0;
}
