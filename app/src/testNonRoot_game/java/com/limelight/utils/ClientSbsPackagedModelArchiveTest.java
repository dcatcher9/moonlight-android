package com.limelight.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.res.AssetManager;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@Config(sdk = 33)
@RunWith(RobolectricTestRunner.class)
public class ClientSbsPackagedModelArchiveTest {
    private static final String MODEL_NOTICE_DIRECTORY = "third_party/client_sbs_models/";

    @Test
    public void packagedZipDepthArchiveMatchesEveryRuntimeContract() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        ClientSbsModelManifest[] manifests = {
                ClientSbsModelManifest.ZIPDEPTH_BASE_STATIC_16_9,
                ClientSbsModelManifest.ZIPDEPTH_BASE_STATIC_21_9,
                ClientSbsModelManifest.ZIPDEPTH_BASE_STATIC_32_9,
        };
        OutputStream sink = new OutputStream() {
            @Override
            public void write(int value) {
            }

            @Override
            public void write(byte[] values, int offset, int length) {
            }
        };

        for (ClientSbsModelManifest manifest : manifests) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (java.io.InputStream archive = context.getAssets().open(
                    manifest.getModelArchiveAssetName(), AssetManager.ACCESS_STREAMING)) {
                ClientSbsModelAssetCache.extractArchivedModel(
                        archive, manifest.getAssetName(), sink, digest);
            }
            assertEquals(manifest.getAssetSha256(), toHex(digest.digest()));
        }
    }

    @Test
    public void retiredCandidateArchivesAreNotPackagedInTheApk() {
        Context context = ApplicationProvider.getApplicationContext();
        for (String retiredArchive : new String[] {
                "client-sbs-zipdepth-models.tar.xz",
                "client-sbs-dav2-models.tar.xz",
                "client-sbs-midas-models.tar.xz",
                "client-sbs-depthart-models.tar.xz",
        }) {
            assertThrows(retiredArchive, java.io.IOException.class,
                    () -> context.getAssets().open(
                            retiredArchive, AssetManager.ACCESS_STREAMING));
        }
    }

    @Test
    public void packagedModelNoticesAreCompleteAndUnchanged() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        String[][] expectedAssets = {
                {"NOTICE.txt", "051142969d3cc5f05df796e5c13bb568b2d02f46b3f3173e60e5a4fb4e43d796"},
                {"LICENSE-APACHE-2.0.txt", "c71d239df91726fc519c6eb72d318ec65820627232b2f796219e87dcf35d0ab4"},
                {"LICENSE-ZIPDEPTH-MIT.txt", "0007e2ff761f1b89ad89327870b807cd4de00cb657b442b62de2f92fdc87d508"},
        };

        for (String[] expected : expectedAssets) {
            byte[] contents = readAsset(context, MODEL_NOTICE_DIRECTORY + expected[0]);
            byte[] canonicalContents = new String(contents, StandardCharsets.UTF_8)
                    .replace("\r\n", "\n")
                    .getBytes(StandardCharsets.UTF_8);
            assertEquals(
                    expected[0],
                    expected[1],
                    toHex(MessageDigest.getInstance("SHA-256").digest(canonicalContents)));
        }

        String notice = new String(
                readAsset(context, MODEL_NOTICE_DIRECTORY + "NOTICE.txt"),
                StandardCharsets.UTF_8);
        assertTrue(notice.contains("ZipDepth original base relative depth"));
        assertTrue(notice.contains("LiteRT 2.3.0 native runtime and accelerator"));
        assertTrue(notice.contains("modified TFLite conversions"));
        assertTrue(notice.contains("LICENSE-APACHE-2.0.txt"));
        assertTrue(notice.contains("LICENSE-ZIPDEPTH-MIT.txt"));
    }

    private static byte[] readAsset(Context context, String assetName) throws Exception {
        try (InputStream input = context.getAssets().open(assetName);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) {
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        }
    }

    private static String toHex(byte[] hash) {
        StringBuilder result = new StringBuilder(hash.length * 2);
        for (byte value : hash) {
            result.append(String.format(java.util.Locale.ROOT, "%02x", value & 0xFF));
        }
        return result.toString();
    }
}
