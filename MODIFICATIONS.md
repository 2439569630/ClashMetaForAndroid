# 本地改版说明

本仓库基于 [MetaCubeX/ClashMetaForAndroid](https://github.com/MetaCubeX/ClashMetaForAndroid) **v2.11.37** 修改，遵循原项目的 **GPL-3.0** 协议。

修改日期：2026-12-05 ~ 2026-12-06
修改内容：Android 16 实时更新（Live Updates）适配、通知交互重构、两个服务生命周期 Bug 修复。

**开发方式**：本改版在 AI 编程助手辅助下完成，所有逻辑变更经人工审查、编译验证与真机实测。
AI 不对生成内容主张版权，本改版完整遵循上游 GPL-3.0 协议。

---

## 一、功能改动

### 1. Android 16 Live Updates（状态栏胶囊 / 厂商「岛」）

**目标**：让代理状态显示在状态栏胶囊和锁屏卡片上。

**实现**：

| 文件 | 改动 |
|---|---|
| `build.gradle.kts` | `targetSdk` 35 → 36 |
| `app/src/main/AndroidManifest.xml` | 新增 `POST_PROMOTED_NOTIFICATIONS` 权限 |
| `DynamicNotificationModule.kt` | 新增 `CATEGORY_TRANSPORT` 分类 + `android.requestPromotedOngoing` extras |

**关键点**：`setRequestPromotedOngoing()` 在 androidx.core 1.17+ 才有，而该版本要求 AGP 8.9.1，会连锁升级 Gradle。反编译确认它内部只是：

```java
extras.putBoolean("android.requestPromotedOngoing", true)
```

所以直接写 extras，**所有依赖版本保持原样**（AGP 8.8.0 / Gradle 8.10.2 / core-ktx 1.8.0）。

### 2. 通知内容重构

原来 `contentTitle` 放的是配置名（静态文本），胶囊上永远是同一个名字。

现在：

```
contentTitle  = ↓{下行速度}      ← 胶囊显示这个
subText       = {节点名} · {延迟}ms
contentText   = ↑{上行速度} · 累计 {累计下载}
```

速度格式做了**固定宽度**处理：

```kotlin
// 数字永远不超过 3 位，超过 1024 就进到下一个单位
// 不足 3 位用 figure space (U+2007) 补齐
"142K" / " 42K" / "  1K"
```

这样胶囊宽度恒定，不会因为数字位数变化而抖动。

### 3. 停止 / 启动闭环

**问题**：前台服务停止后，通知跟着消失，用户没有恢复入口。

**实现**：

- 新增 `service/.../StoppedNotification.kt`：一条独立的普通通知（不请求提升为 Live Updates），带「启动」按钮
- `ExternalControlActivity`：`stopClash()` 时发墓碑通知，`startClash()` 时清掉
- `TunService.onCreate()`：服务重启时清掉残留的墓碑通知

### 4. 设置项：「上岛通知」开关

**位置**：设置 → 应用 → 服务 → 上岛通知（默认开启）

| 文件 | 改动 |
|---|---|
| `ServiceStore.kt` | 新增 `promotedNotification` 字段（key: `promoted_notification`，默认 true） |
| `AppSettingsDesign.kt` | 新增 switch |
| `DynamicNotificationModule.kt` | 每次 `update()` 时按设置动态写入 extras |

用 `builder.setExtras()` 整包替换，开关改完**不用重启服务**，下一秒就生效。

### 5. 节点延迟逐条刷新

**问题**：点「测延迟」后要等整组测完才统一刷新。

**实现**：

- `ProxyViewState.kt`：新增 `liveDelay` 字段，让展示值脱离 `Proxy` 快照
- `ProxyAdapter` / `ProxyPageAdapter`：新增 `updateDelays()`
- `ProxyDesign.kt`：新增 `updateDelays()`，只 `invalidateChildren()` 不重建列表
- `ProxyActivity.kt`：`healthCheck` 放独立协程，主流程每 120ms 轮询 `queryProxyGroup` 把延迟推给界面

---

## 二、Bug 修复

### 1. 服务被系统判定为空闲后停止

**现象**：切后台再返回，代理断开。日志：

```
am_stop_idle_service: TunService
am_foreground_service_stop: TunService, STOP_SERVICE
```

**根因**：

```kotlin
// DynamicNotificationModule 只用 notify()，从不调 startForeground()
notificationManager.notify(R.id.nf_clash_status, notification)
```

服务启动时 `notifyLoadingNotification()` 进过一次前台，但之后每秒的更新都没再声明前台身份。一旦通知失去前台资格（上岛后被系统重新解释通知类型、或通知被清理），`isForeground` 变 false，系统立刻当成「空闲服务」`stopService`。

**修复**：

```kotlin
// 改为
service.startForegroundCompat(R.id.nf_clash_status, notification)
```

重复调用 `startForeground` 是安全的，会更新通知并维持前台状态。

### 2. 服务被强杀后无法重启

**现象**：代理莫名关闭，重开也立刻断。

**根因**：

```kotlin
override fun onCreate() {
    if (StatusProvider.serviceRunning)
        return stopSelf()      // ← 杀手
    StatusProvider.serviceRunning = true
}
```

`serviceRunning` 是进程内静态变量，只有走 `onDestroy` 才会置回 `false`。服务被 SIGKILL 强杀时 `onDestroy` 不执行，标志残留 `true`；`START_STICKY` 拉起服务后 `onCreate` 看到 `true` 就自杀，**永远起不来**。

**修复**：`TunService` 和 `ClashService` 都删掉了这个早退判断，改为无条件 `serviceRunning = true`。

---

## 三、排查记录：`panic: leaking buffer`

**现象**：debug 版启动 20-30 秒后必崩：

```
E/Go: panic: leaking buffer
F/libc: Fatal signal 6 (SIGABRT) in tid xxx (Thread-xxx)
backtrace: #00 pc ... /lib/arm64/libclash.so
```

**排查过程**（走了两轮弯路）：

1. 先怀疑系统杀进程 → 加电池白名单，无效
2. 再怀疑内核 bug → 升级 mihomo 24 个提交，**依然崩**
3. 最后抓 `go build` 实际命令才发现真相

**根因**：

```bash
# debug 构建时 Gradle 插件自动追加了 debug tag
go build -buildmode c-shared -trimpath -o ... \
  -tags foss,with_gvisor,cmfa,debug cfa/native
                                      ^^^^^
```

`core/build.gradle.kts` 里只写了 `foss,with_gvisor,cmfa`，是插件自动加的 `debug`。

于是：

```go
// sing/common/debug/debug.go  (//go:build debug)
const Enabled = true

// sing/common/buf/buffer.go
func (b *Buffer) Leak() {
    if debug.Enabled {
        if b.refs.Load() == 0 {
            panic("leaking buffer")   // ← debug 模式才会执行
        }
    } else {
        b.Release()                    // ← release 模式走这里，不崩
    }
}
```

**debug 构建 = 开发期严格检查，release 构建 = 生产期宽容处理。** 这是通用设计（类似 C 的 `assert` + `NDEBUG`），不是 bug。

**结论**：

- `debug` 包只能验证功能，**不能验证稳定性**
- 稳定性测试必须用 release 构建

---

## 四、构建说明

### 环境

```
JDK 21
Android SDK 36（platforms;android-36 + build-tools;36.0.0）
Go（路径需在 PATH 中）
```

### 命令

```bash
# Release 版（正式使用）
./gradlew app:assembleMetaRelease \
  -x downloadGeoFiles \
  -Pandroid.injected.build.abi=arm64-v8a \
  -Pandroid.injected.testOnly=false

# Debug 版（仅用于功能验证）
./gradlew app:assembleMetaDebug \
  -x downloadGeoFiles \
  -Pandroid.injected.build.abi=arm64-v8a \
  -Pandroid.injected.testOnly=false
```

**参数说明**：

- `-x downloadGeoFiles`：跳过 GeoIP 数据下载。若 `app/src/main/assets/` 里已有 `geoip.metadb`、`geosite.dat`、`ASN.mmdb`、`BundleMRS.7z`，可安全跳过；否则会因网络问题失败。
- `-Pandroid.injected.testOnly=false`：**必须加**，否则 APK 带 `testOnly` 标记，只能通过 `adb install -t` 安装，手机上手动点击会被拒绝。

### 签名

项目根目录需要两个文件（均已在 `.gitignore` 中排除）：

```
release.keystore       # 签名密钥库
signing.properties     # 密码配置
```

`signing.properties` 格式：

```properties
keystore.password=你的密码
key.alias=你的别名
key.password=你的密码
```

缺任一文件时，release 构建会回退到 debug 签名。

### 已知环境问题

**Gradle 构建缓存导致 KSP 失败**：

```
Failed to store cache entry ... for task ':service:kspMetaDebugKotlin':
Could not pack tree 'destination': Could not get file mode for .../ksp/metaDebug/kotlin
```

解决：`~/.gradle/gradle.properties` 里设 `org.gradle.caching=false`，并清掉各模块的 `build/generated/ksp`。

---

## 五、已知限制

1. **通知按钮位置无法自定义**：Live Updates 禁止 `RemoteViews`，action 只能放底部横条，位置和形状由系统模板决定。
2. **状态栏图标只能单色**（标准 Android 行为）：小米 HyperOS 实测不染色，但其他 ROM 可能不同。
3. **节点信息只能到国家级**：`Proxy` 数据类不暴露 server 地址，无法做 IP 级定位。
4. **「测延迟」按钮已移除**：`Clash.healthCheck()` 是 group 级操作，无法精确到单节点，且响应不及时。

---

## 六、协议

本改版遵循原项目的 **GPL-3.0** 协议：

- 保留原 `LICENSE` 与 `NOTICE`
- 修改内容与日期已在本文档标注
- 分发时需一并提供完整对应源码

上游链路：`Kr328/ClashForAndroid` → `xuhaoyang` fork → `MetaCubeX/ClashMetaForAndroid`（内核换成 mihomo）。
