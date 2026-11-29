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
    }
}
