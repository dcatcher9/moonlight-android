package com.limelight.utils;

import android.content.Context;
import android.content.res.AssetManager;
import android.os.Process;

import com.github.luben.zstd.ZstdInputStreamNoFinalizer;
import com.limelight.LimeLog;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.Set;

/**
 * Extraction and verification for Client SBS model assets without initializing LiteRT.
 *
 * <p>Keeping this separate from {@link ClientSbsGpuInferenceEngine} lets stream construction stage
 * the immutable aspect graph on a background CPU thread without loading LiteRT, creating EGL
 * state, or touching the GPU. The authoritative engine initialization uses the same lock and
 * integrity path, so it either reuses the completed file or waits for the single in-flight
 * extraction.</p>
 */
final class ClientSbsModelAssetCache {
    static final String PRODUCTION_MODEL_CACHE = "client-sbs-model-assets";
    static final String BENCHMARK_MODEL_CACHE = "client-sbs-benchmark-model-assets";

    private static final int MODEL_IO_BUFFER_BYTES = 64 * 1024;
    private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();
    private static final Object CACHE_LOCK = new Object();
    // UI-side request admission must never wait for archive I/O or file publication.
    private static final Object PRESTAGE_LOCK = new Object();
    private static final Set<String> VERIFIED_MODELS = new HashSet<>();
    private static final Set<String> AUTHORITATIVELY_VERIFIED_MODELS = new HashSet<>();
    private static final Set<String> ASYNC_PRESTAGES = new HashSet<>();

    interface ArchiveInputOpener {
        InputStream open() throws IOException;
    }

    private ClientSbsModelAssetCache() {
    }

    /**
     * Starts one nonfatal, CPU-only production-cache pre-stage for this immutable graph.
     *
     * <p>Staging retains current manifest buckets on disk. Authoritative initialization removes
     * obsolete files, independently of the one-model GPU residency guard.</p>
     */
    static void prestageProductionModelAsync(Context context,
                                             ClientSbsModelManifest manifest) {
        if (context == null || manifest == null) {
            return;
        }
        Context applicationContext = context.getApplicationContext();
        Context storageContext = applicationContext != null ? applicationContext : context;
        File codeCacheDirectory = storageContext.getCodeCacheDir();
        if (codeCacheDirectory == null) {
            LimeLog.info("Client SBS model asset pre-stage deferred: code cache unavailable");
            return;
        }
        String requestKey = codeCacheDirectory.getAbsolutePath() + ':'
                + manifest.getAssetName() + ':' + manifest.getAssetSha256();
        try {
            startPrestage(requestKey, () -> {
                try {
                    try {
                        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                    } catch (RuntimeException ignored) {
                        // Thread priority is only an optimization; cache integrity is independent.
                    }
                    long startedNs = System.nanoTime();
                    LimeLog.info("Client SBS model asset pre-stage started: " + manifest.getId());
                    File stagedFile = prepareVerifiedModelFile(
                            storageContext, storageContext.getAssets(), manifest,
                            PRODUCTION_MODEL_CACHE, false);
                    LimeLog.info("Client SBS model asset pre-staged: " + manifest.getId()
                            + " bytes=" + stagedFile.length() + " elapsed="
                            + String.format(java.util.Locale.ROOT, "%.1f ms",
                            Math.max(0L, System.nanoTime() - startedNs) / 1_000_000.0));
                } catch (IOException | RuntimeException | OutOfMemoryError error) {
                    // Normal and Host SBS remain independent. Authoritative Client SBS initialization
                    // reports its own failure if the user later requests the unavailable path.
                    // A failed staging allocation must not take down the stream.
                    LimeLog.info("Client SBS model asset pre-stage deferred: " + error);
                }
            });
        } catch (RuntimeException error) {
            LimeLog.info("Client SBS model asset pre-stage could not start: "
                    + error.getMessage());
        }
    }

    /** Admit a background request independently of the worker's cache-integrity lock. */
    static boolean startPrestage(String requestKey, Runnable staging) {
        synchronized (PRESTAGE_LOCK) {
            if (!ASYNC_PRESTAGES.add(requestKey)) {
                return false;
            }
        }
        try {
            Thread prestageThread = new Thread(() -> {
                try {
                    staging.run();
                } finally {
                    synchronized (PRESTAGE_LOCK) {
                        ASYNC_PRESTAGES.remove(requestKey);
                    }
                }
            }, "ClientSbsModelPrestage");
            prestageThread.setDaemon(true);
            prestageThread.start();
            return true;
        } catch (RuntimeException error) {
            synchronized (PRESTAGE_LOCK) {
                ASYNC_PRESTAGES.remove(requestKey);
            }
            throw error;
        }
    }

    static File prepareVerifiedModelFile(Context storageContext,
                                         AssetManager modelAssets,
                                         ClientSbsModelManifest manifest,
                                         String modelCacheName,
                                         boolean pruneOtherModels) throws IOException {
        File modelDirectory = new File(storageContext.getCodeCacheDir(), modelCacheName);
        return prepareVerifiedModelFile(
                modelDirectory,
                manifest.getId(),
                manifest.getAssetName(),
                manifest.getAssetSha256(),
                () -> modelAssets.open(
                        manifest.getModelArchiveAssetName(), AssetManager.ACCESS_STREAMING),
                pruneOtherModels);
    }

    /** Package-private deterministic core used by cache and concurrency JVM tests. */
    static File prepareVerifiedModelFile(File modelDirectory,
                                         String modelId,
                                         String targetAsset,
                                         String expectedSha256,
                                         ArchiveInputOpener archiveInputOpener,
                                         boolean pruneOtherModels) throws IOException {
        synchronized (CACHE_LOCK) {
            if (!modelDirectory.isDirectory() && !modelDirectory.mkdirs()
                    && !modelDirectory.isDirectory()) {
                throw new IOException("Unable to create Client SBS model staging directory");
            }
            String safeId = sanitizeModelId(modelId);
            File verifiedFile = new File(modelDirectory, stagedFileName(modelId, expectedSha256));
            if (pruneOtherModels) {
                pruneStagedModelDirectory(modelDirectory, verifiedFile);
            }

            String verificationKey = modelDirectory.getAbsolutePath() + ':'
                    + targetAsset + ':' + expectedSha256;
            boolean requiresAuthoritativeRevalidation = pruneOtherModels
                    && !AUTHORITATIVELY_VERIFIED_MODELS.contains(verificationKey);
            if (VERIFIED_MODELS.contains(verificationKey) && verifiedFile.isFile()
                    && !requiresAuthoritativeRevalidation) {
                return verifiedFile;
            }
            if (verifiedFile.isFile() && digestMatches(verifiedFile, expectedSha256)) {
                VERIFIED_MODELS.add(verificationKey);
                if (pruneOtherModels) {
                    AUTHORITATIVELY_VERIFIED_MODELS.add(verificationKey);
                }
                return verifiedFile;
            }
            if (verifiedFile.exists() && !verifiedFile.delete()) {
                throw new IOException("Unable to replace corrupt Client SBS staged model");
            }

            File temporaryFile = File.createTempFile(safeId + '-', ".partial", modelDirectory);
            boolean published = false;
            MessageDigest digest = newSha256Digest();
            try {
                try (InputStream archiveInput = archiveInputOpener.open();
                     FileOutputStream fileOutput = new FileOutputStream(temporaryFile);
                     BufferedOutputStream output = new BufferedOutputStream(
                             fileOutput, MODEL_IO_BUFFER_BYTES)) {
                    extractArchivedModel(archiveInput, targetAsset, output, digest);
                    output.flush();
                    fileOutput.getFD().sync();
                }
                String actual = toHex(digest.digest());
                if (!expectedSha256.equals(actual)) {
                    throw new IOException("Client SBS model " + modelId
                            + " SHA-256 mismatch: expected " + expectedSha256
                            + ", got " + actual);
                }
                if (!temporaryFile.renameTo(verifiedFile)) {
                    throw new IOException("Unable to publish verified Client SBS model file");
                }
                published = true;
            } finally {
                if (!published && temporaryFile.exists() && !temporaryFile.delete()) {
                    LimeLog.warning("Unable to remove incomplete Client SBS model staging file");
                }
            }
            VERIFIED_MODELS.add(verificationKey);
            if (pruneOtherModels) {
                AUTHORITATIVELY_VERIFIED_MODELS.add(verificationKey);
            }
            return verifiedFile;
        }
    }

    /** Package-private deterministic archive core used by JVM tests. */
    static void extractArchivedModel(InputStream archiveInput,
                                     String targetAsset,
                                     OutputStream output,
                                     MessageDigest digest) throws IOException {
        boolean targetFound = false;
        try (BufferedInputStream bufferedInput = new BufferedInputStream(
                     archiveInput, MODEL_IO_BUFFER_BYTES);
             ZstdInputStreamNoFinalizer decompressed = new ZstdInputStreamNoFinalizer(bufferedInput);
             TarArchiveInputStream archive = new TarArchiveInputStream(decompressed)) {
            TarArchiveEntry entry;
            while ((entry = archive.getNextEntry()) != null) {
                if (entry.isFile() && targetAsset.equals(entry.getName())) {
                    copyArchiveEntry(archive, output, digest);
                    targetFound = true;
                    break;
                }
            }
        } catch (LinkageError error) {
            throw new IOException("Unable to load the Client SBS Zstandard decoder", error);
        }

        if (!targetFound) {
            throw new IOException("Client SBS model archive is missing " + targetAsset);
        }
    }

    private static void copyArchiveEntry(InputStream input, OutputStream output,
                                         MessageDigest digest) throws IOException {
        byte[] chunk = new byte[MODEL_IO_BUFFER_BYTES];
        int count;
        while ((count = input.read(chunk)) != -1) {
            if (digest != null) {
                digest.update(chunk, 0, count);
            }
            output.write(chunk, 0, count);
        }
    }

    static String stagedFileName(String modelId, String sha256) {
        return sanitizeModelId(modelId) + '-'
                + sha256.substring(0, 16) + ".tflite";
    }

    private static String sanitizeModelId(String modelId) {
        return modelId.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    /** A bounded manifest whitelist; retaining a file never substitutes for digest validation. */
    private static boolean isCurrentProductionModelFile(String name) {
        for (ClientSbsModelManifest model : ClientSbsModelManifest.productionBuckets()) {
            if (name.equals(stagedFileName(model.getId(), model.getAssetSha256()))) {
                return true;
            }
        }
        return false;
    }

    /** Removes obsolete/partial files while retaining all current on-disk aspect buckets. */
    private static void pruneStagedModelDirectory(File modelDirectory, File selectedFile) {
        File[] stagedFiles = modelDirectory.listFiles();
        if (stagedFiles == null) {
            return;
        }
        for (File stagedFile : stagedFiles) {
            if (stagedFile.equals(selectedFile)) {
                continue;
            }
            String name = stagedFile.getName();
            if (stagedFile.isFile()
                    && !isCurrentProductionModelFile(name)
                    && (name.endsWith(".partial") || name.endsWith(".tflite"))
                    && !stagedFile.delete()) {
                LimeLog.warning("Unable to prune stale Client SBS model cache file: " + name);
            }
        }
    }

    /** Serializes benchmark asset deletion with verification/extraction of that same namespace. */
    static boolean clearBenchmarkModelCache(Context context) {
        synchronized (CACHE_LOCK) {
            return deleteExactCodeCacheChild(context.getCodeCacheDir(),
                    BENCHMARK_MODEL_CACHE, "benchmark model cache");
        }
    }

    /**
     * Recursively deletes {@code childName} only when it resolves to a direct child of the code
     * cache. {@code description} names the cache in the refusal and resolution warnings.
     */
    static boolean deleteExactCodeCacheChild(File codeCache, String childName,
                                             String description) {
        File child = new File(codeCache, childName);
        if (!child.exists()) {
            return true;
        }
        try {
            File canonicalRoot = codeCache.getCanonicalFile();
            File canonicalChild = child.getCanonicalFile();
            if (!canonicalRoot.equals(canonicalChild.getParentFile())) {
                LimeLog.warning("Refusing to remove Client SBS " + description
                        + " outside code cache: " + canonicalChild);
                return false;
            }
            return deleteCacheTree(canonicalChild);
        } catch (IOException error) {
            LimeLog.warning("Unable to resolve Client SBS " + description + ": "
                    + error.getMessage());
            return false;
        }
    }

    private static boolean deleteCacheTree(File entry) {
        if (entry.isDirectory()) {
            File[] children = entry.listFiles();
            if (children == null) {
                return false;
            }
            for (File child : children) {
                if (!deleteCacheTree(child)) {
                    return false;
                }
            }
        }
        return !entry.exists() || entry.delete();
    }

    static boolean digestMatches(File file, String expectedSha256) throws IOException {
        MessageDigest digest = newSha256Digest();
        byte[] chunk = new byte[MODEL_IO_BUFFER_BYTES];
        try (InputStream input = new FileInputStream(file)) {
            int count;
            while ((count = input.read(chunk)) != -1) {
                digest.update(chunk, 0, count);
            }
        }
        return expectedSha256.equals(toHex(digest.digest()));
    }

    private static MessageDigest newSha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError("SHA-256 is unavailable", impossible);
        }
    }

    private static String toHex(byte[] hash) {
        char[] result = new char[hash.length * 2];
        for (int index = 0; index < hash.length; index++) {
            int value = hash[index] & 0xFF;
            result[index * 2] = HEX_DIGITS[value >>> 4];
            result[index * 2 + 1] = HEX_DIGITS[value & 0x0F];
        }
        return new String(result);
    }
}
