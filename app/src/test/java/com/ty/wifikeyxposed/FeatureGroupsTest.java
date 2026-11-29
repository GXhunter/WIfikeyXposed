package com.ty.wifikeyxposed;

import org.junit.Test;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class FeatureGroupsTest {

    @Test
    public void defaultStateOnlyEnablesBlockUpdate() {
        Map<String, Object> empty = Collections.emptyMap();
        assertEquals(15, FeatureGroups.allGroups().size());
        for (FeatureGroups.Group group : FeatureGroups.allGroups()) {
            boolean expected = FeatureGroups.ID_BLOCK_UPDATE.equals(group.id);
            assertEquals("Unexpected default for " + group.id, expected, FeatureGroups.isEnabled(empty, group.id));
        }

        Map<String, Object> disabledUpdate = Collections.singletonMap("block_update", Boolean.FALSE);
        assertFalse(FeatureGroups.isEnabled(disabledUpdate, FeatureGroups.ID_BLOCK_UPDATE));
    }

    @Test
    public void legacyPreferenceKeysMergeCleanly() {
        Map<String, Object> ads = new HashMap<>();
        ads.put("remove_ads", false);
        ads.put("block_coin_task_ball", true);
        assertTrue(FeatureGroups.isEnabled(ads, FeatureGroups.ID_REMOVE_ADS));

        Map<String, Object> vipOnlyDeepClean = new HashMap<>();
        vipOnlyDeepClean.put("unlock_vip", false);
        vipOnlyDeepClean.put("deep_clean_vip", true);
        assertFalse(FeatureGroups.isEnabled(vipOnlyDeepClean, FeatureGroups.ID_UNLOCK_VIP));

        Map<String, Object> vipEnabled = Collections.singletonMap("unlock_vip", true);
        assertTrue(FeatureGroups.isEnabled(vipEnabled, FeatureGroups.ID_UNLOCK_VIP));

        Map<String, Object> wifiProtect = new HashMap<>();
        wifiProtect.put("block_wifi_clear_config", true);
        wifiProtect.put("block_wifi_post_clean", false);
        assertTrue(FeatureGroups.isEnabled(wifiProtect, FeatureGroups.ID_PROTECT_WIFI_CONFIG));

        Map<String, Object> guides = new HashMap<>();
        guides.put("bypass_qs_guide", false);
        guides.put("bypass_overlay_guide", true);
        assertTrue(FeatureGroups.isEnabled(guides, FeatureGroups.ID_BYPASS_CONNECT_GUIDES));

        Map<String, Object> tabs = Collections.singletonMap("hide_tab_video", true);
        assertTrue(FeatureGroups.isEnabled(tabs, FeatureGroups.ID_TABS_ENTERTAINMENT));
    }

    @Test
    public void tabAndToolMappingsCoverSupportedTargetsWithoutBreakingCoreTabs() {
        assertNull(FeatureGroups.tabIdToGroupId("connect"));
        assertNull(FeatureGroups.tabIdToGroupId("mine"));
        assertNull(FeatureGroups.tabIdToGroupId(null));
        assertEquals(FeatureGroups.ID_TABS_ENTERTAINMENT, FeatureGroups.tabIdToGroupId("movie"));
        assertEquals(FeatureGroups.ID_TABS_ENTERTAINMENT, FeatureGroups.tabIdToGroupId("game"));
        assertEquals(FeatureGroups.ID_TABS_SOCIAL, FeatureGroups.tabIdToGroupId("nearby"));
        assertEquals(FeatureGroups.ID_TABS_SERVICES, FeatureGroups.tabIdToGroupId("deepseek"));

        assertNull(FeatureGroups.legacyNavNameToGroupId("navigation_home"));
        assertNull(FeatureGroups.legacyNavNameToGroupId("navigation_me"));
        assertEquals(FeatureGroups.ID_TABS_ENTERTAINMENT, FeatureGroups.legacyNavNameToGroupId("navigation_video"));
        assertEquals(FeatureGroups.ID_TABS_SOCIAL, FeatureGroups.legacyNavNameToGroupId("navigation_web"));
        assertEquals(FeatureGroups.ID_TABS_SERVICES, FeatureGroups.legacyNavNameToGroupId("navigation_guard"));

        assertEquals(FeatureGroups.ID_HOME_CLEAN_SPEED, FeatureGroups.toolLabelToGroupId("垃圾清理"));
        assertEquals(FeatureGroups.ID_HOME_NETWORK_TOOLS, FeatureGroups.toolLabelToGroupId("网络测速"));
        assertEquals(FeatureGroups.ID_HOME_PROMO_TOOLS, FeatureGroups.toolLabelToGroupId("快看视频"));
        assertEquals(FeatureGroups.ID_HOME_PROMO_TOOLS, FeatureGroups.toolLabelToGroupId("抖音优惠券"));
        assertNull(FeatureGroups.toolLabelToGroupId("unknown_tool"));
    }

    @Test
    public void homeToolsFullyDisabledAndBundleBlockingRespectGroupBoundaries() {
        Map<String, Object> full = new HashMap<>();
        full.put("remove_ads", true);
        full.put("hide_tool_clean", true);
        full.put("hide_tool_speedtest", true);
        full.put("hide_tool_kuaikan", true);
        assertTrue(FeatureGroups.isHomeToolsFullyDisabled(full));
        assertTrue(FeatureGroups.isBundleBlocked(full, "tools.android.bundle"));
        assertFalse(FeatureGroups.isBundleBlocked(full, "connect.android.bundle"));
        assertFalse(FeatureGroups.isBundleBlocked(full, "im.android.bundle"));
        assertFalse(FeatureGroups.isBundleBlocked(full, "dynamicCard.android.bundle"));
        assertFalse(FeatureGroups.isBundleBlocked(full, "pc_grant.android.bundle"));
        assertFalse(FeatureGroups.isBundleBlocked(full, null));

        // 保留任意一个首页工具组时不应跳过 RN 金刚区，也不应阻断 tools.android.bundle
        Map<String, Object> keepSpeedTest = new HashMap<>(full);
        keepSpeedTest.put("hide_tool_speedtest", false);
        assertFalse(FeatureGroups.isHomeToolsFullyDisabled(keepSpeedTest));
        assertFalse(FeatureGroups.isBundleBlocked(keepSpeedTest, "tools.android.bundle"));

        // 云控与社交页签开启时分别阻断对应 RN bundle
        Map<String, Object> extra = new HashMap<>(full);
        extra.put("remove_cloud_control", true);
        extra.put("hide_tab_nearby", true);
        assertTrue(FeatureGroups.isBundleBlocked(extra, "connect.android.bundle"));
        assertTrue(FeatureGroups.isBundleBlocked(extra, "im.android.bundle"));
        assertTrue(FeatureGroups.isBundleBlocked(extra, "square.android.bundle"));
    }
}
