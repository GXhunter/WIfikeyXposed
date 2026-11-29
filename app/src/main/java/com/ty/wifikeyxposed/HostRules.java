package com.ty.wifikeyxposed;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.ClassData;
import org.luckypray.dexkit.result.FieldData;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.result.UsingFieldData;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** 规则不使用混淆短名；独立于 Android，便于在真实 APK 上复用同一套验证。 */
final class HostRules {
    static final int CACHE_FORMAT = 2;
    static final String DIALOG = "com.wifitutu.ui.dialog.ConnectDialog";
    static final String LAUNCHER = "com.wifitutu.ui.launcher.LauncherActivity";
    static final String HOME = "com.wifitutu.ui.home.HomeDialog";
    static final String STATE = "com.wifitutu.widget.core.ConnProcessState";
    static final String[] KEYS = {"update", "vip", "teen_running", "teen_limited", "teen_open", "teen_close",
            "qs_added", "overlay", "wifi_clear", "wifi_connect", "wifi_delete_mode", "wifi_cleanup",
            "connect_speed", "connect_launch", "connect_state", "connect_flag", "portal_flag",
            "connect_redirect", "banner_skin", "splash", "no_splash", "home_badge",
            "map_bind", "map_binding", "home_register", "bubble_module", "film_module", "cloud_config"};
    static final String[] OPTIONAL_KEYS = {
            "native_loader", "native_bridges",
            "ad_business_module", "ad_main_module",
            "bundle_fetch", "bundle_req_item", "connect_rn_gates"
    };
    private static final Map<String, Integer> RULE_VERSIONS = buildRuleVersions();

    private final DexKitBridge mBridge;
    private final Map<String, MethodData> mMethods = new LinkedHashMap<>();
    private ClassData mBubbleModule;
    private ClassData mFilmModule;
    private String mHomeModuleSuper;

    HostRules(DexKitBridge bridge) {
        mBridge = bridge;
    }

    private static Map<String, Integer> buildRuleVersions() {
        Map<String, Integer> versions = new LinkedHashMap<>();
        for (String key : KEYS) versions.put(key, 2);
        for (String key : OPTIONAL_KEYS) versions.put(key, 2);
        versions.put("bundle_fetch", 3);
        return Collections.unmodifiableMap(versions);
    }

    static int ruleVersion(String key) {
        Integer version = RULE_VERSIONS.get(key);
        if (version == null) throw new IllegalArgumentException("Unknown capability: " + key);
        return version;
    }

    static String[] allKeys() {
        String[] all = new String[KEYS.length + OPTIONAL_KEYS.length];
        System.arraycopy(KEYS, 0, all, 0, KEYS.length);
        System.arraycopy(OPTIONAL_KEYS, 0, all, KEYS.length, OPTIONAL_KEYS.length);
        return all;
    }

    static String symbolKey(String key) {
        return "sym." + key + ".v" + ruleVersion(key);
    }

    static String failureKey(String key) {
        return "fail." + key + ".v" + ruleVersion(key);
    }

    List<String> resolve(String key) {
        if (key.equals("cloud_config")) {
            List<MethodData> methods = concrete(signature(null, "org.json.JSONObject", "java.lang.String")
                    .name("getConfig").declaredClass(ClassMatcher.create()
                            .addInterface("com.link.ida.sdk.protocol.api.interfaces.IWfRemoteConfig")));
            if (methods.isEmpty()) throw new IllegalStateException("Remote config implementations: candidates=0");
            List<String> result = new ArrayList<>();
            for (MethodData method : methods) result.add(method.getDescriptor());
            return result;
        }
        if (key.equals("film_module") || key.equals("bubble_module")
                || key.equals("ad_business_module") || key.equals("ad_main_module")) {
            return Arrays.asList(resolveHomeModule(key).getName());
        }
        if (key.equals("bundle_req_item")) {
            return Collections.singletonList(
                    classWithStrings("BundleItemConfigExt(bundleType=", ", bizModule=").getName());
        }
        if (key.equals("connect_rn_gates")) {
            String owner = "com.wifitutu.manager.mgr.ConnectRnManager";
            List<String> descriptors = new ArrayList<>(3);
            descriptors.add(unique(concrete(signature(owner, "boolean").usingEqStrings("V1_LSKEY_151232")),
                    "connect_rn_bbc").getDescriptor());
            descriptors.add(unique(concrete(signature(owner, "boolean").usingEqStrings("V1_LSKEY_166400")),
                    "connect_rn_agent").getDescriptor());
            descriptors.add(unique(concrete(signature(owner, "boolean").usingEqStrings("V1_LSKEY_166910")),
                    "connect_rn_double").getDescriptor());
            return descriptors;
        }
        if (key.equals("vip")) {
            MethodData userGetter = unique(concrete(MethodMatcher.create()
                    .usingEqStrings("null cannot be cast to non-null type com.wifitutu.link.foundation.core.IUserManager")),
                    "user manager getter");
            String owner = userGetter.getClassName();
            String userType = userGetter.getReturnTypeName();
            List<MethodData> methods = filter(concrete(MethodMatcher.create().declaredClass(owner)
                    .returnType("boolean").paramTypes(userType)),
                    m -> isVipCheck(m, userType));
            if (methods.size() != 2) {
                throw new IllegalStateException("VIP checks: expected two static checks, found " + methods.size());
            }
            List<String> result = new ArrayList<>();
            for (MethodData method : methods) result.add(method.getDescriptor());
            return result;
        }
        if (key.equals("wifi_delete_mode")) {
            return Arrays.asList(fieldUsedBy(method("wifi_connect"), "boolean", true).getDescriptor());
        }
        if (key.equals("portal_flag")) {
            return Arrays.asList(fieldUsedBy(method("connect_speed"), "int", true).getDescriptor());
        }
        if (key.equals("no_splash")) {
            return Arrays.asList(fieldUsedBy(method("splash"), "boolean", true).getDescriptor());
        }
        if (key.equals("native_bridges")) {
            List<ClassData> classes = filter(mBridge.findClass(FindClass.create()
                    .searchPackages("com.wifitutu.link.foundation.native_.bridge.generated")),
                    c -> c.getMethods().stream().anyMatch(m -> Modifier.isNative(m.getModifiers())));
            if (classes.isEmpty()) throw new IllegalStateException("native_bridges: candidates=0");
            List<String> names = new ArrayList<>();
            for (ClassData cls : classes) names.add(cls.getName());
            Collections.sort(names);
            return names;
        }
        return Arrays.asList(method(key).getDescriptor());
    }

    private static boolean isVipCheck(MethodData method, String userType) {
        if (!Modifier.isStatic(method.getModifiers())) return false;
        ClassData vipInfo = null;
        for (MethodData call : method.getInvokes()) {
            if (!userType.equals(call.getClassName()) || call.getParamCount() != 0) continue;
            ClassData ret = call.getReturnType();
            if (ret != null && ret.getMethods().stream().anyMatch(m -> m.getParamCount() == 0
                    && "com.wifitutu.link.foundation.core.VIP_CATEGORY".equals(m.getReturnTypeName()))) {
                vipInfo = ret;
                break;
            }
        }
        if (vipInfo == null) return false;
        Set<String> vipHierarchy = new HashSet<>();
        collectHierarchy(vipInfo, vipHierarchy);
        return method.getInvokes().stream().anyMatch(call -> call.getParamCount() == 0
                && "boolean".equals(call.getReturnTypeName())
                && vipHierarchy.contains(call.getClassName()));
    }

    private static void collectHierarchy(ClassData cls, Set<String> out) {
        if (cls == null || "java.lang.Object".equals(cls.getName()) || !out.add(cls.getName())) return;
        collectHierarchy(cls.getSuperClass(), out);
        for (ClassData iface : cls.getInterfaces()) {
            collectHierarchy(iface, out);
        }
    }

    private ClassData resolveHomeModule(String key) {
        if (mHomeModuleSuper == null) {
            ClassData bubble = unique(mBridge.findClass(FindClass.create().matcher(ClassMatcher.create()
                    .addFieldForType("com.wifitutu.ui.bubble.BubbleHostView")
                    .addFieldForType("java.util.Set"))), "bubble lifecycle");
            ClassData film = classWithStrings("HomeFilmBlock");
            ClassData bubbleSuper = bubble.getSuperClass();
            ClassData filmSuper = film.getSuperClass();
            if (bubbleSuper == null || filmSuper == null
                    || "java.lang.Object".equals(bubbleSuper.getName())
                    || !bubbleSuper.getName().equals(filmSuper.getName())) {
                throw new IllegalStateException("Home module base mismatch");
            }
            mBubbleModule = bubble;
            mFilmModule = film;
            mHomeModuleSuper = bubbleSuper.getName();
        }
        String superName = mHomeModuleSuper;
        switch (key) {
            case "bubble_module":
                return mBubbleModule;
            case "film_module":
                return mFilmModule;
            case "ad_business_module":
                return unique(mBridge.findClass(FindClass.create().matcher(ClassMatcher.create()
                        .superClass(superName)
                        .addFieldForType("com.wifitutu.ad.imp.busi.helper.MainBusinessAdHelper"))), key);
            case "ad_main_module":
                return unique(mBridge.findClass(FindClass.create().matcher(ClassMatcher.create()
                        .superClass(superName)
                        .usingEqStrings("AdMainLifecycle"))), key);
            default:
                throw new IllegalArgumentException("Unknown home module: " + key);
        }
    }

    private MethodData method(String key) {
        if (mMethods.containsKey(key)) return mMethods.get(key);
        MethodMatcher matcher;
        switch (key) {
            case "update":
                matcher = signature(classWithStrings("app_update").getName(), "void", "android.content.Context", "boolean");
                break;
            case "teen_running":
            case "teen_limited":
            case "teen_open":
            case "teen_close":
                String type = unique(concrete(MethodMatcher.create().name("open").returnType("boolean")
                        .paramTypes("java.lang.String").declaredClass(ClassMatcher.create()
                                .addMethod(signature(null, "boolean").name("isRunning"))
                                .addMethod(signature(null, "boolean").name("isLimited")))), "teenager manager").getClassName();
                String name = key.equals("teen_running") ? "isRunning" : key.equals("teen_limited") ? "isLimited" : "open";
                if (key.equals("teen_close")) {
                    MethodData close = unique(filter(concrete(signature(type, "boolean", "java.lang.String")),
                            m -> !m.getName().equals("open")), "teenager close");
                    mMethods.put(key, close);
                    return close;
                }
                matcher = signature(type, "boolean", key.equals("teen_open") ? new String[]{"java.lang.String"} : new String[0]).name(name);
                break;
            case "qs_added":
                ClassData quickSettings = classWithStrings("tt_qsettings");
                String preferencesOwner = quickSettings.getName();
                int nested = preferencesOwner.indexOf('$');
                if (nested >= 0) quickSettings = mBridge.getClassData(preferencesOwner.substring(0, nested));
                // 区分“至少一个已添加”和“全部已添加”，后者会统计数量并比较 List.size。
                MethodData added = unique(filter(quickSettings.getMethods(), m -> m.getParamCount() == 0
                        && m.getReturnTypeName().equals("boolean")
                        && m.getInvokes().stream().anyMatch(call -> call.getName().equals("getComponentName")
                                && call.getReturnTypeName().equals("java.util.List"))
                        && m.getInvokes().stream().noneMatch(call -> call.getClassName().equals("java.util.List")
                                && call.getName().equals("size"))), "QS any-added check");
                mMethods.put(key, added);
                return added;
            case "overlay":
                matcher = signature(null, "boolean", "java.lang.String", "android.content.Context")
                        .addInvoke(MethodMatcher.create().declaredClass("android.provider.Settings")
                                .name("canDrawOverlays").paramTypes("android.content.Context"));
                break;
            case "wifi_connect":
                matcher = signature(null, "void", null, "com.wifitutu.link.foundation.kernel.WIFI_KEY_MODE")
                        .usingEqStrings("_config", "wifi|connect")
                        .addInvoke(MethodMatcher.create().declaredClass("android.net.wifi.WifiConfiguration").name("<init>"));
                break;
            case "wifi_clear":
                String connectOwner = method("wifi_connect").getClassName();
                MethodData clear = unique(filter(concrete(signature(null, "void", "boolean", null)
                        .usingEqStrings("wifi|connect")),
                        m -> m.getClassName().equals(connectOwner) || m.getClassName().startsWith(connectOwner + "$")),
                        "wifi_clear");
                mMethods.put(key, clear);
                return clear;
            case "wifi_cleanup":
                matcher = signature(method("wifi_connect").getClassName(), "void")
                        .addUsingField(logSingleton("删除连接失败的网络配置").getDescriptor());
                break;
            case "connect_speed":
                matcher = signature(DIALOG, "void", "java.lang.Long").usingEqStrings("showSpeedLayout: ", "showSpeedLayout: wifi 异常");
                break;
            case "connect_launch":
                matcher = signature(DIALOG, "void").addUsingField(logSingleton("Go to Speed_Up Page - 1!").getDescriptor());
                break;
            case "connect_state":
                matcher = signature(DIALOG, "void", STATE);
                break;
            case "connect_flag":
                MethodData speed = method("connect_speed");
                Map<String, MethodData> flags = new LinkedHashMap<>();
                for (MethodData invoked : speed.getInvokes()) {
                    if (!DIALOG.equals(invoked.getClassName()) || !"boolean".equals(invoked.getReturnTypeName())
                            || invoked.getParamCount() != 1 || !"int".equals(invoked.getParamTypeNames().get(0))) {
                        continue;
                    }
                    boolean readsDialogInt = invoked.getUsingFields().stream().anyMatch(u ->
                            DIALOG.equals(u.getField().getClassName())
                                    && "int".equals(u.getField().getTypeName())
                                    && !Modifier.isStatic(u.getField().getModifiers())
                                    && u.getUsingType().isRead());
                    if (readsDialogInt) flags.put(invoked.getDescriptor(), invoked);
                }
                MethodData connectFlag = unique(new ArrayList<>(flags.values()), "connect_flag");
                mMethods.put(key, connectFlag);
                return connectFlag;
            case "connect_redirect":
                matcher = signature(null, "boolean", "java.lang.String")
                        .addInvoke(MethodMatcher.create().name("getConnSuccDirct").paramTypes().returnType("java.lang.String"));
                break;
            case "banner_skin":
                matcher = signature(DIALOG, "void").usingEqStrings("askBleSwitch")
                        .addInvoke(MethodMatcher.create().declaredClass("android.view.View").name("setBackgroundResource"));
                break;
            case "splash":
                matcher = signature(LAUNCHER, "void", "int", "int", "boolean")
                        .addInvoke(MethodMatcher.create()
                                .declaredClass("com.wifitutu.ad.widget.api.generate.PageLink$AdLoadWidgetParam")
                                .name("<init>"));
                break;
            case "home_badge":
                matcher = signature(HOME, "void").usingEqStrings("该WiFi可加速");
                break;
            case "map_bind":
                matcher = signature("com.wifitutu_common.ui.WifiList$WifiAdapter", "void",
                        "com.wifitutu.tutu_monitor.monitor.BindingViewHolder", "int");
                break;
            case "map_binding":
                matcher = signature("com.wifitutu.tutu_monitor.monitor.BindingViewHolder", "androidx.databinding.ViewDataBinding");
                break;
            case "home_register":
                type = classWithStrings("#release() 函数内必须显式调用 super.release()").getName();
                matcher = signature(type, "boolean", "java.lang.Class");
                break;
            case "native_loader":
                MethodData sysGetter = unique(concrete(MethodMatcher.create()
                        .usingEqStrings("null cannot be cast to non-null type com.wifitutu.link.foundation.core.ISystemManager")),
                        "system manager getter");
                matcher = signature(null, "boolean", "java.lang.String").name("loadLibrary")
                        .declaredClass(ClassMatcher.create().addInterface(sysGetter.getReturnTypeName()));
                break;
            case "bundle_fetch":
                matcher = signature("com.wifitutu.widget.bundler.core.BundleManager",
                        "void", "java.util.List", "java.lang.String")
                        .usingEqStrings("BundleManager")
                        .addInvoke(MethodMatcher.create().declaredClass("java.util.List").name("isEmpty"));
                break;
            default:
                throw new IllegalArgumentException("Unknown capability: " + key);
        }
        MethodData result = unique(concrete(matcher), key);
        mMethods.put(key, result);
        return result;
    }

    private ClassData classWithStrings(String... strings) {
        return unique(mBridge.findClass(FindClass.create().matcher(ClassMatcher.create().usingEqStrings(strings))),
                "class anchor " + Arrays.toString(strings));
    }

    private FieldData logSingleton(String text) {
        ClassData message = unique(mBridge.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                .usingEqStrings(text))), "log anchor").getDeclaredClass();
        return unique(filter(message.getFields(), f -> Modifier.isStatic(f.getModifiers())
                && f.getTypeName().equals(message.getName())), "log singleton");
    }

    private List<MethodData> concrete(MethodMatcher matcher) {
        return filter(mBridge.findMethod(FindMethod.create().matcher(matcher)),
                m -> m.isMethod() && !Modifier.isAbstract(m.getModifiers()) && !m.getName().startsWith("access$"));
    }

    private static MethodMatcher signature(String owner, String result, String... params) {
        MethodMatcher matcher = MethodMatcher.create().returnType(result).paramTypes(params);
        return owner == null ? matcher : matcher.declaredClass(owner);
    }

    private static FieldData fieldUsedBy(MethodData method, String type, boolean readOnly) {
        Map<String, FieldData> fields = new LinkedHashMap<>();
        for (UsingFieldData use : method.getUsingFields()) {
            if (readOnly && !use.getUsingType().isRead()) continue;
            FieldData field = use.getField();
            if (field.getClassName().equals(method.getClassName()) && field.getTypeName().equals(type)
                    && !Modifier.isStatic(field.getModifiers())) fields.put(field.getDescriptor(), field);
        }
        return unique(new ArrayList<>(fields.values()), method.getName() + " " + type + " field");
    }

    private static <T> List<T> filter(List<T> source, Predicate<T> predicate) {
        List<T> result = new ArrayList<>();
        for (T value : source) if (predicate.test(value)) result.add(value);
        return result;
    }

    static <T> T unique(List<T> candidates, String capability) {
        if (candidates.size() != 1) throw new IllegalStateException(capability + ": candidates=" + candidates.size());
        return candidates.get(0);
    }
}
