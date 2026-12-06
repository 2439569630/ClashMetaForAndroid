# Clash Meta for Android · 个人改版

> 本仓库是 [MetaCubeX/ClashMetaForAndroid](https://github.com/MetaCubeX/ClashMetaForAndroid) 的**个人改版**，基于 **v2.11.37**。
>
> 主要增加了 Android 16 实时更新（Live Updates / 状态栏胶囊）适配，并修复了两个会导致代理意外断开的服务生命周期问题。
>
> 完整的改动清单、排查记录和构建说明见 **[MODIFICATIONS.md](./MODIFICATIONS.md)**。

---

## 这个版本改了什么

### 功能

- **Android 16 Live Updates**：代理状态显示在状态栏胶囊、锁屏卡片，小米 HyperOS 等厂商 ROM 会映射成自家的「岛」
- **通知内容重构**：胶囊显示实时上下行速度（固定宽度，不会因数字变化抖动），展开显示节点、延迟、累计流量
- **停止 / 启动闭环**：停止代理后留一条带「启动」按钮的通知，随时能恢复
- **上岛开关**：设置 → 应用 → 服务 → 上岛通知（默认开启）
- **节点延迟逐条刷新**：测速时每个节点测完立即更新，不再等整组测完

### 修复

- **服务被判定为空闲后停止**：`DynamicNotificationModule` 只用 `notify()` 更新通知，从不调 `startForeground()`，通知一旦失去前台资格，系统立刻 `stopService`
- **服务被强杀后无法重启**：`onCreate()` 里检测到 `serviceRunning == true` 就 `stopSelf()`，但强杀时 `onDestroy` 不执行、标志残留，导致服务永远起不来

### 已知限制

- 通知按钮位置无法自定义（Live Updates 禁止 `RemoteViews`）
- 节点地理位置只能到国家级（`Proxy` 不暴露 server 地址）
- 「测延迟」按钮已移除（`healthCheck()` 是 group 级操作，无法精确到单节点）

---

## 上游项目

| 项目 | 说明 |
|---|---|
| [MetaCubeX/ClashMetaForAndroid](https://github.com/MetaCubeX/ClashMetaForAndroid) | 本改版的上游，CMFA 主仓库 |
| [MetaCubeX/mihomo](https://github.com/MetaCubeX/mihomo) | 内核，子模块位于 `core/src/foss/golang/clash` |
| [Kr328/ClashForAndroid](https://github.com/Kr328/ClashForAndroid) | 最初的 Android 客户端（2023-11 停更） |

**协议**：GPL-3.0。修改内容与日期已在 [MODIFICATIONS.md](./MODIFICATIONS.md) 标注，分发时需一并提供完整对应源码。

---

## 构建

### 环境要求

- **JDK 21**
- **Android SDK 36**（`platforms;android-36` + `build-tools;36.0.0`）
- **Go**（需在 PATH 中，用于编译 mihomo 内核）
- **CMake**

### 步骤

1. **初始化子模块**

   ```bash
   git submodule update --init --recursive
   ```

2. **创建 `local.properties`**

   ```properties
   sdk.dir=/path/to/android-sdk
   ```

3. **准备签名文件**（release 构建需要，已被 `.gitignore` 排除）

   ```
   release.keystore        # 你的密钥库
   signing.properties      # 密码配置
   ```

   `signing.properties` 格式：

   ```properties
   keystore.password=你的密码
   key.alias=你的别名
   key.password=你的密码
   ```

4. **构建**

   ```bash
   # Release（正式使用）
   ./gradlew app:assembleMetaRelease \
     -x downloadGeoFiles \
     -Pandroid.injected.build.abi=arm64-v8a \
     -Pandroid.injected.testOnly=false

   # Debug（仅用于功能验证，不要用于稳定性测试）
   ./gradlew app:assembleMetaDebug \
     -x downloadGeoFiles \
     -Pandroid.injected.build.abi=arm64-v8a \
     -Pandroid.injected.testOnly=false
   ```

### 两个必须知道的坑

**`-x downloadGeoFiles`**：跳过 GeoIP 数据下载。如果 `app/src/main/assets/` 里已有 `geoip.metadb`、`geosite.dat`、`ASN.mmdb`、`BundleMRS.7z`，可安全跳过；否则会因网络问题失败。

**`-Pandroid.injected.testOnly=false`**：**必须加**。否则 APK 带 `testOnly` 标记，只能 `adb install -t` 安装，手机上手动点击会被拒绝。

### Debug 版不能用于稳定性测试

debug 构建时 Gradle 插件会自动给 Go 内核追加 `-tags debug`，启用 `sing` 库的运行时检查。其中一个检查会在 buffer 重复释放时直接 `panic("leaking buffer")`，导致进程 SIGABRT。

**这是开发期的报警器，不是 bug。** 稳定性测试一律用 release 构建。

---

## 开发说明

本改版的代码修改在 **AI 编程助手辅助下完成**，特此说明：

- AI 参与范围：代码编写、问题排查、文档整理
- 人工把关：每一处逻辑变更均经过人工审查，所有版本均通过完整编译验证
- 真机验证：在 Redmi 23116PN5BC（Android 17 / HyperOS V816）上实测通过

AI 仅作为开发工具使用，不对生成的代码主张任何版权。本改版仍完整遵循上游的 **GPL-3.0** 协议，所有源码公开可查。

---

## 致谢

本改版的全部核心工作来自上游：

- **[Kr328](https://github.com/Kr328)** — ClashForAndroid 原作者，整个 UI 架构和 JNI 桥接的设计者
- **[MetaCubeX](https://github.com/MetaCubeX)** — CMFA 与 mihomo 的维护团队
- **mihomo 内核贡献者** — 代理协议、TUN 转发、规则引擎的实现者
- **所有向上游提交过 PR 和 issue 的开发者**

本改版仅做了通知层与服务生命周期的局部调整，其余全部沿用上游实现。

---

## 相关链接

- [改动说明](./MODIFICATIONS.md)
- [上游 Releases](https://github.com/MetaCubeX/ClashMetaForAndroid/releases)
- [mihomo 文档](https://wiki.metacubex.one/)
