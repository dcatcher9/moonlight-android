# Android XR SBS architecture

This document records the current stereoscopic presentation contracts for Artemis on Samsung
Galaxy XR. It is a current implementation guide, not a proposal. Read it before changing surface
routing, SceneCore entities, Client SBS inference, or in-headset controls.

Artemis is an XR-only build. The manifest requires
`android.software.xr.api.spatial`, and the supported hardware target is arm64 Galaxy XR. The
x86_64 split remains useful for disposable Android XR emulator work, but it does not reproduce the
headset's codec, Adreno, OpenCL, or SceneCore performance.

## Presentation modes

The dock has five choices: **2D**, **Host AI 3D**, **Client AI 3D**, **Game 3D**, and **Movie 3D**.
Host means the streaming computer; Client means this device. These names do not assume a Windows
host, headset, phone operating system or vendor.
This document and implementation cover the Android XR client; these names do not imply that an
iPhone or non-XR Android client has been changed.

`PresentationMode` records the user's intent and owns its saved quality tuple. `Game`,
`StreamContainer`, and `XrStreamPresenter` still maintain one active presentation owner, while
`AuthoredStereoModeState` keeps Movie picture interpretation separate from persisted intent:

- **2D** (`NORMAL`) decodes directly into the SceneCore `SurfaceEntity` in mono mode.
- **Host AI 3D** (`HOST_SBS_AI`, also called Host SBS AI in the algorithm/protocol sections) uses
  the direct stereo surface path; Apollo performs depth inference and SBS
  synthesis before encoding. Apollo fits the packed `2W x H` raster inside both encoder axes with
  one even, aspect-preserving scale; the client's pre-ACK fallback mirrors the conservative codec
  limits, while the applied-state ACK remains authoritative for runtime-discovered limits. This
  mode is enabled only when the host advertises the Apollo-3D session/control extension; it is
  disabled on regular Sunshine and Apollo hosts.
- **Client AI 3D** (`CLIENT_SBS_AI`, also called Client SBS AI below) decodes into an external-OES
  `SurfaceTexture`, runs the native LiteRT/GLES
  pipeline on the headset, and presents its packed `2W x H` output through the SceneCore entity in
  side-by-side mode. `W x H` is the client request/output contract: Client SBS does not apply a hidden
  post-decode resolution cap. Choose a smaller stream resolution when a smaller GPU/compositor
  workload is required.
- **Game 3D** (`GAME_3D`) is the source-neutral entry for ReShade or a compatible game-stereo
  provider. On a host with GameProviderV1 and atomic presentation v2, it enters and resumes with
  `SBS_MODE_GAME_MONO` (`2`), using ordinary mono encoding at the selected `W x H` source size.
  A host-confirmed source permits a client-requested transition to `SBS_MODE_GAME_SBS` (`3`),
  whose encoded raster must be exactly `2W x H`. The game desktop and saved quality remain
  `W x H`; only the packed stream widens. ReShade is the first implemented provider. Selecting
  the mode, a Host AI depth-ready phase, a wide frame, or a saved mode does not prove stereo.
- **Movie 3D** (`MOVIE_3D`) also enters on the ordinary `W x H` stream in 2D. Its manual picture
  choices are **2D**, **Half SBS**, and **Full SBS**. Half SBS splits the frame into eyes and
  preserves the normal logical display aspect, restoring horizontally squeezed eyes. Full SBS
  splits the same captured frame and halves the physical display aspect. Neither choice changes
  the desktop, encoded dimensions, resolution setting or bitrate. They interpret the pixels
  already present; they cannot recover detail lost when a player scaled a movie into its desktop.
  There is no automatic Movie detector or Auto control. The format is volatile: a new presenter,
  reconnect, or re-entry into Movie from another mode resets it to 2D. Movie quality remains saved
  independently of this transient format.

Client SBS requires a mono frame from the host application. Sending `SBS_MODE_OFF` disables
Apollo's Host SBS AI packing, but it cannot un-pack SBS pixels that the application itself already
rendered as SBS. Such a frame would be processed as one mono Client SBS input. On legacy
hosts that negotiate the decoded stream below the client request, Client SBS still produces the
requested `W x H` matched-color/per-eye target by upscaling that lower-resolution input.

2D, Host AI 3D, Game 3D and Movie 3D decode directly to SceneCore. Focus uses the same
decoder surface and receives an opaque picture from the host.

Regular Sunshine and Apollo are first-class compatibility hosts for **2D**, **Client AI 3D**, and
manual **Movie 3D** interpretation. Game 3D remains the ordinary mono stream on these hosts too.
Apollo-3D-only controls (Host AI 3D, host depth telemetry/debug dump, and live
video-mode changes) must be capability-gated and must never be sent speculatively to a standard
host. Game source status and modes `2`/`3` additionally require GameProviderV1. Without it, Game
uses `SBS_MODE_OFF` and the source card explains that automatic connection is unavailable.

Client near-identical reuse remains local and works with original Sunshine and Apollo. A separate,
explicitly negotiated host source-identity capability can identify repeated encoder input. Its wire
contract is owned by the companion host's
[Client exact-repeat transport](https://github.com/dcatcher9/Apollo-3D/blob/master/docs/host-sbs.md#client-exact-repeat-transport).
Neither `hostsessionid`, callback counts, zero latency, nor similar decoded pixels imply support.
Missing, malformed, ambiguous or retired metadata falls back to the ordinary local pipeline.

Selecting Game or Movie does not double the capture width. Game waits for explicit source proof
before requesting a packed transport; Movie never requests one.
Quality changes can still require the ordinary guarded live transaction or reconnect. Transitions
to and from the two AI producers retain their existing surface-handoff behavior. After a live
`setOutputSurface()` handoff, reapply the requested surface frame rate because that metadata belongs
to the replacement `Surface`.

### Guarded Game source integration

GameProviderV1 is advertised as authenticated serverinfo `GameProviderV1Supported=1`, host feature
`0x02000000`, and client feature `0x80`; it requires atomic presentation v2 on both ends. Connection
setup freshly gates the initial mode: it may launch Game mono (`2`), never packed Game (`3`). The
presenter issues a guarded mono request after its first frame to establish an acknowledged
presentation generation rather than treating launch state as source authority.

Reliable source status `0x300B` has exactly 20 little-endian bytes:
`{u8 version=1, u8 state, u8 provider, u8 flags=0, u32 presentation_generation,
u32 source_revision, u16 source_width, u16 source_height, u16 packed_width, u16 packed_height}`.
States are waiting `0`, ready `1`, and unsupported `2`; providers are none `0` and ReShade `1`.
Generation and revision are nonzero; every state carries even source dimensions and exact
`2W x H` packed dimensions. A ready status requires a validated provider. Java accepts only the
currently confirmed presentation generation and logical source dimensions, with unsigned
serial-newer revision ordering. Stale, duplicate, malformed, or wrong-generation status cannot
activate stereo. The host repeats current status about once per second, so a status dropped before
ACK/fresh-frame completion can establish proof when its unchanged heartbeat arrives afterward.

An independent host capture/encoder rebuild can advance that presentation generation without a
client request. A valid same-source status with a strictly newer generation triggers one guarded
request to reconfirm the current Game wire mode (`2` to `2`, or `3` to `3`). It does not accept the
new status as stereo proof. Source proof is cleared before posting the request, coalescing repeated
observations; pending transactions ignore observations until their ACK/fresh-frame gate completes.
Stale/equal/ambiguous generations, malformed status and wrong source geometry cannot trigger this
recovery. The existing failure latch also blocks it. Once reconfirmed, the host heartbeat can
establish readiness normally. This keeps source recovery separate from an automatic widening retry.
Failure of a same-mode reconfirmation does not set the widening latch: an ordinary guarded
reconnect starts mono and may establish fresh source proof before widening again. Only a failed
`2` to `3` attempt establishes that latch.

`GameStereoSourceState` keeps source proof separate from intent, actual wire mode, and the
decoder's geometry. Ready in mono requests mode `3` at the same resolution/FPS/bandwidth. The
client closes the decoder gate before sending, validates the correlated ACK's exact packed
raster, then parks, resizes and rebinds the direct surface even when logical `W x H` is unchanged.
Only a fresh matching decoder frame commits SBS interpretation. Ordinary mono encoder fitting is
allowed in mode `2`; an unsupported source remains mono. Mode `3` must never apply Host AI's
codec-fit scaling to authored stereo. Unexpected applied modes or packed rasters fail closed.

Once packed, source loss retains mode `3`; the host fills both eyes with its current mono capture
and the card changes to **Showing 2D**. Valid source recovery changes the card to **3D active**
without another resize. Quality transactions invalidate source proof once the request is queued
and require status for the new confirmed generation. A local decoder-gate or send failure keeps
the unchanged stream's proof and widening-failure latch. ACK and source-status callbacks run on
the same main thread, so queued requests retire the old proof before callbacks can process it.
Exiting Game uses the same ACK and fresh-frame barrier when switching
to OFF or AI. Host AI remains the AI producer even when the host's separate local AR setting
selects ReShade; streamed Game has no global provider toggle or host-restart requirement.

A failed automatic widening attempt latches until explicit Game re-entry or a deliberate relevant
quality change. The latch survives source/receiver/presentation replacement and a same-quality
automatic reconnect; automatic refresh-rate following cannot clear it. A failed ACK may recover
mono only when it proves retained mono state and does not require reconnect. An explicit
`REJECTED_NEEDS_RECONNECT` always reconnects. No failure path repeatedly widens merely because the
host rebuilt its encoder or sent another readiness revision.

The reusable Game subpane retains its independent Resolution/FPS/Bandwidth controls and shows
**Waiting for game**, **3D active**, or **Showing 2D** above them. It does not expose a provider
selector or manual Ready switch. JVM tests cover status ordering, latch behavior, exact raster
validation, visible status changes, and transitions with the decoder/SceneCore boundary mocked.
Physical ReShade-to-Galaxy-XR acceptance remains required. Movie detection is still unimplemented;
its manual format choices are independent of this Game protocol.

### Historical Raw transport compatibility

`HOST_SBS_RAW` remains only as a `PresentationMode` enum constant so stored records that name it
still parse. The client has no Raw transport arithmetic, packing choice, controls or strings. Raw is
absent from the dock and Global Settings, and `PresentationMode.safeStartupMode` restores **2D** for
an old last-mode selection. When `SessionSettingsStore` decodes a record, its `SessionRecordCodec`
copies valid legacy resolution/FPS/bitrate overrides once into Movie when Movie has no explicit
tuple; the original Raw data, shared settings and session identity remain preserved.
`XrSessionSettingsController` commits and global resets cover every mode except Raw, so the stored
Raw overrides are not rewritten. Raw's Full/Half field
is not read, not copied into Movie, and not used as readiness evidence.

Historically, Raw **Full** treated the selected `W x H` as per-eye dimensions and negotiated a
`2W x H` virtual desktop/stream; **Half** kept a `W x H` packed desktop with `W/2 x H` eyes and a
matching `W/(2H)` physical quad. Full's exact packed width was limited to 8192 pixels; entering or
leaving Full, or changing Full/Half while Raw was live, required reconnecting. That workflow required
a virtual-display-backed launch because physical capture only aspect-fitted the desktop. These
historical semantics are no longer implemented. They do not describe the current Movie format
buttons and must not be applied to Game or Movie merely because a mode is selected.

### Shared stream behavior

**Stream gamma** is shared by every presentation mode, with a global default and an override saved
separately for each app on each paired PC. Windows default requests no additional stream correction;
Gamma 2.2 and Gamma 2.4 request the host's Gloam-style HDR shadow transform. The host applies it
once during encoding. No gamma
operation is added to SceneCore, the direct decoder surface, or Client SBS model preprocessing.
Host-corrected pixels do reach Client SBS's existing decoded-input pipeline and may therefore
change inferred depth; this feature does not claim to preserve the model's input pixels.

The setting requires fresh authenticated `StreamGammaV1Supported=1` serverinfo plus mutually
negotiated SDP `x-ss-video.streamGammaVersion:1` / `x-ml-video.streamGammaVersion:1`. Launch and
resume send `streamGamma=0|1|2` only to a supporting host. Original Sunshine/Apollo receive neither
the launch field nor gamma control packets, and Settings reports Windows default as active.
Gamma 2.2/2.4 currently require HDR output; an SDR refusal preserves the desired preference and
reports Windows default as active. The shadow mapping cannot identify a pixel's SDR/HDR origin,
so dark native HDR values are affected too. It does not increase the headset's physical peak nits.

The reliable encrypted control request `0x300C` is exactly eight little-endian bytes:
`{u8 version=1, u8 mode, u16 flags=0, u32 request_id}`. Modes are Windows default `0`, Gamma 2.2 `1`,
and Gamma 2.4 `2`; live IDs are nonzero. ACK `0x300D` is exactly 16 bytes:
`{u8 version=1, u8 status, u8 requested, u8 applied, u32 request_id, u32 generation, f32 white_nits}`.
Statuses are applied `0`, invalid `1`, unsupported `2`, and failed `3`. Generation must be nonzero;
SDR white must be finite and within 40–1000 nits. The host acknowledges actual conversion after an
encoded frame. Stored desired settings never prove applied output. Only a matching request/mode,
valid ACK, and non-regressed generation change the active label. ID zero supplies initial proof and
strictly newer encoder rebuild/white-level synchronization for the same acknowledged requested
mode. Valid synchronization may change the actual mode, for example from an SDR refusal to Gamma
2.4 after HDR returns, while preserving the desired Gamma 2.4 request. Pending requests ignore this
unsolicited synchronization. A five-second live timeout leaves the last confirmed label and releases
the settings controls without an automatic retry loop. A late matching reply may still prove the
latest timed-out request if no newer request has started. After a failure, tapping the selected
gamma option deliberately retries; selecting the already active option otherwise sends no request.
Reconnect and later launches of the same app on the same PC restore the desired setting through
launch/resume. Every new connection still requires fresh host confirmation before reporting it active.

**3D depth** is one control in Host AI 3D and Game 3D, and each mode has its own value. It shows
the scene from the side: mountains, trees and a person between the screen and the viewer. **In
front of the screen** says how far the nearest things come out of the screen, **Behind the screen**
how far the background lies behind it, both as the distance between the left and the right picture
in percent of the picture's width. In front reaches 12.0, and both together are at most 12. Behind
ends where the two pictures of the background would be further apart than the viewer's eyes
(6.3 cm) on the headset's screen, and at 3.1 at most. A scene starts with 5.0 and 0; on a screen
wider than 3.56 m In front starts with `5.0 * 3.56 / width`. `StereoDepth` owns these rules, which
the host's web page shares for AR glasses and shutter monitors. The two have nothing else in
common: the web page neither shows nor changes the headset's depth.

- The app saves a mode's value per app and paired PC shortly after the gesture. A change is seen at
  once, without Apply or reconnect. **Default** clears the saved value.
- The host must announce the exact SDP attribute `x-ss-video.hostSbsDepthLayoutVersion:1`; the
  client sends no SDP attribute and no launch field for it. On any other host the card holds one
  sentence instead of the control, and nothing is sent.
- `x-ss-video.hostSbsDepthTotalMax` says how far both ends go together on this host, in tenths of
  a percent. A host drops a message beyond its own range without an answer, and one that does not
  announce the number ends at 8.0. So the connection has one limit,
  `MoonBridge.getHostSbsDepthTotal`: the numbers, the drawing, the sentence under them and what is
  sent all end there. The saved value stays, and a host that goes farther shows all of it again.
- The reliable encrypted control message `0x300E` goes from the client to the host only and is
  exactly six little-endian bytes: `{u8 version=4, u8 mode, u16 front, u16 behind}`, mode 0 for Host
  AI 3D and 1 for Game 3D, the two ends in tenths of a percent. The host does not answer. When the
  control stream is up the client sends the values of both modes, from then on each at every
  change. `StereoDepthSender` sends for one mode: at most every 22 ms under a moving hand, always
  ending with the newest value. A send that failed is repeated by the next change or by the next
  entry into the mode, never by a timer.
- What is sent is what the headset's screen allows. A wider screen only shows less of the far end,
  and a smaller one brings it back, because the saved value stays. A mode without a saved value
  goes along with the default of the screen's width. Default removes any saved pair, even when
  the limits at the current width make it look identical to the default.
- Before a live request that changes the picture width, the client fits the target mode's depth
  to the expected quad width. On a supporting host this update precedes the video request on
  the reliable stream, even during a drag. If it cannot be queued, the video request stops.
  A change within the active mode keeps the wider of the old and requested widths through
  the ACK. Any further widening tightens the limit. The first confirmed frame reconciles
  the depth with the measured width. A refusal restores the active width.
  Neither step changes the saved pair.

**3D strength** is the pad of Client AI 3D, whose value the headset applies itself, on every host
([Depth Coordinate V2](#adaptive-client-sbs-depth-coordinate-v2)). Moving right increases depth
from 1.5 to 3.5 in steps of 0.05. Moving up increases normalized zero adjustment from −0.20 to
+0.80 in steps of 0.01, bringing the scene closer. Both values are saved per app and paired PC
shortly after the gesture, with no Apply or reconnect. Default restores (2.00, 0.00).

2D and Movie 3D have neither control.

The standard **Video frame pacing** list is the only decoder release-policy control. **Prefer lowest
latency** nonblockingly drains ready MediaCodec outputs, discards superseded buffers, and immediately
submits only the newest. **Balanced** alone uses the two-buffer Choreographer queue. It advances
the target time by one stream interval on each accepted release, preserving the fractional
display interval across callbacks. At 60 FPS on a 90 Hz callback clock this alternates one and
two refresh intervals. An effective FPS change or a full interval of backlog resets the phase.
**Even** holds
each decoded output until its host frame time plus one delay and then submits it immediately, so
that frames the host, the network or the decoder finished at uneven moments are shown at the
host's spacing. The host time is the RTP timestamp of the frame, in milliseconds, carried beside
the decode unit to `HostTimestampFramePacer`. That class learns the offset between the two clocks
from the frames that met the least delay and sizes the delay to the variation it measures, within
two frame intervals; it lengthens the delay after a few late frames and shortens it slowly. A
frame later than the delay is submitted when it is ready. A frame whose host time is no newer
than its predecessor's is the same picture sent again, or one the host finished out of turn: it
is submitted when it is ready and is left out of the measurement, so that a still picture does
not lengthen the delay. Two releases are kept four fifths of a
frame interval apart, so a frame stamped at or before its predecessor's time follows it instead
of replacing it unseen. When this thread falls a whole spacing behind it keeps only the newest
due frame. After a live change in effective FPS, the output thread resets the timing estimator
and schedules already-held Even buffers in FIFO order from the current time at the new spacing.
The durable Surface refresh preference remains independent of this rate. The output dequeue's
timeout is the release timer up to 1.5 ms before a release, and
the thread parks for the rest. On the Galaxy XR the latest release in a five-second report still
runs 1.4-2.9 ms behind its time, and handing a frame to the display takes up to 3-8 ms; polling
the decoder through the last milliseconds did not improve either. The report gives the average
release lag and the number of releases more than a millisecond late beside the latest one,
because the latest alone says little about the usual release. Even does not align releases to
display refreshes. Every
mode logs the same measurement every five seconds as `Frame timing [...]`, so Lowest latency and
Even can be compared on one stream. The former LFR /
"Prefer lower delays" checkbox was an inverted duplicate and must not be reintroduced.

Even treats a short burst following a delivery gap as one interruption. When ready time advances
at least 55 ms more than host time and the variation exceeds the delay cap, the frame is ready
for immediate release. Only its contribution to delay learning waits for the next timestamp.
If the next frame arrives within one release spacing and within three quarters of its host
interval, the spike and subsequent late frames stay out of the delay estimate. Otherwise the
deferred sample goes back into the estimator. Reports still include the measured variations.
Catch-up ends on an on-time frame, an unusable host timestamp, a clock reset, a rate change,
or after 150 ms. During catch-up a newer eligible decoded output can replace the single waiting
catch-up output in its existing release slot. Outputs that could open a mode transition do not
participate. The render gate revalidates each submission. The five-second report counts confirmed
catch-up outputs in `catch_up_frames` and the subset of supersessions from this rule in
`burst_replaced`. Balanced and direct modes retain their own release policies.

For Smoothness and FPS cap, direct presentation keeps the zero release timestamp. If the actual
decoder output is the Client SBS SurfaceTexture, immediate release preserves the decoder PTS
for source attribution. A missing timestamp still grants no proof. Explicit positive release
timestamps retain their existing scheduling and attribution.

The native compressed-frame queue follows the confirmed effective FPS of the active connection.
Its normal capacity is `ceil(0.075 × FPS)` clamped to 3–8 frames. The sole producer applies the latest
limit before admission. On a downshift, existing references drain under the old limit until the
incoming frame fits the new one. A late callback from a prior connection cannot resize this queue.
After at least 50 ms between complete decode units, the producer can admit additional dependent
frames one slot at a time for up to 35 ms while the oldest queued frame is at most 35 ms old.
The temporary limit is `ceil(0.150 × FPS)` clamped to 3–16 frames. This reserves no time for
buffering and adds no wait to the receive path. `Video decode burst` logs an extra admission
at most once a second. On a full queue a new self-contained H.264 or HEVC IDR with parameter
sets, or an AV1 frame marked as a keyframe, can replace the old chain directly. Other overflows
retain the decoder refresh path. In particular, an HEVC CRA does not authorize replacement.

Stopping suppresses MediaCodec frame-rendered callback work immediately but keeps its callback
looper alive until cleanup unregisters the listener and releases the codec. Only then is the looper
asked to quit asynchronously, so late native events cannot target an already stopped handler.

JNI video storage holds one global byte-array reference across callbacks. Allocation and growth
release their temporary local references immediately because the native video thread remains
attached between frames. Failed growth preserves the existing global buffer and requests an IDR;
initial allocation failure cleans up the Java renderer and fails setup. Frames fitting the current
buffer add no allocation or reference operations.

Playback callback threads request Android AUDIO priority for PCM and DISPLAY priority for decoder
input once on their actual native thread; a denied priority request preserves playback. AudioTrack
writes submit complete interleaved frames nonblockingly, yield for 1 ms on zero progress, and stop
retrying at the 40 ms write/native-backlog bound. Stop, focus transitions, and track replacement
invalidate the packet's playback generation so pre-flush PCM cannot resume on a later retry.
When native pending audio reaches 40 ms, recovery discards stale audio until the queue reaches one
actual device output-buffer duration, capped at 20 ms. Audio focus authorizes writes but does not
start an empty track: current-generation PCM primes the existing device start threshold before
playback begins. Focus loss, stop, and track replacement reset that priming. A permanent focus
loss or a refused focus request is requested again when the stream window regains focus. This avoids playing
through the native startup resync/discard interval. On a dead AudioTrack, the audio thread tries
the current route's low-latency and standard configurations immediately. If the route is unavailable,
subsequent PCM callbacks retry after 100 ms with exponential backoff capped at 2 seconds. Focus loss
pauses retries, stop cancels them and a generation check rejects a stale replacement. Only fresh
PCM primes the replacement.
Client gain/limiting always applies. Temporary per-sample peak/RMS metering and five-second level
logs have been removed; bounded backlog-recovery warnings remain operational logs. A recovery
warning requires a complete PCM write on the same playback generation; reaching the native queue
target alone does not clear accumulated drops. The warning labels the queue duration sampled before
that write. Partial/zero-progress attempts retain their drop totals until a complete write succeeds.

After a discard, AudioDec smooths up to the first 2 ms of the next post-gain PCM block in place.
All channels use the same ramp weight from their own last accepted sample. A missing previous
sample, at least 60 ms discarded, or 60 ms since the last accepted write selects a ramp from
silence instead. This estimates a possible underrun without querying the mixer. The recovery
log identifies the join as `pcm_join=previous`, `silence` or `none`. Only a successfully written
prefix updates the last frame. The playback generation invalidates it on focus loss or track
replacement. No extra PCM is queued and a retry never applies gain or the ramp twice.

AudioTrack and focus requests retain `USAGE_GAME` and identify the decoded audiovisual soundtrack
as `CONTENT_TYPE_MOVIE`, which lets Android XR preserve stereo/surround channel rendering.
Spatialization retains the platform default; incoming PCM is not labelled already spatialized.
An earlier stereo opt-out did not change the Galaxy XR's enforced deep-buffer speaker route and
was removed after live qualification. Setup and replacement report requested settings separately from the granted
`AudioTrack.getPerformanceMode()`, actual buffer size and existing start threshold; playback does
not poll these properties. See [XR stereo/surround audio](https://developer.android.com/develop/xr/jetpack-xr-sdk/add-spatial-audio#add-stereo-and-surround-sound-to-your-app)
for the media-content classification contract.

Physical keyboard events retain the original translated key and normalization flags per device and
scan code, falling back to the Android key code when necessary. Multiple physical owners of a wire
key share one press. Device removal releases that device's keys. Focus loss, ungrab and connection
stop release all remaining presses and clear pending shortcuts. Late releases send no extra key-up.

## Direct SceneCore path

Mode entry, HDR changes, and live Client SBS resize share one renderer presentation-completion
transaction. It binds the owning operation to the renderer generation and validated EGL
attachment, and commits once only after a second draw on that same attachment proves the first
swap succeeded. A queued EGL-owner event only requests the confirmation draw; it is not itself
proof of a successful swap. Generation/attachment replacement and owner cancellation
invalidate the proof. The enclosing decoder/resize owner retains its existing fresh-IDR and
cold-backend deadlines; the common proof adds no new timer or inference cadence.

Connection startup retains a cancellable HTTP call scope through response-body consumption.
Stopping cancels that scope before joining the start worker, including established sockets which
do not wake on a Java thread interrupt. Launch, resume, and quit have a 30-second total call
deadline; PIN-entry pairing keeps its separate user-interaction policy. The global connection
permit is released after the startup worker, native stop, and optional bounded quit finish, so
replacement sessions cannot overlap local teardown.

The Galaxy XR startup sequence is:

1. Create a `SurfaceEntity` with the appropriate mono or side-by-side stereo mode. Keep its
   default alpha-capable compositor blending for the video perimeter fade.
2. Set its surface pixel dimensions so the SBS split lands on the exact half-frame boundary.
3. Parent it to `scene.getActivitySpace()`, restore any saved geometry, and request the edge fade
   before enabling it and setting entity alpha to one.
4. Hide the activity's main 2D panel while immersive presentation is active.
5. Give `surfaceEntity.getSurface()` to
   `MediaCodecDecoderRenderer.setRenderTarget(Surface)`.

`ClientSbsRenderSurface` retains an invisible Android `SurfaceView` for input/layout compatibility
and a separate, single EGL owner for the external SceneCore window. The Android holder has no
producer and stays invisible in every mode. Pause, resume, draw requests, and terminal close are
asynchronous requests. No request lock is held during EGL or renderer calls. Android
layout, attachment, detachment and legacy holder callbacks never join the EGL owner, so even a
blocked driver call cannot stop the main-thread transition deadline. Exact factory destruction
acknowledges detach; exact renderer attachment validation and the existing two-draw proof
acknowledge entry/resize. A late callback cannot revive a timed-out or destroyed generation.
Resize and HDR entry publish a draw/transfer gate without taking the GL callback lock. An already
running draw may finish with the renderer's old, privately owned dimensions; geometry replacement
and frame retirement still happen after acknowledged EGL detach. Failed resize or Client SBS
surface handoff closes presentation and invalidates its EGL attachment immediately, without
waiting for an in-flight frame drain or GPU allocation. Only successful handoffs use the ordinary
renderer enable/disable setter; failed owners retain the existing stop/reconnect cleanup order.
The EGL context survives normal pause/resume. Context loss rebuilds it on that same owner and uses
the renderer's existing decoder-parking recovery. Events queued from a draw run after its swap;
render requests remain coalesced. Terminal teardown first finishes native renderer cleanup, then
waits asynchronously for EGL release before disposing SceneCore or allowing reconnect completion.
The existing background cleanup coordinator waits for initialization/draw barriers and releases
context-independent decoder objects; the UI never waits for those locks.
If presentation fails while its EGL context remains current, a specific queued finish operation
can still drain renderer writes for native cleanup. It checks that exact context before issuing
`glFinish`; an absent or replacement context cannot acknowledge the old renderer's completion.

All modes keep the Android input/layout holder INVISIBLE; it has no producer and must not leave
an empty BLAST layer for the system compositor. After decoder parking, Client SBS enables only
the input-layout lifecycle bridge. Once attached with positive child bounds, StreamContainer
delivers created-before-changed metadata to Game, after child layout and deferred past startup.
Unchanged bounds are not republished. Acknowledged EGL detach/direct decoder rebind disables
that bridge without stopping the stream. Unexpected active child/container detachment stops
streaming before renderer cleanup. Game activity stop/destroy also owns session teardown.

The renderer explicitly authorizes one EGL swap only after drawing a complete output framebuffer.
Lifecycle, HDR and first-frame holds cannot rotate an unpopulated back buffer. Ordinary dirty
wakeups retain an already presented matched pair unless a new result, stale-depth fallback or
pending presentation proof requires a draw. Proof draws still populate their own back buffer;
the second-draw proof and post-swap capture ordering are unchanged.

Two historical pitfalls remain important:

- An unparented entity is not part of the rendered scene graph and appears as a black/missing quad.
- The activity's opaque main panel can occlude an otherwise working entity.

All five modes use the same fade on the retained video entity across stereo and shape changes.
SceneCore feathers the left and right sides with radius `0.015`. The vertical alpha texture
`textures/xr_video_vertical_fade.png` applies a smoothstep over 0.5% of the visible height at
the top and 1.5% at the bottom. Its alpha is uniform along each row, so both eyes get the same
vertical fade when the video is SBS. While the texture loads or if SceneCore rejects the mask,
request the symmetric `RectangleFeather(0.015f, 0.015f)` for playback. Dispose the texture after the
entity and release any texture delivered after teardown. Decoded pixels and packed SBS geometry
follow the same direct and Client SBS paths. Preserve entity alpha zero/one around presentation and
HDR transitions. SDK property readback cannot verify what the headset composites.

`CCodec`'s `onWorkDone` message is not a frame counter, and
`setOutputSurface ... failed to set consumer usage (6/BAD_INDEX)` also appears on working paths.
Use the stream/stat counters and actual consumer callbacks to diagnose flow.

## Client SBS native GPU path

Client SBS has one production inference path:

```text
MediaCodec
  -> external-OES SurfaceTexture
  -> SurfaceTexture crop/orientation transform
       |-> GLES SDR exact-area RGBA8 model-input render + near-reuse classification
       |    (one stream-selected static depth-model aspect bucket)
       |    -> client-local integrity-checked near-reuse decision
       |    -> input-ready fence -> native arbitration
       |         |-> infer: native Float32 pack -> LiteRT/OpenCL -> depth + raw-output memo
       |         `-> near: retain the committed depth/profile/warp without postprocessing
       `-> full-resolution matched color texture (same slot)
  -> adopt current color and retain its color-slot lease
  -> infer: GLES raw validity, mean and P05/P95 geometry statistics
  -> source-timed adaptive zero/inverse amplitude
  -> infer: a V2-valid field commits its model input as the near-reuse reference
  -> near only: freeze every depth-derived and comparison-history field
  -> infer: source-aligned raw R32F ZipDepth -> per-graph coordinate
  -> linear relative-depth disparity at the viewer's pop strength
  -> independent hard +/-0.04 representation bound
  -> vertical 2/W upper/lower envelopes with 0.75/0.25 share
  -> horizontal 0.5/W least majorant
  -> host-exact at-most-11-step fixed-point inverse in a 1x-depth RG16F two-eye seed map
  -> one fixed-point correction in a 2x-horizontal x 1x-depth RG16F refined cache
  -> full-resolution refined-warp lookup + matched-color sample directly into the default framebuffer
  -> one EGL swap for the newly adopted result
  -> SceneCore retains that submitted buffer until the next adoption

Any invalid raw field or conditioner, seed-map, refinement, or compose failure presents current
color flat; the live renderer has no seed-only or alternate Bestv2/probe geometry path.
```

Production uses original ZipDepth Base as the single Client SBS model family. It has three
fixed-shape short-side-384 aspect graphs with FP16-stored large weights and Float32 public tensors.
When the renderer is constructed, it chooses the graph with the smallest multiplicative aspect
error, `abs(log(bucketAspect / streamAspect))`. The graph is immutable until the next stream; this
is aspect routing within one model family, not a user-selectable model choice.

| ZipDepth target | Input/output size | Asset | SHA-256 |
| --- | --- | --- | --- |
| 16:9-nearest | `672 x 384` | `zipdepth-base-static-672x384-fp16weights.tflite.model` | `b09b18e895fad5235f4242e985f20774942da499959bf983b275a81f922a1beb` |
| 21:9-nearest | `896 x 384` | `zipdepth-base-static-896x384-fp16weights.tflite.model` | `bcc45536c7251805503d98343a6a799ca743e04a5a5b8968a3a00c7f69f19861` |
| ultrawide-nearest | `928 x 384` | `zipdepth-base-static-928x384-fp16weights.tflite.model` | `1b0b536db3dd481e9e1ca958783d72928f43e244d1cfa03d33963f734a1b410d` |

The XR distribution packages the three fixed-shape graphs in one standard solid family archive:

- `app/src/nonRoot_game/assets/client-sbs-zipdepth-models.tar.zst`

The archive is a standard TAR containing complete `.tflite.model` files under the exact logical
filenames in the table above. One Zstandard frame compresses the complete TAR so the compressor can
exploit redundancy across the three static graphs. There is no base/delta encoding, XOR transform,
custom model representation, or model reconstruction step. The Java manifest maps each graph to
its TAR entry and records its expected SHA-256.

The deterministic TAR/Zstandard archive is 11,419,417 bytes (10.89 MiB), SHA-256
`720c0811aa30312c8d991b350587632f1341827d6fccfc08d6febffce6603318`. Android stores the
compressed asset directly. Retired DA-V2,
MiDaS, and DepthART archives remain outside Android source sets under
`tools/model-sources/retired-client-sbs-archives/`; they are not packaged in any APK.

As soon as the stream's renderer chooses its immutable aspect contract, a low-priority background
thread uses the Zstandard JNI decoder to scan the TAR stream, writes only that complete TAR entry
under `code_cache/client-sbs-model-assets`, and verifies its SHA-256. Staging runs without loading
LiteRT, creating an EGL context, or submitting GPU work. A staging failure leaves Normal and
Host SBS available. Speculative staging does not prune a
different aspect bucket. UI-side admission and request deduplication use a separate short lock;
they never acquire the cache-integrity lock held through extraction, hashing, and publication.
Authoritative first-use initialization takes that worker-side cache lock,
revalidates a speculatively staged file once before trusting it, prunes obsolete or incomplete
staged graphs, and gives LiteRT the verified read-only file. The three current manifest-qualified
aspect files remain on disk after they have been extracted; selecting A, then B, then A does not
delete A merely because another bucket was selected. Each current file is 12,347,556 bytes, so all
three occupy 37,042,668 bytes (35.3 MiB). Retention is a filename/manifest whitelist, not permission
to trust unverified content: existing digest validation and atomic publication still apply.
Later authoritative reuse avoids repeating an already completed digest check.
Zstandard decompression is sequential: selecting a later TAR entry on a cold cache must
decompress the preceding stream even though those earlier files are not materialized. The verified
cache avoids that work on later use.

The selected LiteRT model and compiled GPU delegate remain resident for that stream session after
the first Client SBS activation. 2D, Host AI 3D, Game 3D and Movie 3D submit no Client SBS inference work, but
retain the idle engine so returning to Client SBS has no model reload or compilation stall. Full
stream teardown closes it. A process-wide ownership guard permits at most one Client SBS graph to
be compiling or GPU-resident, including during context recovery and deferred native teardown.

All three public contracts are packed Float32 NHWC RGB `[1, H, W, 3]` to packed Float32 BHWC depth
`[1, H, W, 1]` in shared GL buffers. ZipDepth uses the original `base` checkpoint and learned
convex upsampler, not `base_npu`. Its exact tail is lowered to standard operators, one grouped
convolution is densified, and its global-context
weighted reduction uses an algebraically equivalent 1024x/1024x scale to avoid Adreno FP16
flush-to-zero. Four bias-free linear decoder projections run before their bilinear resize
operators. Four independent nine-output mask convolutions feed the convex tail's four softmax
groups directly. Every graph has 165 operations. Embedded ImageNet normalization consumes the shared
raw `[0,1]` RGB input, and the output is nonnegative high-is-near relative inverse depth.

All three aspect graphs use the same native path. Downsampling integrates the exact source-cell
overlap of each model texel; when either axis is genuinely upscaled it uses pixel-center bilinear
sampling instead. Portrait aspect-fit resolves reflected padding per source cell. HDR conversion is
applied before spatial integration. The model-input render remains an RGBA8 staging texture before
packed Float32 GL input, LiteRT OpenCL
inference, packed Float32 GL depth output, and GLES depth/profile/reprojection. The packaged graphs
insert `DEQUANTIZE` nodes between FP16-stored
weights and the unchanged Float32 graph contract; the GPU delegate can fold those constants into
its internal representation. They use `AUTOMATIC_FP16` compute and report
`LITERT_OPENCL_FP16_GL_IO`. There is no CPU tensor copy or alternate inference backend.
Initialization rejects any packaged graph that is not completely delegated.

The static aspect-bucket design is based on physical Galaxy XR testing: the current Android GPU
delegates require static tensor shapes for complete acceleration. The earlier DA-V2, MiDaS, and
DepthART model-selection work, including rejected dynamic-shape and half-resolution experiments,
remains available as historical evidence in `docs/client-sbs-evaluation.md`,
`docs/client-sbs-dav2-fp16-bisect.md`, and `tools/model-sources/README.md`. Their archived model
families are not selectable, are not fallback backends, and are not present in the APK.

The original-Base ZipDepth graphs pass isolated Galaxy XR validation with complete delegation
in one OpenCL partition, CL/GL interop, and finite structured output. With LiteRT 2.3.0 Low,
the median output-ready times for the split-mask graphs were 7.928 ms at `672 x 384`, 9.904 ms
at `896 x 384`, and 10.226 ms at `928 x 384` in the offscreen natural-fixture comparison.
Live decode, reprojection and thermal qualification are measured separately.

Native initialization extracts and SHA-verifies the selected complete archive entry, verifies its
fixed tensor layouts, compiles it once, and allocates two GL input/output slot pairs from those layouts.
Per-frame code reuses that graph and those allocations; it must never extract, resize, or recompile
in the render loop. LiteRT performs its packed-to-internal conversion on the GPU. Production keeps
the public renderer contract packed
NHWC: a debug-only half4 external-buffer probe was slightly faster but reproducibly left output
pixels unwritten after a fresh refill, so it failed completeness/parity and its temporary runtime
probe has been removed. Debug and release both use the fixed Low GPU-priority hint; the former
ADB override and async runtime probe are also retired.
ZipDepth uses automatic internal OpenCL storage. ML Drift serializes OpenCL programs under the
app-private code cache. The model ID, full graph SHA-256, shape, execution policy, and LiteRT
version identify each cache. If compilation with caching fails, the worker retries without
program caching. The renderer and inference worker
exchange GL fences
across shared EGL contexts; model tensors are not mapped into Java or staged through CPU memory.
Complete one-partition OpenCL delegation is mandatory; partial delegation or CPU execution is an
initialization failure. There is no alternate model selection, inference backend, or live geometry
fallback. The required raw-R32F V2 conditioner, exact 1x fixed-point seed, 2x-horizontal one-correction
refinement, and packed compose initialize as one strict route. If any of them is unavailable or
later fails, Client SBS duplicates current mono color instead of exposing the seed alone or an older
or differently normalized geometry.

There is no production managed Java LiteRT interpreter, QNN/HTP delegate, CPU inference path, PBO
tensor readback, or Java depth-result worker. Native initialization requires full GPU delegation
and OpenCL/OpenGL interoperability. If that contract fails, Client SBS marks the backend
`Unavailable` and duplicates the mono image; it does not select another inference backend. The app,
Normal mode, and Host SBS modes must remain usable.

The inference worker owns native LiteRT creation, invocation, and destruction. Do not destroy the
engine from the renderer thread. Renderer-side failures must signal the owner thread to stop, while
releasing every frame-slot lease, inference claim, and GL fence exactly once. Native teardown waits
for a renderer-context finish acknowledgement; when context-loss recovery finds that EGL no longer
accepts the renderer's previous context, that loss stands in for the acknowledgement.

## Color/depth scheduling and input reuse

Negotiated host source tokens are carried through exact MediaCodec input PTS, output release
timestamps and the latched `SurfaceTexture` timestamp using two bounded primitive metadata rings.
They are copied with each of the existing two color-slot leases. Decoder resets, failed vendor
calls and surface handoffs retire the metadata epoch; renderer generation, output attachment,
transfer and the OES crop/orientation matrix must also agree before reusing presentation.
No decoder output is discarded by this optimization: compressed references and SurfaceTexture
drains continue normally. Only after a valid stereo presentation, with no inference or presentation
transition pending, may a newer proven source repeat skip model rendering/classification, native
decision mapping, matched-color copying and composition/swap. SceneCore retains the submitted buffer.

An identical encoder input can still have improving lossy reconstructions. For each new source,
the initial 500 ms after its first stereo presentation therefore continue ordinary color adoption
before buffer retention becomes eligible. This is a bounded quality heuristic, not proof of decoded
pixel equality; later codec-only refinement is held until changed input or a new IDR invalidates
the source token. Once settled, valid static retention has no expiry. Each proven repeat records
its latch time for the presentation watchdog.
Neither settling nor retention changes the real inference/comparison owner or Near thresholds.
Retention also requires one successful GPU-authenticated Near adoption for the current depth owner.
Every real inference or owner reset clears that confirmation. Allocated textures are insufficient:
rejected raw depth must continue ordinary GPU arbitration until valid comparison history exists.
A missing or reset-pending classifier disables this shortcut.
The Stats row `Host-proven repeats` counts this work avoidance separately from local Near decisions.
Transport-token wrap is rejected when the unsigned frame distance cannot exclude a full token cycle.

Every real Client SBS inference remains paired with the captured color slot that produced it.
Near-identical reuse presents current color with the committed depth, profile, conditioned disparity,
and warp while freezing all downstream history. It always compares with the retained real-inference
input, never the preceding reused frame. Content, valid ownership, and source ordering control the
reuse lifetime; there is no elapsed-time or callback-gap refresh. This prevents a series of individually
small changes from silently replacing the reference. A candidate outside the pixel-change
thresholds runs inference again.

The separate Exact-input/raw-model memoization tier has been removed. There is no equality-only
image/history reduction, retained native raw-output alias, or Exact Stats counter. Historical
measurements of that tier remain in [the evaluation guide](client-sbs-evaluation.md); they do not
qualify the current content-driven Near policy. Sustained moving-content quality and performance
must be evaluated with the current implementation.

Scheduling is readiness-driven rather than timer-driven:

- Depth inference has no FPS ceiling, thermal cadence reduction, or forced post-inference idle
  interval. Android thermal status remains telemetry only.
- Surface callbacks may coalesce to the newest decoded frame. The GL thread continues draining and
  latching pending `SurfaceTexture` frames while inference is busy so the decoder consumer does not
  back up.
- Both renderer-owned `SurfaceTexture` generations register on one urgent-display callback
  `HandlerThread`, never the creating thread's implicit Looper. Each registration carries an
  immutable token checked before and after the frame-state lock; surface replacement, live resize,
  HDR transfer commit, and terminal teardown invalidate older tokens. The callback only publishes
  the newest-frame metadata and queues GL work. Terminal teardown requests Looper exit without
  joining it on the UI thread. The thread is created once after renderer contract construction so
  its handler is final across context recovery; it remains idle in Normal/Host modes. This small
  idle-thread cost avoids a lazy-start race with surface registration and terminal teardown.
- A monotonic source-step approximation advances on every accepted decoder callback, including
  callbacks coalesced before one `updateTexImage()` latch. The callback sequence assigned to a
  latch is protected through `updateTexImage()`, preserving monotonic source identity across
  coalesced frames. Callback count is not a reuse-expiry clock.
- Decoder-drain admission yields to every requested presentation draw, including a ready result
  and the stale-depth deadline. Any already-queued drain returns without latching, callbacks retain
  only their newest metadata, and admission reopens at draw entry. Invalid surfaces still reject
  drains. This bounds progress
  to the running drain plus at most one queued drain even when callbacks keep arriving; a bounded
  queue alone would not provide fairness in the EGL owner's event-first loop. Surface invalidation
  closes admission, so drains cannot starve pause/resize work before the next draw.
- A single-flight inference claim prevents the worker queue from growing.
- There are exactly two native input/output tensor slots and exactly two matching full-resolution
  color slots. A capture, its public LiteRT tensors, and its eventual depth result always use the
  same slot index. Reuse adds no raw-output cache, concurrent inference, or result queue.
- The two slots allow one published color/depth state to remain active while the newest uncaptured
  frame is arbitrated. LiteRT invocation itself remains single-flight.
- The renderer submits the model-input fence before the full-resolution color copy. That lets the
  worker begin waiting on the same-slot decision while the renderer finishes capturing the matched
  color, without weakening their shared lease/generation identity.
- The fused classifier compares clamped model RGB with the qualified near owner's retained
  RGBA8 input. Packing and Near comparison share the fetched and clamped current RGB values.
  The native lazy-pack path neither writes nor reads the current tensor slot. Apollo's near bounds are
  literal: `16 x 16` tiles, medium absolute channel
  delta `>= 1/64`, strong delta `>= 0.20`, at most 10% medium pixels globally, at most 2.5% strong
  pixels globally, and no more than 75% strong pixels in any tile with at least 64 admitted pixels.
  The client also checks high-contrast changes spanning multiple tiles in the same reduction.
  Each tile with at least 64 admitted pixels contributes `max(strong - 4, 0)` to C. Reject Near
  when at least three tiles contribute, C exceeds 128 and `4 × C > medium + 64` across the grid.
  Medium includes strong pixels. This catches thin moving features while allowing up to two
  8 × 8 cursor footprints through this additional check.
  Every expected input pixel must be finite and admitted; malformed or incomplete evidence forces
  inference.
- A near comparison is eligible only in the same renderer generation, with presentable depth,
  a positive real-owner source sequence, a strictly newer positive candidate sequence, and a
  candidate capture timestamp that does not precede the owner's. Neither elapsed age nor the
  number of intervening callbacks forces inference. Reuse never commits new model-input history
  or renews ownership.
- The renderer alternates two model-sized RGBA8 targets. Each capture draws into the target
  outside the retained history, and the classifier samples both textures at the same coordinates.
  A real inference reserves its target for comparison when it submits the history commit. A single
  GPU invocation publishes the new owner only for a V2-valid depth field. Invalid or collapsed
  depth clears owner eligibility. Discard and near reuse leave the retained target in place.
  Generation and input-contract resets clear the owner and the retained target selection.
- Java applies a negative-only owner-order check using the newest real-inference capture. It
  cannot authorize reuse or infer GPU owner validity from Java history presence. Native still
  authenticates a fresh decision for every candidate; an old token cannot authorize another input.
- When packing is lazy and Java has ruled out a reuse decision, the classifier stages the
  model-input history transaction without dispatching the pack/classify or decision shaders.
  Native packs the fenced model texture for inference. The resulting depth still controls
  whether the pending input becomes the next reuse owner.
- The worker waits on the input fence and reads only a client-local, integrity-checked 32-byte
  decision record. Its final word classifies reuse, content rejection, invalid ownership, or
  invalid evidence without adding another map or synchronization point. Retired Exact tag 3 and
  retired reason values 3, 4, and 10 cannot authorize reuse. This record
  never crosses the network.
  Buffer identity/allocation/range changes and map/unmap failures disable further decision reads
  for that engine lifetime and fail open to LiteRT. A stale token, malformed record, or explicit
  infer decision affects only the current frame, so later valid records remain eligible. This tiny
  CPU map is an Android implementation difference from Apollo's CUDA conditional graph and must be
  measured for stalls on Galaxy XR; no image or tensor is read back to CPU.
- On near reuse, native skips LiteRT and returns a flushed fence through the normal per-slot ownership
  protocol. The renderer activates the current color but freezes model-input history, the
  adaptive camera, profile, conditioned disparity, and cached warp at the last real
  inference.
- Native compiles an optional pack shader once. When available with the classifier, it packs only
  on INFER, including malformed/stale decisions, map/unmap failure, content rejection, and invalid
  ownership. It clamps RGB to `[0,1]` and flips GL row `y` to tensor row `H-1-y`, exactly like the
  eager packer. If lazy packing or the classifier is unavailable, the renderer keeps eager packing.
  The shared model texture stays immutable through worker completion and history commit/discard.
  A commit reserves that texture for comparison without a full-frame copy or a CPU readback.
- An inferred result is adopted only after its output fence is ordered,
  depth/profile processing succeeds, and the history commit is submitted. Only then is the
  single-flight claim released and the next callback-backed frame allowed to arbitrate. This makes
  the reuse owner unambiguous across renderer and inference contexts.
- After an adoption, the renderer queues the next capture from a GL continuation validated against
  both generation and output attachment. The adopted pair therefore returns through its EGL swap
  before the next full-resolution color copy/model submission begins. Callback-driven no-swap
  drains still latch and capture when no newly adopted pair is waiting for presentation.
- Shared-context fences order input production, inference output, and GPU postprocessing without
  blocking the GL thread on normal operation.
- Each adopted real pair or accepted reuse is rendered directly into the EGL default framebuffer
  once, followed by one swap. There is no packed SBS offscreen texture or repeated packed-frame
  blit. Callback-driven drains with no adoption perform no draw or swap; SceneCore retains the last
  submitted buffer.
- The prior packed pair remains eligible through exactly 250 ms from its matched color capture.
  On motion after proven static repeats, measure that display deadline from the latest proven
  repeat latch while the owner, source ordering, metadata epoch and transform remain valid.
  An unproven delivery cannot extend this deadline. The original inference age and comparison
  owner stay unchanged. After the deadline a single draw swaps current OES color duplicated
  flat, and later callbacks keep flat color live until a sufficiently fresh result is adopted. This
  fallback does not release slots or change depth, profile, camera, or comparison history.
- The active color-slot lease remains renderer-owned until the next adoption. The newer color takes
  ownership before the superseded lease is released; no offscreen SBS cache owns rendered pixels.

The client cannot reproduce Apollo's exact DDup admission because MediaCodec/SurfaceTexture does
not expose Desktop Duplication present IDs, dirty/move rectangles, or host route authority. Its
near-identical branch therefore authenticates decoded-pixel similarity, monotonic source identity,
generation, and valid retained depth ownership. Host DDup exact-copy/idle/route decisions could be followed
exactly only through the separately negotiated optional extension described above; legacy hosts
remain on the local path.

Busy claims, occupied mailboxes, or unavailable color slots drop capture opportunities while the
last submitted output remains retained; they must not create an unbounded queue or detach depth
from color.

Fence ownership is part of the slot contract:

1. The renderer renders model input and publishes the client-local decision (also packing eagerly
   when native lazy packing is unavailable), then transfers a nonzero
   input-ready fence and any nonzero previous output-consumed fence for the same slot to native.
2. Native first waits on and deletes the current input-publication fence, then maps and authenticates
   that exact decision record. It waits on and deletes the prior-output/slot-reuse dependency only
   afterward; both dependencies must succeed before either reuse or LiteRT inference. Native
   returns a new ready fence owned by the caller.
3. For real inference, the renderer orders the ready fence, dispatches output
   reads and history commit, then creates a new output-consumed fence. Near reuse and unread/discarded results retain the
   ready fence itself because no renderer read of that output buffer was submitted.
4. Slot reuse transfers that consumed fence back to native. Shutdown transfers the newest final
   consumer fence for both slots to the inference worker for bounded teardown.
5. A slot receives a previous output-consumed fence only while native has returned a ready fence
   for it that has not been consumed back. The input-ready fence of a capture that failed before
   reaching native stays only as that slot's teardown dependency; the next run on the slot
   supersedes it.

Never delete a transferred fence twice, reuse a slot without its consumer fence, or close the native
engine from the renderer thread.

## Adaptive Client SBS Depth Coordinate V2

Client SBS has one manual depth control, its
[3D strength](#shared-stream-behavior). Client geometry consumes the
original ZipDepth raw high-is-near field directly. It follows the current Host AI linear adaptive
coordinate structure and the Host/Game slope-conditioning and inverse-warp design. The former
normalized P2/P98 stretch, subject recentering, Bestv2 polynomial, shot-latched camera,
nonlinear far/near curve, soft fourth-root container, and adaptive pop do not participate in
reprojection. Pop is the viewer's Client AI 3D strength: a uniform of the first conditioning
pass, so a change needs no new program, and at 1.75 it multiplies each coordinate by the
same Float32 value the former compiled-in constant did. A second uniform adds the normalized placement adjustment before gain and clipping.

Original ZipDepth Base does not share the host hybrid model's output units. Each immutable graph
therefore carries one positive, offline-fitted raw-coordinate scale, retained as its adaptive
amplitude floor:

| ZipDepth graph | V2 raw-coordinate scale `s` |
|---|---:|
| `672 x 384` | `0.04864449` |
| `896 x 384` | `0.04707071` |
| `928 x 384` | `0.05421491` |

The scales were fitted independently from 192 paired frames across eight clips. For each clip, the
host hybrid prediction was exact-area resized to the ZipDepth graph, both producers were centered
on their first-frame arithmetic means, and a through-origin least-squares fit matched
`(zipRaw - zipMean) / s` to `(hostRaw - hostMean) / 2.25`. The manifest rejects a missing,
non-finite, or non-positive scale. `tools/calibrate-zipdepth-v2-scale.py` reproduces the fit and
rejects incomplete pairs, non-finite fields, unexpected shapes, or reversed polarity. These are
model/graph calibration constants, not permission to copy the host's `2.25` raw scale onto original
ZipDepth and not proof that the two model families produce identical depth.

Those fits used historical source-PyTorch FP32 predictions with the former 3x3-footprint model
resize and RGBA8 quantization. The current client uses exact-area preprocessing and LiteRT's
automatic FP16 GPU execution. The inherited values are starting amplitude priors, not a new
qualification of the adaptive floor policy on that runtime. Recalibration needs paired current
inputs/outputs for every graph, with checks of floor activation, normalized relief, and temporal
zero/scale behavior. Saved predictions without matched source clocks can audit raw statistics but
cannot qualify the source-time controller. Preserve the current values until such evidence
supports a change.

The amplitude prior and raw-unit collapse validity deserve model-specific checks. Display-space
parallax and slope limits, artistic pop, and time-domain controller rates are separate policies;
a different model does not by itself justify copying new values into those controls.

Each complete finite, noncollapsed field supplies the arithmetic mean of all raw output texels
and separate geometry P05/P95 bounds. The geometry histogram has 256 bins over the same exact
finite raw extrema; P05 is the lower crossing-bin edge and P95 the upper crossing-bin edge.
These are histogram estimates, not sorted percentiles.

With graph calibration `s`, the targets are `zeroTarget = mean(raw)` and
`DTarget = max((P95-P05)/2, s)`, with `kTarget = 1/DTarget`. The floor keeps small depth contrast
from automatically earning full stereo strength; it is a model-specific artistic amplitude
reference, not physical game-depth calibration or a measured noise floor.

The first valid field with a positive source-observation timestamp initializes zero and inverse
amplitude immediately. Later strictly advancing observations use the Host controller:

```text
alpha = 1 - exp(-dt / 0.5)
kNew = k * exp(clamp(alpha * (log(kTarget) - log(k)), -log(2)*dt, +log(2)*dt))
zeroNew = zero + clamp(alpha * (zeroTarget - zero), -dt/kNew, +dt/kNew)
```

Inverse amplitude can double or halve once per second; zero moves at most one normalized-depth
unit per second. The GPU consumes a split 64-bit microsecond clock from the matched color lease's
capture timestamp. This is Android's local decoded-source observation clock, not authenticated
host capture time. Inference completion, draw/swap time and callback count cannot spend adaptation
time. Zero, repeated or regressed timestamps cannot authorize adaptation. Invalid depth or an
interruption disarms timing while preserving established zero/scale; the next valid observation
rearms without spending the missing interval. A source gap over 250 ms has the same rearm behavior.
Near reuse dispatches no controller work and freezes the complete geometry tuple. Input-domain,
model, renderer-generation and explicit resets clear the controller. The client has no scene-cut
detector: after an abrupt content change the same rate-limited controller follows the new field.

For a finite raw sample `d` and the current zero/inverse amplitude, the pointwise mapping is:

```text
c = (d - zero) * k
requested = pop * 0.00375 * (c + zeroAdjustment)
p = clamp(requested, -0.04, +0.04)
```

The hard signed bound is independent of strength. Moving zero translates unsaturated pointwise
placement without changing relative relief at fixed scale; adapting scale changes that relief.
Neither the model floor nor source-time filtering guarantees invariance to arbitrary per-frame
model gauge changes. Relief, temporal pumping and foreground framing require measured validation.
The source-aligned `R32F` ZipDepth output feeds the raw V2 conditioner directly. The one-texel
profile publishes the adaptive zero, raw mean, inverse amplitude and geometry readiness together.
The shader subtracts the zero from raw depth at full Float32 precision and maps the result to
bounded parallax.

Two GLES 3.1 dispatches condition the production fields. One 64-lane workgroup per column builds
the vertical envelope and writes the `R32F` intermediate. One workgroup per row builds the
horizontal majorant and writes the linearly sampled `R32F` parallax. Each lane scans a contiguous
chunk. The workgroup merges chunk endpoints with the original repeated Float32 decay, then scans
each chunk from its merged boundary. Shared memory holds the line scratch, and image/texture
barriers publish each output. Fields with a dimension above 928 use the four-pass serial path
with an `RGBA32F` vertical envelope texture.

Vertical upper/lower envelopes use a step of `2/W` and combine as `0.75 * upper + 0.25 * lower`.
The horizontal result is the least majorant `max_s(v(s) - 0.5 * |x-s| / W)`. This bound makes each
eye mapping contractive. Starting from `x0 = u`, the map shader executes at most 11 updates: left
`x[n+1] = u - p(x[n])`, right `x[n+1] = u + p(x[n])`. It mirrors the host's exact-settle exit when
both paired-eye next coordinates equal their current coordinates; there is no epsilon convergence
shortcut, and a non-settled sample still executes all 11 updates.

The seed pass follows that exact host iteration schedule at one texel per source-aligned depth texel
and stores small signed left- and right-eye source displacements in red and green of a linearly
sampled `RG16F` map. A second `RG16F` target is 2x in the horizontal axis and 1x in the vertical
axis. Each refined texel bilinearly samples the exact 1x seed, reconstructs both source positions,
and performs one more paired-eye fixed-point correction against the conditioned `R32F` parallax
field. The full-width packed-SBS draw then consumes the refined cache and request-resolution matched
color. Its steady per-output cost remains one warp-map lookup plus one color lookup; refinement runs
only when a real inferred raw result is postprocessed or the viewer changes either axis, and
near-identical reuse freezes both caches. A strength change rebuilds the conditioned field and both
caches from the raw depth and profile the renderer already holds; it runs no inference and leaves
the adaptive camera and the reuse reference as they were.
The live
renderer compiles no seed-only, Bestv2, or frontmost-probe geometry fallback. Direct/full-resolution
`R32F` inversion and a blind 2x-by-2x 11-step map remain deferred experiments.

For the `672x384` graph, the exact seed is 258,048 fragments, 0.98 MiB, and at most 5,677,056
conditioned-parallax samples per changed depth. Its `1344x384` refined target is 516,096 fragments
and 1.97 MiB. The one-correction pass adds 516,096 `RG16F` seed lookups plus 1,032,192 `R32F`
parallax lookups, or 1,548,288 logical texture samples. Both maps together occupy 2.95 MiB, and the
strict build performs at most 6,709,248 parallax samples plus those seed lookups. This is far below
the 22,708,224 parallax samples of a blind 2x-by-2x 11-step solve, while halving the horizontal
interpolation interval where warped knots cause serration. These are analytical shader costs, not a
claim of proportional latency: the September 4 4K trace already reached thermal status 4 with
69-98% GPU-busy windows, so the refined route still requires same-clip sustained device validation.
`RG16F` itself is not the likely visible serration source: within the `+/-0.04` container its worst
rounding error is below 0.06 source pixel at 3840-pixel eye width.

Every raw output texel must be finite and nonnegative, the raw field's population standard deviation
must exceed Apollo's `1e-6` collapse floor, the adaptive zero/scale must be valid, and every
conditioner/seed/refinement/compose stage must succeed. A violation publishes current mono color
duplicated flat and never applies the 1x seed alone, old geometry to the failed frame, or a legacy
mapping. An invalid or collapsed result preserves the established adaptive zero/scale, disarms
its clock and presents flat. The next usable field rearms timing;
it initializes geometry only if no camera has yet been established.
Near-identical reuse is the
whole-geometry freeze exception and remains subject to the fixed-owner content and validity checks
above. An invalid or collapsed result invalidates the cached geometry owner, so the next
accepted candidate must run real inference again.

The raw P05/P95 geometry statistics supply only the adaptive amplitude target. The client keeps
no other normalization range, normalized depth field or temporal depth filter.
Subtitle and foreground-ROI plane conditioning are absent from the client
conditioner: Host uses OCR-derived temporal pixel masks, while Game uses native depth/UI resources.
The client shares their linear bounded geometry and warp structure without claiming equivalent
depth sources, native UI evidence, or direct per-output-pixel inversion. See the current
[three-path audit](client-host-sbs-parity.md) for those remaining differences.

## Depth health

The client has no scene-cut detector. The companion host replaced its shot-latched camera with a
continuously adapting zero plane and amplitude, and the client uses the same continuous camera, so
no client decision depends on recognising an editorial cut. The model-input texture carries only
area-resized, tone-mapped SDR RGB; its alpha is opaque and unused. The model draw disables and
restores GL dithering so the RGBA8 reference that Near reuse compares is quantized
deterministically.

Each real inference runs six compute dispatches on the returned raw field. The first three clear
scratch, reduce raw extrema and per-workgroup mean/M2 moments, and fill the geometry histogram.
The resolve workgroup merges those moments in parallel and builds the cumulative histogram in
shared memory. One lane publishes completeness, the mean, collapse and P05/P95. The last two
dispatches write the gated, source-aligned raw `R32F` field and publish the updated adaptive-camera
profile. Near reuse skips all six.

Validity has two levels, published as two bits of one GPU frame-state word:

- *Complete*: every expected output texel is finite and nonnegative. One NaN, infinite or negative
  texel rejects the whole field.
- *V2-valid*: the field is complete, its population standard deviation exceeds `1e-6`, its
  P05/P95 bounds are valid, and the adaptive camera accepted this source observation.

Only a V2-valid field marks the profile ready and feeds reprojection. Any other field publishes
a not-ready profile and presents current color flat; it preserves the established adaptive
zero/scale and disarms the camera clock. An incomplete or collapsed field is also written to the
raw depth texture as zero. The near-reuse commit reads the final frame-state word on the GPU
to publish eligibility for the retained model-input texture.

The classifier is an optional reuse component, not a depth-pipeline readiness gate. If it cannot
be created or fails at runtime, Client SBS continues full inference and reprojection with eager
tensor packing and no reuse.

Each private depth/disparity processor uploads its immutable sampler bindings, tensor/output
dimensions, packed FP32 stride and coordinate calibration once when its programs are created.
Per-frame uploads are the source offset and the source timestamp. Resets preserve the immutable
uniforms; context recreation creates and initializes new programs.

Depth-health Stats are observations, not geometry inputs. While Stats is visible, a tiny
asynchronous copy of the 64-byte GPU state runs every five postprocessed raw observations. When
Stats is hidden, neither the copy nor its GPU-to-CPU map runs. Its enabled poll is
nonblocking. The state holds the frame-state word, cumulative counts of incomplete fields and of
complete fields rejected as collapsed, the valid-sample count, the adaptive zero, current mean,
active and target inverse amplitude, raw P05/P95 and the source clock. A
temporarily missing health sample must not stall or disable depth.

## Surface and lifecycle ownership

The central contract is:

> Whoever owns presentation supplies the initial `Surface` through
> `MediaCodecDecoderRenderer.setRenderTarget()` before codec setup, and supplies every live
> replacement through the guarded `MediaCodecDecoderRenderer.setOutputSurfaceAsync()` transaction.

Mode switches are guarded asynchronous surface handoffs. Keep the decoder target, SceneCore surface
size/stereo mode, renderer generation, and entity visibility synchronized. A stale callback from a
previous generation must not retarget the decoder or publish a depth result.
Register the mode owner before validating its target or closing the decoder gate. A failure before
the host request is queued releases that owner, preserving the current mode and allowing another tap.
Ordinary live binds run on one decoder-owned serial worker, never the UI thread or the urgent
frame-rendered callback thread. Each decoder handoff is bounded at two seconds, and the two-bind
Host resize shares one two-second end-to-end deadline. Timeout invalidates the decoder request
epoch, and an uncancellable native call that returns late restores the retained previous target
while it still owns the codec-recovery lock. The worker checks that absolute owner deadline after
the native call returns and before publishing the new Java render target, so a delayed main Looper
cannot convert a late vendor success into an unowned surface switch. Initial pre-configure
surface selection remains synchronous because `MediaCodec.configure()` needs its final target.
Unexpected GL context recovery is the other deliberate synchronous exception: it parks and
reasserts the persistent dummy before the GL thread releases the retired BufferQueue, while
lifecycle cleanup serializes through the same codec-recovery lock before releasing either target.

On crossings into or out of Client SBS, keep SceneCore's last submitted picture and its current
stereo/shape interpretation visible while MediaCodec crosses its recovery barrier, parks on the
persistent dummy, and binds the replacement producer. A failed park therefore leaves the old
picture visible. Entering Client SBS commits the new SceneCore interpretation only after a fresh
decoder IDR has produced a packed EGL buffer that survives the renderer's swap proof; leaving
Client SBS commits it at the fresh direct-output edge. Direct producer size changes retain their
existing eager hide because they do not have the Client SBS producer-ownership gap.
When an inactive Client mode's saved quality differs from the live stream, fuse that request into
the entry: retain the old picture and interpretation, await the authoritative `0x3008` ACK, then
perform exactly one decoder/surface handoff at the ACKed geometry and the same packed-swap proof.
Publish the ACKed quality before the mode so the settings callback cannot start a second request.
A Client tuple that cannot apply live reconnects before any presentation handoff, including on
regular Sunshine/Apollo hosts. Before entering Client, compare the target against the existing
renderer's immutable graph and crop contract even when the target already matches the decoder.
A live resize in a direct mode can change the decoded aspect while the paused renderer keeps
its original graph. The same pre-transition decision applies to every target mode: a
Normal/Host AI switch must not ACK an interim current-mode tuple and overwrite the target mode's
saved resolution before reconnecting into it.
The Client-entry GL thread holds its mandatory initial draw until that fresh decoder callback, so
the EGL owner cannot submit an empty first buffer over the retained SceneCore picture.
Decoder output and the first matching packed swap can reach the UI thread in either order.
Commit when both proofs match this transition. Start the packed-swap watchdog at the decoder
output edge only if swap proof is still missing.

Crossing Client SBS ownership or a live Host AI/Game packed-size boundary changes the decoder
target or encoded dimensions. Before those transitions, close the compressed-frame gate and flush
MediaCodec through its all-thread recovery barrier. After the replacement surface is bound, request
a new IDR and admit only a serial-newer IDR before reopening the gate. Game retains ordinary
capture dimensions while its validated packed stream may be wider; Movie's picture-format choice changes only SceneCore
interpretation and aspect.

On destroy or mode exit:

- Stop new Client SBS captures.
- Let the inference owner thread close native LiteRT.
- Perform terminal worker joining and retained-engine close retries on a background coordinator;
  never block the Activity/UI thread on `awaitTermination()` or a cleanup-thread join. Post the
  dependent SceneCore/surface release and reconnect callback to main only after native cleanup
  succeeds.
- Release pending and active color leases and delete owned fences/GL resources.
- Detach/release the old decoder surface only after the replacement target is ready.
- Cancel delayed render retries so they cannot resurrect a destroyed renderer.

## Reconnect and saved-view contract

The host's `/serverinfo` response is the authority for whether a stream session exists. Artemis
does not duplicate the host's disconnect grace period with a client timer. Apollo-3D advertises a
generation-scoped `hostsessionid` element (including value zero while idle); its presence is the
capability bit and its nonzero value remains mandatory for exact resume/cancel protection. Regular
Sunshine and Apollo omit that element, so they use the standard GameStream running-app identity for
resume and the standard tokenless cancel request. Absence is not equivalent to an advertised zero.

- A new host session restores that app's saved settings on that PC and always starts in **2D**
  (`NORMAL`), with 2D's saved stream quality. It does not continue the presentation mode the app
  last used; each mode's saved quality remains available when the user selects it. An app without
  a saved profile inherits Global Settings. The new active-session record receives fresh ownership
  and generation identity, and its recorded mode is 2D. A Resume request that no local session
  record confirms is such a new session and also starts in 2D.
- Resuming the same host session/app, including an automatic in-place settings restart,
  starts with the last successfully applied presentation intent and that mode's saved stream-quality
  tuple. A live mode switch becomes durable only after its surface handoff (and transition IDR when
  required) succeeds.
- Restored Game intent starts mono and requires fresh source proof before widening; restored Movie
  intent starts with its format reset to 2D.
  Neither saved identity proves current stereo content. Legacy Raw restores Normal.
- Panel height is durable per machine and is restored independently of presentation mode.
- A settings restart snapshots the live quad before SceneCore teardown and transiently hands its effective
  height plus real-world pose to the replacement Activity. This preserves both physical size and
  apparent size from the user's chosen distance; pose is not made a durable cross-session setting.
  While Cinema View is applied, the handoff also carries the height and pose that Exit Cinema
  restores, so the replacement resumes Cinema View and the durable per-PC height stays the
  pre-Cinema height.
- Transport, authentication, and pre-frame startup failures preserve the last successful saved mode.
  Restoring its intent never supplies current host, stereo-source, or gamma proof.

The video receiver applies a 10-second silence deadline from startup and from each accepted RTP
packet, including after a partial first frame or successful playback. Poll timeouts and rejected
packets cannot extend it. A separate 10-second deadline from the first accepted packet limits
startup without a complete keyframe even when fragments keep arriving. The protocol has no idle
signal for custom hosts intentionally sending a static image at 0.1 FPS or slower.

An unexpected control-transport disconnect or loss of video traffic during an established stream
automatically resumes the same session while the Activity remains foreground. A local ENet service
failure uses the transport-disconnect code even when the local socket error is positive. The
original error stays in the log. Host termination messages keep their own reason codes. Recovery reuses the
ordinary native-stop, asynchronous XR/surface-release, and in-place Activity recreation path. It
keeps the established Resume request, saved mode/quality, and captured view pose; it does not apply
staged settings, cancel the host application, or fall back to a fresh launch. Restored Game and Movie
still follow the source-proof and 2D-interpretation rules above. The existing HTTP startup retry
loop runs first; subsequent transient transport/time-out or HTTP 503 failures may schedule another
attempt with 1/2/4/8/8-second backoff, up to five attempts. The budget resets only after a decoded
frame followed by ten seconds of connected foreground playback. This is a retry budget, not a
decision that the host session has expired; fresh serverinfo remains authoritative. A changed or
ended session, authentication refusal, host-session contract violation (stage failure -200),
graceful host termination, protected content, or decoder/conversion failure remains terminal. The
dock's Disconnect action and the startup spinner's Cancel remain available. Quit while a reconnect
is scheduled or held, or after a native start failed behind a successful launch, still sends the
host's cancel request once, and only while no other connection holds the host-session transaction. Explicit exit, backgrounding while the device is awake, or destruction cancels
pending recovery; lifecycle events belonging to the actual recreate operation cannot finish its
replacement. No internet validation requirement is imposed on local-network hosts.

Loss of the device's default network is that same transport loss, reported at once instead of after
the ten-second control timeout; Apollo drops a silent peer sooner, so waiting cannot save the stream.
A recovery scheduled without a network skips its backoff, and any recovery holds before surface
release and recreation while no default network exists, showing that it is waiting for Wi-Fi; the
returning network releases it immediately instead of spending attempts offline.
Game checks for confirmed device sleep on screen-off and pause, with stop as a fallback. Either
signal can arrive first. A pause while interactive leaves playback alone. Sleep during an established
or recovered stream starts normal asynchronous disconnection before XR stop observers run, releases
held input, and finishes Game without sending Quit. Surface and HTTP callbacks from the stopped
attempt cannot start a new stream or reactivate controls. Debug builds log a single main-thread
stack if a confirmed sleep transition is still pending after three seconds.

Sleep while automatic recovery is scheduled, or before its first rendered frame, keeps Game.
An interrupted attempt stops. A pending restart waits even if Wi-Fi returns before Android stops
the Activity. Once Game is back in the foreground and the device is interactive, start, resume or
screen-on continues the held restart exactly once within the original budget. This also covers a
quick re-wear where pause is followed by resume without stop. Fresh serverinfo still decides whether
the session exists. An expired or replaced session ends automatic recovery and returns to the PC
library with a message. A manual request shows the specific refusal. Neither path launches a new
session or cancels the current one.

The host's current running-app identity must travel explicitly through the Game intent; elapsed
client time is not a resume decision.
A typed `HostSessionLaunchRequest` carries Start, Resume, or explicitly confirmed Replace authority
from the library to the connection worker. Resume and Replace validate the original app identity
and, for Apollo-3D, the original token against fresh serverinfo before mutating the host. Start never
sends `/cancel`: on the custom host advertising the token contract, `/launch` atomically rejects
active streams and pending handshakes while permitting replacement of an idle retained session.
Standard Sunshine/Apollo still require idle app state before Start. Resume rejects a changed or
expired session instead of silently launching with old preferences. Replace cancels only the
captured session; after successful cancel, its retry authority becomes Start. Standard hosts use
app identity and tokenless cancel. Their protocol cannot detect a same-app generation
replacement without a token. Successful establishment replaces the Activity's launch request with
Resume so settings restarts and Activity recreation cannot replay replacement authority.

`PresentationMode` is the shared saved intent identity; current Movie picture interpretation is
separate transient presenter state. The per-app/per-PC settings profile owns the successfully applied
intent;
`XrViewStateStore` stores only per-PC panel height. Existing Normal/Host AI/Client AI identities and
height keys remain unchanged. Game and Movie add independent identities. Legacy Raw is retained for
data compatibility but normalized to Normal on startup, including startup overrides and reconnect.
Migration copies only compatible Raw quality into an absent Movie profile, preserves the old Raw
map and all session/resume identity, and records `raw_mode_migrated` on the next atomic write so a
later Movie reset cannot resurrect old quality. This does not reset preferences or pairings.

Live-quality state remains logical `W x H` in the client. On an extension-capable Apollo-3D host,
the `0x3007`/`0x3008` boundary carries base `W x H` control geometry. Host SBS AI performs its
packing inside Apollo; Game and Movie do not inherit legacy Raw's desktop width multiplier.
MediaCodec recovery state instead retains the actual encoded dimensions: packed/capped Host AI,
exact `2W x H` for packed Game, and ordinary mono encoding for 2D, waiting Game, Movie and Client AI.
On a regular Sunshine or Apollo host, every stream-quality change follows the standard
commit-and-reconnect path, and automatic headset-panel-rate following is disabled because there is
no live video-mode control/ack contract.

Atomic presentation protocol v2 reuses reliable control types `0x3007`/`0x3008` only when the
client advertises Moonlight feature `0x08` and Apollo advertises host feature `0x20000000`. Its
little-endian request body is exactly 20 bytes:
`{u8 version=2, u8 desired_mode, u16 flags=0, u32 request_id, u16 source_width,
u16 source_height, u32 fps_x100, u32 total_wire_bitrate_kbps}`. Its ACK body is exactly 28 bytes:
`{u8 version=2, u8 status, u8 applied_mode, u8 flags=0, u32 request_id,
u32 state_generation, u16 applied_source_width, u16 applied_source_height,
u16 exact_encoded_width, u16 exact_encoded_height, u32 fps_x100,
u32 effective_encoder_bitrate_kbps}`. A mode/geometry-changing request closes the decoded-output
gate before it is sent. The client commits it only after a matching, newer applied generation and
a fresh frame at the ACK's exact encoded raster (plus the packed-swap proof for Client SBS). An
FPS/bitrate-only request may settle directly from that ACK, without a new decoded-frame proof, only
when there is no mode transition or logical source-geometry change and the ACK raster exactly
matches the decoder's current output. Failure or ambiguity reconnects without a fire-and-forget
rollback packet.

Compatibility is deliberately asymmetric:

| Client / host | Presentation-control behavior |
|---|---|
| Current Moonlight 3D / current Apollo-3D | Atomic v2 for every live quality request and OFF/AI wire-mode crossing; negotiated GameProviderV1 adds guarded Game mono/packed modes |
| Current Moonlight 3D / upstream/original Apollo or Sunshine | No proprietary presentation controls; stream-quality changes use the standard reconnect path |

Older Moonlight 3D clients and pre-v2 Apollo-3D hosts are outside this compatibility contract.
There is no `0x3003` presentation command and no 12-byte request or 14-byte ACK fallback; live
presentation control is available only after mutual atomic-v2 feature negotiation.

This live presentation transaction is independent of offline whole-clip conversion. In particular,
the offline/online no-lookahead policy does not change these control packets or their ordering.

Artemis stores a settings profile separately for each app on each paired PC. Profiles contain shared
stream overrides, independent per-mode overrides, and the last successfully applied presentation
intent. Ending the host app or starting another app preserves these profiles; returning to the same
app on the same PC restores its profile. The stored presentation intent is continued only by a
resume; a new host session starts in 2D. The same app on another PC has a separate profile.
Global Settings remain the inheritance source wherever a profile has no override, and an override
is stored only while it differs from its current global value.

The settings hierarchy is **Global Settings → app on a paired PC → presentation mode**. Global
Settings supply defaults across apps and PCs. **App Settings** saves the shared choices for one
app on one PC, and each presentation mode within that profile saves its own quality tuple. Shared
app choices apply to every mode; a mode's quality override applies only to that mode in that app/PC
profile. Choosing another app, PC, or mode never overwrites its siblings' saved overrides.

Exactly one active-session record per PC owns the current app metadata, host session token, and
local generation ID used to reject stale panel writes. A new session receives fresh active ownership
while loading its settings profile. Retained profiles never authorize Resume, Replace, or Cancel,
and never prove that gamma or stereo content is active on a new connection. Existing valid legacy
current-session settings are retained as that app's profile on the next save, end, or start; migration
does not carry an old token or panel generation into a new session.

Each of the five presentation modes owns an independent stream-quality tuple: **resolution, frame
rate, and bitrate**. Changing one mode's tuple never changes another mode. In-session choices apply
automatically after a short debounce; there is no Apply button. Rapid choices within that window
coalesce into the final target. Gamma and live quality transactions are serialized, and settings
and presentation choices are disabled while a transaction is outstanding so an ACK cannot consume
a later edit. Live-compatible quality changes retain the guarded ACK and first-frame completion
paths. A failure releases controls and reports the last proven state without repeatedly resending
the failed target.

Selecting a mode whose saved or newly selected tuple cannot apply live commits the complete pending
session record and restarts into that tuple before any host presentation request or surface handoff.
Shared settings that require stream negotiation, such as HDR or codec, use the same automatic
restart. An interim mode ACK must not persist a new HDR/codec choice before the stream adopts it.
Committing the whole record ensures shared and other-mode choices survive Activity recreation.
The owned-stream restart disconnects only the stream, waits for native and XR resource cleanup,
and resumes the established session with its bound app identity and host token. It requires no
confirmation because it neither quits the game nor replaces a host session. A changed or ended
session is rejected by the existing Resume checks; automatic settings work must never bypass them
or fall back to Start, Replace, or `/cancel`. Actions that explicitly end or replace a game retain
their separate confirmation and ownership policy.

With no reconnect-only work, a same-tuple Game/Movie/2D switch remains live. Entering Game starts
mono; leaving packed Game uses a guarded transition back to the ordinary stream. The AI modes
retain their guarded wire-mode and decoder-ownership transitions. The Client SBS ZipDepth aspect
graph is derived from the pending Client SBS resolution and is not an independent setting. Movie's
manual format is not a saved preference and is not committed with quality or used to change stream
geometry.

The resolution ladder keeps its six established landscape choices first, then adds twelve common
phone/tablet source sizes. One explicit portrait counterpart for each of the eighteen landscape
choices follows by swapping `W` and `H`, for 36 choices in Global Settings. Each mode's compact
in-session subpane presents the original six landscape choices and their six portrait counterparts;
phone/tablet presets remain global choices rather than filling the contextual pane. If a mode
inherits one of those presets or another non-subpane size, the pane preserves it as the selected
Custom card until the user chooses a compact preset. `XrResolutionOptions` owns both orderings and
their IDs; the Android resource arrays mirror the Global Settings ladder. These are source/virtual-
desktop dimensions displayed in XR, not additional Android device targets. The compact
phone/tablet labels map to these exact landscape requests:

| Label | Source dimensions |
| --- | --- |
| Phone 18:9 | `2160 x 1080` |
| Phone 19.5:9 | `2340 x 1080` |
| Phone 20:9 | `2400 x 1080` |
| Phone wide | `2424 x 1080` |
| Tablet 1200p | `1920 x 1200` |
| Tablet 1600p | `2560 x 1600` |
| Tablet 4:3 | `2048 x 1536` |
| Tablet 4:3+ | `2732 x 2048` |
| Tablet 3:2 | `2160 x 1440` |
| Tablet 1640p | `2360 x 1640` |
| Tablet 1668p | `2388 x 1668` |
| Tablet 1668p+ | `2420 x 1668` |

The phone/tablet entries retain the existing Client SBS aspect handling: landscape input selects
the nearest packaged landscape graph and directly resizes to it, while portrait input uses the
reflected aspect-fit path described below. They do not add Client SBS tensor shapes. Host SBS
source-to-tensor routing is defined separately in the companion host's
[Host SBS contract](https://github.com/dcatcher9/Apollo-3D/blob/master/docs/host-sbs.md).

All portrait IDs are literal host/virtual-display requests; they do not toggle Android's
resolution-inversion option or rotate
the XR activity. Landscape/portrait crossings reconnect so the decoder can use a real
orientation-specific adaptive envelope rather than a synthetic `5120 x 5120` maximum. Resizes
within the current orientation remain live when that envelope and the active presentation
pipeline allow them. Client SBS aspect-fits portrait color into its landscape model with reflected
side padding and crops the matching padding from depth, avoiding a nonuniform portrait stretch;
that immutable crop/shader contract participates in the reconnect decision. The model-input area
filter divides its source-to-model ratio by the occupied `contentSize`, so a 9:16 frame is filtered
over the real portrait-content grid rather than the wider padded tensor grid. Every footprint tap
is reflected before the decoder transform; mirroring only the center is incorrect where a
footprint crosses a padding fold.

Mode switches validate the encoded raster against the live decoder envelope even for an unchanged
logical desktop. Use the negotiated Host AI fit and reserve exact double width for a capable Game
provider when the codec permits it. Check the actual ACK raster again before adoption. A decoder
without adaptive limits can reconfirm its current raster. An unsupported automatic Game widening
leaves the confirmed mono transport in place.

The settings truly shared by all five modes are **codec, video frame pacing, HDR, stream gamma,
Full/Limited video range, audio layout, and play audio on the host PC**. The App Settings pane
edits this shared set for the current app on the current PC, plus the current presentation mode's
bitrate, which each mode keeps separately. Global Settings provide the defaults
for both the shared set and the quality baseline inherited independently by each mode.

The factory baseline for a fresh install is **3840 x 2160 at 60 FPS, 200 Mbps, HEVC, HDR, Full
range, and latency pacing**, with stereo audio and host audio off. There is no global Raw packing
picker. Client SBS always uses ZipDepth. In-session **Use global defaults** inherits and automatically
applies the values currently saved in Global Settings rather than forcing this factory baseline,
clearing the corresponding saved profile overrides through the usual guarded commit. A mode row's
**Use saved settings** discards pending edits and restores that mode's durable app/PC values,
falling back to its current global values where no profile override exists.

2D, Game, Movie and Host AI 3D therefore begin with a durable **60 FPS ceiling**. Client SBS
defaults to **1920 x 1080 at 30 FPS with a 72 Hz panel preference**. A headset panel/thermal
transition may temporarily lower the effective on-wire rate to an offered rung, but it never
rewrites the selected ceiling; the host
automatically follows the panel back upward, at most to that ceiling, when the panel recovers. The
SceneCore presentation Surface advertises the durable ceiling rather than the temporary effective
rate so a recreated output swapchain cannot pin the panel at a throttled mode. Client SBS votes
`max(72, durable FPS)` and, while its durable ceiling is at most 72, also requests the advertised
72 Hz window mode at the current physical resolution. The window preference uses that mode's
actual rate (`72.00001` on Galaxy XR). The headset's display service rejected an unadvertised 60 Hz
refresh-only request, so the client uses an advertised mode and does not request a hidden mode ID
or an unadvertised window rate. If no matching 72 Hz mode is advertised, the previous window hints
remain in effect while SceneCore retains its 72 Hz Surface vote. This panel preference does not
raise the 30 FPS stream or inference cadence. Android XR
retains final control of the physical refresh rate. The scoped window preference restores the
previous window hints when leaving Client SBS, committing a higher durable ceiling, or destroying
the presenter; a temporarily capped ACK cannot keep a higher user ceiling pinned to 72. In Client
SBS the decoder writes to the renderer's offscreen `SurfaceTexture`; that input is not the
display-rate authority. The actual `SurfaceEntity` output receives the mode-aware durable vote
after every `getSurface()` replacement, committed presentation-mode change, and successful explicit
ceiling change. The input/layout holder remains neutral; only the external SceneCore output
receives the vote.

An ACK may clamp a panel-follow request below both its temporary rung and the durable ceiling—for
example ceiling 90, request 72, applied 60. That 60 is the effective on-wire rate only; dynamic
panel/host throttling never ratchets the explicit 90 ceiling downward. ACK-clamped geometry and the
requested total wire bitrate remain durable. Every explicit FPS selection is likewise a maximum:
an ACK below a direct 90 request or a direct lower ceiling such as 60 changes only the effective
on-wire rate and never lowers that durable ceiling. A mode switch without a target-mode quality
change requests the live tuple at the durable ceiling; only its wire request is capped to the
panel. A missing application ACK proves no applied
tuple, even when a matching fresh-IDR proves the requested geometry: the final FPS/bitrate clamps
remain unknown. The same fail-closed rule covers an unknown/future ACK status, `APPLIED` with an
unusable tuple, failure to adopt the host-authoritative geometry on the client, or any client resize
failure after the reliable host request was already queued. No decoder/surface resize transition
begins before a resolution request's valid `APPLIED` ACK. After receiving the authoritative,
possibly clamped geometry, the client starts exactly one post-ACK confirmation transition, adopts
that geometry behind its closed decoder gate, and opens the gate for a fresh IDR. Client SBS keeps
its previous packed SceneCore picture visible through this proof; direct producers retain their
established hidden boundary.
Its watchdog may issue bounded IDR retries, but only matching output from that generation may settle
and reveal the new geometry. A failed rearm, timeout, or post-ACK output whose dimensions
contradict the ACK follows the same hidden
mandatory-resync path, not the generic decoder-failure dialog. None may publish the previous tuple
as a rollback or settle the requested tuple as a live success.
An explicit `NEEDS_RECONNECT` response to a user-origin Client SBS resolution request has no local
surface rollback: the client keeps the old picture visible, commits the staged target through the
normal guarded settings path, and reconnects immediately. `INVALID`, `FAILED`,
automatic panel-follow, and non-Client-SBS refusals retain their established rollback handling.
Client SBS bounds its local EGL detach and exact-attach stages independently. Its packed-output
swap wait retains a longer fail-closed fallback while the reliable host outcome and decoder
transition are outstanding. A matching post-ACK decoder output then re-arms a fresh short window
and explicitly nudges the renderer for the same-generation, same-attachment two-draw presentation
proof; time spent waiting for the host ACK can never consume that proof budget. After draw one arms
the candidate, its second render request is queued behind the current EGL-swap iteration so an
in-draw dirty request cannot be coalesced before the first swap returns. When that authoritative
host/decoder boundary arrives during first-use model verification or delegate compilation, the
short proof watchdog polls while the backend remains explicitly `Initializing`, up to one
30-second initialization ceiling. Observing that cold backend become ready grants exactly one new
2-second packed-presentation proof window and nudges the renderer again; the combined cold path is
therefore bounded to 32 seconds. Already-ready, unavailable, and ordinary warm paths retain the
short watchdog, so the exception cannot hide a broken EGL/presentation transition.
A post-ACK Client SBS packed-swap proof at unchanged geometry has no resize transaction; it uses
the same two-second budget as the mode-entry proof and, on expiry, fails closed to the mandatory
resync while the old picture stays visible.
Before a persistent Client SBS decoder `SurfaceTexture` crosses any live-resize generation, the GL
thread unconditionally acquires and discards its latest queued image under the frame lock, clears
the matching callback state, and only then advances the generation. Merely clearing the Java
callback flag is forbidden because it can consume BufferQueue's notification edge without
releasing the pending image, leaving MediaCodec apparently productive while Client SBS latching is
starved.
Fast user changes, automatic panel-follow changes, and resolution changes therefore all fail closed
to reconnect. The client clears local transition ownership but neither claims success nor restores
an unacknowledged previous tuple. Fast paths and a resolution path with matching decoder output may
reveal the quad while reconnect starts; unresolved/mismatched resolution geometry remains hidden.
For a user-origin ambiguous result, the reconnect path may commit that user's staged target.
Panel-follow recovery never commits staged UI edits: it reconnects the last durable ceiling and may
reapply the observed lower rung afterward. If a user-origin staged commit lost its generation race,
mandatory resynchronization still reconnects the last durable record; a stale-settings warning must
never leave an ambiguous live stream running.

An automatic settings restart commits every pending shared setting, every per-mode quality tuple,
and the selected startup intent as one guarded replacement of the active record and its app/PC
profile. The Client SBS model is fixed; Movie packing remains transient. It then waits for decoder
and deferred GPU/XR cleanup before
recreating the singleTask `Game` activity in place. The
old Activity's ordinary no-history stop path must not finish this intentional replacement, so the
stream resumes immediately instead of exposing the application grid. A stale panel generation
cannot write into a replacement session. Legacy records that stored quality as shared values are
read compatibly and are expanded into all mode scopes on the next atomic commit.

## HDR and color range

Normal and Host SBS are direct decoder paths. Leave the `SurfaceEntity` content color metadata
unset so SceneCore consumes the decoded `HardwareBuffer` dataspace, HDR transfer, and source range.

Client SBS is a new RGB producer after OES sampling. Apply the `SurfaceTexture` transform matrix to
all OES samples so crop/orientation metadata is identical for the model input and matched color.
The rectangular model input is always SDR and tonemaps PQ before ZipDepth inference. That does not
require the full-resolution presentation path to become SDR.

The native Adreno driver on Galaxy XR uses OpenGL ES 3.1 compute for direct full-frame SDR
and HDR input when each source-to-model axis ratio is from 2 through 7.5. The existing
model aspect selector picks one of the three supported grids. This includes 1920 × 1080
and wide or custom sources in the supported ratio range. The lower bound keeps upscales
and small downscales on the fragment path. The upper bound limits the tap pitch to
1.875 source texels. A line between tap centers near an 8× ratio can receive too
little weight to remain detectable after RGBA8 quantization. Higher ratios retain
the exact area fragment filter.

The primary compute shader uses four bilinear OES taps in a rotated grid, with a different
X and Y coordinate for every tap. On HDR input, each tap passes through the existing PQ tone
mapping before the four colors are averaged. The shader keeps the FP16 and rounded RGBA8
export. An image/texture barrier publishes the target before the reuse classifier or tensor pack
reads it. A compatible EGL context allocates immutable RGBA8 model input targets even if the
stream starts below the compute ratio range. The renderer compiles the separate 8 × 8 SDR and
16 × 4 HDR programs when the stream first reaches an eligible size in that context. A same-context resize can
activate compute on the existing targets. Compute creation tries the exact area program if the
4-Rooks program cannot compile. A separate exact-area compute path handles portrait sources
384–5760 pixels tall on the 672 × 384 model when the content and both side pads occupy whole
columns. Each invocation filters one content texel and writes all corresponding reflected
columns, including folds wider than the content. For 2160 × 3840 and 2160 × 5120 this filters
216 and 162 columns respectively while writing all 672. The full model input and inference shape
stay unchanged. Non-aligned reflected padding, other unsupported sizes, and compute setup or
first-dispatch failure use the fragment path, with exact area weights for downsampling. The
4-Rooks approximation applies only to the model input. The matched-color and stereo output
paths still use the stream's decoded color.

HDR presentation is negotiated and verified at runtime:

- Prefer a 10/10/10/2 EGL window, with an 8/8/8/8 window as the supported SDR choice.
- Verify the actual default-framebuffer channel precision; do not infer it from the requested EGL
  config.
- For the two matched-color targets, try framebuffer-complete `RGB10_A2`, then `RGBA16F` when
  renderable, then `RGBA8`.
- Advertise BT.2020/ST2084/FULL to SceneCore only when the stream is HDR, the actual window is
  10-bit, and the selected matched-color targets retain HDR precision end to end.
- Otherwise tonemap the presentation to BT.709/sRGB/FULL. SDR input uses BT.709/SDR/FULL.

An SDR/PQ change in Client SBS is a guarded frame boundary, not an immediate global shader toggle.
Hide the video entity, invalidate old-transfer color/depth work, gate decoder input/output to a
fresh IDR, install the target SceneCore metadata while hidden, and reveal only after GL swaps its
first new-transfer packed output. Direct modes continue to follow per-buffer MediaCodec metadata.

Reusing the source YUV limited/full flag would apply range interpretation twice after OES has
already produced normalized RGB. Clear explicit Client SBS metadata before returning to a direct
mode so SceneCore again follows the decoded `HardwareBuffer` metadata.

Force presentation output alpha to one. External-OES video may sample with alpha zero, which
otherwise makes the SceneCore quad transparent or black. The private model-input texture also
writes alpha one; tensor packing and Near comparison read only RGB.

## In-headset controls and stats

### Single-PC home

Optimize Home for the usual one-PC LAN. Exactly one discovered PC uses a centered 760 x 250 dp hero
card whose whole surface opens that PC's application library. The card exposes only useful session
context: connection state, the active LAN address, the headset's negotiated Wi-Fi download/upload
link rates, virtual-display readiness, current-session readiness, and a short next-action cue. Wake
or Pair remains an explicit primary action when needed;
secondary machine actions stay behind the compact `+`. If a second PC appears, Home automatically
falls back to the compact multi-machine grid.

### Spatial control layout

In-stream control panels use a shared nine-patch backdrop with an opaque center and an 8 dp
alpha fade around its rounded perimeter. Only the center stretches as the panel resizes.
SceneCore panel corner radii are zero so the backdrop defines the corners, and local alpha is
one to keep labels and controls at full opacity. Hidden/loading panels retain their visibility
gates. The glance strip keeps its opacity when the dock collapses. The collapsed dock shows its
rounded reveal pill on a transparent root and crops both its raster and physical quad around the
pill at the same metres per pixel, restoring the original raster on reveal. The runtime pixel
density couples panel metres and raster dimensions: `setSize()` converts back to
`setSizeInPixels()`. Entity scale is the separate multiplier. The dock uses one pixel-size request
rather than a second metre-size request
that would overwrite its cropped raster. Collapsed-pill attention animates that separate entity
scale, keeping its physical input target aligned with the artwork without resizing the raster on
every animation frame. Revealing the full dock restores its original scale and raster.

A passive glance strip sits above the video and never intercepts input. It keeps the PC/application
identity, active presentation mode, live stream tuple, and reconnect/status cue visible without
requiring a pane. The main dock remains level at its fixed pose beneath the video. Opening or closing
another surface must not move that dock.

The contextual mode panel is anchored directly below the dock and pitches upward toward the
viewer while leaving the dock pose unchanged. When fitting mode content between its 0.52 m
baseline and 0.90 m cap, keep the hosted Android raster and physical quad consistent with the
runtime pixel density and entity scale. Derive target dimensions from the original raster/metre
pair so repeated mode refreshes cannot accumulate rounding drift; retain the whole-pane
`ScrollView` beyond the cap. App Settings opens to the **left** of the video;
its inner edge remains anchored outside the video and the panel yaws inward toward the viewer's
face. **Stats** uses the **right** side as a compact, single-column panel whose
inner edge is anchored just beyond the video's right edge. It yaws inward around local Y so its
outer edge wraps toward the current head position, with a clearance limit preventing it from
approaching the viewer too closely. Its Android raster and physical height grow together with the
visible rows from the authored 1920 x 1440 / 1.05 m baseline to the authored 2538 px / 1.85 m
cap; actual SDK raster dimensions remain subject to runtime density and integer quantization.
Only content beyond that cap uses the bounded vertical `ScrollView`. Recompute side-panel
poses when they open, on video resize/mode change, after screen movement/Cinema View, and on the
existing slow Stats refresh. Never poll head pose from the video frame loop or while the associated
side panel is hidden.

Presentation intents form one single-select group. Navigation/disconnect actions remain separate
one-shot controls. A session highlights its app/PC profile's restored intent only after that mode is
active; an app without a saved profile starts in 2D. Highlighting Game or Movie does not assert stereo:
their picture state begins in 2D, and Game stays mono until the negotiated source and frame gates pass.

The Host AI 3D tile and host debug action are disabled when `/serverinfo` does not advertise the
Apollo-3D session/control extension. 2D, Client AI 3D and manual Movie interpretation remain
available. Game remains available on all hosts; without GameProviderV1 it stays mono and shows
automatic source connection as unavailable. No host capability is inferred from its operating system.

The five mode tiles live in one level toolbar `PanelEntity` and share one contextual
`PanelEntity` directly beneath it. An inactive mode tile switches modes on its first tap; tapping
the active tile again toggles that mode's row. A passive down/up chevron with a conventional aspect
ratio sits centered against the lower edge of the tile and communicates the expandable state
without a small nested "Options" target. It does not change the fixed dock/tile geometry. Every
mode row owns that mode's resolution/FPS/bitrate tuple. Resolution uses visual cards with every landscape choice in the
first group and every portrait choice beginning on the row below; either group may wrap further
when the panel is narrow. FPS uses a compact segmented control, and bitrate uses a connected
six-rung segmented ladder at **50 / 70 / 100 / 140 / 200 / 300 Mbps**, with the stream-shape
recommendation marked on its rung. Game uses mono cost until its packed transport is confirmed.
Then the marker reflects both full-width eyes, even during a duplicate-eye source fallback.
Changing the marker leaves the selected bitrate and saved settings untouched. The
row identifies Global versus This App inheritance, shows the tuple currently backing the
live decoder, and automatically applies selections through a guarded live transaction or an owned
stream restart.

2D and Host AI rows also show their presentation/source status. Client AI adds only its fixed
ZipDepth identity, resolution-derived aspect bucket, and live GPU backend status; it has no model
selector, convergence, balance, or depth-inference cadence controls. Host AI and Game show a
[3D depth](#shared-stream-behavior) card above the quality rows. On its left is the side view, in
which the person, the mountains and the grip below each of them can be pulled; on the empty floor
the nearer end is. A pull starts after 16 dp and only the way of the hand counts, so a trembling
hand changes nothing and nothing jumps. On its right are the two numbers with minus and plus, which
move by 0.1 and repeat while held, one sentence that says why an end stops, and **Default**. Client
AI shows a
[3D strength](#shared-stream-behavior) card there. The row fills
the card width, with the live values, sample side view and **Default** on the left. The pad on the right
accepts taps and drags, with a 58 dp grip and a diamond at the default. The neutral row
is four-fifths of the way down the active grid. The 41 × 101 dots
mark every selectable pair. The grip tracks the pinch continuously and settles on the selected
dot at release. **Default** clears both overrides. Both controls stay usable during settings
transactions.
Game's card identifies
ReShade or a compatible provider and reflects host-confirmed source status, without a provider
selector, Ready toggle, or image heuristic. Movie's card exposes only the implemented 2D/Half SBS/Full SBS interpretation
buttons, with no Auto choice. Restoring
values is scoped:
the shared pane's **Use global defaults** selects and automatically applies the currently saved global shared values, while a
mode row's **Use saved settings** restores only that mode's durable app/PC quality tuple. It does not
restore transient Movie packing or reinterpret legacy Raw's Full/Half field.

The **App Settings** tile opens the left App Settings panel for values saved for the current app on the
current PC. Its controls use two short semantic columns: Video (HDR, gamma, range, codec) and
Delivery (pacing, audio layout, host audio, bitrate), with large XR-readable labels, choice targets,
and status text. Every row except bitrate is shared by all modes; the bitrate row edits the current
presentation mode's bitrate and says that other modes keep their own. A staged change reads
**Updating** when it applies live and **Reconnect required** otherwise; the bitrate row follows the
selected mode's live-apply classification.
Each setting is a distinct raised card under a strong semantic heading; mode options likewise group
resolution, motion, bandwidth, live state, and Client SBS depth details into visually separate
surfaces rather than one undifferentiated row.

**Use virtual display only while streaming** defaults to on in Global Settings → Streaming
defaults. It is a global reconnect-time preference rather than an in-session setting. The client
trusts `VirtualDisplayOnlySupported=1` only from authenticated `/serverinfo` and sends
`virtualDisplayOnly=1|0` on `/launch` and `/resume` only to a supporting host. The client sends the
choice independently of the legacy `virtualDisplay` launch flag because Apollo's generated
Virtual Display tile is classified by the host. The host applies the choice only to a
virtual-display-backed session; physical-display streams are unaffected. Older hosts receive no
new parameter and retain their existing behavior. When an approved AR-glasses output must remain
active, the host automatically keeps the shared Windows cursor on the virtual display. The owning
host behavior and protocol are in
[Virtual desktop interaction](https://github.com/dcatcher9/Apollo-3D/blob/master/docs/virtual-desktop.md).
This client/host feature still requires live Galaxy XR verification.

Keep **2D**, **Host AI 3D**, **Client AI 3D**, **Game 3D**, **Movie 3D**, Settings, Focus, Stats,
and **Disconnect** visible in the dock. Host AI describes processing on the streaming computer;
Client AI describes processing on this device. These are separate buttons with separate saved
quality, not a combined AI tile with a second processor-selection step.
Debug builds append **Dump 3D** immediately after **Disconnect**. All tiles have the same width;
the panel width follows the actual button count, with no secondary-action expander.
Dump is available during a stable connected Host AI presentation after depth reports ready, or
in Game 3D when GameProviderV1 and atomic presentation v2 are negotiated. Game dump remains
available while its source is missing or the stream is mono, so those failures can be diagnosed.
It uses the existing no-payload host dump command; it is disabled during transitions, on
unsupported hosts, and in Movie 3D, Client AI 3D, and 2D.
Disconnect stops streaming and returns directly to the current PC's application library without
an intermediate machine-selection step or `/cancel`. The explicit dock action cancels reconnect
and starts the existing asynchronous connection shutdown before navigating, so Android's activity
transition cannot postpone the host disconnect. Later lifecycle callbacks reuse the idempotent stop;
native shutdown still precedes decoder/EGL/XR resource destruction. The host retains the session for
its resume grace window. There is no separate Library or End session tile in the immersive dock; explicit
End session remains available in the application library. Stats is a direct one-tap toggle.
Ordinary host controls require an active connection and a Game activity that is neither finishing
nor destroyed. This closes the interval between Disconnect's `finish()` and `onStop()`: late panel
refresh observations and queued quality changes cannot reconfigure the retained host session.
Queued first-frame, decoder-transition and packed-swap completions follow the same guard, so they
cannot commit a mode or quality, or initiate recovery, after Disconnect. Teardown still owns their
generation invalidation; rejected late callbacks do not roll back host state. A valid first frame
may arrive while Game is connecting, before `connectionStarted()`, and remains eligible to commit.
Initial panel observations are still retained until the stream becomes ready.
Stats visibility is independent,
so it stays open while left-side Settings or the lower mode row opens. The Stats choice is
persisted so an in-place
reconnect or activity recreation cannot silently clear it. All controls remain ordinary clickable
Android `View`s grouped within their respective panel; never create one entity per control.

**Focus** is a session-only on/off tile on the existing dock. It requires Focus v1
(0x01000000) and status v2 (0x00400000). HDR also requires 0x00800000.
Encrypted reliable 0x300F carries version 2, action (0 off, 1 on, 2 subscribe) and
a nonzero little-endian uint16 sequence. The host reports 0x3010 on changes with
version 2, state (0 unavailable, 1 off, 2 drawn, 3 pending), echoed sequence,
little-endian uint32 presentation generation and one-byte SBS mode. Only a
matching drawn status selects the tile. A finished stereo export is unavailable.
Host AI and confirmed host-depth Game 3D use one native-resolution person matte for both
eyes. The host keeps people sharp over the blurred video. Decoder surfaces, colour metadata, screen pose and
the headset environment stay unchanged. There is no background picker. The tile starts
off and releases the request when the route loses support.

Enum values in both Global Settings and the App Settings panel are ordinary buttons in one
connected segmented surface, not radio dialogs or cycle-only rows. Compact choices use equal-width,
single-line horizontal segments with an 80 dp minimum gaze-target height. If every localized label
cannot fit, the entire control becomes a
full-width connected vertical stack with up to two lines per choice; never produce a ragged wrap or
make the user scroll an enum sideways. Bitrate follows the same direct-manipulation rule with its
six-rung connected segmented ladder; do not regress it to an inline slider or bandwidth meter.
Client AI has no model selector: its Options row configures stream quality while Stats reports the
active ZipDepth aspect graph. Movie uses a direct **2D / Half SBS / Full SBS** picture-format group;
this describes the existing picture and does not advertise a newly negotiated per-eye resolution.
The obsolete Raw **Per-Eye Resolution** picker is removed from the dock and Global Settings.
Tapping the running application card resumes it directly; a
compact close button in its top-right corner ends the session. More stays in the bottom-right and is
reserved for secondary actions such as details, hiding, and shortcut/export tools. The compact card
aspect fits one complete row inside the Galaxy XR library viewport even while the current-session
banner is visible, so a single row never creates a pointless vertical scroll range.

After the first decoded frame, the dock may **soft-collapse** after eight seconds of true idle. This
does not disable or move the dock `PanelEntity`: it hides only the full control row and leaves a
centered, gazeable reveal pill showing the active mode and current status. The passive glance strip
keeps its normal brightness. The pill has a 480 dp minimum width and 112 dp minimum height,
title-sized text, and a visible accent outline that brightens on hover/focus/press. Its
actual clickable View supplies the target; the collapsed panel crops around that measured
View and its raster remains bounded by the full dock raster. Looking at the pill smoothly enlarges
the cropped entity to 200% with a responsive 280 ms expansion and a subtle spring settle
(about 202.3% peak), keeping the pill centered and expanding its physical input target along with
its contents. Looking away leaves the target expanded for a 250 ms grace period before a 380 ms
cubic ease-out shrink with no undershoot below the resting size. Looking back during the grace
period cancels the pending shrink; repeated loss observations do not restart the timer. Reveal,
Activity stop, and destruction cancel any pending shrink. Reentry during an overshoot eases down
to 200% without another bounce. Keyboard
focus and pointer hover remain additional attention paths; reversing attention retargets from the
current scale.
Eye gaze is distinct from Android View focus/hover: SceneCore deliberately sends no hover events
for [`GAZE_AND_GESTURE` input](https://developer.android.com/reference/androidx/xr/scenecore/InputEvent.Source).
Home requests the optional `EYE_TRACKING_FINE` runtime permission once when the app opens on a
device with eye input. Android retains a normal grant across launches; an app-level marker also
prevents repeated automatic prompts after denial or permission revocation. Access can be changed
later in Android's app permission settings. The streaming tracker only checks the existing grant
and never opens a permission dialog. It samples eyes only while the pill is collapsed and Game is resumed.
`XrDockGazeTracker` samples coherent perception snapshots at 30 Hz, transforms each open, tracked eye
ray through the tracked head pose into the dock's local space, and tests its current scaled target.
Eye pose orientation follows [OpenXR's eye axes](https://registry.khronos.org/OpenXR/specs/1.1/man/html/XrEyeANDROID.html):
local +Z points into the eye, so the outward gaze ray uses `Pose.getForward()` (local -Z).
The SDK's native eye pose is passed through without an orientation flip. Regression tests preserve
this actual direction through the coordinate transform instead of mocking a reversed ray into a hit.
Brief blinks or missing tracking retain a hit for at most 150 ms. A valid look away starts the
separate 250 ms shrink grace period immediately, avoiding shrink/expand pulses during brief gaze slips.
Reveal stops sampling immediately and schedules a foreground disable. Pause, stop and destruction
cancel sampling and pending configuration work. The Activity-bound XR session pauses perception
and retains its configuration. The tracker avoids synchronous configuration during XR shutdown,
rechecks visibility and permission after resume, and leaves terminal cleanup to the session. Raw eye poses
are neither saved nor logged. Debug builds emit six bounded two-second operational summaries after
activation (snapshot/head/eye availability and target-hit counts), plus scale-transition diagnostics,
to distinguish missing tracking from presentation failures. Denied permission or unsupported tracking leaves ordinary activation
available without prompting during a stream.
Hovering, focusing, or activating a full-dock control reveals the row and restarts the timer. While
collapsed, gaze, hover, or focus enlarges only the pill; the first press from an explicit pinch reveals the
full row (with click activation retained for keyboard/controller input). Reveal, Activity stop, and
destruction cancel the attention animation and restore the resting scale, so stale animation
callbacks cannot enlarge the full dock or touch a disposed entity.

Auto-collapse is allowed only while session controls are enabled, no dock child is hovered or
focused, no Settings/Stats/mode-options pane is open, no reconnect-required change is pending,
and no mode switch, decoder handoff/IDR gate, or depth-engine transition is active. If any guard
becomes active, cancel the timer and keep the full dock visible so settings work and its status cannot be
hidden. This is a soft visibility policy only; it must not alter the dock pose or presentation mode.

### Stats content and telemetry

Stats remains available in every presentation mode. There is no performance-logging switch and no
periodic `ClientSbsPerf` / `DecoderPerf` log line. Startup, capability, transition, failure, and
bounded playback-recovery logs remain available. Closing Stats stops decoder frame timing, detailed
Client-SBS counters, GL timer queries, and asynchronous health-copy polling; reopening starts fresh
sample windows for them rather than including hidden time. Device load (app CPU and device GPU
busy) is not tied to Stats: the passive glance strip samples it every 2 seconds while the streaming
Activity is started, and Stats reads the same sampler.
Host SBS depth-health telemetry follows the same visibility rule: hiding Stats unsubscribes,
cancels subscription retries, and drops the latest host state and its rate windows; reopening
requests fresh samples at 100 ms. Late replies cannot restore a hidden subscription. Operational host depth/mode status and
the host's independent diagnostics switch remain active under their own policies.
Host Stats uses the current 240-byte telemetry v2 extension. Original Sunshine/Apollo hosts
without this extension remain supported and report Host telemetry as unsupported. The parser
skips the body's reserved bytes 44..47 and 64..75 and accepts its reserved valid-field bits 3, 8
and 9 and runtime-flag bits 4, 5 and 8 either set or clear; none of them reaches Stats. The pane
reports publication sequence/receive age and GPU-copy sequence/receive age separately: a
transport heartbeat keeps the connection live without making an old GPU observation fresh.
With host diagnostics enabled, consecutive cumulative GPU outcome copies provide infer/reuse/
invalid rates using their host copy timestamps, independent of network delivery jitter. Reuse
percentage excludes invalid outcomes. Output warp/packed-repeat/flat rates have their own sample
clock and denominator. Duplicate copies do not manufacture zero rates; absent, stale, reset,
regressed, or ambiguously wrapped baselines require two fresh samples. Hiding Stats clears these windows.
Host stage means are explicitly labelled averages since mode change, with sample counts and
unavailable stages shown as not sampled. CPU conversion/encode wall time, source content age, and
GPU stage durations overlap and are not a sum of end-to-end latency. Without host diagnostics,
the pane explains how to enable performance sampling while retaining basic depth health.
Hidden decoder windows retain aggregate stream/loss accounting without allocating completed-window
snapshots or histogram copies, and do not sample a pruning clock for absent timing records. Visible
Stats retain unchanged row text and share one pending panel-sizing callback, cancelled when the
panel is hidden or destroyed. The session latency averages in the decoder crash report count only
frames measured while Stats was visible and read 0 when no frame was measured. Client SBS rows with
no sample in the current window read as not sampled rather than zero.

The pane shows the video size, HDR/SDR and range, negotiated codec/profile and Android decoder,
low-latency component/options, output-pacing policy, sequence/receive/output/release/surface FPS,
network bandwidth and RTT, video delivery, host/decode latency, app CPU core-equivalent load, and device GPU
busy/clock. Client SBS adds Android thermal status, model/backend/input shape,
latch/inference/reuse/output FPS, near-identical reuse ratio, host-proven repeats, content/invalid
rejection counts, decision-read wall, LiteRT call wall, real result age, and four separate GL GPU
averages. There are no exact-reuse or age/frame-gap rejection counters.
Receive FPS counts frames reassembled after FEC, before decoder admission. Sequence FPS includes
the intervening frame numbers. Video delivery reports gaps as a percentage of received plus
missing frames. Sender skips can contribute. Decoder drops count local overflow, refresh flushes
and associated recovery discards separately. Connection quality warnings use completed transport
frames before decoder admission. The last frame admitted for decoder recovery remains independent.
On updated Apollo-3D hosts, host processing latency measures the current conversion pass through
packet publication; retained encoder-input repeats carry no processing sample. Accurate source
content age remains a separate host diagnostic measurement, not part of this processing average.

The four GPU regions are model render + near-reuse classification, matched-color copy, raw-V2
depth state, and disparity conditioning + inverse maps + packed draw. Nonblocking
`GL_EXT_disjoint_timer_query` rings poll only ready results and discard clock-disjoint samples.
On Galaxy XR's native Adreno driver, the matched-color raster draw keeps its elapsed-time query.
Compute and mixed stages use 64-bit GPU timestamp pairs because elapsed queries underreport
compute. The timer submits pending work before both markers without waiting for completion.
If timestamp entry points or counters are unavailable on that driver, only the matched-color
raster region is sampled. Unavailable measurements are omitted. The model-input region includes
eager tensor packing. Native deferred packing runs in the worker context outside that query.
These are sampled GLES durations, not per-process utilization. They cannot time LiteRT's OpenCL
execution or SceneCore composition and must not be summed into device GPU busy.

`LiteRT run call wall (not pure GPU)` includes runtime overhead and blocking within the LiteRT
call and excludes reuse. `Decision read avg / max` brackets validation and the authenticated
32-byte map/copy/unmap; immutable object/range checks are cached after first success. The map can
wait for pending GPU work despite the earlier server-side fence wait, so its wall time overlaps
the input/classifier dependency and is not additive with the GPU stage duration. Real depth-result
age measures capture-to-adoption latency. It is neither a Near expiry clock nor final XR latency.

The depth policy remains `Uncapped | one in flight | newest frame when free`; thermal status is
telemetry, not a hidden throttle. Near reuse compares current model pixels with the retained real
inference owner and can continue indefinitely while content and ownership remain valid. It does
not renew its owner from the preceding reused frame. A static source need not produce identical
lossy decoded pixels; reuse remains a thresholded content decision.

The fault row retains occupied color slots, flat outputs, invalid raw transactions and complete
raw fields rejected as collapsed. Expected callback coalescing, latest-frame replacement and
single-flight busy events are scheduling behavior rather than faults.
Client camera rows report sampled adaptive zero and mean target, active amplitude/inverse and
target inverse, raw P05/P95 and the selected graph's amplitude floor, plus clock/current-valid
state. Established geometry can be shown as held while an invalid current observation reports
unavailable targets. Client pop is the viewer's strength, separate from camera adaptation. The
client pane has no
cut, history or depth-change rows; retired stretch/recenter/subject/Bestv2
and adaptive-pop fields are not live geometry.

Host pop is the strength that an earlier host reports, not the Client AI 3D value; a host that
takes the 3D depth reports none, and the row leaves it out. Host telemetry
v2 does not report adaptive zero, amplitude, percentiles, controller clock or a geometry-policy
revision. The pane must not infer those values from retired subject/anchor fields or use the
legacy adaptive-pop flag as proof of the new camera policy. Host pipeline readiness and finite
raw fraction also do not prove that the current frame has valid stereo geometry.

Health copies contain the 64-byte depth state: validity bits, fault counters, the adaptive
camera and the source clock. Copies,
fences and maps remain asynchronous, failures back off without disabling valid depth, and recovery
requires a fresh completed sample. Near reuse freezes postprocess health. Client health is sampled
every five visible observations. Stats draws no plots and neither side keeps a sample history:
the host pane shows the latest publication received at the visible 100 ms cadence, and a repeated
host heartbeat publication renews liveness without renewing a rate or the publication age.

GL latches may outpace inference/reuse adoption while the transaction is occupied. Composition
and swaps follow real inference plus reuse adoption; drains without adoption retain the existing
SceneCore buffer. Repeated packed draws without adoption are a regression; the one draw that
follows a strength change is the exception. There is no managed
CPU tensor path or Java postprocess worker. SceneCore final presentation timing and per-app NPU
utilization are unavailable; custom CPU/GPU temperature probes are not part of Stats.

### Spatial UI learnings

These rules come from Galaxy XR observations across SceneCore alpha16 through beta02:

- Host several clickable Android `View`s inside one `PanelEntity`, like a toolbar. Separate panels
  per tile do not receive the same native child-view gaze highlight.
- A clickable hosted view's `OnClickListener` receives gaze/pinch input. Per-control
  `InteractableComponent`s are unnecessary and suppress the view's own hover highlight.
- The system gaze highlight does not provide a View hover/focus callback: `GAZE_AND_GESTURE`
  input withholds hover events. Custom gaze-only behavior requires consented eye tracking.
- Use `InteractableComponent` only for genuine entity-level input. Runtime hover action objects do
  not reliably compare by identity with the SDK hover constants.
- For icon-over-label tiles, use a vertical `LinearLayout` with an `ImageView` and `TextView` rather
  than a Button compound drawable.
- Panel contents scale with the entity's physical meter size. Tune meter dimensions together with
  child dp/sp sizes, padding, and margins.
- Hiding a `PanelEntity` does not hide its hosted Android view or stop indeterminate drawables.
  Synchronize animated panels with their Android root visibility, hidden before attachment and
  whenever the panel is inactive; use `INVISIBLE` when its measured raster bounds must survive.
  The depth-status spinner is visible only during its delayed loading indicator, and ready, idle,
  mode reset, and destruction hide the Android root to stop its animation.
- Stats/settings position refresh compares the requested local pose against SceneCore's cached
  PARENT pose before calling `setPose`. Identical values skip a native node transaction; real
  tracking, geometry and external pose changes remain eligible without a dead zone.
- Host depth-preparation status is a transient `PanelEntity` centered on the video and offset
  slightly toward the viewer. Phase 1 means process-wide engine preparation; phase 3 means
  per-stream GPU-pipeline setup for the already resident model.
- Immersive screens need explicit in-app navigation because the hidden main panel provides no 2D
  system back affordance.

## Jetpack XR dependencies and minification

SceneCore, runtime, runtime-openxr, ARCore, and arcore-openxr are pinned together to
`1.0.0` (2026-10-21; rc01, beta02, and the earlier DP4/beta releases preceded it). Keep the five artifacts
aligned; mixed Java and native OpenXR versions can crash `ViewCameraState` construction.

Debug builds are not minified. Release builds run R8 with `proguard-android-optimize.txt` and
`app/proguard-rules.pro`, which keep the whole `androidx.xr` tree, the platform-provided
`com.android.extensions.xr` classes and interfaces, and the JNI bridge `com.limelight.nvstream.jni`.
The source tree also compiles stubs of three platform XR callback interfaces, including
`com.android.extensions.xr.function.Consumer`, so R8 lambda desugaring cannot leave their methods
abstract. `assembleNonRoot_gameRelease` needs no signing configuration and produces unsigned APKs.
No unit test or CI job builds or runs a minified APK, so check a release build on the headset
before distributing it.

## Testing

Use [client-sbs-evaluation.md](client-sbs-evaluation.md) for exact unit, assemble, native GPU smoke,
update-install, log, and sustained-stream procedures.

The October 24 physical SM-I610 gate passed the 20 GPU tests of that date: all three fully
delegated OpenCL models, native reuse/fences, adaptive depth and recovery, disparity conditioning,
inverse seed/refinement/packed rendering, and the source/cut/reliable-history behavior that was
removed on 2026-11-14. Settings and pairings
were hash-verified unchanged. This is Adreno/CL-GL correctness evidence; sustained decoder-to-XR
streaming, calibration, comfort and thermal acceptance remain separate. The device suite changed
with that removal and has not been rerun on the headset. The
[test record](client-sbs-evaluation.md#physical-galaxy-xr-gpu-gate-2026-10-24) owns artifacts and limits.

On the user's physical Galaxy XR, never run Gradle's connected Android test task: it uninstalls the
target application afterward and erases global defaults, saved app/PC settings, certificates,
and pairings. Install
the main and test APKs with `adb install -r`, invoke instrumentation manually, and uninstall only
`com.limelight.moonlight3ddebug.test`.

For every mode/surface change, test:

- Pair, list apps, launch, disconnect-without-ending, resume, and end a session against current
  regular Sunshine, regular Apollo, and Apollo-3D. Verify the two standard hosts never receive
  Apollo-3D control messages, use app-identity resume/tokenless cancel, and reconnect for quality
  changes; verify Apollo-3D retains exact generation-token checks and live controls.
- Set gamma, shared settings, and distinct mode quality tuples; end the host app and launch it again.
  The same app on the same PC must restore those settings and start in 2D. Launch
  another app on that PC and the same app on another PC to verify independent profiles. An app
  without a profile starts 2D with inherited global defaults. Host-confirmed resume and the
  automatic settings restart restore the last successful intent with that mode's saved quality tuple.
  A restored gamma preference must wait for fresh host confirmation before being labelled active.
  End or replace the session with a settings panel or ACK outstanding: stale work must not update
  either the successor's active record or its profile. Load a valid legacy current-session record,
  then save, end, or launch and verify that its app/PC settings migrate without reviving ownership.
  Game starts mono and revalidates the source; Movie resets to 2D on resume. Replace a running app, then change a reconnect-only setting
  and switch among mode quality tuples; neither intentional
  resume may replay the initial replacement authority. Race an active session against Start:
  the custom host must reject `/launch` without any client `/cancel`, while an idle retained session
  can be replaced through `/launch`. Standard hosts retain the client's running-app rejection.
  Race a different app against Resume and grace expiry against Resume; neither may cancel a
  successor or launch with the expired session's preferences. With landscape Normal and portrait Host
  AI saved separately, switching in either direction must reconnect into the target tuple and
  preserve both resolutions.
- Select distinct resolution/FPS/bitrate tuples for all five modes and confirm they remain isolated.
  A mode whose tuple cannot apply live must reconnect into that tuple automatically.
  After a 2D live resize from 1920×1080 to 2560×1080, selecting a matching 2560×1080 Client
  tuple must reconnect before decoder handoff. Selecting a Client tuple compatible with the
  original renderer can still apply live within the decoder envelope.
  Compatible same-tuple switches stay live through the applicable ACK/frame barrier,
  including exit from packed Game. Selecting Game begins in mono; only validated source readiness
  may widen its encoded stream. Neither Game readiness nor Movie format doubles the desktop.
  Movie format never changes encoded width. Any other pending edits must be
  committed in the same atomic record before that automatic Activity recreation.
- Change several bitrate rungs or quality choices within the debounce window and verify only the
  final tuple is sent. Combine gamma and quality choices; each transaction must settle before the
  next starts, with controls disabled only while actual work is outstanding. A timeout or refused
  gamma choice leaves the last confirmed active label, releases controls, and never creates a retry
  loop. Stop or recreate before the debounce fires; no delayed edit or old ACK may affect the new
  connection.
- Change HDR, codec, or another reconnect-only choice during an established owned session. The
  stream must restart automatically without a confirmation or `/cancel`, preserve the game and
  pose, and resume the same app/token. Test fresh serverinfo reporting a changed app, changed token,
  and ended session: every Resume must fail closed without quitting a successor or launching a new
  game. Reset to the currently saved global defaults and verify inheritance plus unrelated mode
  tuples survive the same guarded record write.
- Game stays mono on hosts without GameProviderV1. On a supporting host, exercise source status
  before and after ACK/frame completion, exact packed raster acceptance, unsupported mono fitting,
  source-loss duplicate-eye fallback, overlay/focus recovery, and exit to OFF/AI. Wide frames and
  Host AI depth-ready callbacks must not activate Game stereo. A refused widening must not retry
  after new source revisions or automatic reconnect; explicit re-entry or quality edits may retry.
- Movie initially presents 2D. Explicit Half SBS preserves logical aspect; Full SBS halves the
  physical aspect for the same captured raster. Leaving and re-entering Movie, creating a new
  presenter, or reconnecting clears the manual format while retaining Movie's quality tuple.
- Old Raw last-mode records restore 2D and preserve session identity and original data. Only
  compatible quality copies to an unset Movie tuple, with no width multiplication or format copy;
  explicit Movie settings and later defaults resets must survive without repeated migration.
- 2D, Host AI, Game and Movie remain direct and work when Client SBS initialization fails.
- Test all three original-Base ZipDepth aspect graphs from
  `client-sbs-zipdepth-models.tar.zst` on Galaxy XR. Every graph must report
  `LITERT_OPENCL_FP16_GL_IO`. The smoke test enforces
  `LiteRtCompiledModelIsFullyAccelerated() == true`; confirm exactly one OpenCL partition from the
  accompanying LiteRT delegate log, together with OpenCL/OpenGL interoperability, the expected
  fixed tensor layouts, finite non-flat depth, and 165/165-operation coverage. Record archive
  extraction/SHA verification, compile/init, and warm invocation latency for every aspect graph.
- All three original-Base ZipDepth graphs have passed the isolated physical-device graph gate in
  one OpenCL partition with CL/GL interop and finite structured output. Controlled low-priority
  LiteRT 2.3.0 median/p95 times are 8.772/9.147 ms for `672 x 384`, 11.241/11.672 ms for `896 x 384`, and
  11.604/12.000 ms for `928 x 384`. These are not end-to-end stream or thermal results.
- The September SM-I610 disparity hardware gate, before the adaptive coordinate migration, compiled and dispatched all three four-pass conditioner
  shapes without a GL error. Mean repeated-dispatch wall time over 20 dispatches plus a final
  `glFinish()` was 1.336, 1.579, and 1.620 ms for `672 x 384`, `896 x 384`, and `928 x 384`.
  This excludes the inverse-map render, packed draw, LiteRT, decode, and XR
  composition; it is historical driver evidence, not qualification of the new adaptive input mapping.
- The September SM-I610 raw V2 state gate verified arithmetic mean publication, first-shot latching,
  ordinary current-mean motion without camera drift, and strict rejection of a field containing one
  NaN. The rejected `32 x 32` field reported `1023 / 1024` valid samples and published neither
  current geometry readiness nor a history advance. The shot latch is retired; this evidence does
  not validate continuous adaptation, its separate histogram or the source-clock state.
- The SM-I610 offscreen render gate must compile and execute the production exact 1x inverse seed,
  2x-horizontal one-correction refinement, and packed-compose fragments through both `RG16F`
  targets. Its synthetic draw must return the expected left/right gradient samples with no GL error.
- Exercise representative 16:9, 21:9, and 32:9 streams and every bucket boundary. Confirm the
  nearest ZipDepth graph is selected and LiteRT is not recreated during a stable stream. Record
  exact-output cadence, reuse, thermals, depth detail/pop, and visible geometry.
- On every graph, require `Client SBS contractive disparity: R32F WxH`, an initialization log with
  `seed=WxH refined=2WxH`, distinct exact-seed and seeded-refinement validation logs, and the exact
  active path `RG16F 1x 11-iteration seed + 2x-horizontal x1 refinement, packed single draw`.
  Any conditioner, seed-map, refinement-target, correction, or packed-compose failure must draw
  current color flat; a live seed-only, `legacy inverse probe`, cached-probe, or direct-probe path is
  a regression. Before live
  qualification, run
  `com.limelight.sbs.ClientSbsGpuDepthProcessorInstrumentedTest`,
  `com.limelight.sbs.ClientSbsGpuNearReuseDecisionInstrumentedTest`,
  `com.limelight.utils.ClientSbsModelInputReuseInstrumentedTest`,
  `com.limelight.sbs.ClientSbsGpuDisparityProcessorInstrumentedTest` and
  `com.limelight.utils.ClientSbsContractiveRenderInstrumentedTest` on Galaxy XR; all conditioner
  shapes and both production fragment stages must execute without a GL error. Exercise moving silhouettes,
  hair/thin diagonals, and high-contrast object boundaries, then
  run at least 15 minutes while recording compose time, output cadence, GPU clock, and thermal
  status.
- Validate that the graph-specific raw amplitude floors are exactly `0.04864449`, `0.04707071`, and
  `0.05421491`. The first usable timed field initializes mean zero and robust amplitude; ordinary
  observations adapt them with bounded rates, and abrupt content changes do not reset them.
  Repeated, regressed, invalid and over-250-ms-gap observations must not spend missing time. Near
  reuse freezes the controller, while a genuine input-domain reset clears it.
  Inject one invalid raw texel and verify the current frame is flat, the adaptive zero/scale is
  held, and the next near candidate runs real inference.
- At 1080p and 4K, compare the exact-area model input against an offline area reference on thin
  diagonals and one-pixel edges. Bilinear sampling is expected only when either source axis is
  genuinely upscaled into the selected model grid.
- Retired DA-V2, MiDaS, and DepthART comparisons remain offline historical evidence in
  `docs/client-sbs-evaluation.md`; their archives must be absent from the assembled APK.
- Left/right eyes are not swapped and the packed split is centered exactly.
- Against a bright environment, check the main video fade on all four edges in 2D and both eyes of
  SBS. Check that the narrower band is at the top. Repeat after resizing, entering Cinema View,
  and switching picture formats. The center must stay opaque and transition-hidden frames must
  stay hidden.
- HDR input shows either verified preserved HDR with a high-precision target or the explicit
  BT.709/sRGB tonemap path; SDR shows BT.709/SDR. Direct modes clear Client SBS metadata.
- A hard edit does not reset the adaptive camera and does not present flat: zero and amplitude
  move toward the new scene within their per-second rate bounds, and the changed content is
  rejected by Near reuse so it runs real inference.
- The four GL GPU averages receive non-disjoint samples without stalling and remain distinct from
  LiteRT call-wall latency.
- The glance strip remains passive; the level dock does not move when the upward-pitched mode pane,
  inward-yawed left Settings pane, or wrapped right Stats pane opens. Disconnect remains visible
  immediately before Dump 3D in debug builds.
- Disconnect returns to the current PC's library without requesting host quit; Resume stays
  available during the host's grace window. End session in the library explicitly cancels it.
- After eight idle seconds the dock leaves its reveal/status pill. After granting eye-tracking
  permission, looking at it animates only the pill to 200%; looking away animates it back when
  no pointer hover or keyboard focus remains. The first explicit press/pinch opens
  the full dock at its normal size.
  It must remain expanded while a pane, pending settings transaction, depth preparation,
  mode/decoder transition, or focused/hovered full-dock control is active.
- Repeated disconnect/resume/mode switches do not leak surfaces, entities, EGL contexts, leases, or
  fences and do not recreate LiteRT during a stable stream.
