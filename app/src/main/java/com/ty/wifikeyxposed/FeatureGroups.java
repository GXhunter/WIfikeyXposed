package com.ty.wifikeyxposed;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * UI 与 MainHook 共用的配置分组契约，合并为 15 项远程开关并兼容历史配置键。
 */
public final class FeatureGroups {

    public static final String ID_REMOVE_ADS = "group_remove_ads";
    public static final String ID_UNLOCK_VIP = "group_unlock_vip";
    public static final String ID_BLOCK_UPDATE = "group_block_update";
    public static final String ID_BYPASS_CONNECT_GUIDES = "group_bypass_connect_guides";

    public static final String ID_TABS_ENTERTAINMENT = "group_tabs_entertainment";
    public static final String ID_TABS_SOCIAL = "group_tabs_social";
    public static final String ID_TABS_SERVICES = "group_tabs_services";

    public static final String ID_HOME_CLEAN_SPEED = "group_home_clean_speed";
    public static final String ID_HOME_NETWORK_TOOLS = "group_home_network_tools";
    public static final String ID_HOME_PROMO_TOOLS = "group_home_promo_tools";

    public static final String ID_REMOVE_CLOUD_CONTROL = "group_remove_cloud_control";
    public static final String ID_LITE_TEENAGER = "group_lite_teenager";
    public static final String ID_PROTECT_WIFI_CONFIG = "group_protect_wifi_config";
    public static final String ID_BYPASS_ANTI_TAMPER = "group_bypass_anti_tamper";
    public static final String ID_FIX_NATIVE_BRIDGE = "group_fix_native_bridge";

    public static final class Group {
        public final String id;
        public final String[] readKeys;
        public final String[] writeKeys;
        public final boolean defaultEnabled;

        private Group(String id, String[] readKeys, String[] writeKeys, boolean defaultEnabled) {
            this.id = id;
            this.readKeys = readKeys;
            this.writeKeys = writeKeys;
            this.defaultEnabled = defaultEnabled;
        }

        private Group(String id, boolean defaultEnabled, String... keys) {
            this(id, keys, keys, defaultEnabled);
        }
    }

    private static final List<Group> ALL_GROUPS = Collections.unmodifiableList(Arrays.asList(
            new Group(ID_REMOVE_ADS, false, "remove_ads", "block_coin_task_ball"),
            new Group(
                    ID_UNLOCK_VIP,
                    new String[]{"unlock_vip"},
                    new String[]{"unlock_vip", "deep_clean_vip"},
                    false
            ),
            new Group(ID_BLOCK_UPDATE, true, "block_update"),
            new Group(ID_BYPASS_CONNECT_GUIDES, false, "bypass_qs_guide", "bypass_overlay_guide"),

            new Group(
                    ID_TABS_ENTERTAINMENT,
                    false,
                    "hide_tab_video", "hide_tab_film", "hide_tab_game", "hide_tab_welfare", "hide_tab_shopmall"
            ),
            new Group(
                    ID_TABS_SOCIAL,
                    false,
                    "hide_tab_nearby", "hide_tab_im", "hide_tab_kouxin", "hide_tab_web"
            ),
            new Group(
                    ID_TABS_SERVICES,
                    false,
                    "hide_tab_deepseek", "hide_tab_ai", "hide_tab_guard", "hide_tab_bus"
            ),

            new Group(
                    ID_HOME_CLEAN_SPEED,
                    false,
                    "hide_tool_clean", "hide_tool_speedup", "hide_tool_cooling", "hide_tool_pieces", "hide_speed_up"
            ),
            new Group(
                    ID_HOME_NETWORK_TOOLS,
                    false,
                    "hide_tool_speedtest", "hide_tool_network", "hide_tool_security"
            ),
            new Group(
                    ID_HOME_PROMO_TOOLS,
                    false,
                    "hide_tool_kuaikan", "hide_tool_novel", "hide_tool_game",
                    "hide_tool_douyin_coupon", "hide_tool_friend_msg", "hide_tool_more"
            ),

            new Group(ID_REMOVE_CLOUD_CONTROL, false, "remove_cloud_control"),
            new Group(ID_LITE_TEENAGER, false, "lite_teenager"),
            new Group(
                    ID_PROTECT_WIFI_CONFIG,
                    false,
                    "block_wifi_clear_config", "block_wifi_delete_model", "block_wifi_post_clean"
            ),
            new Group(ID_BYPASS_ANTI_TAMPER, false, "bypass_anti_tamper"),
            new Group(ID_FIX_NATIVE_BRIDGE, false, "fix_native_bridge_crash")
    ));

    private static final Map<String, Group> GROUP_MAP;

    static {
        Map<String, Group> map = new HashMap<>();
        for (Group g : ALL_GROUPS) {
            map.put(g.id, g);
        }
        GROUP_MAP = Collections.unmodifiableMap(map);
    }

    private FeatureGroups() {}

    public static Group byId(String groupId) {
        return groupId == null ? null : GROUP_MAP.get(groupId);
    }

    public static List<Group> allGroups() {
        return ALL_GROUPS;
    }

    public static String[] writeKeysFor(String groupId) {
        Group group = byId(groupId);
        return group == null ? new String[0] : group.writeKeys;
    }

    public static boolean isEnabled(Map<String, ?> settings, String groupId) {
        Group group = byId(groupId);
        if (group == null) return false;
        if (settings == null || settings.isEmpty()) return group.defaultEnabled;

        boolean hasAnyBoolean = false;
        for (String key : group.readKeys) {
            Object value = settings.get(key);
            if (value instanceof Boolean) {
                hasAnyBoolean = true;
                if ((Boolean) value) return true;
            }
        }
        return hasAnyBoolean ? false : group.defaultEnabled;
    }

    public static String tabIdToGroupId(String id) {
        if (id == null) return null;
        switch (id) {
            case "movie":
            case "film":
            case "game":
            case "welfare":
            case "shopmall":
                return ID_TABS_ENTERTAINMENT;
            case "nearby":
            case "im":
            case "kouxin":
                return ID_TABS_SOCIAL;
            case "deepseek":
            case "ai":
            case "guard":
            case "bus":
                return ID_TABS_SERVICES;
            case "connect":
            case "mine":
            default:
                return null;
        }
    }

    public static String legacyNavNameToGroupId(String resName) {
        if (resName == null) return null;
        switch (resName) {
            case "navigation_video":
            case "navigation_welfare":
                return ID_TABS_ENTERTAINMENT;
            case "navigation_nearby":
            case "navigation_im":
            case "navigation_web":
            case "navigation_kouxin":
                return ID_TABS_SOCIAL;
            case "navigation_guard":
                return ID_TABS_SERVICES;
            case "navigation_home":
            case "navigation_me":
            default:
                return null;
        }
    }

    public static String toolLabelToGroupId(String label) {
        if (label == null || label.isEmpty()) return null;
        switch (label) {
            case "垃圾清理":
            case "手机加速":
            case "手机降温":
            case "文件碎片":
                return ID_HOME_CLEAN_SPEED;
            case "网络测速":
            case "网络加速":
            case "安全检测":
                return ID_HOME_NETWORK_TOOLS;
            case "免费小说":
            case "游戏中心":
            case "更多":
            case "好友消息":
                return ID_HOME_PROMO_TOOLS;
            default:
                if (label.contains("快看") || label.contains("抖音优惠")) {
                    return ID_HOME_PROMO_TOOLS;
                }
                return null;
        }
    }

    /** 只有去广告与全部首页工具组均开启时，才完全跳过首页 RN 金刚区容器加载。 */
    public static boolean isHomeToolsFullyDisabled(Map<String, ?> settings) {
        return isEnabled(settings, ID_REMOVE_ADS)
                && isEnabled(settings, ID_HOME_CLEAN_SPEED)
                && isEnabled(settings, ID_HOME_NETWORK_TOOLS)
                && isEnabled(settings, ID_HOME_PROMO_TOOLS);
    }

    /** 按当前已启用功能组判断指定 RN Bundle 是否应跳过后台状态检查与下载。 */
    public static boolean isBundleBlocked(Map<String, ?> settings, String bundleName) {
        if (bundleName == null) return false;
        switch (bundleName) {
            case "tools.android.bundle":
                return isHomeToolsFullyDisabled(settings);
            case "connect.android.bundle":
                return isEnabled(settings, ID_REMOVE_CLOUD_CONTROL);
            case "im.android.bundle":
            case "square.android.bundle":
                return isEnabled(settings, ID_TABS_SOCIAL);
            default:
                return false;
        }
    }
}
