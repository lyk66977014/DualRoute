# DualRoute（双网路由）

免 Root、原生 Android（Kotlin / Jetpack Compose / Material 3）+ Go `gVisor` 直拨路由引擎的分应用双物理网络路由器，专为 **「国内 Wi-Fi + 境外漫游移动数据 + 可选独立代理」三通道并行** 场景设计。

## Beta 下载

适合愿意反馈问题的 Beta 测试者。Android 10（API 29）及以上可安装。优先选择 ARM64 APK，x86_64 模拟器可用 Universal APK。

[**下载 ARM64 APK（适合大多数 Android 手机）**](https://github.com/lyk66977014/DualRoute/releases/download/v0.8.3-beta/DualRoute-v0.8.3-arm64-release.apk)

[下载 Universal APK（含 x86_64）](https://github.com/lyk66977014/DualRoute/releases/download/v0.8.3-beta/DualRoute-v0.8.3-universal-release.apk) · [Beta 发布说明](https://github.com/lyk66977014/DualRoute/releases/tag/v0.8.3-beta) · [反馈问题](https://github.com/lyk66977014/DualRoute/issues)

## 核心特性
- **四类六种分应用物理网络策略**：
  - `系统默认`（不加入 VPN，零拦截绕过）
  - `仅 Wi-Fi` / `仅移动数据`（严格强绑物理网卡，断网 fail-closed 拦截，严禁串网）
  - `Wi-Fi 优先` / `移动数据优先`（按需 `requestNetwork(CELLULAR)` 蜂窝保活；主网断线自动回退，恢复稳态 3 秒后自动切回）
  - `禁止联网`
- **物理网卡与代理出站彻底解耦（同一 VPN 内完成）**：
  - 代理功能默认关闭、零额外开销；开启后可为同一应用分别配置 Wi-Fi 出站与移动数据出站（直连或指定节点/策略组），例如：`Telegram = 优先 Wi-Fi（Wi-Fi 走代理 ↔ 故障或断网回退漫游直连）`。
  - **路由保护**：代理启用时，已绑定代理的槽位在节点不可用时按配置阻断或跨网回退；单栈首选网在线时拒绝无法承载的直连 IP 族。
- **主流代理协议与全格式订阅（按 `-tags with_xray` 隔离编译 Xray-core v26.3.27）**：
  - 协议：`VLESS + REALITY`、`Hysteria2`、`Shadowsocks (AEAD / SS-2022)`、`Trojan`、`VMess`、`SOCKS5`、`HTTP CONNECT`。
  - 订阅格式：原生支持 **Base64 / 明文分享链接**、**Clash / Clash Meta (Mihomo) YAML**、**sing-box JSON** 与二维码扫码导入，内置源码核验的主流客户端 User-Agent 预设与订阅编辑。
  - 策略组：`最低延迟 (URLTest)`（多选订阅、别名正则、HTTP/HTTPS 测速网址、切换容差防抖、空闲暂停定时测速、单组一键测速）与 `故障转移 (主备)`。
- **三通道隔离 DNS 与单栈防泄漏**：
  - Wi-Fi 直连 DNS / 漫游移动数据 DNS / 代理远程 TCP DNS（TTL 钳制 ≤ 30s）；
  - 纯 IPv4 直连物理网自动对 `AAAA` 返回空 `NOERROR`，消除异构双网下的 Happy Eyeballs 延迟与撞墙超时。
- **零中转、零解密、本地硬件加密**：
  - 直连由本机 `VpnService` + `android_setsocknetwork()` 绑定物理网络。代理模式使用用户配置的节点。应用不拆解 TLS。
  - 代理凭据与订阅地址经 **Android Keystore + Google Tink (`AES256-GCM`)** 本地加密存储，`allowBackup="false"`；
  - 控制中心快捷开关磁贴（独立开启/关闭双态矢量图标）与常驻通知一键停止。

## Beta 使用边界

Android 16 上，受管应用名单变更会重建 VPN。关闭系统「阻止不使用 VPN 的连接」时，切换期间受管应用可能短暂使用系统默认网络。开启系统阻断后，名单外的应用也可能无法联网。仅修改已受管应用的出站规则可在现有 VPN 内应用。Hysteria2 端口跳跃暂未启用，使用节点主端口。

## 构建说明

### 环境要求
- JDK 17（`JAVA_HOME`）
- Android SDK（API 36）+ NDK（`ANDROID_HOME`）
- Go 1.27+（`go` 在 `PATH` 中）

### 1. 编译 Go 原生引擎（双 ABI，16KB 页对齐）
```powershell
# 完整版（含 Xray-core 代理协议）
.\scripts\build-engine.ps1

# 精简引擎（不含 Xray-core，保留原生 SOCKS5 / HTTP CONNECT）
.\scripts\build-engine.ps1 -NoXray
```

### 2. 运行测试
```powershell
Push-Location engine
go test -count=1 ./...
go test -count=1 -tags with_xray ./...
Pop-Location
```

### 3. 编译 APK
```powershell
# 现代 64 位真机专用包（仅 arm64-v8a，约 32.7 MB）
.\scripts\build-apk.ps1 -Release -Arm64Only

# 双架构通用包（arm64-v8a + x86_64，含桌面模拟器）
.\scripts\build-apk.ps1 -Release
```

### 4. 本地 Release 签名配置（可选）
如需使用自定义 Release 签名密钥，可在 `%USERPROFILE%\.dualroute-signing\signing.properties`（不纳入版本控制）配置：
```properties
storeFile=C:/path/to/your-release.jks
storePassword=...
keyAlias=...
keyPassword=...
```
未配置该文件或传入 `-PuseDebugSign=true` 时，Gradle 会自动回退为 debug 签名方便本地开发。

## 开源许可证与第三方声明
- DualRoute 应用与 Go 直拨路由引擎采用 **Apache License 2.0**（见 [LICENSE](LICENSE)）。
- 第三方开源组件清单及 MPL-2.0 隔离声明见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
