package com.limelight.utils;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.limelight.preferences.RetiredClientSbsModelIds;

import org.junit.Test;

public class ClientSbsModelManifestTest {
    private static final ClientSbsModelManifest MANIFEST =
            ClientSbsModelManifest.ZIPDEPTH_BASE_STATIC_16_9;

    @Test
    public void zipDepthBaseSelectsAllThreeShort384AspectBuckets() {
        assertSame(ClientSbsModelManifest.ZIPDEPTH_BASE_STATIC_16_9,
                ClientSbsModelManifest.forStream(
                        ClientSbsModelManifest.ZIPDEPTH_BASE_FP16_ID, 16.0 / 9.0));
        assertSame(ClientSbsModelManifest.ZIPDEPTH_BASE_STATIC_21_9,
                ClientSbsModelManifest.forStream(
                        ClientSbsModelManifest.ZIPDEPTH_BASE_FP16_ID, 21.0 / 9.0));
        assertSame(ClientSbsModelManifest.ZIPDEPTH_BASE_STATIC_32_9,
                ClientSbsModelManifest.forStream(
                        ClientSbsModelManifest.ZIPDEPTH_BASE_FP16_ID, 32.0 / 9.0));

        // Pin both nearest-aspect cutovers. These boundaries also determine whether a live
        // Client SBS resize may retain the already-compiled graph and reprojection shader.
        assertSame(ClientSbsModelManifest.ZIPDEPTH_BASE_STATIC_16_9,
                ClientSbsModelManifest.forStream(
                        ClientSbsModelManifest.ZIPDEPTH_BASE_FP16_ID, 2.02));
        assertSame(ClientSbsModelManifest.ZIPDEPTH_BASE_STATIC_21_9,
                ClientSbsModelManifest.forStream(
                        ClientSbsModelManifest.ZIPDEPTH_BASE_FP16_ID, 2.03));
        assertSame(ClientSbsModelManifest.ZIPDEPTH_BASE_STATIC_32_9,
                ClientSbsModelManifest.forStream(
                        ClientSbsModelManifest.ZIPDEPTH_BASE_FP16_ID, 2.38));

        assertZipDepthManifest(
                ClientSbsModelManifest.ZIPDEPTH_BASE_STATIC_16_9,
                "zipdepth-base-static-672x384",
                "zipdepth-base-static-672x384-fp16weights.tflite.model",
                "85d5506edb7cb377b098e85a244567d8af7d68089bc4ca808e2fbd0a56a8db9d",
                672, 384);
        assertZipDepthManifest(
                ClientSbsModelManifest.ZIPDEPTH_BASE_STATIC_21_9,
                "zipdepth-base-static-896x384",
                "zipdepth-base-static-896x384-fp16weights.tflite.model",
                "65a3fba7df01fc47e4a14e7df1a4ea2197c5a8ee8d23f1e177079b738b87ce0b",
                896, 384);
        assertZipDepthManifest(
                ClientSbsModelManifest.ZIPDEPTH_BASE_STATIC_32_9,
                "zipdepth-base-static-928x384",
                "zipdepth-base-static-928x384-fp16weights.tflite.model",
                "71cee03ca1ad7c706919c4663e41b16847403d7a40483776fc071810afe9d563",
                928, 384);
    }

    @Test
    public void retiredAndUnknownFamiliesCannotReachTheProductionRuntime() {
        String[] unsupportedIds = {
                RetiredClientSbsModelIds.DA_V2_STATIC,
                RetiredClientSbsModelIds.MIDAS_V2,
                RetiredClientSbsModelIds.DEPTHART_S448_FP16,
                "depth-anything-v2-small-static-buckets",
                "depth-anything-v2-small-dynamic",
                "depth-anything-v2-small-static-350",
                "future-model-family",
        };
        for (String unsupportedId : unsupportedIds) {
            assertThrows(unsupportedId, IllegalArgumentException.class,
                    () -> ClientSbsModelManifest.forStream(unsupportedId, 16.0 / 9.0));
        }
    }

    @Test
    public void zipDepthRejectsInvalidSourceAspect() {
        assertThrows(IllegalArgumentException.class,
                () -> ClientSbsModelManifest.forStream(
                        ClientSbsModelManifest.ZIPDEPTH_BASE_FP16_ID, Double.NaN));
    }

    @Test
    public void checkpointBenchmarkAllowsIndependentRankFourOutput() {
        ClientSbsModelManifest checkpoint =
                ClientSbsModelManifest.createCheckpointBenchmarkManifest(
                        "external-checkpoint-t1504",
                        "d707ea7be998540979ac4b5d630770810b531aa0944ae3a52853d9af85ffb6dc",
                        new int[] {1, 196, 350, 3},
                        new int[] {1, 196, 350, 32},
                        ClientSbsModelManifest.GpuExecutionPolicy.AUTOMATIC_FP16);

        assertArrayEquals(new int[] {1, 196, 350, 32},
                checkpoint.getOutputTensor().getShape());
        assertEquals(196 * 350 * 32 * Float.BYTES, checkpoint.getOutputByteSize());
        checkpoint.validateFloatGpuCheckpointContract();
        assertThrows(IllegalStateException.class,
                checkpoint::validateFloatGpuRendererContract);
    }

    @Test
    public void checkpointBenchmarkRejectsNonBatchOneTensor() {
        assertThrows(IllegalStateException.class,
                () -> ClientSbsModelManifest.createCheckpointBenchmarkManifest(
                        "external-checkpoint-invalid",
                        "d707ea7be998540979ac4b5d630770810b531aa0944ae3a52853d9af85ffb6dc",
                        new int[] {2, 196, 350, 3},
                        new int[] {2, 196, 350, 32},
                        ClientSbsModelManifest.GpuExecutionPolicy.AUTOMATIC_FP16));
    }

    @Test
    public void tensorShapesAreDefensiveCopies() {
        int[] shape = MANIFEST.getInputTensor().getShape();
        shape[1] = 1;
        assertArrayEquals(new int[] {1, 384, 672, 3},
                MANIFEST.getInputTensor().getShape());
    }

    private static void assertZipDepthManifest(ClientSbsModelManifest manifest,
                                               String id,
                                               String assetName,
                                               String assetSha256,
                                               int width,
                                               int height) {
        assertEquals(id, manifest.getId());
        assertEquals("client-sbs-zipdepth-models.tar.zst",
                manifest.getModelArchiveAssetName());
        assertEquals(assetName, manifest.getAssetName());
        assertEquals(assetSha256, manifest.getAssetSha256());
        assertArrayEquals(new int[] {1, height, width, 3},
                manifest.getInputTensor().getShape());
        assertArrayEquals(new int[] {1, height, width, 1},
                manifest.getOutputTensor().getShape());
        assertEquals("image", manifest.getInputTensor().getName());
        assertEquals("depth", manifest.getOutputTensor().getName());
        assertEquals(width * height * 3 * Float.BYTES, manifest.getInputByteSize());
        assertEquals(width * height * Float.BYTES, manifest.getOutputByteSize());
        assertTrue(ClientSbsPipelineContract.forStream(
                ClientSbsModelManifest.ZIPDEPTH_BASE_FP16_ID, (double) width / height)
                .usesDirectFullFrameResize());
        assertSame(ClientSbsModelManifest.GpuExecutionPolicy.AUTOMATIC_FP16,
                manifest.getGpuExecutionPolicy());
        assertFalse(manifest.getGpuExecutionPolicy().forcesFp32Compute());
        assertEquals("FP16", manifest.getGpuExecutionPolicy().getComputePrecisionLabel());
        assertEquals("LITERT_OPENCL_FP16_GL_IO",
                manifest.getGpuExecutionPolicy().getBackendId());
        manifest.validateFloatGpuRendererContract();
    }
}
