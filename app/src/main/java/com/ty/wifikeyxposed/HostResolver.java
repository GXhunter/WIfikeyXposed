package com.ty.wifikeyxposed;

import android.content.pm.ApplicationInfo;
import android.util.AtomicFile;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.wrap.DexField;
import org.luckypray.dexkit.wrap.DexMethod;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** 只在安装阶段解析；关闭 Bridge 后回调持有本代 ClassLoader 解析的成员。 */
final class HostResolver implements AutoCloseable {
    private static final int MAX_FAILURE_LEN = 160;
    private static final int DEX_HEADER_SIZE = 112;
    private static final int DEX_ENDIAN_CONSTANT = 0x12345678;
    private static final long MAX_MEMORY_DEX_BYTES = 64L * 1024L * 1024L;
    private static final String MERGED_ZIP_PREFIX = "wifikey-dex-merge-";
    private static final String MERGED_ZIP_SUFFIX = ".zip";
    private static final Pattern CLASSES_DEX_PATTERN = Pattern.compile("^classes(?:[2-9][0-9]*)?\\.dex$");
    private final ClassLoader mLoader;
    private final List<File> mApkFiles;
    private final String mPackageName;
    private final Consumer<String> mLog;
    private final File mCacheDir;
    private final AtomicFile mCacheFile;
    private final Properties mCache = new Properties();
    private final Map<String, List<String>> mResolved = new HashMap<>();
    private final Map<String, RuntimeException> mFailures = new HashMap<>();
    private final boolean mAllowScan;
    private boolean mFastPathVerified;
    private DexKitBridge mBridge;
    private HostRules mRules;
    private File mTempMergedApk;
    private RuntimeException mBridgeFailure;
    private boolean mDirty;

    enum DexStatus {
        VALID_CODE,
        NO_DEX,
        INVALID
    }

    HostResolver(ApplicationInfo host, ClassLoader loader, Consumer<String> log) throws Exception {
        this(host, loader, log, true);
    }

    HostResolver(ApplicationInfo host, ClassLoader loader, Consumer<String> log, boolean allowScan) throws Exception {
        if (host == null || !"com.snda.wifilocating".equals(host.packageName)) {
            throw new IllegalArgumentException("Unexpected host");
        }
        mLoader = loader;
        mApkFiles = collectApkFiles(host);
        mPackageName = host.packageName;
        mLog = log;
        mAllowScan = allowScan;
        mCacheDir = new File(host.dataDir, "cache");
        mCacheFile = new AtomicFile(new File(mCacheDir, "wifikey-symbols.properties"));
        if (mAllowScan) {
            cleanupStaleMergedZips(mCacheDir);
        }
        try (FileInputStream input = mCacheFile.openRead()) {
            mCache.load(input);
        } catch (IOException | IllegalArgumentException ignored) {
            mCache.clear();
        }
        String meta = apkMeta(mApkFiles);
        boolean headerValid = validCacheHeader(mCache, HostRules.CACHE_FORMAT, mPackageName);
        if (headerValid && meta.equals(mCache.getProperty("apk.meta"))
                && isSha256Hex(mCache.getProperty("apk.sha256"))) {
            // 元数据匹配已签名的持久化缓存时跳过冷启动全文件 SHA-256 读盘。
            mFastPathVerified = false;
            return;
        }
        if (!mAllowScan) {
            // 辅助进程严格只读主进程缓存，不计算全文件摘要也不写盘。
            mCache.clear();
            mFastPathVerified = true;
            return;
        }
        String sha = fingerprint(mApkFiles);
        mFastPathVerified = true;
        if (headerValid && sha.equals(mCache.getProperty("apk.sha256"))) {
            mCache.setProperty("apk.meta", meta);
            mDirty = true;
            return;
        }
        resetCache(mCache, HostRules.CACHE_FORMAT, mPackageName, meta, sha);
        mDirty = true;
    }

    private static List<File> collectApkFiles(ApplicationInfo host) throws IOException {
        return collectApkFiles(host.sourceDir, host.splitSourceDirs);
    }

    static List<File> collectApkFiles(String sourceDir, String[] splitSourceDirs) throws IOException {
        if (sourceDir == null || sourceDir.isEmpty()) {
            throw new IOException("Host APK missing");
        }
        List<File> files = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        seen.add(sourceDir);
        files.add(new File(sourceDir));
        if (splitSourceDirs != null && splitSourceDirs.length > 0) {
            List<String> splits = new ArrayList<>();
            for (String split : splitSourceDirs) {
                if (split != null && !split.isEmpty() && seen.add(split)) {
                    splits.add(split);
                }
            }
            Collections.sort(splits);
            for (String split : splits) {
                files.add(new File(split));
            }
        }
        return Collections.unmodifiableList(files);
    }

    Method method(String key) throws ReflectiveOperationException {
        return HostRules.unique(methods(key), key);
    }

    List<Method> methods(String key) throws ReflectiveOperationException {
        List<String> values = symbols(key);
        try {
            return restoreMethods(values);
        } catch (ReflectiveOperationException | RuntimeException e) {
            if (!mAllowScan) throw e;
            invalidate(key);
            return restoreMethods(symbols(key));
        }
    }

    private List<Method> restoreMethods(List<String> descriptors) throws ReflectiveOperationException {
        if (descriptors.isEmpty()) throw new NoSuchMethodException("Empty descriptors");
        List<Method> result = new ArrayList<>();
        for (String descriptor : descriptors) {
            Method method = new DexMethod(descriptor).getMethodInstance(mLoader);
            if (!new DexMethod(method).serialize().equals(descriptor)) throw new NoSuchMethodException("Descriptor mismatch");
            method.setAccessible(true);
            result.add(method);
        }
        return result;
    }

    Field field(String key) throws ReflectiveOperationException {
        List<String> values = symbols(key);
        try {
            return restoreField(values);
        } catch (ReflectiveOperationException | RuntimeException e) {
            if (!mAllowScan) throw e;
            invalidate(key);
            return restoreField(symbols(key));
        }
    }

    private Field restoreField(List<String> descriptors) throws ReflectiveOperationException {
        String descriptor = HostRules.unique(descriptors, "field");
        Field field = new DexField(descriptor).getFieldInstance(mLoader);
        if (!new DexField(field).serialize().equals(descriptor)) throw new NoSuchFieldException("Descriptor mismatch");
        field.setAccessible(true);
        return field;
    }

    Class<?> type(String key) throws ClassNotFoundException {
        return HostRules.unique(types(key), key);
    }

    List<Class<?>> types(String key) throws ClassNotFoundException {
        List<String> values = symbols(key);
        try {
            return restoreTypes(values);
        } catch (ClassNotFoundException | RuntimeException e) {
            if (!mAllowScan) throw e;
            invalidate(key);
            return restoreTypes(symbols(key));
        }
    }

    private List<Class<?>> restoreTypes(List<String> names) throws ClassNotFoundException {
        if (names.isEmpty()) throw new ClassNotFoundException("Empty class list");
        List<Class<?>> result = new ArrayList<>(names.size());
        for (String name : names) result.add(mLoader.loadClass(name));
        return result;
    }

    private List<String> symbols(String key) {
        if (mFailures.containsKey(key)) throw mFailures.get(key);
        if (mResolved.containsKey(key)) return mResolved.get(key);
        String symKey = HostRules.symbolKey(key);
        String cached = mCache.getProperty(symKey);
        if (cached != null && !cached.isEmpty()) {
            List<String> values = Arrays.asList(cached.split("\n"));
            mResolved.put(key, values);
            mLog.accept("Resolved " + key + " (cache): " + values);
            return values;
        }
        String failKey = HostRules.failureKey(key);
        String cachedFailure = mCache.getProperty(failKey);
        if (cachedFailure != null && !cachedFailure.isEmpty()) {
            IllegalStateException failure = new IllegalStateException("Cached failure for " + key + ": " + cachedFailure);
            mFailures.put(key, failure);
            throw failure;
        }
        if (!mAllowScan) {
            throw new IllegalStateException("Scan disabled in secondary process: " + key);
        }
        try {
            ensureBridge();
        } catch (RuntimeException e) {
            mFailures.put(key, e);
            throw e;
        }
        try {
            List<String> values = mRules.resolve(key);
            mResolved.put(key, values);
            mCache.setProperty(symKey, String.join("\n", values));
            mCache.remove(failKey);
            mDirty = true;
            mLog.accept("Resolved " + key + " (scan): " + values);
            return values;
        } catch (IllegalStateException e) {
            mCache.setProperty(failKey, encodeFailure(e));
            mCache.remove(symKey);
            mDirty = true;
            mFailures.put(key, e);
            throw e;
        } catch (RuntimeException e) {
            mFailures.put(key, e);
            throw e;
        }
    }

    private void ensureBridge() {
        if (mBridge != null) return;
        if (mBridgeFailure != null) throw mBridgeFailure;
        if (!mFastPathVerified) {
            try {
                String meta = apkMeta(mApkFiles);
                String sha = fingerprint(mApkFiles);
                mFastPathVerified = true;
                if (!sha.equals(mCache.getProperty("apk.sha256"))) {
                    resetCache(mCache, HostRules.CACHE_FORMAT, mPackageName, meta, sha);
                    mResolved.clear();
                    mFailures.clear();
                    mDirty = true;
                    mLog.accept("Host APK digest changed after fast-path; symbol cache reset");
                }
            } catch (Exception e) {
                IllegalStateException failure = new IllegalStateException("Host fingerprint check failed", e);
                mBridgeFailure = failure;
                throw failure;
            }
        }
        List<File> codeApks;
        try {
            codeApks = selectCodeApks(mApkFiles);
        } catch (IllegalStateException e) {
            mBridgeFailure = e;
            throw e;
        }
        try {
            System.loadLibrary("dexkit");
            mBridge = openBridge(codeApks);
            int threads = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));
            mBridge.setThreadNum(threads);
            mRules = new HostRules(mBridge);
        } catch (LinkageError | RuntimeException e) {
            cleanupTempMergedApk();
            IllegalStateException failure = new IllegalStateException("DexKit unavailable: " + e.getMessage(), e);
            mBridgeFailure = failure;
            throw failure;
        }
    }

    private DexKitBridge openBridge(List<File> codeApks) {
        if (codeApks.size() == 1) {
            return DexKitBridge.create(codeApks.get(0).getPath());
        }
        try {
            mTempMergedApk = mergeCodeApksToZip(codeApks, mCacheDir);
            mLog.accept("Merged " + codeApks.size() + " code APKs for DexKit scan");
            return DexKitBridge.create(mTempMergedApk.getPath());
        } catch (IOException mergeError) {
            cleanupTempMergedApk();
            mLog.accept("Temp DEX merge unavailable, trying bounded in-memory fallback: " + mergeError.getMessage());
            long maxHeapBytes = Math.max(16L * 1024L * 1024L, Runtime.getRuntime().maxMemory() / 4L);
            long limit = Math.min(MAX_MEMORY_DEX_BYTES, maxHeapBytes);
            try {
                byte[][] dexBuffers = readCodeApksToMemory(codeApks, limit);
                return DexKitBridge.create(dexBuffers);
            } catch (IOException memError) {
                throw new IllegalStateException("Split DEX load failed: " + memError.getMessage(), memError);
            }
        }
    }

    private void cleanupTempMergedApk() {
        if (mTempMergedApk != null) {
            if (mTempMergedApk.exists() && !mTempMergedApk.delete()) {
                mTempMergedApk.deleteOnExit();
            }
            mTempMergedApk = null;
        }
    }

    private void invalidate(String key) {
        if (!mAllowScan) return;
        mResolved.remove(key);
        mCache.remove(HostRules.symbolKey(key));
        mCache.remove(HostRules.failureKey(key));
        mDirty = true;
        mLog.accept("Rebuilding invalid symbol: " + key);
    }

    static String encodeFailure(Throwable error) {
        String message = error.getMessage();
        String prefix = message != null && message.contains("candidates=0") ? "MISSING:"
                : message != null && message.contains("candidates=") ? "AMBIGUOUS:" : "INVALID:";
        String safe = message == null ? "" : message.replace('\r', ' ').replace('\n', ' ');
        String encoded = prefix + safe;
        return encoded.length() > MAX_FAILURE_LEN ? encoded.substring(0, MAX_FAILURE_LEN) : encoded;
    }

    static String apkMeta(File apk) throws IOException {
        if (apk == null || !apk.isFile()) throw new IOException("Host APK missing");
        return apk.getPath() + "|" + apk.length() + "|" + apk.lastModified();
    }

    static String apkMeta(List<File> apkFiles) throws IOException {
        if (apkFiles == null || apkFiles.isEmpty()) throw new IOException("Host APK missing");
        if (apkFiles.size() == 1) return apkMeta(apkFiles.get(0));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < apkFiles.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(apkMeta(apkFiles.get(i)));
        }
        return sb.toString();
    }

    static boolean hasValidDexHeader(File apk) {
        return inspectApkDex(apk, true) == DexStatus.VALID_CODE;
    }

    /**
     * 校验基础 APK 与所有 split APK 的 DEX 文件头：
     * - base.apk 必须含有效 classes.dex 且全部 classes*.dex 通过 112 字节头检查；
     * - 纯资源 / 原生库 split（无根目录 classes*.dex）安全过滤；
     * - 任意含非法/不支持 DEX 版本（如 DEX 041）或损坏的 split 一律拒绝进入 libdexkit。
     */
    static List<File> selectCodeApks(List<File> apkFiles) {
        if (apkFiles == null || apkFiles.isEmpty()) {
            throw new IllegalStateException("Host APK missing");
        }
        List<File> codeApks = new ArrayList<>();
        File base = apkFiles.get(0);
        if (inspectApkDex(base, true) != DexStatus.VALID_CODE) {
            throw new IllegalStateException("Unsupported or invalid DEX header");
        }
        codeApks.add(base);
        for (int i = 1; i < apkFiles.size(); i++) {
            File split = apkFiles.get(i);
            DexStatus status = inspectApkDex(split, false);
            if (status == DexStatus.VALID_CODE) {
                codeApks.add(split);
            } else if (status == DexStatus.INVALID) {
                throw new IllegalStateException("Unsupported or invalid DEX header in split: " + split.getName());
            }
        }
        return codeApks;
    }

    static DexStatus inspectApkDex(File apk, boolean requirePrimaryDex) {
        if (apk == null || !apk.isFile()) return DexStatus.INVALID;
        try (ZipFile zip = new ZipFile(apk)) {
            boolean hasAnyDex = false;
            boolean hasPrimaryDex = false;
            byte[] header = new byte[DEX_HEADER_SIZE];
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!CLASSES_DEX_PATTERN.matcher(name).matches()) continue;
                hasAnyDex = true;
                if ("classes.dex".equals(name)) hasPrimaryDex = true;
                if (!isValidDexEntryHeader(zip, entry, header)) return DexStatus.INVALID;
            }
            if (!hasAnyDex) return requirePrimaryDex ? DexStatus.INVALID : DexStatus.NO_DEX;
            if (requirePrimaryDex && !hasPrimaryDex) return DexStatus.INVALID;
            return DexStatus.VALID_CODE;
        } catch (IOException e) {
            return DexStatus.INVALID;
        }
    }

    static File mergeCodeApksToZip(List<File> codeApks, File cacheDir) throws IOException {
        if (cacheDir == null) throw new IOException("Cache directory unavailable");
        if (!cacheDir.isDirectory() && !cacheDir.mkdirs()) {
            throw new IOException("Cannot create cache directory");
        }
        File temp = File.createTempFile(MERGED_ZIP_PREFIX, MERGED_ZIP_SUFFIX, cacheDir);
        boolean ok = false;
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(temp))) {
            zos.setLevel(Deflater.NO_COMPRESSION);
            byte[] buffer = new byte[65536];
            int dexIndex = 1;
            for (File apk : codeApks) {
                try (ZipFile zip = new ZipFile(apk)) {
                    List<ZipEntry> dexEntries = collectSortedDexEntries(zip);
                    for (ZipEntry entry : dexEntries) {
                        String outName = dexIndex == 1 ? "classes.dex" : "classes" + dexIndex + ".dex";
                        dexIndex++;
                        zos.putNextEntry(new ZipEntry(outName));
                        try (InputStream in = zip.getInputStream(entry)) {
                            int n;
                            while ((n = in.read(buffer)) != -1) zos.write(buffer, 0, n);
                        }
                        zos.closeEntry();
                    }
                }
            }
            ok = true;
            return temp;
        } finally {
            if (!ok && temp.exists() && !temp.delete()) {
                temp.deleteOnExit();
            }
        }
    }

    static byte[][] readCodeApksToMemory(List<File> codeApks, long maxTotalBytes) throws IOException {
        List<byte[]> result = new ArrayList<>();
        long total = 0L;
        byte[] buffer = new byte[65536];
        for (File apk : codeApks) {
            try (ZipFile zip = new ZipFile(apk)) {
                List<ZipEntry> dexEntries = collectSortedDexEntries(zip);
                for (ZipEntry entry : dexEntries) {
                    long declaredSize = entry.getSize();
                    if (declaredSize > 0 && total + declaredSize > maxTotalBytes) {
                        throw new IllegalStateException("Split DEX exceeds in-memory limit");
                    }
                    ByteArrayOutputStream out = new ByteArrayOutputStream(
                            declaredSize > 0 && declaredSize <= Integer.MAX_VALUE ? (int) declaredSize : 65536);
                    try (InputStream in = zip.getInputStream(entry)) {
                        int n;
                        while ((n = in.read(buffer)) != -1) {
                            total += n;
                            if (total > maxTotalBytes) {
                                throw new IllegalStateException("Split DEX exceeds in-memory limit");
                            }
                            out.write(buffer, 0, n);
                        }
                    }
                    result.add(out.toByteArray());
                }
            }
        }
        return result.toArray(new byte[0][]);
    }

    private static List<ZipEntry> collectSortedDexEntries(ZipFile zip) {
        List<ZipEntry> dexEntries = new ArrayList<>();
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            if (CLASSES_DEX_PATTERN.matcher(entry.getName()).matches()) {
                dexEntries.add(entry);
            }
        }
        dexEntries.sort((a, b) -> Integer.compare(dexOrdinal(a.getName()), dexOrdinal(b.getName())));
        return dexEntries;
    }

    private static int dexOrdinal(String name) {
        if ("classes.dex".equals(name)) return 1;
        return Integer.parseInt(name.substring("classes".length(), name.length() - ".dex".length()));
    }

    static void cleanupStaleMergedZips(File cacheDir) {
        if (cacheDir == null || !cacheDir.isDirectory()) return;
        File[] files = cacheDir.listFiles((dir, name) ->
                name.startsWith(MERGED_ZIP_PREFIX) && name.endsWith(MERGED_ZIP_SUFFIX));
        if (files == null) return;
        for (File stale : files) {
            //noinspection ResultOfMethodCallIgnored
            stale.delete();
        }
    }

    private static boolean isValidDexEntryHeader(ZipFile zip, ZipEntry entry, byte[] header) throws IOException {
        try (InputStream in = zip.getInputStream(entry)) {
            int read = 0;
            while (read < DEX_HEADER_SIZE) {
                int n = in.read(header, read, DEX_HEADER_SIZE - read);
                if (n <= 0) return false;
                read += n;
            }
        }
        if (header[0] != 'd' || header[1] != 'e' || header[2] != 'x' || header[3] != '\n' || header[7] != 0) {
            return false;
        }
        if (header[4] != '0') return false;
        boolean supportedVersion = (header[5] == '3' && header[6] >= '5' && header[6] <= '9')
                || (header[5] == '4' && header[6] == '0');
        if (!supportedVersion) return false;
        int headerSize = readLittleEndianInt(header, 36);
        int endianTag = readLittleEndianInt(header, 40);
        return headerSize == DEX_HEADER_SIZE && endianTag == DEX_ENDIAN_CONSTANT;
    }

    private static int readLittleEndianInt(byte[] buf, int offset) {
        return (buf[offset] & 0xFF)
                | ((buf[offset + 1] & 0xFF) << 8)
                | ((buf[offset + 2] & 0xFF) << 16)
                | ((buf[offset + 3] & 0xFF) << 24);
    }

    private static boolean isSha256Hex(String value) {
        if (value == null || value.length() != 64) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex) return false;
        }
        return true;
    }

    static void resetCache(Properties cache, int format, String packageName, String meta, String sha256) {
        cache.clear();
        cache.setProperty("format", Integer.toString(format));
        cache.setProperty("package", packageName);
        cache.setProperty("apk.meta", meta);
        cache.setProperty("apk.sha256", sha256);
    }

    static boolean validCacheHeader(Properties values, int format, String packageName) {
        return Integer.toString(format).equals(values.getProperty("format"))
                && packageName.equals(values.getProperty("package"))
                && isSha256Hex(values.getProperty("apk.sha256"))
                && checksum(values).equals(values.getProperty("checksum"));
    }

    static String fingerprint(File apk) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        updateDigestWithFile(digest, apk);
        return toHex(digest.digest());
    }

    static String fingerprint(List<File> apkFiles) throws Exception {
        if (apkFiles == null || apkFiles.isEmpty()) throw new IOException("Host APK missing");
        if (apkFiles.size() == 1) return fingerprint(apkFiles.get(0));
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (File apk : apkFiles) {
            String header = apk.getPath() + "\u0000" + apk.length() + "\u0000";
            digest.update(header.getBytes(StandardCharsets.UTF_8));
            updateDigestWithFile(digest, apk);
        }
        return toHex(digest.digest());
    }

    private static void updateDigestWithFile(MessageDigest digest, File apk) throws IOException {
        try (FileInputStream input = new FileInputStream(apk)) {
            byte[] buffer = new byte[65536];
            int length;
            while ((length = input.read(buffer)) != -1) digest.update(buffer, 0, length);
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) result.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        return result.toString();
    }

    static String checksum(Properties values) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String key : new java.util.TreeSet<>(values.stringPropertyNames())) {
                if (key.equals("checksum")) continue;
                digest.update((key + "\u0000" + values.getProperty(key) + "\u0000")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            StringBuilder result = new StringBuilder();
            for (byte value : digest.digest()) result.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
            return result.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void close() {
        if (mBridge != null) {
            mBridge.close();
            mBridge = null;
            mRules = null;
        }
        cleanupTempMergedApk();
        if (!mDirty || !mAllowScan) return;
        FileOutputStream output = null;
        try {
            mCache.setProperty("checksum", checksum(mCache));
            output = mCacheFile.startWrite();
            mCache.store(output, "WiFiKey resolved members");
            mCacheFile.finishWrite(output);
            mDirty = false;
        } catch (IOException e) {
            mCacheFile.failWrite(output);
            mLog.accept("Symbol cache not saved: " + e.getClass().getSimpleName());
        }
    }
}
