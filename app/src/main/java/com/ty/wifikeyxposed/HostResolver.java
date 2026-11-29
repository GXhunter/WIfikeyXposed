package com.ty.wifikeyxposed;

import android.content.pm.ApplicationInfo;
import android.util.AtomicFile;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.wrap.DexField;
import org.luckypray.dexkit.wrap.DexMethod;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** 只在安装阶段解析；关闭 Bridge 后回调持有本代 ClassLoader 解析的成员。 */
final class HostResolver implements AutoCloseable {
    private static final int MAX_FAILURE_LEN = 160;
    private static final int DEX_HEADER_SIZE = 112;
    private static final int DEX_ENDIAN_CONSTANT = 0x12345678;
    private static final Pattern CLASSES_DEX_PATTERN = Pattern.compile("^classes(?:[2-9][0-9]*)?\\.dex$");
    private final ClassLoader mLoader;
    private final String mApk;
    private final String mPackageName;
    private final Consumer<String> mLog;
    private final AtomicFile mCacheFile;
    private final Properties mCache = new Properties();
    private final Map<String, List<String>> mResolved = new HashMap<>();
    private final Map<String, RuntimeException> mFailures = new HashMap<>();
    private final boolean mAllowScan;
    private boolean mFastPathVerified;
    private DexKitBridge mBridge;
    private HostRules mRules;
    private RuntimeException mBridgeFailure;
    private boolean mDirty;

    HostResolver(ApplicationInfo host, ClassLoader loader, Consumer<String> log) throws Exception {
        this(host, loader, log, true);
    }

    HostResolver(ApplicationInfo host, ClassLoader loader, Consumer<String> log, boolean allowScan) throws Exception {
        if (host == null || !"com.snda.wifilocating".equals(host.packageName)) {
            throw new IllegalArgumentException("Unexpected host");
        }
        // shortcut: 当前只验证 base DEX；出现 split/动态代码时先停用自适应，覆盖真实样本后再扩展。
        if (host.splitSourceDirs != null && host.splitSourceDirs.length != 0) {
            throw new IllegalStateException("Split APK requires separate validation");
        }
        mLoader = loader;
        mApk = host.sourceDir;
        mPackageName = host.packageName;
        mLog = log;
        mAllowScan = allowScan;
        mCacheFile = new AtomicFile(new File(host.dataDir, "cache/wifikey-symbols.properties"));
        try (FileInputStream input = mCacheFile.openRead()) {
            mCache.load(input);
        } catch (IOException | IllegalArgumentException ignored) {
            mCache.clear();
        }
        File apkFile = new File(mApk);
        String meta = apkMeta(apkFile);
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
        String sha = fingerprint(apkFile);
        mFastPathVerified = true;
        if (headerValid && sha.equals(mCache.getProperty("apk.sha256"))) {
            mCache.setProperty("apk.meta", meta);
            mDirty = true;
            return;
        }
        resetCache(mCache, HostRules.CACHE_FORMAT, mPackageName, meta, sha);
        mDirty = true;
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
        File apkFile = new File(mApk);
        if (!mFastPathVerified) {
            try {
                String meta = apkMeta(apkFile);
                String sha = fingerprint(apkFile);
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
        if (!hasValidDexHeader(apkFile)) {
            IllegalStateException failure = new IllegalStateException("Unsupported or invalid DEX header");
            mBridgeFailure = failure;
            throw failure;
        }
        try {
            System.loadLibrary("dexkit");
            mBridge = DexKitBridge.create(mApk);
            int threads = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));
            mBridge.setThreadNum(threads);
            mRules = new HostRules(mBridge);
        } catch (LinkageError | RuntimeException e) {
            IllegalStateException failure = new IllegalStateException("DexKit unavailable: " + e.getMessage(), e);
            mBridgeFailure = failure;
            throw failure;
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

    static boolean hasValidDexHeader(File apk) {
        if (apk == null || !apk.isFile()) return false;
        try (ZipFile zip = new ZipFile(apk)) {
            boolean hasPrimaryDex = false;
            byte[] header = new byte[DEX_HEADER_SIZE];
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!CLASSES_DEX_PATTERN.matcher(name).matches()) continue;
                if ("classes.dex".equals(name)) hasPrimaryDex = true;
                if (!isValidDexEntryHeader(zip, entry, header)) return false;
            }
            return hasPrimaryDex;
        } catch (IOException e) {
            return false;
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
        try (FileInputStream input = new FileInputStream(apk)) {
            byte[] buffer = new byte[65536];
            int length;
            while ((length = input.read(buffer)) != -1) digest.update(buffer, 0, length);
        }
        StringBuilder result = new StringBuilder();
        for (byte value : digest.digest()) result.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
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
