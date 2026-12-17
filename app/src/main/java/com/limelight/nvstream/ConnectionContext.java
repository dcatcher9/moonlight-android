package com.limelight.nvstream;

import com.limelight.nvstream.http.ComputerDetails;

import java.security.cert.X509Certificate;

import javax.crypto.SecretKey;

public class ConnectionContext {
    public ComputerDetails.AddressTuple serverAddress;
    public int httpsPort;
    public boolean isNvidiaServerSoftware;
    public X509Certificate serverCert;
    public StreamConfiguration streamConfig;
    public NvConnectionListener connListener;
    public SecretKey riKey;
    public int riKeyId;
    
    // This is the version quad from the appversion tag of /serverinfo
    public String serverAppVersion;
    public String serverGfeVersion;
    public int serverCodecModeSupport;

    // This is the sessionUrl0 tag from /resume and /launch
    public String rtspSessionUrl;

    // Apollo-3D session capability. Token-capable hosts require the locally persisted token on
    // resume/cancel. Standard Sunshine and Apollo hosts use the legacy tokenless contract.
    public boolean hostSessionIdSupported;
    public boolean virtualDisplayOnlySupported;
    // Fresh authenticated serverinfo capability; also promises atomic presentation v2.
    public boolean gameProviderV1Supported;
    public boolean streamGammaV1Supported;
    public boolean hostSbsStrengthV1Supported;
    public String expectedHostSessionId;
    public String hostSessionId;
    public boolean resumedHostSession;
    
    public int negotiatedWidth, negotiatedHeight;
    public boolean negotiatedHdr;

    public int negotiatedRemoteStreaming;
    public int negotiatedPacketSize;

    public int videoCapabilities;
}
