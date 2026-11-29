package com.ty.wifikeyxposed;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

public class HostResolverTest {
    private static final String SHA_A = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final String SHA_B = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210";

    @Test
    public void cacheRejectsChangedFormatPackageShaAndDamagedMembers() {
        Properties cache = new Properties();
        HostResolver.resetCache(cache, HostRules.CACHE_FORMAT, "com.snda.wifilocating", "/a.apk|100|1", SHA_A);
        cache.setProperty(HostRules.symbolKey("vip"), "method-one\nmethod-two");
        cache.setProperty(HostRules.failureKey("splash"), "MISSING:splash: candidates=0");
        cache.setProperty("checksum", HostResolver.checksum(cache));

        assertTrue(HostResolver.validCacheHeader(cache, HostRules.CACHE_FORMAT, "com.snda.wifilocating"));
        assertFalse(HostResolver.validCacheHeader(cache, HostRules.CACHE_FORMAT + 1, "com.snda.wifilocating"));
        assertFalse(HostResolver.validCacheHeader(cache, HostRules.CACHE_FORMAT, "other.pkg"));

        cache.setProperty(HostRules.symbolKey("vip"), "method-one");
        assertFalse(HostResolver.validCacheHeader(cache, HostRules.CACHE_FORMAT, "com.snda.wifilocating"));

        HostResolver.resetCache(cache, HostRules.CACHE_FORMAT, "com.snda.wifilocating", "/a.apk|100|1", SHA_B);
        cache.setProperty("checksum", HostResolver.checksum(cache));
        assertTrue(HostResolver.validCacheHeader(cache, HostRules.CACHE_FORMAT, "com.snda.wifilocating"));
        cache.setProperty("apk.sha256", "not-a-sha");
        cache.setProperty("checksum", HostResolver.checksum(cache));
        assertFalse(HostResolver.validCacheHeader(cache, HostRules.CACHE_FORMAT, "com.snda.wifilocating"));
    }

    @Test
    public void fingerprintUsesContentEvenWhenFileSizeDoesNotChange() throws Exception {
        Path file = Files.createTempFile("wifikey-host", ".apk");
        try {
            Files.write(file, new byte[]{1, 2, 3});
            String oldSha = HostResolver.fingerprint(file.toFile());
            String meta = HostResolver.apkMeta(file.toFile());
            assertTrue(meta.contains("|3|"));
            Files.write(file, new byte[]{1, 2, 4});
            assertNotEquals(oldSha, HostResolver.fingerprint(file.toFile()));
        } finally {
            Files.delete(file);
        }
    }

    @Test
    public void failureEncodingCategorizesAndBoundsLength() {
        assertEquals("MISSING:x: candidates=0",
                HostResolver.encodeFailure(new IllegalStateException("x: candidates=0")));
        assertEquals("AMBIGUOUS:x: candidates=2",
                HostResolver.encodeFailure(new IllegalStateException("x: candidates=2")));
        StringBuilder longMsg = new StringBuilder("line1\n");
        for (int i = 0; i < 200; i++) longMsg.append('a');
        String encoded = HostResolver.encodeFailure(new IllegalStateException(longMsg.toString()));
        assertTrue(encoded.startsWith("INVALID:line1 "));
        assertFalse(encoded.contains("\n"));
        assertEquals(160, encoded.length());
    }

    @Test
    public void dexHeaderCheckAcceptsValidDexAndRejectsInvalidOrDex041() throws Exception {
        Path validSingle = Files.createTempFile("valid-single", ".apk");
        Path validMulti = Files.createTempFile("valid-multi", ".apk");
        Path multiDex041 = Files.createTempFile("multi-dex041", ".apk");
        Path truncatedMulti = Files.createTempFile("truncated-multi", ".apk");
        Path badHeaderSize = Files.createTempFile("bad-header-size", ".apk");
        Path noDexZip = Files.createTempFile("nodex", ".apk");
        try {
            byte[] dex039 = validDexHeader("039");
            byte[] dex040 = validDexHeader("040");
            byte[] dex041 = validDexHeader("041");
            byte[] badSize = validDexHeader("039");
            badSize[36] = 0x60;

            writeZipEntries(validSingle, new String[]{"classes.dex"}, new byte[][]{dex039});
            writeZipEntries(validMulti,
                    new String[]{"classes.dex", "classes2.dex", "assets/extra.dex"},
                    new byte[][]{dex039, dex040, new byte[]{1, 2, 3}});
            writeZipEntries(multiDex041,
                    new String[]{"classes.dex", "classes2.dex"},
                    new byte[][]{dex039, dex041});
            writeZipEntries(truncatedMulti,
                    new String[]{"classes.dex", "classes2.dex"},
                    new byte[][]{dex039, new byte[]{'d', 'e', 'x', '\n', '0', '3', '9', 0}});
            writeZipEntries(badHeaderSize, new String[]{"classes.dex"}, new byte[][]{badSize});
            writeZipEntries(noDexZip,
                    new String[]{"AndroidManifest.xml"},
                    new byte[][]{"manifest".getBytes(StandardCharsets.UTF_8)});

            assertTrue(HostResolver.hasValidDexHeader(validSingle.toFile()));
            assertTrue(HostResolver.hasValidDexHeader(validMulti.toFile()));
            assertFalse(HostResolver.hasValidDexHeader(multiDex041.toFile()));
            assertFalse(HostResolver.hasValidDexHeader(truncatedMulti.toFile()));
            assertFalse(HostResolver.hasValidDexHeader(badHeaderSize.toFile()));
            assertFalse(HostResolver.hasValidDexHeader(noDexZip.toFile()));
        } finally {
            Files.deleteIfExists(validSingle);
            Files.deleteIfExists(validMulti);
            Files.deleteIfExists(multiDex041);
            Files.deleteIfExists(truncatedMulti);
            Files.deleteIfExists(badHeaderSize);
            Files.deleteIfExists(noDexZip);
        }
    }

    private static byte[] validDexHeader(String version) {
        byte[] header = new byte[112];
        header[0] = 'd';
        header[1] = 'e';
        header[2] = 'x';
        header[3] = '\n';
        header[4] = (byte) version.charAt(0);
        header[5] = (byte) version.charAt(1);
        header[6] = (byte) version.charAt(2);
        header[7] = 0;
        // header_size = 0x70 (112) little-endian at offset 36
        header[36] = 0x70;
        // endian_tag = 0x12345678 little-endian at offset 40
        header[40] = 0x78;
        header[41] = 0x56;
        header[42] = 0x34;
        header[43] = 0x12;
        return header;
    }

    private static void writeZipEntries(Path target, String[] names, byte[][] contents) throws Exception {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(target))) {
            for (int i = 0; i < names.length; i++) {
                zos.putNextEntry(new ZipEntry(names[i]));
                zos.write(contents[i]);
                zos.closeEntry();
            }
        }
    }
}
