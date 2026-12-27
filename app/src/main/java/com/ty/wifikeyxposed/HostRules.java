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
            "vip_info_expired", "vip_info_svip", "vip_info_category",
            "native_loader", "native_bridges",
            "ad_business_module", "ad_main_module",
            "bundle_fetch", "bundle_req_item", "connect_rn_gates"
    };
    private static final String VIP_CATEGORY_TYPE = "com.wifitutu.link.foundation.core.VIP_CATEGORY";
    private static final String BRIDGE_VIP_INFO_TYPE =
            "com.wifitutu.link.foundation.native_.model.generate.vip.BridgeUserVipInfo";
    private static final Map<String, Integer> RULE_VERSIONS = buildRuleVersions();

    private final DexKitBridge mBridge;
    private final Map<String, MethodData> mMethods = new LinkedHashMap<>();
    private VipCheckContext mVipChecks;
    private VipAccessorContext mVipAccessors;
    private ClassData mBubbleModule;
    private ClassData mFilmModule;
    private String mHomeModuleSuper;

    private static final class VipCheckContext {
        final List<MethodData> methods;
        final List<String> checks;
        final ClassData vipInfoType;

        VipCheckContext(List<MethodData> methods, List<String> checks, ClassData vipInfoType) {
            this.methods = methods;
            this.checks = checks;
            this.vipInfoType = vipInfoType;
        }
    }

    private static final class VipAccessorContext {
        final List<String> expiredAccessors;
        final List<String> svipAccessors;
        final List<String> categoryAccessors;

        VipAccessorContext(
                List<String> expiredAccessors,
                List<String> svipAccessors,
                List<String> categoryAccessors) {
            this.expiredAccessors = expiredAccessors;
            this.svipAccessors = svipAccessors;
            this.categoryAccessors = categoryAccessors;
        }
    }

    HostRules(DexKitBridge bridge) {
        mBridge = bridge;
    }

    private static Map<String, Integer> buildRuleVersions() {
        Map<String, Integer> versions = new LinkedHashMap<>();
        for (String key : KEYS) versions.put(key, 2);
        for (String key : OPTIONAL_KEYS) versions.put(key, 2);
        versions.put("overlay", 3);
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
            return resolveVipChecks().checks;
        }
        if (key.equals("vip_info_expired")) {
            return resolveVipAccessors().expiredAccessors;
        }
        if (key.equals("vip_info_svip")) {
            return resolveVipAccessors().svipAccessors;
        }
        if (key.equals("vip_info_category")) {
            return resolveVipAccessors().categoryAccessors;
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

    private VipCheckContext resolveVipChecks() {
        if (mVipChecks != null) return mVipChecks;

        MethodData userGetter = unique(concrete(MethodMatcher.create()
                .usingEqStrings("null cannot be cast to non-null type com.wifitutu.link.foundation.core.IUserManager")),
                "user manager getter");
        String owner = userGetter.getClassName();
        String userType = userGetter.getReturnTypeName();
        List<MethodData> methods = filter(concrete(MethodMatcher.create().declaredClass(owner)
                .returnType("boolean").paramTypes(userType)),
                m -> findVipInfoType(m, userType) != null);
        if (methods.size() != 2) {
            throw new IllegalStateException("VIP checks: expected two static checks, found " + methods.size());
        }

        List<String> checkDescriptors = new ArrayList<>(2);
        ClassData vipInfoType = null;
        for (MethodData method : methods) {
            checkDescriptors.add(method.getDescriptor());
            ClassData current = findVipInfoType(method, userType);
            if (vipInfoType == null) {
                vipInfoType = current;
            } else if (current == null || !vipInfoType.getName().equals(current.getName())) {
                throw new IllegalStateException("VIP info interface mismatch across static checks");
            }
        }
        Collections.sort(checkDescriptors);

        mVipChecks = new VipCheckContext(
                Collections.unmodifiableList(methods),
                Collections.unmodifiableList(checkDescriptors),
                vipInfoType);
        return mVipChecks;
    }

    private VipAccessorContext resolveVipAccessors() {
        if (mVipAccessors != null) return mVipAccessors;

        VipCheckContext checkCtx = resolveVipChecks();
        ClassData vipInfoType = checkCtx.vipInfoType;
        Set<String> vipHierarchy = new HashSet<>();
        collectHierarchy(vipInfoType, vipHierarchy);
        Set<String> firstBoolCalls = collectVipHierarchyBoolCalls(checkCtx.methods.get(0), vipHierarchy);
        Set<String> secondBoolCalls = collectVipHierarchyBoolCalls(checkCtx.methods.get(1), vipHierarchy);
        String[] names = deriveVipAccessorNames(firstBoolCalls, secondBoolCalls);
        String expiredName = names[0];
        String svipName = names[1];
        String categoryName = findVipCategoryMethodName(vipInfoType);

        List<ClassData> targetImpls = resolveVipInfoImpls(vipInfoType);
        List<String> expiredDescriptors = resolveConcreteAccessors(targetImpls, expiredName, "boolean", "vip_info_expired");
        List<String> svipDescriptors = resolveConcreteAccessors(targetImpls, svipName, "boolean", "vip_info_svip");
        List<String> categoryDescriptors = resolveConcreteAccessors(targetImpls, categoryName, VIP_CATEGORY_TYPE, "vip_info_category");

        mVipAccessors = new VipAccessorContext(
                Collections.unmodifiableList(expiredDescriptors),
                Collections.unmodifiableList(svipDescriptors),
                Collections.unmodifiableList(categoryDescriptors));
        return mVipAccessors;
    }

    private static ClassData findVipInfoType(MethodData method, String userType) {
        if (!Modifier.isStatic(method.getModifiers())) return null;
        ClassData vipInfo = null;
        for (MethodData call : method.getInvokes()) {
            if (!userType.equals(call.getClassName()) || call.getParamCount() != 0) continue;
            ClassData ret = call.getReturnType();
            if (ret != null && hasVipCategoryGetter(ret)) {
                vipInfo = ret;
                break;
            }
        }
        if (vipInfo == null) return null;
        Set<String> vipHierarchy = new HashSet<>();
        collectHierarchy(vipInfo, vipHierarchy);
        boolean invokesBoolGetter = method.getInvokes().stream().anyMatch(call -> call.getParamCount() == 0
                && "boolean".equals(call.getReturnTypeName())
                && vipHierarchy.contains(call.getClassName()));
        return invokesBoolGetter ? vipInfo : null;
    }

    private static boolean hasVipCategoryGetter(ClassData cls) {
        return cls.getMethods().stream().anyMatch(m -> m.getParamCount() == 0
                && VIP_CATEGORY_TYPE.equals(m.getReturnTypeName()));
    }

    private static Set<String> collectVipHierarchyBoolCalls(MethodData method, Set<String> vipHierarchy) {
        Set<String> names = new HashSet<>();
        for (MethodData call : method.getInvokes()) {
            if (call.getParamCount() == 0
                    && "boolean".equals(call.getReturnTypeName())
                    && vipHierarchy.contains(call.getClassName())) {
                names.add(call.getName());
            }
        }
        return names;
    }

    /**
     * 两个静态 VIP 谓词（isVIP / isSVIP）都调用 isExpired()，其中仅 isSVIP 额外调用 isSVIP()。
     * 交集唯一即为 expired 访问器名，对称差唯一即为 svip 访问器名。
     */
    static String[] deriveVipAccessorNames(Set<String> firstCalls, Set<String> secondCalls) {
        if (firstCalls == null || secondCalls == null) {
            throw new IllegalStateException("vip_info accessors: null invoke sets");
        }
        Set<String> common = new HashSet<>(firstCalls);
        common.retainAll(secondCalls);
        Set<String> extra = new HashSet<>(firstCalls);
        extra.addAll(secondCalls);
        extra.removeAll(common);
        String expired = unique(new ArrayList<>(common), "vip_info_expired name");
        String svip = unique(new ArrayList<>(extra), "vip_info_svip name");
        return new String[]{expired, svip};
    }

    private static String findVipCategoryMethodName(ClassData vipInfoType) {
        Set<String> names = new HashSet<>();
        for (MethodData m : vipInfoType.getMethods()) {
            if (m.getParamCount() == 0 && VIP_CATEGORY_TYPE.equals(m.getReturnTypeName())) {
                names.add(m.getName());
            }
        }
        return unique(new ArrayList<>(names), "vip_info_category name");
    }

    private List<ClassData> resolveVipInfoImpls(ClassData vipInfoType) {
        List<ClassData> allConcrete = filter(
                mBridge.findClass(FindClass.create().matcher(ClassMatcher.create().addInterface(vipInfoType.getName()))),
                c -> !Modifier.isInterface(c.getModifiers()) && !Modifier.isAbstract(c.getModifiers()));
        if (allConcrete.isEmpty()) {
            throw new IllegalStateException("vip_info impls: candidates=0");
        }
        Map<String, ClassData> byName = new LinkedHashMap<>();
        for (ClassData cls : allConcrete) byName.put(cls.getName(), cls);

        // 优先定位由 native BridgeUserVipInfo 转换得到的主用户 VIP 实现类（避免误覆盖电影 VIP 等独立模型）
        Map<String, ClassData> primary = new LinkedHashMap<>();
        List<MethodData> converters = concrete(MethodMatcher.create().paramTypes(BRIDGE_VIP_INFO_TYPE));
        for (MethodData converter : converters) {
            ClassData matched = byName.get(converter.getReturnTypeName());
            if (matched != null) primary.put(matched.getName(), matched);
        }
        List<ClassData> selected = new ArrayList<>(primary.isEmpty() ? byName.values() : primary.values());
        selected.sort((a, b) -> a.getName().compareTo(b.getName()));
        return selected;
    }

    private static List<String> resolveConcreteAccessors(
            List<ClassData> impls,
            String methodName,
            String returnType,
            String capability) {
        Set<String> descriptors = new HashSet<>();
        for (ClassData impl : impls) {
            MethodData found = findConcreteMethodInHierarchy(impl, methodName, returnType);
            if (found != null) descriptors.add(found.getDescriptor());
        }
        if (descriptors.isEmpty()) {
            throw new IllegalStateException(capability + ": candidates=0");
        }
        List<String> sorted = new ArrayList<>(descriptors);
        Collections.sort(sorted);
        return sorted;
    }

    private static MethodData findConcreteMethodInHierarchy(ClassData start, String name, String returnType) {
        Set<String> visited = new HashSet<>();
        for (ClassData cur = start; cur != null && !"java.lang.Object".equals(cur.getName()); cur = cur.getSuperClass()) {
            if (!visited.add(cur.getName())) break;
            for (MethodData m : cur.getMethods()) {
                if (isConcreteMethod(m)
                        && !Modifier.isStatic(m.getModifiers())
                        && name.equals(m.getName())
                        && m.getParamCount() == 0
                        && returnType.equals(m.getReturnTypeName())) {
                    return m;
                }
            }
        }
        return null;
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
            case "overlay": {
                MethodData overlay = resolveOverlay();
                mMethods.put(key, overlay);
                return overlay;
            }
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

    /**
     * 定位悬浮窗权限校验入口 `(String, Context) -> boolean`：
     * 1) 优先匹配直接调用 `Settings.canDrawOverlays(Context)`（5.2.52/5.2.55）或经由 R8 API-23
     *    outlining 生成的 `static (Context) -> boolean` 桥接调用（5.2.61/5.2.62）的方法；
     * 2) 仅当上述路径为 0 候选时（例如未来 minSdk >= 26 移除 canDrawOverlays 分支），
     *    回退到同类中含 `MANAGE_OVERLAY_PERMISSION` Intent 动作字符串的唯一 `(String, Context) -> boolean` 方法。
     */
    private MethodData resolveOverlay() {
        List<MethodData> directCanDrawCallers = concrete(MethodMatcher.create()
                .addInvoke(MethodMatcher.create()
                        .declaredClass("android.provider.Settings")
                        .name("canDrawOverlays")
                        .paramTypes("android.content.Context")));
        Map<String, MethodData> candidates = new LinkedHashMap<>();
        for (MethodData caller : directCanDrawCallers) {
            if (isOverlayCheckSignature(caller)) {
                candidates.put(caller.getDescriptor(), caller);
                continue;
            }
            if (Modifier.isStatic(caller.getModifiers())
                    && "boolean".equals(caller.getReturnTypeName())
                    && caller.getParamCount() == 1
                    && "android.content.Context".equals(caller.getParamTypeNames().get(0))) {
                for (MethodData indirect : caller.getCallers()) {
                    if (isConcreteMethod(indirect) && isOverlayCheckSignature(indirect)) {
                        candidates.put(indirect.getDescriptor(), indirect);
                    }
                }
            }
        }
        if (candidates.isEmpty()) {
            List<ClassData> overlayClasses = mBridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create().usingEqStrings("android.settings.action.MANAGE_OVERLAY_PERMISSION")));
            for (ClassData cls : overlayClasses) {
                for (MethodData m : cls.getMethods()) {
                    if (isConcreteMethod(m) && isOverlayCheckSignature(m)) {
                        candidates.put(m.getDescriptor(), m);
                    }
                }
            }
        }
        return unique(new ArrayList<>(candidates.values()), "overlay");
    }

    private static boolean isOverlayCheckSignature(MethodData m) {
        if (Modifier.isStatic(m.getModifiers())) return false;
        if (!"boolean".equals(m.getReturnTypeName()) || m.getParamCount() != 2) return false;
        List<String> params = m.getParamTypeNames();
        return "java.lang.String".equals(params.get(0)) && "android.content.Context".equals(params.get(1));
    }

    private static boolean isConcreteMethod(MethodData m) {
        return m.isMethod() && !Modifier.isAbstract(m.getModifiers()) && !m.getName().startsWith("access$");
    }

    private List<MethodData> concrete(MethodMatcher matcher) {
        return filter(mBridge.findMethod(FindMethod.create().matcher(matcher)), HostRules::isConcreteMethod);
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
