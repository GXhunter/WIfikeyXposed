package com.ty.wifikeyxposed;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class HostRulesTest {
    @Test
    public void missingAndAmbiguousTargetsAreRejected() {
        assertThrows(IllegalStateException.class, () -> HostRules.unique(Collections.emptyList(), "missing"));
        assertThrows(IllegalStateException.class, () -> HostRules.unique(Arrays.asList("old", "new"), "ambiguous"));
        assertEquals("only", HostRules.unique(Collections.singletonList("only"), "unique"));
    }

    @Test
    public void allRuleKeysHavePositiveVersionsAndDistinctCacheKeys() {
        String[] all = HostRules.allKeys();
        assertEquals(HostRules.KEYS.length + HostRules.OPTIONAL_KEYS.length, all.length);
        Set<String> seen = new HashSet<>();
        for (String key : all) {
            assertTrue("Duplicate key: " + key, seen.add(key));
            assertTrue(HostRules.ruleVersion(key) >= 1);
            assertNotEquals(HostRules.symbolKey(key), HostRules.failureKey(key));
        }
        assertThrows(IllegalArgumentException.class, () -> HostRules.ruleVersion("unknown_rule"));
        assertTrue(HostRules.ruleVersion("overlay") >= 3);
        assertTrue(HostRules.ruleVersion("vip_info_expired") >= 2);
        assertTrue(HostRules.ruleVersion("vip_info_svip") >= 2);
        assertTrue(HostRules.ruleVersion("vip_info_category") >= 2);
    }

    @Test
    public void vipAccessorNameDerivationRequiresUniqueIntersectionAndDifference() {
        Set<String> isVipCalls = Collections.singleton("k");
        Set<String> isSvipCalls = new HashSet<>(Arrays.asList("k", "v"));
        String[] forward = HostRules.deriveVipAccessorNames(isVipCalls, isSvipCalls);
        assertEquals("k", forward[0]);
        assertEquals("v", forward[1]);

        String[] reverse = HostRules.deriveVipAccessorNames(isSvipCalls, isVipCalls);
        assertEquals("k", reverse[0]);
        assertEquals("v", reverse[1]);

        // 缺少交集、缺少差集或存在多个歧义访问器时均须拒绝
        assertThrows(IllegalStateException.class, () ->
                HostRules.deriveVipAccessorNames(Collections.singleton("k"), Collections.singleton("k")));
        assertThrows(IllegalStateException.class, () ->
                HostRules.deriveVipAccessorNames(Collections.singleton("a"), Collections.singleton("b")));
        assertThrows(IllegalStateException.class, () ->
                HostRules.deriveVipAccessorNames(
                        new HashSet<>(Arrays.asList("k", "g")),
                        new HashSet<>(Arrays.asList("k", "g", "v"))));
        assertThrows(IllegalStateException.class, () ->
                HostRules.deriveVipAccessorNames(
                        Collections.singleton("k"),
                        new HashSet<>(Arrays.asList("k", "v", "g"))));
    }
}
