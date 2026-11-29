# WIfikeyXposed 项目开发约束

开发、修复、审查或适配本模块时使用 `lsposed-development` 技能，并遵守以下项目级约定。

## 基本参数

- **Xposed API 代际**：现代 `libxposed API 102`（`io.github.libxposed:api:102.0.0` 为 `compileOnly`；`io.github.libxposed:service:102.0.0` 为 `implementation`，内含 `lint.jar`）。禁用 legacy `de.robv.android.xposed`。
- **入口与配置**：
  - `META-INF/xposed/java_init.list`：`com.ty.wifikeyxposed.MainHook`
  - `META-INF/xposed/scope.list`：`com.snda.wifilocating`
  - `META-INF/xposed/module.prop`：`minApiVersion=102`、`targetApiVersion=102`、`staticScope=true`、`autoHotReload=false`
- **目标包与进程**：
  - 目标包：`com.snda.wifilocating`（WiFi万能钥匙）
  - 主进程：`com.snda.wifilocating`；其余非目标包/系统进程在 `onModuleLoaded` 调用 `detach()`；辅助进程仅在开启 `fix_native_bridge_crash` 时以只读缓存模式加载。
- **平台与构建**：`minSdk = 30`（Android 11+）、`targetSdk = 36`、`compileSdk = 37`。
- **开源协议**：`GPL-3.0-only`（见根目录 `LICENSE`）。

## 常用构建与检查命令

```bash
./gradlew :app:testDebugUnitTest --console=plain
./gradlew :app:lintDebug :app:lintRelease --console=plain
./gradlew :app:assembleDebug --console=plain
./gradlew :app:assembleRelease --console=plain
```

## 开发交付与安装约定

- **完成后默认安装到开发手机**：以后每次完成代码修改并通过本地检查后，均须构建 Debug APK（无需发布证书，产物路径 `app/build/outputs/apk/debug/app-debug.apk`），确认在线 ADB 开发设备与包名（`com.ty.wifikeyxposed`）后直接通过 `adb -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk` 安装到手机。
- **安装约束**：无需预先比对 APK 与已安装应用的签名，也无需为开发安装递增 `versionCode`；以 ADB 的实际结果为准，安装失败时如实记录原始错误，不得擅自卸载旧包、清数据或修改设备设置。

## 约束与架构边界

1. **解析与缓存分离**：所有混淆内部入口集中在纯 Java 的 [HostRules.java](app/src/main/java/com/ty/wifikeyxposed/HostRules.java) 与 [HostResolver.java](app/src/main/java/com/ty/wifikeyxposed/HostResolver.java)。唯一目标禁止 `first()` / 索引兜底；支持 `CACHE_FORMAT`、单条规则版本号、APK 元数据快路径 + SHA-256 校验与持久化失败缓存。
2. **异常与回调保护**：禁止用 `catch (Throwable)` 吞掉 `HookFailedError`；所有 Hook 安装使用 `ExceptionMode.PROTECTIVE`，多步骤 Hook 组失败必须逆序 `unhook()` 回滚。
3. **视图与开关诚实性**：UI 与 `MainHook` 开关严格一一对应，不保留无实现空开关；不直接删除宿主数据目录；视图隐藏项使用托管恢复以支持开关关闭恢复；禁止无收敛 Hook 全局 `View.setVisibility`。
4. **已验证与未验证状态**：
   - 规则定位已在本地离线真实 APK `5.2.52`（261104）与 `5.2.55`（261116）上覆盖验证（单一 base APK）。
   - split APK、动态 DEX 与各开关改版后的全量真机回归仍需按实际测试补充，未实机测试的能力不得宣称已验证。
