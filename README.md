# WiFi万能钥匙 Xposed 模块

WiFi万能钥匙（`com.snda.wifilocating`）的现代 `libxposed API 102` 模块，基于结构/签名/调用特征自适应定位内部入口，提供本地 SVIP 解锁、广告与推广净化、底栏与首页组件精简、引导跳过及 WiFi 清理防护。

[![Latest Release](https://img.shields.io/github/v/release/GXhunter/WIfikeyXposed?label=Release)](https://github.com/GXhunter/WIfikeyXposed/releases/latest)
[![Android 11+](https://img.shields.io/badge/平台-Android_11%2B-green)](https://github.com/GXhunter/WIfikeyXposed/releases)
[![License: GPL-3.0-only](https://img.shields.io/badge/License-GPL--3.0--only-blue.svg)](LICENSE)

## 功能特性（按生效时机分类）

设置页采用 `FeatureGroups` 统一管理的 15 项分组开关（并兼容历史配置键迁移读取），同时在高级区提供「隐藏桌面图标」：

### 核心净化
- **全面去广告**：拦截开屏广告、首页/连接页广告横幅、VIP 红包全屏引导、右下角广告浮球、连接后自动加速与推广跳转，并深度阻断广告聚合 SDK 初始化、首页广告生命周期模块及全禁用时的 `tools.android.bundle` 加载（界面项返回即生效，含 SDK/首页引擎拦截需重启宿主完整生效，关闭后可恢复）。
- **解锁本地会员**：解锁本地会员状态校验，并同步隐藏「我的」页会员横幅与徽标（切回页面生效，关闭后恢复）。
- **禁止应用更新**（默认开启）：屏蔽自动/手动更新检测（即时生效）与「我的」页「发现新版本」红点（切回页面生效）。
- **跳过连接引导**：连接 WiFi 时跳过快捷磁贴与悬浮窗权限引导弹窗（即时生效）。

### 底栏精简（需重启宿主生效）
始终保留「首页/连接」与「我的」，其余按用途分组精简：
- **娱乐与消费**：隐藏视频、电影、游戏、福利/赚钱、商城，并拦截电影模块注册。
- **社交与资讯**：隐藏发现/附近、消息/聊天、逛逛、资讯/网页，并跳过 `im.android.bundle` / `square.android.bundle` 下载检查。
- **AI 与扩展服务**：隐藏 DeepSeek AI、AI 连接、安全守护、公交出行。

### 首页组件精简（返回首页生效，仅影响显示）
- **清理与加速**：隐藏垃圾清理、手机加速、降温、文件碎片与立即加速按钮。
- **网络辅助工具**：隐藏网络测速、网络加速、安全检测。
- **娱乐与引流**：隐藏快看、免费小说、游戏中心、抖音优惠券、好友消息、更多；与「全面去广告」及上述两组同时开启时跳过 RN 金刚区引擎加载并收起容器占位（重启生效）。

### 高级与兼容（默认折叠，需重启宿主生效）
- **去除云控系统**：屏蔽远程策略、广告云控与 RN 新首页远端探测，并跳过 `connect.android.bundle` 下载检查（按需解析）。
- **精简版青少年模式**：启用宿主内置精简逻辑并屏蔽时长限制（按需解析）。
- **WiFi 配置防静默清理**（实验性）：拦截连接前清除、先删后加与失败后清理（按需解析）。
- **绕过防篡改检测**：屏蔽宿主 native 完整性校验接口。
- **修复启动崩溃 (Android 17)**：仅 16KB 内存页设备无法打开宿主时开启，预加载正版 `.so` 并在无原生库时短路兜底（按需解析；建议强行停止宿主以重启子进程）。
- **其他工具**：设置页支持「隐藏桌面图标」（保留 LSPosed 管理器与宿主「我的」页入口）及「重启 WiFi 万能钥匙」快捷拉起。

## 技术与兼容说明

- **Xposed API**：`libxposed API 102`（`minApiVersion=102`，`targetApiVersion=102`，`staticScope=true`，`autoHotReload=false`）。配置通过 `XposedService` 远程偏好实时同步，并在 UI 中三态呈现连接与作用域授权状态。
- **自适应解析**：使用 [DexKit](https://github.com/LuckyPray/DexKit)（2.3.0）结合方法签名、业务字符串与调用/字段读写关系定位混淆入口，采用缓存格式版本与单条规则独立版本号，绑定宿主 APK 元数据快路径 + SHA-256 指纹与失败缓存。匹配缺失或歧义时停用对应能力并保留宿主原行为。
- **系统与 ABI**：最低 Android 11（`minSdk 30`），`targetSdk 36`，`compileSdk 37`。打包携带 `arm64-v8a`、`armeabi-v7a`、`x86`、`x86_64` 四架构 `libdexkit.so`。
- **样本验证范围与限制**：
  - 本地离线真 APK 规则回归已覆盖单一 base APK：`5.2.52`（261104）与 `5.2.55`（261116）。
  - 当前未覆盖 split APK 与动态加载 DEX（遇到时会明确停用自适应定位）。
  - 本仓库最近一次结构重构后尚未完成全功能真机逐项验收；具体运行状态请以模块设置页提示与 LSPosed 日志为准。

## 构建与校验

```bash
./gradlew :app:testDebugUnitTest --console=plain
./gradlew :app:lintDebug :app:lintRelease --console=plain
./gradlew :app:assembleRelease --console=plain
```

## 项目结构

```text
WIfikeyXposed/
├── AGENTS.md                       # 项目级开发与审查约束
├── LICENSE                         # GPL-3.0-only 开源协议
├── .github/workflows/release.yml   # 单测、Lint、Release 构建、DEX/签名校验与草稿发布
└── app/src/
    ├── main/
    │   ├── java/com/ty/wifikeyxposed/
    │   │   ├── MainHook.java       # API 102 入口、Hook 安装与视图托管
    │   │   ├── FeatureGroups.java  # 15 项开关分组契约与兼容键映射
    │   │   ├── HostRules.java      # DexKit 跨版本定位规则（独立于 Android）
    │   │   ├── HostResolver.java   # APK 指纹缓存、失败缓存与反射恢复
    │   │   ├── ConnectionState.java# 连接弹窗状态收口
    │   │   ├── ModuleApp.kt        # XposedService 全局监听与主线程状态分发
    │   │   └── SettingsActivity.kt # Compose MD3 设置页与三态服务状态机
    │   └── resources/META-INF/xposed/
    │       ├── java_init.list
    │       ├── module.prop
    │       └── scope.list
    └── test/java/com/ty/wifikeyxposed/
        ├── ConnectionStateTest.java
        ├── FeatureGroupsTest.java
        ├── HostResolverTest.java
        └── HostRulesTest.java
```

## 安装与使用

1. 从 [本 fork 的 Releases](https://github.com/GXhunter/WIfikeyXposed/releases/latest) 下载最新 APK（使用独立签名；同包名上游版本无法直接覆盖安装）。
2. 安装后在 LSPosed 管理器启用本模块并勾选目标应用 `com.snda.wifilocating`（或打开模块设置页通过「申请添加作用域」授权）。
3. 强行停止并重新启动 WiFi万能钥匙。

## 开源协议与说明

- 本项目遵循 [GNU General Public License v3.0 only (GPL-3.0-only)](LICENSE)。
- 仅供技术学习与研究，请勿用于商业或违法用途。
