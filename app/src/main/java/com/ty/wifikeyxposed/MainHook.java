package com.ty.wifikeyxposed;

/*
 * 模块核心说明:
 * 1. 目标应用：WiFi万能钥匙 (com.snda.wifilocating)
 * 2. 核心功能：本地 SVIP 解锁、多模块去广告 (开屏/连接页/金刚区/气泡/弹窗)、底栏与金刚区精简、可选能力保护。
 * 3. API 规范：基于 libxposed API 102（compileOnly api + implementation service）。
 * 4. 跨版本适配：内部混淆入口经 HostRules + HostResolver（DexKit）按签名、字符串与调用关系解析并按指纹缓存；
 *    匹配缺失或歧义时停用对应能力并保留宿主原行为，不在运行时硬编码单版本混淆名。
 */

import android.app.Activity;
import android.app.Application;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

import java.io.File;
import java.lang.annotation.Annotation;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainHook extends XposedModule {
    private static final String TAG = "WiFiKeyXposed";
    private static final String TARGET_PACKAGE = "com.snda.wifilocating";
    private static final String ME_FRAGMENT_CLASS = "com.wifitutu.ui.me.MeFragment";
    private static final String AD_STRATEGY_CLASS = "com.wifi.business.potocol.sdk.base.strategy.AdStrategy";
    private static final String REMOTE_CONFIG_INTERFACE = "com.link.ida.sdk.protocol.api.interfaces.IWfRemoteConfig";
    private static final String ACTION_RESTART = "com.ty.wifikeyxposed.ACTION_RESTART";
    private static final String HOST_COMMAND_PERMISSION = "com.ty.wifikeyxposed.permission.SEND_HOST_COMMAND";

    /** ajnixx 包 — jni_bind/jni_tick/jni_invoke 等 native 方法 (崩溃堆栈直接来源) */
    private static final String[] AJNIXX_BRIDGE_CLASSES = {
        "com.nnt.ajnixx.Activity$Companion",
        "com.nnt.ajnixx.MainThread$Companion",
        "com.nnt.ajnixx.Callback"
    };

    private static final String[] LEGACY_NAV_NAMES = {
        "navigation_nearby", "navigation_video",
        "navigation_welfare", "navigation_im", "navigation_web",
        "navigation_guard", "navigation_kouxin"
    };

    /**
     * 首页金刚区(工具网格 rn_layout, 由 React Native 渲染)里的运营/推广位名称。
     * 这些格子与真实工具同处一个网格, 数据由服务端下发(getConnTools), 内容为购物/短视频/App 下载等广告位,
     * 既不属于本地工具配置也没有资源 id, 只能在视图层按名称识别 —— 受 FeatureGroups.ID_REMOVE_ADS 控制。
     */
    private static final String[] HOME_PROMO_NAMES = {
        "福利商城", "看看", "附近的人", "随身WiFi", "智能日历", "一句记账",
        "AI趣味照", "记加班", "记工簿", "今日运势", "消灭星星", "水果消消乐",
        "算 24 点", "算24点", "马戏团连线", "每日赛事", "每日数独", "打企鹅"
    };

    private final AtomicBoolean mInstalled = new AtomicBoolean(false);
    private final AtomicBoolean mAppBound = new AtomicBoolean(false);
    private Handler mMainHandler;
    private volatile String mProcessName;
    private ClassLoader mHostClassLoader;
    private String mHostNativeLibDir;
    private android.content.pm.ApplicationInfo mHostInfo;
    private HostResolver mResolver;
    private SharedPreferences mPreferences;
    private volatile Map<String, ?> mSettings = Collections.emptyMap();

    private WeakReference<Activity> mHomeActivityRef;

    private final Runnable mSettingsRefreshTask = () -> {
        Activity act = mHomeActivityRef != null ? mHomeActivityRef.get() : null;
        if (act != null && !act.isFinishing() && !act.isDestroyed()) {
            installHomeWatch(act);
        }
    };

    private final SharedPreferences.OnSharedPreferenceChangeListener mSettingsListener = (preferences, key) -> {
        mSettings = new java.util.HashMap<>(preferences.getAll());
        if (mMainHandler != null && isMainProcess()) {
            mMainHandler.removeCallbacks(mSettingsRefreshTask);
            mMainHandler.postDelayed(mSettingsRefreshTask, 80);
        }
    };

    // 宿主资源 ID 缓存
    private boolean mHostIdsLoaded;
    private int mIdLayoutParent;
    private int mIdWifiList;
    private int mIdStateLayout;
    private int mIdCrhStateLayout;
    private int mIdScrollLayout;
    private int mIdMapLayout;
    private int mIdAdBanner;
    private int mIdSpeedUpLayout;
    private int mIdConnectBg;
    private int mIdAdLayout;
    private int mIdRecentUsedView;
    private int mIdArrowWhite;
    private final int[] mLegacyNavIds = new int[LEGACY_NAV_NAMES.length];

    // 宿主常用反射成员缓存
    private Field mHomeSizeCallback;
    private Method mHomeSizeInvoke;
    private Boolean mSupportsHomeToolsResize;
    private Class<?> mTabLayoutClass;
    private Method mGetTabsMethod;
    private Method mRemoveTabsMethod;
    private Method mTabGetNameMethod;
    private Method mTabGetIdMethod;

    // 托管视图与生命周期引用（统一由 WeakHashMap / WeakReference 持有，支持开关关闭恢复）
    private final Map<Object, Boolean> mConnectedDialogs = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<View, int[]> mHiddenViews = new WeakHashMap<>();
    private final Map<View, String> mHiddenKeys = new WeakHashMap<>();
    private final Map<View, Integer> mCollapsedHomeTools = new WeakHashMap<>();
    private View mHomeWatchRoot;
    private ViewTreeObserver.OnGlobalLayoutListener mHomeWatchListener;
    private Runnable mHomeResizeTask;
    private Runnable mHomeSweepTask;
    private Runnable mScheduledHomeTask;
    private Runnable mHomeEmptyCheckTask;
    private int mHomeCollapseRetries;

    private final View.OnAttachStateChangeListener mHomeAttachListener = new View.OnAttachStateChangeListener() {
        @Override
        public void onViewAttachedToWindow(View view) {}

        @Override
        public void onViewDetachedFromWindow(View view) {
            if (view == mHomeWatchRoot) removeHomeWatch();
        }
    };

    private volatile boolean mNativeBroken = false;

    public MainHook() {
        super();
    }

    private XposedInterface.HookHandle hookProtective(
            Executable target,
            XposedInterface.Hooker hooker,
            List<XposedInterface.HookHandle> group) {
        XposedInterface.HookHandle handle = hook(target)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(hooker);
        if (group != null) group.add(handle);
        return handle;
    }

    private static void unhookAll(List<XposedInterface.HookHandle> handles) {
        for (int i = handles.size() - 1; i >= 0; i--) {
            try {
                handles.get(i).unhook();
            } catch (RuntimeException ignored) {}
        }
        handles.clear();
    }

    private static Field uniqueField(Class<?> owner, Class<?> type) throws NoSuchFieldException {
        Field result = null;
        for (Class<?> curr = owner; curr != null && curr != Object.class; curr = curr.getSuperclass()) {
            for (Field field : curr.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || !type.isAssignableFrom(field.getType())) continue;
                if (result != null) throw new NoSuchFieldException("Ambiguous " + type.getSimpleName());
                result = field;
            }
        }
        if (result == null) throw new NoSuchFieldException(type.getSimpleName());
        result.setAccessible(true);
        return result;
    }

    private boolean isGroupEnabled(String groupId) {
        return FeatureGroups.isEnabled(mSettings, groupId);
    }

    private boolean isMainProcess() {
        String proc = mProcessName != null ? mProcessName : Application.getProcessName();
        return TARGET_PACKAGE.equals(proc);
    }

    private void ensureHostIds(Resources res) {
        if (mHostIdsLoaded || res == null) return;
        mIdLayoutParent = res.getIdentifier("layout_parent", "id", TARGET_PACKAGE);
        mIdWifiList = res.getIdentifier("wifi_list", "id", TARGET_PACKAGE);
        mIdStateLayout = res.getIdentifier("state_layout", "id", TARGET_PACKAGE);
        mIdCrhStateLayout = res.getIdentifier("crh_state_layout", "id", TARGET_PACKAGE);
        mIdScrollLayout = res.getIdentifier("scroll_layout", "id", TARGET_PACKAGE);
        mIdMapLayout = res.getIdentifier("map_layout", "id", TARGET_PACKAGE);
        mIdAdBanner = res.getIdentifier("ad_banner", "id", TARGET_PACKAGE);
        mIdSpeedUpLayout = res.getIdentifier("speed_up_layout", "id", TARGET_PACKAGE);
        mIdConnectBg = res.getIdentifier("connect_bg", "id", TARGET_PACKAGE);
        mIdAdLayout = res.getIdentifier("ad_layout", "id", TARGET_PACKAGE);
        mIdRecentUsedView = res.getIdentifier("recent_used_view", "id", TARGET_PACKAGE);
        mIdArrowWhite = res.getIdentifier("wkr_icon_arrow_white", "drawable", TARGET_PACKAGE);
        for (int i = 0; i < LEGACY_NAV_NAMES.length; i++) {
            mLegacyNavIds[i] = res.getIdentifier(LEGACY_NAV_NAMES[i], "id", TARGET_PACKAGE);
        }
        mHostIdsLoaded = true;
    }

    @Override
    public void onModuleLoaded(@NonNull ModuleLoadedParam param) {
        super.onModuleLoaded(param);
        mProcessName = param.getProcessName();
        if (param.isSystemServer() || mProcessName == null
                || (!TARGET_PACKAGE.equals(mProcessName) && !mProcessName.startsWith(TARGET_PACKAGE + ":"))) {
            detach();
        }
    }

    @Override
    public void onPackageReady(@NonNull PackageReadyParam param) {
        super.onPackageReady(param);
        if (!TARGET_PACKAGE.equals(param.getPackageName())) return;
        if (!mInstalled.compareAndSet(false, true)) return;

        mMainHandler = new Handler(Looper.getMainLooper());
        log(4, TAG, "Hooking into: " + param.getPackageName() + " (" + mProcessName + ")");

        mHostClassLoader = param.getClassLoader();
        mHostInfo = param.getApplicationInfo();
        mHostNativeLibDir = (mHostInfo != null) ? mHostInfo.nativeLibraryDir : null;
        installAllHooks(mHostClassLoader, mHostNativeLibDir);
    }

    private void loadSettings() {
        if ((getFrameworkProperties() & PROP_CAP_REMOTE) == 0L) {
            log(5, TAG, "Remote preferences unsupported by framework, using defaults");
            return;
        }
        try {
            mPreferences = getRemotePreferences("settings");
            mPreferences.registerOnSharedPreferenceChangeListener(mSettingsListener);
            mSettings = new java.util.HashMap<>(mPreferences.getAll());
        } catch (RuntimeException e) {
            log(5, TAG, "Settings unavailable, using defaults: " + e.getMessage());
        }
    }

    private void installAllHooks(ClassLoader classLoader, String nativeLibDir) {
        long started = SystemClock.elapsedRealtime();
        loadSettings();

        boolean mainProcess = isMainProcess();
        boolean needNativeCompat = isGroupEnabled(FeatureGroups.ID_FIX_NATIVE_BRIDGE);
        // 辅助进程仅在开启 Android 17 崩溃修复时以只读模式读取主进程缓存；否则零解析直接返回。
        if (!mainProcess && !needNativeCompat) return;

        try {
            mResolver = new HostResolver(mHostInfo, classLoader, message -> log(4, TAG, message), mainProcess);
        } catch (Exception e) {
            log(5, TAG, "Adaptive resolver unavailable: " + e.getMessage());
        }

        try {
            if (needNativeCompat) {
                hookNativeBridgeCompat(classLoader, nativeLibDir);
            }
            if (!mainProcess) return;

            hookAppLifecycleAndRestart(classLoader);
            hookAntiTamper(classLoader);
            hookVipStatus();
            hookBottomNavigation(classLoader);
            hookOptionalHomeModules();
            hookOptionalHomeTabs(classLoader);
            hookFloatingBall(classLoader);
            hookFullscreenGuide(classLoader);
            hookAppUpdate();
            hookWifiMapRow(classLoader);
            hookHomeRootWatcher(classLoader);
            hookRnHomeView(classLoader);
            hookBundleManagerFetch(classLoader);
            hookPostConnectPromotions();
            hookAds(classLoader);
            hookAdSdkInit(classLoader);
            hookQuickSettingsBypass();
            hookHomeSpeedUpBadge(classLoader);
            hookMineRecentApps(classLoader);
            hookMeFragment(classLoader);

            // 下列能力标注为「需重启目标应用生效」，未开启时不触发 DexKit 解析或挂钩。
            if (isGroupEnabled(FeatureGroups.ID_REMOVE_CLOUD_CONTROL)) {
                hookCloudControl(classLoader);
                hookConnectRnBlock();
            }
            if (isGroupEnabled(FeatureGroups.ID_LITE_TEENAGER)) {
                hookTeenagerMode();
            }
            hookWifiSilentDelete();
            scheduleStartupHomeHides();
        } finally {
            if (mResolver != null) mResolver.close();
            mResolver = null;
            log(4, TAG, "Hook installation attempts finished in "
                    + (SystemClock.elapsedRealtime() - started) + "ms");
        }
    }

    private void hookAppLifecycleAndRestart(ClassLoader classLoader) {
        try {
            Class<?> appClass = classLoader.loadClass("android.app.Application");
            Method onCreateMethod = appClass.getDeclaredMethod("onCreate");
            hookProtective(onCreateMethod, chain -> {
                Object result = chain.proceed();
                if (!(chain.getThisObject() instanceof Application)) return result;
                Application app = (Application) chain.getThisObject();
                if (!mAppBound.compareAndSet(false, true)) return result;

                ensureHostIds(app.getResources());
                app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
                    @Override
                    public void onActivityCreated(@NonNull Activity activity, Bundle savedInstanceState) {
                        trackHomeActivity(activity);
                    }

                    @Override
                    public void onActivityStarted(@NonNull Activity activity) {}

                    @Override
                    public void onActivityResumed(@NonNull Activity activity) {
                        trackHomeActivity(activity);
                    }

                    @Override
                    public void onActivityPaused(@NonNull Activity activity) {}

                    @Override
                    public void onActivityStopped(@NonNull Activity activity) {}

                    @Override
                    public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle outState) {}

                    @Override
                    public void onActivityDestroyed(@NonNull Activity activity) {
                        Activity tracked = mHomeActivityRef != null ? mHomeActivityRef.get() : null;
                        if (tracked == activity) mHomeActivityRef = null;
                    }
                });

                BroadcastReceiver receiver = new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context context, Intent intent) {
                        if (intent != null && ACTION_RESTART.equals(intent.getAction())) {
                            doSuicide();
                        }
                    }
                };
                IntentFilter filter = new IntentFilter(ACTION_RESTART);
                // 当前 Context 属于宿主；只接收模块签名权限持有者发送的跨应用重启指令。
                ContextCompat.registerReceiver(app, receiver, filter,
                        HOST_COMMAND_PERMISSION, null, ContextCompat.RECEIVER_EXPORTED);
                return result;
            }, null);
            log(4, TAG, "Installed Application lifecycle & restart receiver");
        } catch (ReflectiveOperationException e) {
            log(6, TAG, "Failed to hook Application lifecycle: " + e.getMessage());
        }
    }

    private void trackHomeActivity(Activity activity) {
        if ("com.wifitutu.ui.main.HomeMainActivity".equals(activity.getClass().getName())) {
            mHomeActivityRef = new WeakReference<>(activity);
        }
    }

    private void doSuicide() {
        log(4, TAG, "Restart requested, stopping pid " + Process.myPid());
        Process.killProcess(Process.myPid());
        System.exit(0);
    }

    /** 实现底栏精简功能 */
    private void hookBottomNavigation(ClassLoader classLoader) {
        try {
            Method tabFilter = findTabFilter(classLoader);
            Method getId = tabFilter.getParameterTypes()[0].getMethod("getId");
            // 5.2.52 移动了枚举类，从实际方法签名取类型。
            Object teenagerEnum = Enum.valueOf(tabFilter.getReturnType().asSubclass(Enum.class), "TEENAGER");
            hookProtective(tabFilter, chain -> {
                Object result = chain.proceed();
                if (result != null) return result;
                String id = (String) getId.invoke(chain.getArgs().get(0));
                String groupId = FeatureGroups.tabIdToGroupId(id);
                if (groupId != null && isGroupEnabled(groupId)) {
                    return teenagerEnum;
                }
                return null;
            }, null);
            log(4, TAG, "Hooked tab filter: " + tabFilter);
        } catch (ReflectiveOperationException | IllegalStateException | IllegalArgumentException e) {
            log(5, TAG, "Bottom-tab filter unavailable: " + e.getMessage());
        }

        // 旧式底栏布局兼容：仅在旧 MainActivity.onResume 后按预缓存 ID 同步显示态（支持开关关闭恢复）。
        try {
            Class<?> mainActivityCls = classLoader.loadClass("com.wifitutu.ui.main.MainActivity");
            Method onResumeMethod = mainActivityCls.getDeclaredMethod("onResume");
            hookProtective(onResumeMethod, chain -> {
                Object result = chain.proceed();
                Object self = chain.getThisObject();
                if (self instanceof Activity) {
                    WeakReference<Activity> ref = new WeakReference<>((Activity) self);
                    mMainHandler.postDelayed(() -> {
                        Activity act = ref.get();
                        if (act != null && !act.isFinishing() && !act.isDestroyed()) {
                            refreshBottomTabs(act);
                        }
                    }, 1500);
                }
                return result;
            }, null);
        } catch (ReflectiveOperationException e) {
            log(5, TAG, "Legacy MainActivity bottom-tab fallback skipped: " + e.getMessage());
        }
    }

    private void refreshBottomTabs(Activity activity) {
        ensureHostIds(activity.getResources());
        View root = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
        if (root == null) return;
        for (int i = 0; i < LEGACY_NAV_NAMES.length; i++) {
            int id = mLegacyNavIds[i];
            if (id == 0) continue;
            View v = root.findViewById(id);
            if (v == null) continue;
            String groupId = FeatureGroups.legacyNavNameToGroupId(LEGACY_NAV_NAMES[i]);
            if (groupId != null) {
                setManagedHidden(v, groupId, isGroupEnabled(groupId), false);
            }
        }
    }

    private boolean isHomePromo(String name) {
        if (name == null) return false;
        for (String promo : HOME_PROMO_NAMES) {
            if (promo.equals(name)) return true;
        }
        return false;
    }

    private boolean setManagedHidden(View view, String key, boolean hidden, boolean collapseHeight) {
        if (view == null) return false;
        ViewGroup.LayoutParams params = view.getLayoutParams();
        int[] original = mHiddenViews.get(view);
        if (!hidden) {
            if (original == null) {
                mHiddenKeys.remove(view);
                return false;
            }
            mHiddenViews.remove(view);
            mHiddenKeys.remove(view);
            if (view.getVisibility() == View.GONE) view.setVisibility(original[0]);
            boolean shouldRestoreHeight = (original.length > 2 && original[2] == 1) || collapseHeight;
            if (shouldRestoreHeight && params != null && params.height == 0) {
                params.height = original[1];
                view.setLayoutParams(params);
            }
            return true;
        }
        mHiddenKeys.put(view, key);
        int currentHeight = params != null ? params.height : 0;
        if (view.getVisibility() == View.GONE && (!collapseHeight || params == null || params.height == 0)) {
            if (original == null) {
                mHiddenViews.put(view, new int[]{View.GONE, currentHeight, collapseHeight ? 1 : 0});
            }
            return false;
        }
        if (original == null) {
            mHiddenViews.put(view, new int[]{view.getVisibility(), currentHeight, collapseHeight ? 1 : 0});
        } else {
            if (view.getVisibility() != View.GONE) {
                original[0] = view.getVisibility();
            }
            if (collapseHeight && original.length > 2 && original[2] == 0) {
                original[1] = currentHeight;
                original[2] = 1;
            }
        }
        view.setVisibility(View.GONE);
        if (collapseHeight && params != null && params.height != 0) {
            params.height = 0;
            view.setLayoutParams(params);
        }
        return true;
    }

    private void restoreTurnedOffViews() {
        if (mHiddenKeys.isEmpty()) return;
        for (Map.Entry<View, String> entry : new ArrayList<>(mHiddenKeys.entrySet())) {
            View view = entry.getKey();
            String groupId = entry.getValue();
            if (view == null || groupId == null) continue;
            if (!isGroupEnabled(groupId)) {
                setManagedHidden(view, groupId, false, false);
            }
        }
    }

    // 隐藏广告横幅、立即加速按钮、金刚区广告位、工具项与气泡浮层，并支持开关关闭后恢复
    private void hideSpecialViews(ViewGroup root) {
        ensureHostIds(root.getResources());
        restoreTurnedOffViews();

        boolean removeAds = isGroupEnabled(FeatureGroups.ID_REMOVE_ADS);
        boolean hideSpeedUp = isGroupEnabled(FeatureGroups.ID_HOME_CLEAN_SPEED);
        boolean anyTool = isAnyToolHideEnabled();

        if (removeAds || hideSpeedUp || anyTool) {
            sweepHomeTree(root, removeAds, hideSpeedUp, anyTool);
        }
        collapseEmptyHomeTools(root);
        updateHomePromotions(root);

        if (isGroupEnabled(FeatureGroups.ID_TABS_ENTERTAINMENT)) {
            removeGameTab(root);
        }
    }

    private void sweepHomeTree(ViewGroup root, boolean removeAds, boolean hideSpeedUp, boolean anyTool) {
        List<View> stack = new ArrayList<>();
        for (int i = 0; i < root.getChildCount(); i++) {
            stack.add(root.getChildAt(i));
        }
        while (!stack.isEmpty()) {
            View v = stack.remove(stack.size() - 1);
            int id = v.getId();
            if (removeAds && mIdAdBanner != 0 && id == mIdAdBanner) {
                setManagedHidden(v, FeatureGroups.ID_REMOVE_ADS, true, false);
            }
            if (hideSpeedUp && mIdSpeedUpLayout != 0 && id == mIdSpeedUpLayout) {
                setManagedHidden(v, FeatureGroups.ID_HOME_CLEAN_SPEED, true, false);
            }
            if (removeAds && v.getClass().getName().startsWith("com.wifitutu.ui.bubble.")) {
                if (setManagedHidden(v, FeatureGroups.ID_REMOVE_ADS, true, false)) {
                    log(4, TAG, "Hid ad bubble: " + v.getClass().getName());
                }
                continue;
            }
            if (v instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) v;
                if (removeAds) {
                    String label = gridItemLabel(group);
                    if (label != null && isHomePromo(label)) {
                        if (setManagedHidden(group, FeatureGroups.ID_REMOVE_ADS, true, false)) {
                            log(4, TAG, "Hid home promo: " + label);
                        }
                        continue;
                    }
                }
                if (anyTool && hideMatchingTool(group)) {
                    continue;
                }
                for (int i = 0; i < group.getChildCount(); i++) {
                    stack.add(group.getChildAt(i));
                }
            } else if (anyTool) {
                hideMatchingTool(v);
            }
        }
    }

    private boolean hideMatchingTool(View view) {
        CharSequence cd = view.getContentDescription();
        if (cd != null) {
            String desc = cd.toString().trim();
            String groupId = FeatureGroups.toolLabelToGroupId(desc);
            if (groupId != null && isGroupEnabled(groupId)) {
                if (setManagedHidden(view, groupId, true, false)) log(4, TAG, "Hid tool (desc): " + desc);
                return view instanceof ViewGroup;
            }
        }
        if (view instanceof TextView) {
            String text = ((TextView) view).getText().toString().trim();
            String groupId = FeatureGroups.toolLabelToGroupId(text);
            if (groupId != null && isGroupEnabled(groupId)) {
                if (setManagedHidden(view, groupId, true, false)) log(4, TAG, "Hid tool (text): " + text);
            }
            return false;
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View sub = vg.getChildAt(i);
                if (sub instanceof TextView) {
                    String text = ((TextView) sub).getText().toString().trim();
                    String groupId = FeatureGroups.toolLabelToGroupId(text);
                    if (groupId != null && isGroupEnabled(groupId)) {
                        if (setManagedHidden(vg, groupId, true, false)) log(4, TAG, "Hid tool (child text): " + text);
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * 移除底栏「游戏」标签。
     * 标签列表由 HomeTabLayout.setTabs(...) 灌入, 这里复用预缓存的方法通过 removeTabs 按 id 摘除，
     * 剩余标签会自动重新等分布局。
     */
    private void removeGameTab(View root) {
        if (mTabLayoutClass == null || mGetTabsMethod == null || mRemoveTabsMethod == null
                || mTabGetNameMethod == null || mTabGetIdMethod == null) {
            return;
        }
        try {
            View tabLayout = findViewByClass(root, mTabLayoutClass);
            if (tabLayout == null) return;
            Object tabs = mGetTabsMethod.invoke(tabLayout);
            if (!(tabs instanceof List<?>)) return;

            String gameId = null;
            for (Object tab : (List<?>) tabs) {
                if (tab == null) continue;
                Object nameObj = mTabGetNameMethod.invoke(tab);
                if ("游戏".equals(nameObj)) {
                    Object idObj = mTabGetIdMethod.invoke(tab);
                    if (idObj instanceof String) gameId = (String) idObj;
                    break;
                }
            }
            if (gameId == null) return;
            mRemoveTabsMethod.invoke(tabLayout, Collections.singletonList(gameId));
            log(4, TAG, "Removed bottom tab: " + gameId);
        } catch (ReflectiveOperationException e) {
            log(5, TAG, "removeGameTab failed: " + e.getMessage());
        }
    }

    private static View findViewByClass(View root, Class<?> targetClass) {
        if (targetClass == null) return null;
        List<View> stack = new ArrayList<>();
        stack.add(root);
        while (!stack.isEmpty()) {
            View v = stack.remove(stack.size() - 1);
            if (targetClass.isInstance(v)) return v;
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) stack.add(g.getChildAt(i));
            }
        }
        return null;
    }

    private static View findViewByClassName(View root, String className) {
        List<View> stack = new ArrayList<>();
        stack.add(root);
        while (!stack.isEmpty()) {
            View v = stack.remove(stack.size() - 1);
            if (className.equals(v.getClass().getName())) return v;
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) stack.add(g.getChildAt(i));
            }
        }
        return null;
    }

    private boolean supportsHomeLayout() {
        if (mSupportsHomeToolsResize == null) {
            try {
                Class<?> tools = mHostClassLoader.loadClass("com.wifitutu.ui.view.RnHomesView");
                mHomeSizeCallback = tools.getDeclaredField("onSizeChanged");
                mHomeSizeCallback.setAccessible(true);
                mHomeSizeInvoke = mHomeSizeCallback.getType().getMethod("invoke", Object.class, Object.class, Object.class, Object.class);
                mSupportsHomeToolsResize = ViewGroup.class.isAssignableFrom(tools);
            } catch (ReflectiveOperationException e) {
                mSupportsHomeToolsResize = false;
                log(5, TAG, "Home size callback unavailable: " + e.getMessage());
            }
        }
        return mSupportsHomeToolsResize;
    }

    private static boolean isScrollHeaderEmpty(ViewGroup scrollLayout) {
        if (scrollLayout.getChildCount() != 1) return false;
        View inner = scrollLayout.getChildAt(0);
        if (!(inner instanceof ViewGroup)) return false;
        ViewGroup container = (ViewGroup) inner;
        for (int i = 0; i < container.getChildCount(); i++) {
            View child = container.getChildAt(i);
            if (child.getVisibility() != View.GONE
                    && !child.getClass().getName().endsWith(".Barrier")) {
                return false;
            }
        }
        return true;
    }

    private void updateHomePromotions(ViewGroup root) {
        if (mIdLayoutParent == 0 || mIdWifiList == 0) return;
        View home = root.findViewById(mIdLayoutParent);
        if (home == null) return;
        View list = home.findViewById(mIdWifiList);
        if (!(list instanceof ViewGroup)
                || !"com.wifitutu_common.ui.WifiList".equals(list.getClass().getName())) {
            return;
        }
        boolean hidden = isGroupEnabled(FeatureGroups.ID_REMOVE_ADS);
        if (!hidden) {
            if (mHomeEmptyCheckTask != null && mMainHandler != null) {
                mMainHandler.removeCallbacks(mHomeEmptyCheckTask);
                mHomeEmptyCheckTask = null;
            }
            mHomeCollapseRetries = 0;
        }
        boolean resized = false;
        if (mIdStateLayout != 0) resized |= setManagedHidden(home.findViewById(mIdStateLayout), FeatureGroups.ID_REMOVE_ADS, hidden, false);
        if (mIdCrhStateLayout != 0) resized |= setManagedHidden(home.findViewById(mIdCrhStateLayout), FeatureGroups.ID_REMOVE_ADS, hidden, false);
        ViewGroup rows = (ViewGroup) list;
        if (mIdMapLayout != 0) {
            for (int i = 0; i < rows.getChildCount(); i++) {
                View row = rows.getChildAt(i);
                if (row.getId() == mIdMapLayout) setManagedHidden(row, FeatureGroups.ID_REMOVE_ADS, hidden, true);
            }
        }
        View scroll = mIdScrollLayout != 0 ? home.findViewById(mIdScrollLayout) : null;
        boolean staleEmptyScroll = hidden && scroll instanceof ViewGroup
                && scroll.getHeight() > 1 && isScrollHeaderEmpty((ViewGroup) scroll);
        if (resized || !staleEmptyScroll) {
            mHomeCollapseRetries = 0;
        }
        if (resized || (staleEmptyScroll && mHomeCollapseRetries < 3)) {
            if (!resized) mHomeCollapseRetries++;
            View tools = findViewByClassName(home, "com.wifitutu.ui.view.RnHomesView");
            if (tools != null) refreshHomeToolsSize(tools, tools.getVisibility() == View.GONE ? 0 : tools.getHeight());
            if (hidden && scroll instanceof ViewGroup && mHomeCollapseRetries < 3 && mMainHandler != null) {
                if (mHomeEmptyCheckTask != null) {
                    mMainHandler.removeCallbacks(mHomeEmptyCheckTask);
                }
                final WeakReference<ViewGroup> rootRef = new WeakReference<>(root);
                final WeakReference<View> scrollRef = new WeakReference<>(scroll);
                mHomeEmptyCheckTask = () -> {
                    mHomeEmptyCheckTask = null;
                    ViewGroup currentRoot = rootRef.get();
                    View currentScroll = scrollRef.get();
                    if (currentRoot != null && currentRoot.isAttachedToWindow()
                            && currentScroll instanceof ViewGroup
                            && currentScroll.getHeight() > 1
                            && isScrollHeaderEmpty((ViewGroup) currentScroll)) {
                        updateHomePromotions(currentRoot);
                    }
                };
                mMainHandler.postDelayed(mHomeEmptyCheckTask, 180);
            }
        }
    }

    private void hookWifiMapRow(ClassLoader classLoader) {
        if (mResolver == null) return;
        List<XposedInterface.HookHandle> handles = new ArrayList<>();
        try {
            classLoader.loadClass("com.wifitutu_common.ui.WifiList$WifiAdapter");
            Class<?> holder = classLoader.loadClass("com.wifitutu.tutu_monitor.monitor.BindingViewHolder");
            Method bind = mResolver.method("map_bind");
            Method getBinding = mResolver.method("map_binding");
            Class<?> mapBinding = classLoader.loadClass("com.wifitutu_common.databinding.ItemWifiMapBinding");
            Field itemView = holder.getField("itemView");
            if (bind.getReturnType() != void.class || itemView.getType() != View.class
                    || !getBinding.getReturnType().isAssignableFrom(mapBinding)) {
                throw new NoSuchMethodException("Unexpected WiFi row binding signature");
            }
            hookProtective(bind, chain -> {
                Object holderObj = chain.getArgs().get(0);
                View row = holderObj != null ? (View) itemView.get(holderObj) : null;
                if (row != null) {
                    ensureHostIds(row.getResources());
                    // 先归还上次绑定的布局属性，避免复用把零高度带到新的列表项。
                    setManagedHidden(row, FeatureGroups.ID_REMOVE_ADS, false, true);
                }
                Object result = chain.proceed();
                if (row != null && mIdMapLayout != 0 && row.getId() == mIdMapLayout
                        && mapBinding.isInstance(getBinding.invoke(holderObj))) {
                    setManagedHidden(row, FeatureGroups.ID_REMOVE_ADS, isGroupEnabled(FeatureGroups.ID_REMOVE_ADS), true);
                }
                return result;
            }, handles);
            log(4, TAG, "Hooked WiFi map row binding");
        } catch (ReflectiveOperationException | IllegalStateException | LinkageError e) {
            unhookAll(handles);
            log(5, TAG, "Failed to hook WiFi map row: " + e.getMessage());
        }
    }

    private void collapseEmptyHomeTools(ViewGroup root) {
        View tools = findViewByClassName(root, "com.wifitutu.ui.view.RnHomesView");
        if (!(tools instanceof ViewGroup)) return;
        if (!supportsHomeLayout()) return;
        ViewGroup group = (ViewGroup) tools;
        if (group.getChildCount() == 0) {
            if (FeatureGroups.isHomeToolsFullyDisabled(mSettings) && tools.getVisibility() == View.VISIBLE) {
                mCollapsedHomeTools.putIfAbsent(tools, tools.getVisibility());
                tools.setVisibility(View.GONE);
                refreshHomeToolsSize(tools, 0);
                log(4, TAG, "Collapsed unmounted home tools");
            }
            return;
        }
        boolean enabled = isGroupEnabled(FeatureGroups.ID_REMOVE_ADS) || isAnyToolHideEnabled();
        if (!enabled || hasVisibleToolContent(group)) {
            Integer visibility = mCollapsedHomeTools.remove(tools);
            if (visibility != null) {
                tools.setVisibility(visibility);
                if (tools.getHeight() > 0) {
                    refreshHomeToolsSize(tools, tools.getHeight());
                } else {
                    tools.post(() -> {
                        if (tools.isAttachedToWindow()) refreshHomeToolsSize(tools, tools.getHeight());
                    });
                }
            }
        } else if (tools.getVisibility() == View.VISIBLE) {
            // RN 隐藏子格子不会重算 Yoga 高度，空网格需连同外层占位一起收起。
            mCollapsedHomeTools.putIfAbsent(tools, tools.getVisibility());
            tools.setVisibility(View.GONE);
            refreshHomeToolsSize(tools, 0);
            log(4, TAG, "Collapsed empty home tools, height=" + tools.getHeight());
        }
    }

    private void refreshHomeToolsSize(View tools, int height) {
        if (mHomeResizeTask != null) mMainHandler.removeCallbacks(mHomeResizeTask);
        final WeakReference<View> toolsRef = new WeakReference<>(tools);
        mHomeResizeTask = () -> {
            mHomeResizeTask = null;
            View target = toolsRef.get();
            if (target == null || !target.isAttachedToWindow()) return;
            try {
                // 5.2.52 用此回调更新 defaultMarginTop 并重测 scrollLayout；GONE 不会触发 onSizeChanged。
                if (!supportsHomeLayout()) return;
                Object callback = mHomeSizeCallback.get(target);
                if (callback == null) return;
                mHomeSizeInvoke.invoke(callback, target.getWidth(), height, target.getWidth(), target.getHeight());
            } catch (ReflectiveOperationException | IllegalArgumentException e) {
                log(5, TAG, "Failed to refresh home tools size: " + e.getMessage());
            }
        };
        mMainHandler.post(mHomeResizeTask);
    }

    private boolean hasVisibleToolContent(ViewGroup group) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child.getVisibility() == View.GONE) continue;
            if (child instanceof ViewGroup) {
                if (hasVisibleToolContent((ViewGroup) child)) return true;
            } else if (!(child instanceof TextView)
                    || ((TextView) child).getText().length() > 0) {
                return true;
            }
        }
        return false;
    }

    /** 识别金刚区单个格子: 恰有一个非空文字子 View + 至少一处图标; 非格子返回 null */
    private String gridItemLabel(ViewGroup group) {
        String text = null;
        int textCount = 0;
        boolean hasIcon = false;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof TextView) {
                CharSequence cs = ((TextView) child).getText();
                String t = cs == null ? "" : cs.toString().trim();
                if (!t.isEmpty()) {
                    text = t;
                    textCount++;
                }
            } else if (child instanceof ImageView) {
                hasIcon = true;
            } else if (child instanceof ViewGroup && containsImageView((ViewGroup) child)) {
                hasIcon = true;
            }
        }
        if (!hasIcon || textCount != 1) return null;
        return text;
    }

    private boolean containsImageView(ViewGroup group) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof ImageView) return true;
            if (child instanceof ViewGroup && containsImageView((ViewGroup) child)) return true;
        }
        return false;
    }

    /**
     * HomeMainActivity 才是首页宿主 (com.wifitutu.ui.main.MainActivity 不是它的父类)。
     * 直接把隐藏逻辑挂在首页 Activity 的根 View 上。
     */
    private void hookHomeRootWatcher(ClassLoader classLoader) {
        try {
            Class<?> mainCls = classLoader.loadClass("com.wifitutu.ui.main.HomeMainActivity");
            int hooked = 0;
            for (Method m : mainCls.getDeclaredMethods()) {
                String name = m.getName();
                if (!name.equals("onResume") && !name.equals("onWindowFocusChanged")) continue;
                hookProtective(m, chain -> {
                    Object result = chain.proceed();
                    if (chain.getThisObject() instanceof Activity) {
                        Activity act = (Activity) chain.getThisObject();
                        mHomeActivityRef = new WeakReference<>(act);
                        scheduleHomeHides(act);
                    }
                    return result;
                }, null);
                hooked++;
            }
            log(4, TAG, "Hooked HomeMainActivity lifecycle, count: " + hooked);
        } catch (ReflectiveOperationException e) {
            log(5, TAG, "Failed to hook HomeMainActivity: " + e.getMessage());
        }
    }

    private void scheduleHomeHides(Activity activity) {
        if (mScheduledHomeTask != null) mMainHandler.removeCallbacks(mScheduledHomeTask);
        final WeakReference<Activity> ref = new WeakReference<>(activity);
        mScheduledHomeTask = () -> {
            Activity act = ref.get();
            if (act != null) installHomeWatch(act);
        };
        mMainHandler.postDelayed(mScheduledHomeTask, 600);
        mMainHandler.postDelayed(mScheduledHomeTask, 2500);
    }

    private void installHomeWatch(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        if (activity.getWindow() == null) return;
        View decor = activity.getWindow().getDecorView();
        if (decor instanceof ViewGroup) {
            installHomeWatch((ViewGroup) decor);
        }
    }

    private void installHomeWatch(ViewGroup root) {
        if (!root.isAttachedToWindow()) return;
        hideSpecialViews(root);
        if (root == mHomeWatchRoot) return;
        removeHomeWatch();
        mHomeWatchRoot = root;
        final WeakReference<ViewGroup> rootRef = new WeakReference<>(root);
        mHomeWatchListener = () -> {
            ViewGroup target = rootRef.get();
            if (target == null || !target.isAttachedToWindow()) return;
            if (mHomeSweepTask != null) mMainHandler.removeCallbacks(mHomeSweepTask);
            mHomeSweepTask = () -> {
                mHomeSweepTask = null;
                ViewGroup current = rootRef.get();
                if (current != null && current.isAttachedToWindow()) {
                    hideSpecialViews(current);
                }
            };
            mMainHandler.postDelayed(mHomeSweepTask, 80);
        };
        root.addOnAttachStateChangeListener(mHomeAttachListener);
        root.getViewTreeObserver().addOnGlobalLayoutListener(mHomeWatchListener);
        log(4, TAG, "Home layout watcher installed");
    }

    /**
     * 金刚区容器 RnHomesView 控制：
     * 1) 全禁用首页工具 + 去广告时，仅在 RnView.onAttachedToWindow() 期间临时将 optionIsReady 置 false 后
     *    执行基础 attach，彻底阻止 _helper.n() 加载 tools.android.bundle 与发起网络请求，并在 finally 中恢复
     *    宿主原有的 optionIsReady 状态、收起 RnHomesView 占位；
     * 2) 仅隐藏部分工具或未启用全禁用时透传宿主原状态，并挂接视图层精确隐藏任务。
     */
    private void hookRnHomeView(ClassLoader classLoader) {
        Class<?> rnCls = null;
        Field readyField = null;
        try {
            Class<?> rnBaseCls = classLoader.loadClass("com.wifitutu.link.foundation.react_native.RnView");
            Field candidate = rnBaseCls.getDeclaredField("optionIsReady");
            if (candidate.getType() != boolean.class || Modifier.isStatic(candidate.getModifiers())) {
                throw new NoSuchFieldException("Unexpected RnView.optionIsReady signature");
            }
            candidate.setAccessible(true);
            readyField = candidate;
        } catch (ReflectiveOperationException e) {
            log(5, TAG, "RnView.optionIsReady unavailable: " + e.getMessage());
        }

        final Field optionReadyField = readyField;
        try {
            rnCls = classLoader.loadClass("com.wifitutu.ui.view.RnHomesView");
            int hooked = 0;
            for (Constructor<?> c : rnCls.getDeclaredConstructors()) {
                hookProtective(c, chain -> {
                    Object result = chain.proceed();
                    Object self = chain.getThisObject();
                    if (self instanceof View && !FeatureGroups.isHomeToolsFullyDisabled(mSettings)) {
                        scheduleHideFromView((View) self);
                    }
                    return result;
                }, null);
                hooked++;
            }
            log(4, TAG, "Hooked RnHomesView constructors: " + hooked);
        } catch (ReflectiveOperationException e) {
            log(5, TAG, "hookRnHomeView unavailable: " + e.getMessage());
        }

        if (rnCls != null) {
            final Class<?> homeToolsCls = rnCls;
            final AtomicBoolean loggedEngineSkip = new AtomicBoolean(false);
            try {
                Class<?> rnBaseCls = classLoader.loadClass("com.wifitutu.link.foundation.react_native.RnView");
                Method attachMethod = rnBaseCls.getDeclaredMethod("onAttachedToWindow");
                if (attachMethod.getReturnType() != void.class || Modifier.isStatic(attachMethod.getModifiers())) {
                    throw new NoSuchMethodException("Unexpected RnView.onAttachedToWindow signature");
                }
                hookProtective(attachMethod, chain -> {
                    Object self = chain.getThisObject();
                    if (!homeToolsCls.isInstance(self)) {
                        return chain.proceed();
                    }
                    if (!FeatureGroups.isHomeToolsFullyDisabled(mSettings)) {
                        return chain.proceed();
                    }
                    boolean original = optionReadyField != null && optionReadyField.getBoolean(self);
                    if (optionReadyField != null) {
                        optionReadyField.setBoolean(self, false);
                    }
                    try {
                        Object result = chain.proceed();
                        if (self instanceof View) {
                            View toolsView = (View) self;
                            if (toolsView.getVisibility() != View.GONE) {
                                mCollapsedHomeTools.putIfAbsent(toolsView, toolsView.getVisibility());
                            }
                            toolsView.setVisibility(View.GONE);
                            refreshHomeToolsSize(toolsView, 0);
                        }
                        if (loggedEngineSkip.compareAndSet(false, true)) {
                            log(4, TAG, "Blocked RnHomesView engine attach (tools.android.bundle skipped)");
                        }
                        return result;
                    } finally {
                        if (optionReadyField != null) {
                            optionReadyField.setBoolean(self, original);
                        }
                    }
                }, null);
                log(4, TAG, "Hooked RnHomesView attach guard");
            } catch (ReflectiveOperationException e) {
                log(5, TAG, "RnHomesView attach guard unavailable: " + e.getMessage());
            }
        }
    }

    /** 过滤已禁用功能对应的 RN Bundle 状态检查与下载请求（保留核心卡片）。 */
    private void hookBundleManagerFetch(ClassLoader classLoader) {
        if (mResolver == null) return;
        try {
            Method fetch = mResolver.method("bundle_fetch");
            Class<?> itemCls = mResolver.type("bundle_req_item");
            if (fetch.getReturnType() != void.class || fetch.getParameterCount() != 2
                    || fetch.getParameterTypes()[0] != List.class || fetch.getParameterTypes()[1] != String.class) {
                throw new NoSuchMethodException("Unexpected BundleManager fetch signature");
            }
            Field bizModuleField = findBizModuleField(classLoader, itemCls);
            hookProtective(fetch, chain -> {
                Object arg0 = chain.getArgs().get(0);
                if (!(arg0 instanceof List<?>)) return chain.proceed();
                List<?> reqList = (List<?>) arg0;
                if (reqList.isEmpty()) return chain.proceed();

                String fetchSource = String.valueOf(chain.getArgs().get(1));
                List<Object> kept = null;
                List<String> skipped = null;
                for (int i = 0; i < reqList.size(); i++) {
                    Object item = reqList.get(i);
                    String bundleName = null;
                    if (itemCls.isInstance(item)) {
                        Object raw = bizModuleField.get(item);
                        if (raw instanceof String) bundleName = (String) raw;
                    }
                    if (FeatureGroups.isBundleBlocked(mSettings, bundleName)) {
                        if (kept == null) kept = new ArrayList<>(reqList.subList(0, i));
                        if (skipped == null) skipped = new ArrayList<>();
                        skipped.add(bundleName);
                    } else if (kept != null) {
                        kept.add(item);
                    }
                }
                if (kept == null) return chain.proceed();
                log(4, TAG, "Filtered RN bundle fetch (" + fetchSource + "): skipped=" + skipped);
                if (kept.isEmpty()) return null;
                Object[] args = chain.getArgs().toArray();
                args[0] = kept;
                return chain.proceed(args);
            }, null);
            log(4, TAG, "Hooked BundleManager RN fetch filter");
        } catch (ReflectiveOperationException | IllegalStateException | LinkageError e) {
            log(5, TAG, "BundleManager fetch filter unavailable: " + e.getMessage());
        }
    }

    private static Field findBizModuleField(ClassLoader classLoader, Class<?> itemCls)
            throws ReflectiveOperationException {
        Class<?> serializedNameCls = classLoader.loadClass("com.google.gson.annotations.SerializedName");
        Method valueMethod = serializedNameCls.getMethod("value");
        List<Field> candidates = new ArrayList<>();
        for (Field f : itemCls.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || f.getType() != String.class) continue;
            for (Annotation ann : f.getDeclaredAnnotations()) {
                if (serializedNameCls.isInstance(ann) && "2".equals(valueMethod.invoke(ann))) {
                    f.setAccessible(true);
                    candidates.add(f);
                    break;
                }
            }
        }
        return HostRules.unique(candidates, "bundle bizModule field");
    }

    private void scheduleHideFromView(View anchor) {
        final WeakReference<View> anchorRef = new WeakReference<>(anchor);
        Runnable pass = () -> {
            View current = anchorRef.get();
            if (current == null || !current.isAttachedToWindow()) return;
            View root = current;
            while (root.getParent() instanceof View) {
                root = (View) root.getParent();
            }
            if (root instanceof ViewGroup) {
                installHomeWatch((ViewGroup) root);
            }
        };
        mMainHandler.postDelayed(pass, 300);
        mMainHandler.postDelayed(pass, 1500);
        mMainHandler.postDelayed(pass, 4000);
    }

    /** 安装 hook 后主动补一次首页隐藏 (通过公开 Lifecycle 追踪到的 HomeMainActivity，不再反射私有 ActivityThread) */
    private void scheduleStartupHomeHides() {
        Runnable task = () -> {
            Activity act = mHomeActivityRef != null ? mHomeActivityRef.get() : null;
            if (act != null) installHomeWatch(act);
        };
        mMainHandler.postDelayed(task, 1000);
        mMainHandler.postDelayed(task, 3500);
    }

    private void removeHomeWatch() {
        if (mMainHandler != null) {
            if (mHomeSweepTask != null) {
                mMainHandler.removeCallbacks(mHomeSweepTask);
                mHomeSweepTask = null;
            }
            if (mHomeResizeTask != null) {
                mMainHandler.removeCallbacks(mHomeResizeTask);
                mHomeResizeTask = null;
            }
            if (mHomeEmptyCheckTask != null) {
                mMainHandler.removeCallbacks(mHomeEmptyCheckTask);
                mHomeEmptyCheckTask = null;
            }
        }
        mHomeCollapseRetries = 0;
        try {
            if (mHomeWatchRoot != null && mHomeWatchListener != null) {
                ViewTreeObserver observer = mHomeWatchRoot.getViewTreeObserver();
                if (observer.isAlive()) observer.removeOnGlobalLayoutListener(mHomeWatchListener);
            }
        } finally {
            if (mHomeWatchRoot != null) {
                mHomeWatchRoot.removeOnAttachStateChangeListener(mHomeAttachListener);
            }
            mHomeWatchRoot = null;
            mHomeWatchListener = null;
        }
    }

    private boolean isAnyToolHideEnabled() {
        return isGroupEnabled(FeatureGroups.ID_HOME_CLEAN_SPEED)
                || isGroupEnabled(FeatureGroups.ID_HOME_NETWORK_TOOLS)
                || isGroupEnabled(FeatureGroups.ID_HOME_PROMO_TOOLS);
    }

    private void hookCloudControl(ClassLoader classLoader) {
        if (mResolver == null) return;
        List<XposedInterface.HookHandle> handles = new ArrayList<>();
        try {
            List<Method> methods = mResolver.methods("cloud_config");
            Class<?> contract = classLoader.loadClass(REMOTE_CONFIG_INTERFACE);
            for (Method method : methods) {
                if (!contract.isAssignableFrom(method.getDeclaringClass()) || Modifier.isAbstract(method.getModifiers())) {
                    throw new NoSuchMethodException("Remote config implementation");
                }
            }
            for (Method method : methods) {
                hookProtective(method, chain ->
                        isGroupEnabled(FeatureGroups.ID_REMOVE_CLOUD_CONTROL) ? null : chain.proceed(), handles);
            }
            log(4, TAG, "Installed remote config implementations: " + methods.size());
        } catch (ReflectiveOperationException | IllegalStateException | LinkageError e) {
            unhookAll(handles);
            log(5, TAG, "Remote config unavailable: " + e.getMessage());
        }
        try {
            Method method = classLoader.loadClass(AD_STRATEGY_CLASS).getDeclaredMethod("getTaiChiValue");
            if (method.getReturnType() != String.class) throw new NoSuchMethodException("Ad strategy");
            hookProtective(method, chain ->
                    isGroupEnabled(FeatureGroups.ID_REMOVE_CLOUD_CONTROL) ? "" : chain.proceed(), null);
            log(4, TAG, "Installed ad strategy cloud control");
        } catch (ReflectiveOperationException e) {
            log(5, TAG, "Ad strategy cloud control unavailable: " + e.getMessage());
        }
    }

    private void hookTeenagerMode() {
        if (mResolver == null) return;
        List<XposedInterface.HookHandle> handles = new ArrayList<>();
        try {
            for (String key : new String[]{"teen_running", "teen_limited", "teen_open", "teen_close"}) {
                Method method = mResolver.method(key);
                if (method.getReturnType() != boolean.class) throw new NoSuchMethodException(key);
                hookProtective(method, chain -> isGroupEnabled(FeatureGroups.ID_LITE_TEENAGER)
                        ? !key.equals("teen_limited") : chain.proceed(), handles);
            }
            log(4, TAG, "Installed teenager mode group (" + handles.size() + ")");
        } catch (ReflectiveOperationException | IllegalStateException | LinkageError e) {
            unhookAll(handles);
            log(5, TAG, "Teenager mode unavailable: " + e.getMessage());
        }
    }

    /** 宿主保留的 native 声明是已验证的入口，受 FeatureGroups.ID_BYPASS_ANTI_TAMPER 开关控制。 */
    private void hookAntiTamper(ClassLoader classLoader) {
        try {
            Class<?> manager = classLoader.loadClass("com.wifitutu.link.foundation.native_.AppManager");
            Method check = manager.getDeclaredMethod("is_cheat_");
            if (check.getReturnType() != boolean.class || !Modifier.isNative(check.getModifiers())) {
                throw new NoSuchMethodException("Native integrity check signature");
            }
            hookProtective(check, chain ->
                    isGroupEnabled(FeatureGroups.ID_BYPASS_ANTI_TAMPER) ? false : chain.proceed(), null);
            log(4, TAG, "Installed native integrity check");
        } catch (ReflectiveOperationException e) {
            log(5, TAG, "Native integrity check unavailable: " + e.getMessage());
        }
    }

    /**
     * Android 15+/16KB Page Size 启动崩溃兼容修复（通过 HostResolver 按结构动态定位 loader 与 bridge）。
     */
    private void hookNativeBridgeCompat(ClassLoader classLoader, String nativeLibDir) {
        if (mResolver == null) return;
        final Set<String> logged = Collections.newSetFromMap(new ConcurrentHashMap<>());
        final XposedInterface.Hooker nativeShortCircuit = chain -> {
            if (!mNativeBroken) return chain.proceed();
            logOnce(logged, chain.getExecutable());
            return defaultValueOf((Method) chain.getExecutable());
        };
        final XposedInterface.Hooker javaGuard = chain -> {
            try {
                return chain.proceed();
            } catch (UnsatisfiedLinkError e) {
                logOnce(logged, chain.getExecutable());
                return defaultValueOf((Method) chain.getExecutable());
            }
        };

        List<XposedInterface.HookHandle> handles = new ArrayList<>();
        try {
            List<Class<?>> bridgeClasses = mResolver.types("native_bridges");
            for (Class<?> cls : bridgeClasses) {
                guardClassMethods(cls, nativeShortCircuit, javaGuard, handles);
            }
            for (String name : AJNIXX_BRIDGE_CLASSES) {
                try {
                    guardClassMethods(classLoader.loadClass(name), nativeShortCircuit, javaGuard, handles);
                } catch (ClassNotFoundException e) {
                    log(5, TAG, "Optional ajnixx bridge missing: " + name);
                }
            }
            hookLibraryLoader(nativeLibDir, handles);
            log(4, TAG, "NativeBridge compat installed, methods hooked: " + handles.size());
        } catch (ReflectiveOperationException | IllegalStateException | LinkageError e) {
            unhookAll(handles);
            log(5, TAG, "NativeBridge compat unavailable: " + e.getMessage());
        }
    }

    private void hookLibraryLoader(String nativeLibDir, List<XposedInterface.HookHandle> handles)
            throws ReflectiveOperationException {
        if (nativeLibDir == null) return;
        Method loadMethod = mResolver.method("native_loader");
        if (loadMethod.getReturnType() != boolean.class || loadMethod.getParameterCount() != 1
                || loadMethod.getParameterTypes()[0] != String.class) {
            throw new NoSuchMethodException("Unexpected library loader signature");
        }
        hookProtective(loadMethod, chain -> {
            Object arg = chain.getArgs().get(0);
            String name = arg instanceof String ? (String) arg : null;
            File so = name != null ? new File(nativeLibDir, "lib" + name + ".so") : null;
            boolean hasBundledSo = so != null && so.exists();
            boolean rescued = false;
            if (hasBundledSo) {
                if ("link-foundation".equals(name)) {
                    File patchSo = new File(nativeLibDir, "libpatch.so");
                    if (patchSo.exists()) {
                        try { System.load(patchSo.getAbsolutePath()); } catch (UnsatisfiedLinkError | SecurityException ignored) {}
                    }
                }
                try {
                    System.load(so.getAbsolutePath());
                    rescued = true;
                    log(4, TAG, "Preloaded native library: " + name);
                } catch (UnsatisfiedLinkError | SecurityException e) {
                    log(6, TAG, "Preload failed (" + name + "): " + e.getMessage());
                }
            }
            Object original;
            try {
                original = chain.proceed();
            } catch (UnsatisfiedLinkError e) {
                mNativeBroken = true;
                log(6, TAG, "Native library load threw UnsatisfiedLinkError (" + name + ") — short-circuit engaged");
                return Boolean.FALSE;
            }
            if (hasBundledSo && !rescued) {
                mNativeBroken = true;
                log(6, TAG, "Native layer unavailable (" + name + ") — short-circuit engaged");
                return Boolean.FALSE;
            }
            if (original instanceof Boolean) {
                return original;
            }
            return rescued ? Boolean.TRUE : Boolean.FALSE;
        }, handles);
    }

    private void logOnce(Set<String> logged, Executable ex) {
        String key = ex.getDeclaringClass().getSimpleName() + "." + ex.getName();
        if (logged.add(key)) {
            log(6, TAG, "Native bridge degraded (no native layer): " + key);
        }
    }

    private void guardClassMethods(
            Class<?> cls,
            XposedInterface.Hooker nativeHooker,
            XposedInterface.Hooker javaHooker,
            List<XposedInterface.HookHandle> handles) {
        for (Method m : cls.getDeclaredMethods()) {
            if (m.isSynthetic() || Modifier.isAbstract(m.getModifiers())) continue;
            if (Modifier.isNative(m.getModifiers())) {
                try { m.setAccessible(true); } catch (SecurityException ignored) {}
            }
            hookProtective(m, Modifier.isNative(m.getModifiers()) ? nativeHooker : javaHooker, handles);
        }
    }

    /** 按方法返回类型给出安全默认值 (String 给空串, 避免 Kotlin @NotNull 调用方 NPE) */
    private static Object defaultValueOf(Method m) {
        Class<?> r = m.getReturnType();
        if (r == void.class) return null;
        if (!r.isPrimitive()) {
            if (r == String.class) return "";
            return null;
        }
        if (r == boolean.class) return Boolean.FALSE;
        if (r == long.class) return 0L;
        if (r == float.class) return 0.0f;
        if (r == double.class) return 0.0d;
        if (r == short.class) return (short) 0;
        if (r == byte.class) return (byte) 0;
        if (r == char.class) return '\0';
        return 0;
    }

    /**
     * 正常联网后不进入自动加速或推广跳转。
     * 保留连接结果、认证门户和用户主动打开的加速工具。
     */
    private void hookPostConnectPromotions() {
        if (mResolver == null) return;
        List<XposedInterface.HookHandle> handles = new ArrayList<>();
        try {
            Method update = mResolver.method("connect_state");
            Method speed = mResolver.method("connect_speed");
            Method launch = mResolver.method("connect_launch");
            Method hasFlag = mResolver.method("connect_flag");
            Field portal = mResolver.field("portal_flag");
            Class<?> dialogType = speed.getDeclaringClass();
            Class<?> stateType = update.getParameterTypes()[0];
            if (!android.app.Dialog.class.isAssignableFrom(dialogType) || !stateType.isEnum()
                    || portal.getType() != int.class || portal.getDeclaringClass() != dialogType
                    || update.getDeclaringClass() != dialogType || hasFlag.getDeclaringClass() != dialogType
                    || launch.getDeclaringClass() != dialogType) {
                throw new NoSuchMethodException("Connection state structure");
            }
            Object available = Enum.valueOf(stateType.asSubclass(Enum.class), "CON_NET_AVAILABLE");
            hookProtective(update, chain -> {
                Object result = chain.proceed();
                Object arg = chain.getArgs().get(0);
                if (arg instanceof Enum<?>) {
                    String state = ((Enum<?>) arg).name();
                    Boolean connected = ConnectionState.update(mConnectedDialogs.get(chain.getThisObject()), state);
                    if (connected == null) mConnectedDialogs.remove(chain.getThisObject());
                    else mConnectedDialogs.put(chain.getThisObject(), connected);
                }
                return result;
            }, handles);
            hookProtective(speed, chain -> {
                android.app.Dialog dialog = (android.app.Dialog) chain.getThisObject();
                if (!isGroupEnabled(FeatureGroups.ID_REMOVE_ADS)
                        || !Boolean.TRUE.equals(mConnectedDialogs.get(dialog))
                        || portal.getInt(dialog) != 4
                        || Boolean.TRUE.equals(hasFlag.invoke(dialog, portal.getInt(dialog)))) {
                    return chain.proceed();
                }
                if (dialog.isShowing()) {
                    update.invoke(dialog, available);
                    dialog.dismiss();
                }
                log(4, TAG, "Skipped automatic WiFi speed-up after confirmed connection");
                return null;
            }, handles);
            hookProtective(launch, chain -> {
                Object dialog = chain.getThisObject();
                if (isGroupEnabled(FeatureGroups.ID_REMOVE_ADS) && Boolean.TRUE.equals(mConnectedDialogs.get(dialog))
                        && portal.getInt(dialog) == 4
                        && !Boolean.TRUE.equals(hasFlag.invoke(dialog, portal.getInt(dialog)))) {
                    return null;
                }
                return chain.proceed();
            }, handles);
            log(4, TAG, "Installed WiFi post-connect speed-up control");
        } catch (ReflectiveOperationException | IllegalStateException | IllegalArgumentException | LinkageError e) {
            unhookAll(handles);
            log(5, TAG, "Post-connect speed-up unavailable: " + e.getMessage());
        }
        try {
            Method redirect = mResolver.method("connect_redirect");
            if (redirect.getReturnType() != boolean.class || redirect.getParameterCount() != 1
                    || redirect.getParameterTypes()[0] != String.class) {
                throw new NoSuchMethodException("Connect redirect signature");
            }
            hookProtective(redirect, chain -> isGroupEnabled(FeatureGroups.ID_REMOVE_ADS) ? false : chain.proceed(), null);
            log(4, TAG, "Installed WiFi post-connect promotion control");
        } catch (ReflectiveOperationException | IllegalStateException | LinkageError e) {
            log(5, TAG, "Post-connect promotion unavailable: " + e.getMessage());
        }
    }

    /** 仅收起顶部推广，保留共用容器和蓝牙提示。 */
    private void hookConnectDialogBanner() {
        if (mResolver == null) return;
        List<XposedInterface.HookHandle> handles = new ArrayList<>();
        try {
            Method skin = mResolver.method("banner_skin");
            Class<?> type = skin.getDeclaringClass();
            if (!android.app.Dialog.class.isAssignableFrom(type)) throw new NoSuchMethodException("Dialog type");
            Method create = type.getDeclaredMethod("onCreate", Bundle.class);
            hookProtective(skin, chain -> isGroupEnabled(FeatureGroups.ID_REMOVE_ADS) ? null : chain.proceed(), handles);
            hookProtective(create, chain -> {
                Object result = chain.proceed();
                android.app.Dialog dialog = (android.app.Dialog) chain.getThisObject();
                ensureHostIds(dialog.getContext().getResources());
                if (mIdConnectBg == 0 || mIdAdLayout == 0) return result;
                View banner = dialog.findViewById(mIdConnectBg);
                View container = dialog.findViewById(mIdAdLayout);
                // 同一容器也承载蓝牙切网提示，只处理已验证的推广图片。
                if (banner instanceof ImageView && container != null
                        && banner.getParent() == container && !"askBleSwitch".equals(banner.getTag())) {
                    setManagedHidden(banner, FeatureGroups.ID_REMOVE_ADS, isGroupEnabled(FeatureGroups.ID_REMOVE_ADS), false);
                }
                return result;
            }, handles);
            log(4, TAG, "Installed WiFi connect banner control");
        } catch (ReflectiveOperationException | IllegalStateException | LinkageError e) {
            unhookAll(handles);
            log(5, TAG, "Connect banner unavailable: " + e.getMessage());
        }
    }

    private void hookAds(ClassLoader classLoader) {
        hookConnectDialogBanner();
        if (mResolver != null) {
            try {
                Class<?> launcherClass = classLoader.loadClass("com.wifitutu.ui.launcher.LauncherActivity");
                Method loadSplashAd = mResolver.method("splash");
                Field noSplash = mResolver.field("no_splash");
                if (loadSplashAd.getDeclaringClass() != launcherClass || noSplash.getDeclaringClass() != launcherClass
                        || loadSplashAd.getReturnType() != void.class || noSplash.getType() != boolean.class) {
                    throw new IllegalStateException("Unexpected splash ad signature");
                }
                noSplash.setAccessible(true);
                hookProtective(loadSplashAd, chain -> {
                    if (!isGroupEnabled(FeatureGroups.ID_REMOVE_ADS)) return chain.proceed();
                    Activity launcher = (Activity) chain.getThisObject();
                    boolean original = noSplash.getBoolean(launcher);
                    noSplash.setBoolean(launcher, true);
                    try {
                        log(4, TAG, "Skipping splash ad load");
                        return chain.proceed();
                    } finally {
                        noSplash.setBoolean(launcher, original);
                    }
                }, null);
            } catch (ReflectiveOperationException | IllegalStateException | LinkageError e) {
                log(5, TAG, "Splash control unavailable: " + e.getMessage());
            }
        }

        try {
            Class<?> abstractAdsClass = classLoader.loadClass("com.wifi.business.potocol.sdk.base.ad.AbstractAds");
            Method isBlocked = abstractAdsClass.getDeclaredMethod("isBlocked");
            if (isBlocked.getReturnType() != boolean.class) {
                throw new NoSuchMethodException("AbstractAds.isBlocked signature");
            }
            hookProtective(isBlocked, chain -> isGroupEnabled(FeatureGroups.ID_REMOVE_ADS) ? true : chain.proceed(), null);
        } catch (ReflectiveOperationException e) {
            log(5, TAG, "AbstractAds.isBlocked unavailable: " + e.getMessage());
        }

        try {
            Class<?> adStrategyClass = classLoader.loadClass(AD_STRATEGY_CLASS);
            Method getBlock = adStrategyClass.getDeclaredMethod("getBlock");
            if (getBlock.getReturnType() != boolean.class) {
                throw new NoSuchMethodException("AdStrategy.getBlock signature");
            }
            hookProtective(getBlock, chain -> isGroupEnabled(FeatureGroups.ID_REMOVE_ADS) ? true : chain.proceed(), null);
        } catch (ReflectiveOperationException e) {
            log(5, TAG, "AdStrategy.getBlock unavailable: " + e.getMessage());
        }
    }

    /**
     * 精简广告聚合底座 TCoreApp：
     * 保留 TCoreApp.init(Context, ISdkConfig) 主壳以维持 sContext / sAdConfig / ShellSdkBridge 非空，
     * 仅跳过三方与内部广告 SDK 初始化、后台策略/物料/探针拉取，以及亮灭屏/网络常驻广播注册。
     */
    private void hookAdSdkInit(ClassLoader classLoader) {
        try {
            Class<?> coreAppCls = classLoader.loadClass("com.wifi.business.core.TCoreApp");
            Class<?> sdkConfigCls = classLoader.loadClass("com.wifi.business.potocol.sdk.ISdkConfig");
            String[] names = {"initThirdSdk", "initAdSdk", "initOnBackgroundThread", "registerReceiver"};
            Class<?>[][] paramTable = {
                    {Context.class, sdkConfigCls, int.class},
                    {int.class},
                    {Context.class, sdkConfigCls},
                    {Context.class}
            };
            int hooked = 0;
            for (int i = 0; i < names.length; i++) {
                String name = names[i];
                try {
                    Method m = coreAppCls.getDeclaredMethod(name, paramTable[i]);
                    if (m.getReturnType() != void.class || !Modifier.isStatic(m.getModifiers())) {
                        throw new NoSuchMethodException("Unexpected signature for " + name);
                    }
                    final AtomicBoolean logged = new AtomicBoolean(false);
                    hookProtective(m, chain -> {
                        if (!isGroupEnabled(FeatureGroups.ID_REMOVE_ADS)) {
                            return chain.proceed();
                        }
                        if (logged.compareAndSet(false, true)) {
                            log(4, TAG, "Skipped TCoreApp." + name);
                        }
                        return null;
                    }, null);
                    hooked++;
                } catch (ReflectiveOperationException e) {
                    log(5, TAG, "TCoreApp." + name + " unavailable: " + e.getMessage());
                }
            }
            log(hooked > 0 ? 4 : 5, TAG, "Hooked TCoreApp init slimming steps: " + hooked);
        } catch (ClassNotFoundException e) {
            log(5, TAG, "TCoreApp unavailable: " + e.getMessage());
        }
    }

    /** 拦截 ConnectRnManager 的 RN 新首页实验开关与冷启动探测，避免误切 RN 首页触发 Hermes 加载。 */
    private void hookConnectRnBlock() {
        if (mResolver == null) return;
        List<XposedInterface.HookHandle> handles = new ArrayList<>();
        try {
            List<Method> gates = mResolver.methods("connect_rn_gates");
            if (gates.size() != 3) {
                throw new NoSuchMethodException("Expected 3 ConnectRnManager gates, found " + gates.size());
            }
            for (Method m : gates) {
                if (m.getReturnType() != boolean.class || m.getParameterCount() != 0
                        || Modifier.isStatic(m.getModifiers())) {
                    throw new NoSuchMethodException("Unexpected ConnectRnManager gate signature: " + m.getName());
                }
            }
            for (Method m : gates) {
                hookProtective(m, chain -> isGroupEnabled(FeatureGroups.ID_REMOVE_CLOUD_CONTROL)
                        ? Boolean.FALSE
                        : chain.proceed(), handles);
            }
            log(4, TAG, "Installed ConnectRnManager gate block (" + handles.size() + ")");
        } catch (ReflectiveOperationException | IllegalStateException | LinkageError e) {
            unhookAll(handles);
            log(5, TAG, "ConnectRnManager gate block unavailable: " + e.getMessage());
        }
    }

    /** 隐藏首页加速推广，保留复用同一控件的认证和网络状态提示。 */
    private void hookHomeSpeedUpBadge(ClassLoader classLoader) {
        if (mResolver == null) return;
        try {
            Class<?> home = classLoader.loadClass("com.wifitutu.ui.home.HomeDialog");
            Class<?> bindingType = classLoader.loadClass("com.wifitutu.databinding.DialogHomeBinding");
            Method render = mResolver.method("home_badge");
            Field binding = uniqueField(home, bindingType);
            Field currentAction = bindingType.getField("currentAction");
            if (render.getReturnType() != void.class || binding.getType() != bindingType
                    || currentAction.getType() != TextView.class) {
                throw new NoSuchMethodException("Unexpected home action binding");
            }
            final AtomicBoolean loggedBadgeHide = new AtomicBoolean(false);
            hookProtective(render, chain -> {
                Object result = chain.proceed();
                Object bound = binding.get(chain.getThisObject());
                TextView action = bound != null ? (TextView) currentAction.get(bound) : null;
                if (action != null && "该WiFi可加速".contentEquals(action.getText())) {
                    boolean hide = isGroupEnabled(FeatureGroups.ID_REMOVE_ADS);
                    if (setManagedHidden(action, FeatureGroups.ID_REMOVE_ADS, hide, false)
                            && hide
                            && loggedBadgeHide.compareAndSet(false, true)) {
                        log(4, TAG, "Hidden WiFi acceleration badge");
                    }
                }
                return result;
            }, null);
            log(4, TAG, "Hooked WiFi acceleration badge");
        } catch (ReflectiveOperationException | IllegalStateException | LinkageError e) {
            log(5, TAG, "WiFi acceleration badge hook not installed: " + e.getMessage());
        }
    }

    /** XML 绑定需要保留控件实例；跳过此实例刷新，不读取历史、不绑定推广列表。 */
    private void hookMineRecentApps(ClassLoader classLoader) {
        try {
            Class<?> recent = classLoader.loadClass("com.wifitutu.ui.liteapp.view.RecentUsedAppView");
            Method refresh = recent.getDeclaredMethod("refresh");
            if (!View.class.isAssignableFrom(recent) || refresh.getReturnType() != void.class) {
                throw new NoSuchMethodException("Unexpected recent apps refresh");
            }
            hookProtective(refresh, chain -> {
                View view = (View) chain.getThisObject();
                ensureHostIds(view.getResources());
                if (mIdRecentUsedView == 0 || view.getId() != mIdRecentUsedView) {
                    return chain.proceed();
                }
                boolean hidden = isGroupEnabled(FeatureGroups.ID_REMOVE_ADS);
                setManagedHidden(view, FeatureGroups.ID_REMOVE_ADS, hidden, false);
                return hidden ? null : chain.proceed();
            }, null);
            log(4, TAG, "Hooked Mine recent apps refresh");
        } catch (ReflectiveOperationException e) {
            log(5, TAG, "Mine recent apps hook not installed: " + e.getMessage());
        }
    }

    private void hookMeFragment(ClassLoader classLoader) {
        List<XposedInterface.HookHandle> handles = new ArrayList<>();
        try {
            Class<?> meFragmentClass = classLoader.loadClass(ME_FRAGMENT_CLASS);
            Class<?> bindingClass = classLoader.loadClass("com.wifitutu.databinding.FragmentMeBinding");
            Field bindingField = uniqueField(meFragmentClass, bindingClass);

            Field newVersionField = optionalBindingField(bindingClass, "newVersion");
            Field[] promoFields = {
                optionalBindingField(bindingClass, "regionVip"),
                optionalBindingField(bindingClass, "regionMovieVip")
            };
            Field[] flagFields = {
                optionalBindingField(bindingClass, "vipFlag"),
                optionalBindingField(bindingClass, "vipSepWifiFlag"),
                optionalBindingField(bindingClass, "vipSepMovieFlag")
            };
            Field aboutUsField = optionalBindingField(bindingClass, "aboutUs");
            Field checkUpdateField = optionalBindingField(bindingClass, "checkUpdate");

            List<Method> targets = new ArrayList<>();
            targets.add(meFragmentClass.getDeclaredMethod("onResume"));
            try {
                targets.add(meFragmentClass.getDeclaredMethod("onHiddenChanged", boolean.class));
            } catch (NoSuchMethodException e) {
                log(5, TAG, "MeFragment.onHiddenChanged unavailable: " + e.getMessage());
            }
            for (Method m : targets) {
                hookProtective(m, chain -> {
                    Object result = chain.proceed();
                    Object frag = chain.getThisObject();
                    Object binding = bindingField.get(frag);
                    if (binding == null) return result;
                    View anchor = readViewField(binding, aboutUsField);
                    if (anchor == null) anchor = readViewField(binding, checkUpdateField);
                    View dot = readViewField(binding, newVersionField);
                    View[] promos = {readViewField(binding, promoFields[0]), readViewField(binding, promoFields[1])};
                    View[] flags = {readViewField(binding, flagFields[0]), readViewField(binding, flagFields[1]), readViewField(binding, flagFields[2])};

                    final View finalAnchor = anchor;
                    mMainHandler.post(() -> {
                        boolean unlockVip = isGroupEnabled(FeatureGroups.ID_UNLOCK_VIP);
                        boolean blockUpdate = isGroupEnabled(FeatureGroups.ID_BLOCK_UPDATE);
                        for (View v : promos) setManagedHidden(v, FeatureGroups.ID_UNLOCK_VIP, unlockVip, false);
                        for (View v : flags) setManagedHidden(v, FeatureGroups.ID_UNLOCK_VIP, unlockVip, false);
                        setManagedHidden(dot, FeatureGroups.ID_BLOCK_UPDATE, blockUpdate, false);
                        if (finalAnchor != null) performInjection(finalAnchor);
                    });
                    return result;
                }, handles);
            }
            log(4, TAG, "Hooked MeFragment lifecycle (" + handles.size() + ")");
        } catch (ReflectiveOperationException e) {
            unhookAll(handles);
            log(6, TAG, "Failed to hook MeFragment: " + e.getMessage());
        }
    }

    private static Field optionalBindingField(Class<?> bindingClass, String name) {
        try {
            Field f = bindingClass.getField(name);
            f.setAccessible(true);
            return f;
        } catch (NoSuchFieldException e) {
            return null;
        }
    }

    private static View readViewField(Object binding, Field field) {
        if (field == null) return null;
        try {
            Object v = field.get(binding);
            return v instanceof View ? (View) v : null;
        } catch (IllegalAccessException e) {
            return null;
        }
    }

    /** 自动与手动检查更新最终进入同一个入口。 */
    private void hookAppUpdate() {
        if (mResolver == null) return;
        try {
            Method method = mResolver.method("update");
            if (method.getReturnType() != void.class || !Arrays.equals(method.getParameterTypes(),
                    new Class<?>[]{Context.class, boolean.class})) {
                throw new NoSuchMethodException("Update signature");
            }
            hookProtective(method, chain ->
                    isGroupEnabled(FeatureGroups.ID_BLOCK_UPDATE) ? null : chain.proceed(), null);
            log(4, TAG, "Installed automatic/manual update check");
        } catch (ReflectiveOperationException | IllegalStateException | LinkageError e) {
            log(5, TAG, "Update check unavailable: " + e.getMessage());
        }
    }

    private void performInjection(View anchor) {
        final Context context = anchor.getContext();
        ensureHostIds(context.getResources());
        View p = (View) anchor.getParent();

        if (!(p instanceof LinearLayout)) {
            if (p != null && p.getParent() instanceof LinearLayout) {
                anchor = p;
                p = (View) anchor.getParent();
            } else {
                return;
            }
        }

        LinearLayout parent = (LinearLayout) p;
        if (parent.findViewWithTag("wifikey_xposed_entry") != null) return;

        // 直接克隆原生菜单项外观 (aboutUs / privacyPolicy 等同款 TextView):
        // 字号/颜色/字体/内边距/右侧箭头全部取自真实菜单项, 不再自己拼一个"外来户"样式
        TextView item = new TextView(context);
        item.setTag("wifikey_xposed_entry");
        item.setText("Wifi万能钥匙增强");

        if (anchor instanceof TextView) {
            TextView src = (TextView) anchor;
            item.setTextSize(TypedValue.COMPLEX_UNIT_PX, src.getTextSize());
            item.setTextColor(src.getTextColors());
            item.setTypeface(src.getTypeface());
            item.setGravity(src.getGravity());
            item.setIncludeFontPadding(src.getIncludeFontPadding());
            item.setPadding(src.getPaddingLeft(), src.getPaddingTop(), src.getPaddingRight(), src.getPaddingBottom());
            Drawable[] arrows = src.getCompoundDrawablesRelative();
            Drawable arrow = cloneDrawable(arrows != null && arrows.length > 2 ? arrows[2] : null);
            if (arrow == null) {
                Drawable[] absArrows = src.getCompoundDrawables();
                arrow = cloneDrawable(absArrows != null && absArrows.length > 2 ? absArrows[2] : null);
            }
            if (arrow != null) {
                item.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, arrow, null);
            } else if (mIdArrowWhite != 0) {
                item.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, mIdArrowWhite, 0);
            }
            item.setBackground(cloneDrawable(src.getBackground()));
        } else {
            int pad = (int) (16 * context.getResources().getDisplayMetrics().density);
            item.setPadding(pad, pad, pad, pad);
        }

        item.setClickable(true);
        if (anchor.getLayoutParams() != null) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(anchor.getLayoutParams());
            lp.height = LinearLayout.LayoutParams.WRAP_CONTENT;
            item.setLayoutParams(lp);
        }
        item.setOnClickListener(v -> {
            try {
                Intent intent = new Intent();
                intent.setComponent(new ComponentName("com.ty.wifikeyxposed", "com.ty.wifikeyxposed.SettingsActivity"));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(intent);
            } catch (ActivityNotFoundException | SecurityException e) {
                log(5, TAG, "Cannot open module settings: " + e.getMessage());
            }
        });

        parent.addView(item, 0);

        View sampleDivider = null;
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (child.getClass() == View.class) {
                sampleDivider = child;
                break;
            }
        }
        View divider = new View(context);
        if (sampleDivider != null) {
            divider.setBackground(cloneDrawable(sampleDivider.getBackground()));
            divider.setLayoutParams(new LinearLayout.LayoutParams(sampleDivider.getLayoutParams()));
        } else {
            divider.setBackgroundColor(Color.parseColor("#f2f2f2"));
            int dividerHeight = Math.max(1, Math.round(1.5f * context.getResources().getDisplayMetrics().density));
            divider.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dividerHeight));
        }
        parent.addView(divider, 1);
    }

    /** 复用同款 Drawable (箭头/背景) 时克隆一份, 避免共享 ConstantState 导致状态串台 */
    private Drawable cloneDrawable(Drawable src) {
        if (src == null) return null;
        Drawable.ConstantState cs = src.getConstantState();
        return cs != null ? cs.newDrawable() : src;
    }

    private void hookVipStatus() {
        if (mResolver == null) return;
        List<XposedInterface.HookHandle> handles = new ArrayList<>();
        try {
            List<Method> checks = mResolver.methods("vip");
            for (Method check : checks) {
                if (check.getReturnType() != boolean.class || !Modifier.isStatic(check.getModifiers())
                        || check.getParameterCount() != 1) {
                    throw new NoSuchMethodException("VIP signature");
                }
            }
            for (Method check : checks) {
                hookProtective(check, chain ->
                        isGroupEnabled(FeatureGroups.ID_UNLOCK_VIP) ? true : chain.proceed(), handles);
            }
            log(4, TAG, "Installed VIP checks: " + checks.size());
        } catch (ReflectiveOperationException | IllegalStateException | LinkageError e) {
            unhookAll(handles);
            log(5, TAG, "VIP checks unavailable: " + e.getMessage());
        }
        hookVipInfoAccessors();
    }

    /**
     * 拦截 VIPInfo 实现类的 isExpired / isSVIP / VIP_CATEGORY 访问器，覆盖跳过静态判定直接读取对象属性的调用点；
     * 与静态谓词分组隔离，解析或校验失败时独立回滚，不影响主 VIP 判定。
     */
    private void hookVipInfoAccessors() {
        List<XposedInterface.HookHandle> infoHandles = new ArrayList<>();
        try {
            List<Method> expiredMethods = mResolver.methods("vip_info_expired");
            List<Method> svipMethods = mResolver.methods("vip_info_svip");
            List<Method> categoryMethods = mResolver.methods("vip_info_category");

            for (Method m : expiredMethods) {
                if (m.getReturnType() != boolean.class || Modifier.isStatic(m.getModifiers())
                        || m.getParameterCount() != 0) {
                    throw new NoSuchMethodException("VIP expired accessor signature");
                }
            }
            Set<Class<?>> vipImplOwners = new java.util.HashSet<>();
            for (Method m : svipMethods) {
                if (m.getReturnType() != boolean.class || Modifier.isStatic(m.getModifiers())
                        || m.getParameterCount() != 0) {
                    throw new NoSuchMethodException("VIP svip accessor signature");
                }
                vipImplOwners.add(m.getDeclaringClass());
            }
            Object[] categoryValues = new Object[categoryMethods.size()];
            for (int i = 0; i < categoryMethods.size(); i++) {
                Method m = categoryMethods.get(i);
                if (!m.getReturnType().isEnum() || Modifier.isStatic(m.getModifiers())
                        || m.getParameterCount() != 0) {
                    throw new NoSuchMethodException("VIP category accessor signature");
                }
                Object value = selectVipCategoryConstant(m.getReturnType());
                if (value == null) {
                    throw new NoSuchMethodException("VIP category enum constant unavailable");
                }
                categoryValues[i] = value;
                vipImplOwners.add(m.getDeclaringClass());
            }

            final Class<?>[] ownerSnapshot = vipImplOwners.toArray(new Class<?>[0]);
            final AtomicBoolean loggedExpired = new AtomicBoolean(false);
            final AtomicBoolean loggedSvip = new AtomicBoolean(false);
            final AtomicBoolean loggedCategory = new AtomicBoolean(false);
            for (Method m : expiredMethods) {
                final boolean inheritedFromBase = !vipImplOwners.contains(m.getDeclaringClass());
                hookProtective(m, chain -> {
                    if (!isGroupEnabled(FeatureGroups.ID_UNLOCK_VIP)) return chain.proceed();
                    if (inheritedFromBase && !isInstanceOfAny(chain.getThisObject(), ownerSnapshot)) {
                        return chain.proceed();
                    }
                    if (loggedExpired.compareAndSet(false, true)) {
                        log(4, TAG, "Spoofed VIP info expired -> false");
                    }
                    return Boolean.FALSE;
                }, infoHandles);
            }
            for (Method m : svipMethods) {
                hookProtective(m, chain -> {
                    if (!isGroupEnabled(FeatureGroups.ID_UNLOCK_VIP)) return chain.proceed();
                    if (loggedSvip.compareAndSet(false, true)) {
                        log(4, TAG, "Spoofed VIP info svip -> true");
                    }
                    return Boolean.TRUE;
                }, infoHandles);
            }
            for (int i = 0; i < categoryMethods.size(); i++) {
                final Object targetCategory = categoryValues[i];
                hookProtective(categoryMethods.get(i), chain -> {
                    if (!isGroupEnabled(FeatureGroups.ID_UNLOCK_VIP)) return chain.proceed();
                    if (loggedCategory.compareAndSet(false, true)) {
                        log(4, TAG, "Spoofed VIP info category -> " + targetCategory);
                    }
                    return targetCategory;
                }, infoHandles);
            }
            log(4, TAG, "Installed VIP info accessors: " + infoHandles.size());
        } catch (ReflectiveOperationException | IllegalStateException | LinkageError e) {
            unhookAll(infoHandles);
            log(5, TAG, "VIP info accessors unavailable: " + e.getMessage());
        }
    }

    private static Object selectVipCategoryConstant(Class<?> enumType) {
        Object[] constants = enumType.getEnumConstants();
        if (constants == null || constants.length == 0) return null;
        Object year = null;
        Object fallback = null;
        for (Object constant : constants) {
            if (!(constant instanceof Enum<?>)) continue;
            String name = ((Enum<?>) constant).name();
            if ("SEASON".equals(name)) return constant;
            if ("YEAR".equals(name)) year = constant;
            else if (fallback == null && !"UNKNOWN".equals(name)) fallback = constant;
        }
        return year != null ? year : fallback;
    }

    private static boolean isInstanceOfAny(Object target, Class<?>[] types) {
        if (target == null) return false;
        for (Class<?> type : types) {
            if (type.isInstance(target)) return true;
        }
        return false;
    }

    /** 分别定位连接前清理、先删后加和失败后清理；按需解析（需重启宿主生效）。 */
    private void hookWifiSilentDelete() {
        if (mResolver == null || !isGroupEnabled(FeatureGroups.ID_PROTECT_WIFI_CONFIG)) return;
        try {
            Method clear = mResolver.method("wifi_clear");
            if (clear.getReturnType() != void.class || clear.getParameterCount() != 2
                    || clear.getParameterTypes()[0] != boolean.class) {
                throw new NoSuchMethodException("Clear config signature");
            }
            hookProtective(clear, chain -> {
                if (isGroupEnabled(FeatureGroups.ID_PROTECT_WIFI_CONFIG)) {
                    Object[] args = chain.getArgs().toArray();
                    args[0] = false;
                    return chain.proceed(args);
                }
                return chain.proceed();
            }, null);
            log(4, TAG, "Installed WiFi pre-connect cleanup protection");
        } catch (ReflectiveOperationException | IllegalStateException | LinkageError e) {
            log(5, TAG, "WiFi pre-connect cleanup unavailable: " + e.getMessage());
        }
        try {
            Method connect = mResolver.method("wifi_connect");
            Field deleteMode = mResolver.field("wifi_delete_mode");
            if (deleteMode.getType() != boolean.class || deleteMode.getDeclaringClass() != connect.getDeclaringClass()) {
                throw new NoSuchFieldException("Delete mode signature");
            }
            hookProtective(connect, chain -> {
                if (!isGroupEnabled(FeatureGroups.ID_PROTECT_WIFI_CONFIG)) return chain.proceed();
                Object self = chain.getThisObject();
                boolean original = deleteMode.getBoolean(self);
                deleteMode.setBoolean(self, false);
                try {
                    return chain.proceed();
                } finally {
                    deleteMode.setBoolean(self, original);
                }
            }, null);
            log(4, TAG, "Installed WiFi delete/add protection");
        } catch (ReflectiveOperationException | IllegalStateException | LinkageError e) {
            log(5, TAG, "WiFi delete/add protection unavailable: " + e.getMessage());
        }
        try {
            Method cleanup = mResolver.method("wifi_cleanup");
            if (cleanup.getReturnType() != void.class || cleanup.getParameterCount() != 0) {
                throw new NoSuchMethodException("Cleanup signature");
            }
            hookProtective(cleanup, chain ->
                    isGroupEnabled(FeatureGroups.ID_PROTECT_WIFI_CONFIG) ? null : chain.proceed(), null);
            log(4, TAG, "Installed WiFi failed-connect cleanup protection");
        } catch (ReflectiveOperationException | IllegalStateException | LinkageError e) {
            log(5, TAG, "WiFi failed-connect cleanup unavailable: " + e.getMessage());
        }
    }

    /** 仅处理引导入口，系统权限状态由 Android 管理。 */
    private void hookQuickSettingsBypass() {
        if (mResolver == null) return;
        try {
            Method added = mResolver.method("qs_added");
            if (added.getReturnType() != boolean.class || added.getParameterCount() != 0) {
                throw new NoSuchMethodException("QS added signature");
            }
            hookProtective(added, chain -> isGroupEnabled(FeatureGroups.ID_BYPASS_CONNECT_GUIDES) ? true : chain.proceed(), null);
            log(4, TAG, "Installed QS guide check");
        } catch (ReflectiveOperationException | IllegalStateException | LinkageError e) {
            log(5, TAG, "QS guide check unavailable: " + e.getMessage());
        }
        try {
            Method overlay = mResolver.method("overlay");
            if (overlay.getReturnType() != boolean.class || !Arrays.equals(overlay.getParameterTypes(),
                    new Class<?>[]{String.class, Context.class})) {
                throw new NoSuchMethodException("Overlay check signature");
            }
            final AtomicBoolean loggedOverlay = new AtomicBoolean(false);
            hookProtective(overlay, chain -> {
                Object permission = chain.getArgs().get(0);
                if (isGroupEnabled(FeatureGroups.ID_BYPASS_CONNECT_GUIDES)
                        && ("android:system_alert_window".equals(permission)
                        || "android.permission.SYSTEM_ALERT_WINDOW".equals(permission))) {
                    if (loggedOverlay.compareAndSet(false, true)) {
                        log(4, TAG, "Bypassed overlay guide check (" + permission + ") -> true");
                    }
                    return true;
                }
                return chain.proceed();
            }, null);
            log(4, TAG, "Installed overlay guide check");
        } catch (ReflectiveOperationException | IllegalStateException | LinkageError e) {
            log(5, TAG, "Overlay guide check unavailable: " + e.getMessage());
        }
    }

    /** 减少广告气泡、首页常驻广告生命周期与电影页签的注册；具体显示仍有视图层兜底。 */
    private void hookOptionalHomeModules() {
        if (mResolver == null) return;
        try {
            Method register = mResolver.method("home_register");
            if (register.getReturnType() != boolean.class || register.getParameterCount() != 1
                    || register.getParameterTypes()[0] != Class.class) {
                throw new NoSuchMethodException("Home register signature");
            }
            Class<?> bubble = mResolver.type("bubble_module");
            Class<?> film = mResolver.type("film_module");
            Class<?> adBusiness = optionalHostType("ad_business_module");
            Class<?> adMain = optionalHostType("ad_main_module");
            hookProtective(register, chain -> {
                Object component = chain.getArgs().get(0);
                boolean removeAds = isGroupEnabled(FeatureGroups.ID_REMOVE_ADS);
                if (removeAds && (component == bubble || component == adBusiness || component == adMain)) {
                    if (component == adBusiness || component == adMain) {
                        log(4, TAG, "Blocked home ad lifecycle module: " + ((Class<?>) component).getName());
                    }
                    return false;
                }
                if (component == film && isGroupEnabled(FeatureGroups.ID_TABS_ENTERTAINMENT)) {
                    return false;
                }
                return chain.proceed();
            }, null);
            log(4, TAG, "Installed optional home module registration");
        } catch (ReflectiveOperationException | IllegalStateException | LinkageError e) {
            log(5, TAG, "Optional home modules unavailable: " + e.getMessage());
        }
    }

    private Class<?> optionalHostType(String key) {
        try {
            return mResolver.type(key);
        } catch (ClassNotFoundException | IllegalStateException | LinkageError e) {
            log(5, TAG, "Optional home module unavailable (" + key + "): " + e.getMessage());
            return null;
        }
    }

    /** 在底栏入口过滤可选页签，保留连接、认证和设置入口，并预缓存 HomeTabLayout 反射方法。 */
    private void hookOptionalHomeTabs(ClassLoader classLoader) {
        try {
            Class<?> tabLayout = classLoader.loadClass("com.wifitutu.widget.maintab.HomeTabLayout");
            Class<?> tabItem = findTabFilter(classLoader).getParameterTypes()[0];
            Method getId = tabItem.getMethod("getId");
            Method getName = tabItem.getMethod("getName");
            Method getTabs = tabLayout.getMethod("getTabs");
            Method removeTabs = tabLayout.getMethod("removeTabs", List.class);
            Method setTabs = tabLayout.getDeclaredMethod("setTabs", List.class, Bundle.class);
            if (setTabs.getReturnType() != void.class || Modifier.isStatic(setTabs.getModifiers())) {
                throw new NoSuchMethodException("Tab setter");
            }
            mTabLayoutClass = tabLayout;
            mTabGetIdMethod = getId;
            mTabGetNameMethod = getName;
            mGetTabsMethod = getTabs;
            mRemoveTabsMethod = removeTabs;

            hookProtective(setTabs, chain -> {
                Object arg = chain.getArgs().get(0);
                if (!(arg instanceof List<?>)) return chain.proceed();
                List<?> original = (List<?>) arg;
                List<?> filtered = filterOptionalHomeTabs(original, tabItem, getId);
                if (filtered == original) return chain.proceed();
                Object[] args = chain.getArgs().toArray();
                args[0] = filtered;
                return chain.proceed(args);
            }, null);
            log(4, TAG, "Installed optional home tab filter");
        } catch (ReflectiveOperationException e) {
            log(5, TAG, "Optional home tab filter unavailable: " + e.getMessage());
        }
    }

    private static Method findTabFilter(ClassLoader classLoader) throws ReflectiveOperationException {
        Class<?> extensions = classLoader.loadClass("com.wifitutu.widget.maintab.ExtentionsKt");
        List<Method> candidates = new ArrayList<>();
        for (Method method : extensions.getDeclaredMethods()) {
            if (!Modifier.isStatic(method.getModifiers()) || method.getParameterCount() != 1
                    || !method.getReturnType().isEnum()) continue;
            Class<?> tab = method.getParameterTypes()[0];
            if (!tab.isInterface()) continue;
            try {
                if (tab.getMethod("getId").getReturnType() != String.class) continue;
                Enum.valueOf(method.getReturnType().asSubclass(Enum.class), "TEENAGER");
                candidates.add(method);
            } catch (NoSuchMethodException | IllegalArgumentException ignored) {
                // 排除同签名但并非底栏过滤器的方法。
            }
        }
        return HostRules.unique(candidates, "tab filter");
    }

    private List<?> filterOptionalHomeTabs(List<?> original, Class<?> tabItem, Method getId)
            throws ReflectiveOperationException {
        List<Object> filtered = null;
        for (int i = 0; i < original.size(); i++) {
            Object item = original.get(i);
            String id = tabItem.isInstance(item) ? (String) getId.invoke(item) : null;
            if (isOptionalHomeTabBlocked(id)) {
                if (filtered == null) filtered = new ArrayList<>(original.subList(0, i));
            } else if (filtered != null) {
                filtered.add(item);
            }
        }
        return filtered == null ? original : filtered;
    }

    private boolean isOptionalHomeTabBlocked(String id) {
        if (id == null || "connect".equals(id) || "mine".equals(id)) return false;
        String groupId = FeatureGroups.tabIdToGroupId(id);
        return groupId != null && isGroupEnabled(groupId);
    }

    private void hookFloatingBall(ClassLoader classLoader) {
        String[] classes = {
            "com.wifitutu.ui.bubble.BubbleView",
            "com.wifitutu.ui.bubble.BubbleViewV2"
        };
        int hooked = 0;
        for (String className : classes) {
            try {
                Class<?> cls = classLoader.loadClass(className);
                for (Method m : cls.getDeclaredMethods()) {
                    if (m.isSynthetic() || m.getReturnType() != void.class) continue;
                    String mn = m.getName();
                    int params = m.getParameterCount();
                    boolean match = ("refreshBubbleView".equals(mn) && params == 0)
                            || ("fetchDataIfNecessary".equals(mn) && params == 0)
                            || ("showBubbleIfOrNot".equals(mn) && params == 1
                            && (m.getParameterTypes()[0] == int.class || m.getParameterTypes()[0] == String.class));
                    if (!match) continue;
                    hookProtective(m, chain -> {
                        if (isGroupEnabled(FeatureGroups.ID_REMOVE_ADS)) {
                            return null;
                        }
                        return chain.proceed();
                    }, null);
                    hooked++;
                }
            } catch (ClassNotFoundException e) {
                log(5, TAG, "Bubble class unavailable: " + className);
            }
        }
        log(hooked > 0 ? 4 : 5, TAG, "hookFloatingBall installed: " + hooked);
    }

    /**
     * 屏蔽启动时的「恭喜!红包到账」VIP 红包弹窗。
     * 仅拦截带 isVipGuide / vipCouponAmount 参数的红包样式，保留其它全屏引导。
     */
    private void hookFullscreenGuide(ClassLoader classLoader) {
        try {
            Class<?> cls = classLoader.loadClass("com.wifitutu.ad.imp.busi.entry.ui.FullscreenGuideActivity");
            Method onCreate = cls.getDeclaredMethod("onCreate", Bundle.class);
            hookProtective(onCreate, chain -> {
                Object result = chain.proceed();
                if (isGroupEnabled(FeatureGroups.ID_REMOVE_ADS) && chain.getThisObject() instanceof Activity) {
                    Activity act = (Activity) chain.getThisObject();
                    Intent intent = act.getIntent();
                    if (intent != null && (intent.getBooleanExtra("isVipGuide", false)
                            || intent.getIntExtra("vipCouponAmount", 0) > 0)) {
                        log(4, TAG, "Blocked VIP red-packet guide ad");
                        act.finish();
                    }
                }
                return result;
            }, null);
            log(4, TAG, "Hooked FullscreenGuideActivity");
        } catch (ReflectiveOperationException e) {
            log(5, TAG, "hookFullscreenGuide unavailable: " + e.getMessage());
        }
    }
}
