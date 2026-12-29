// Exact production bytes and SDP gate of the 3D depth, without opening native sockets.
// The host's test_stereo_depth.cpp reads the same bytes.
#define LC_CONTROL_TELEMETRY_TEST
#include "../../main/jni/moonlight-core/moonlight-common-c/src/ControlStream.c"
#undef assert
#define assert(c) do { if (!(c)) { fprintf(stderr, "%s:%d: %s\n", __FILE__, __LINE__, #c); abort(); } } while (0)

CONNECTION_LISTENER_CALLBACKS ListenerCallbacks;
unsigned int StreamGammaVersion;
unsigned int HostSbsDepthTotal;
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

#define TAKEN "a=x-ss-video.hostSbsDepthLayoutVersion:1\r\n"
#define TOTAL "a=x-ss-video.hostSbsDepthTotalMax:"

static void checkSdp(void) {
    // A host that does not say how far it goes ends at 8.0 %.
    assert(hostSbsDepthTotalFromSdp(TAKEN) == 80);
    assert(hostSbsDepthTotalFromSdp("a=x-ss-video.hostSbsDepthLayoutVersion:1\n") == 80);
    assert(hostSbsDepthTotalFromSdp("a=x-ss-video.hostSbsStrengthVersion:1\r\n" TAKEN) == 80);
    // The lines of cmd_describe in the host's rtsp.cpp.
    assert(hostSbsDepthTotalFromSdp("a=x-ss-video.streamGammaVersion:1\n"
                                    "a=x-ss-video.hostSbsDepthLayoutVersion:1\n"
                                    "a=x-ss-video.hostSbsDepthTotalMax:120\n"
                                    "a=x-ss-video.hostSbsStrengthVersion:1\n") == 120);
    // As far as the host goes, no farther than this client, and never below what every host takes.
    const struct { const char* sdp; unsigned int total; } totals[] = {
        {TAKEN TOTAL "95\r\n", 95}, {TOTAL "95\r\n" TAKEN, 95}, {TAKEN TOTAL "120", 120},
        {TAKEN TOTAL "150\r\n", 120}, {TAKEN TOTAL "79\r\n", 80}, {TAKEN TOTAL "0\r\n", 80},
        // No number, or more than one line with it, says nothing.
        {TAKEN TOTAL "\r\n", 80}, {TAKEN TOTAL "120junk\r\n", 80}, {TAKEN TOTAL "12.0\r\n", 80},
        {TAKEN TOTAL " 120\r\n", 80}, {TAKEN TOTAL "-120\r\n", 80}, {TAKEN TOTAL "4294967416\r\n", 80},
        {TAKEN TOTAL "120\r\n" TOTAL "120\r\n", 80},
        // Alone it does not offer the message.
        {TOTAL "120\r\n", 0}, {"", 0}, {NULL, 0},
    };
    for (int i = 0; i < (int)(sizeof(totals) / sizeof(totals[0])); i++) {
        assert(hostSbsDepthTotalFromSdp(totals[i].sdp) == totals[i].total);
    }
    assert(!hostSbsDepthTotalFromSdp("a=x-ss-video.hostSbsDepthLayoutVersion:0\r\n"));
    assert(!hostSbsDepthTotalFromSdp("a=x-ss-video.hostSbsDepthLayoutVersion:2\r\n"));
    assert(!hostSbsDepthTotalFromSdp("a=x-ss-video.hostSbsDepthLayoutVersion:01\r\n"));
    assert(!hostSbsDepthTotalFromSdp("a=x-ss-video.hostSbsDepthLayoutVersion:1junk\r\n"));
    assert(!hostSbsDepthTotalFromSdp(TAKEN TAKEN));
    // What released hosts announce for their own strength, depth pad and Volume is not this depth.
    assert(!hostSbsDepthTotalFromSdp("a=x-ss-video.hostSbsStrengthVersion:1\r\n"
                                     "a=x-ss-video.hostSbsDepthPadVersion:1\r\n"
                                     "a=x-ss-video.hostSbsVolumeVersion:1\r\n"));
}

static void checkGate(void) {
    // Not negotiated, or a control stream that is not encrypted: nothing goes out.
    for (int missing = 0; missing < 2; missing++) {
        HostSbsDepthTotal = missing != 0 ? 120 : 0;
        packetTypes = (short*)(missing != 1 ? packetTypesGen7Enc : packetTypesGen7);
        assert(!LiGetHostSbsDepthTotal() && LiSendHostSbsDepth(HOST_SBS_DEPTH_SOURCE_GAME, 50, 0) == -1 && sends == 0);
    }
    packetTypes = (short*)packetTypesGen7Enc;
    assert(LiGetHostSbsDepthTotal() == 120);
}

// 8.0, 8.1 and 12 % on a host that ends at 8.0, on one that goes to 12, and on the first again.
static void checkReconnects(void) {
    const unsigned int hosts[] = {80, 120, 80};
    for (int i = 0; i < 3; i++) {
        const int farther = hosts[i] == 120 ? 1 : -1;
        HostSbsDepthTotal = hosts[i];
        assert(LiGetHostSbsDepthTotal() == hosts[i]);
        assert(LiSendHostSbsDepth(HOST_SBS_DEPTH_SOURCE_HOST_AI, 80, 0) == 1);
        assert(LiSendHostSbsDepth(HOST_SBS_DEPTH_SOURCE_HOST_AI, 49, 31) == 1);
        assert(LiSendHostSbsDepth(HOST_SBS_DEPTH_SOURCE_HOST_AI, 81, 0) == farther);
        assert(LiSendHostSbsDepth(HOST_SBS_DEPTH_SOURCE_HOST_AI, 50, 31) == farther);
        assert(LiSendHostSbsDepth(HOST_SBS_DEPTH_SOURCE_GAME, 120, 0) == farther);
        assert(LiSendHostSbsDepth(HOST_SBS_DEPTH_SOURCE_GAME, 121, 0) == -1);
    }
    HostSbsDepthTotal = 120;
    sends = 0;
}

int main(void) {
    checkSdp();
    checkGate();
    checkReconnects();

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
