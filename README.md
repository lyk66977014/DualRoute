# 独立诊断版

[使用说明](DIAGNOSTIC.md) · [标准版源码](https://github.com/lyk66977014/DualRoute/tree/v0.8.8-beta)

# DualRoute（双网路由）

免 Root、原生 Android（Kotlin / Jetpack Compose / Material 3）+ Go `gVisor` 直拨路由引擎的分应用双物理网络路由器，专为 **「国内 Wi-Fi + 境外漫游移动数据 + 可选独立代理」三通道并行** 场景设计。

## Beta 下载

V0.8.8-beta 需要 Android 13（API 33）及以上。优先选择 ARM64 APK，x86_64 模拟器可用 Universal APK。

[**下载 ARM64 APK（适合大多数 Android 手机）**](https://github.com/lyk66977014/DualRoute/releases/download/v0.8.8-beta/DualRoute-v0.8.8-arm64-release.apk)

[下载 Universal APK（含 x86_64）](https://github.com/lyk66977014/DualRoute/releases/download/v0.8.8-beta/DualRoute-v0.8.8-universal-release.apk) · [Beta 发布说明](https://github.com/lyk66977014/DualRoute/releases/tag/v0.8.8-beta) · [反馈问题](https://github.com/lyk66977014/DualRoute/issues)

[Android 10–12 可使用 V0.8.4-beta](https://github.com/lyk66977014/DualRoute/releases/tag/v0.8.4-beta)

## V0.8.8-beta 更新

- 分应用列表支持按完整策略、出站或名称查看。点击共享 UID 徽标，可查看会一起变更的应用。
- 手动配置锁可防止误改。解锁需验证身份，VPN 启停不受影响。
- 代理 IPv6 默认关闭。代理 DNS 支持重复请求合并和短时缓存。直连与系统默认应用不受该开关限制。
- **新导出的完整备份不加密，包含节点凭据和订阅地址。请勿上传到公开仓库或问题反馈区。**

## 可选诊断版

[下载独立诊断 APK（Universal）](https://github.com/lyk66977014/DualRoute/releases/download/v0.8.8-beta/DualRoute-v0.8.8-diagnostic-universal.apk) · [诊断说明与源码](https://github.com/lyk66977014/DualRoute/blob/diagnostic-v0.8.8-beta/DIAGNOSTIC.md)

日常使用请选择上方标准版。诊断版独立安装、独立配置，同一 Android 空间只能启用一个 VPN。切换服务期间受管应用可能暂时走系统网络。诊断记录默认关闭，只在本机保存，请勿公开分享原始日志。零告警不能证明所有流量均受保护。

## 分应用策略

- 搜索框左侧进入多选，右侧管理策略模板。列表顶部下拉刷新，安装和卸载应用后列表也会自动更新。
- 批量配置与单应用使用同一套编辑器。只统一当前策略适用的选项，隐藏的出站和回退设置保留。所选应用的出站不一致时，需要先明确选择。
- 删除节点、策略组或订阅前会提示相关应用和模板。请留意备用网络是否可能使用移动数据。

## 代理检测与回退

在设置中选择检测网址和间隔，保存后策略编辑页与模板会显示新的分钟数。路由运行时，请按提示重启路由以应用更改。

- 选择切换到备用网络时，首选网络可用但代理持续故障，达到等待时间并确认故障后才尝试备用网络。使用移动数据可能产生漫游费用。
- 选择「等待代理恢复」时，应用不会仅因代理故障切换网络。首选物理网络本身不可用时，优先策略仍会尝试备用网络。要始终禁用移动数据，请选「仅 Wi-Fi」。

## 换机与备份

在设置中导出完整配置，在新设备导入并重新授权 VPN。新备份无需密码，文件包含未加密的节点凭据和订阅链接，请妥善保管，只导入可信文件。旧加密备份仍需原密码。导入完整备份会替换当前配置，运行中的路由需重启才能生效。

## 核心特性
- **四类六种分应用物理网络策略**：
  - `系统默认`（不加入 VPN，零拦截绕过）
  - `仅 Wi-Fi` / `仅移动数据`（严格强绑物理网卡，断网 fail-closed 拦截，严禁串网）
  - `Wi-Fi 优先` / `移动数据优先`（按需 `requestNetwork(CELLULAR)` 蜂窝保活；主网断线自动回退，恢复稳态 3 秒后自动切回）
  - `禁止联网`
- **物理网卡与代理出站彻底解耦（同一 VPN 内完成）**：
  - 每个应用可分别为 Wi-Fi 和移动数据选择直连、代理节点或策略组。保存后按提示应用配置。只加载生效规则引用的候选节点，取消最后一个绑定后释放代理实例。
  - 单节点正常通信时不做周期测速。短时间内多次建连失败、首包超时等异常会触发同一网卡、同一节点的连通性确认。检测不能保证所有目标站点可用。
  - 首选网络在线且代理经检测不可用时，只有允许代理故障回退的优先策略才会在等待期结束并再次确认失败后切换。等待期间可能断网。物理网络断开仍按基础策略处理。恢复时需同一网络间隔 3 秒连续两次检测成功。
  - 设置页的检测间隔同时用于自动选择组测速和故障回退等待，默认 5 分钟。可在节点页手动测单个节点或全部节点。仅生效的自动选择组按需周期测速。
  - Android 共享 UID 的应用共同使用网络策略。遇到已有受管规则冲突时先阻断，编辑后可统一应用。
  - 从关闭代理且留有绑定的旧版本升级时，可恢复原绑定，或将旧规则另存为模板并继续直连。
  - **路由保护**：已绑定代理的槽位在节点不可用时按配置阻断或跨网回退；单栈首选网在线时拒绝无法承载的直连 IP 族。
- **主流代理协议与全格式订阅（按 `-tags with_xray` 隔离编译 Xray-core v26.3.27）**：
  - 协议：`VLESS + REALITY`、`Hysteria2`、`Shadowsocks (AEAD / SS-2022)`、`Trojan`、`VMess`、`SOCKS5`、`HTTP CONNECT`。
  - 订阅格式：原生支持 **Base64 / 明文分享链接**、**Clash / Clash Meta (Mihomo) YAML**、**sing-box JSON** 与二维码扫码导入，内置源码核验的主流客户端 User-Agent 预设与订阅编辑。
  - 策略组：`最低延迟 (URLTest)`（多选订阅、别名正则、全局检测网址、切换容差、空闲暂停定时测速）与 `故障转移 (主备)`。
- **三通道隔离 DNS 与单栈防泄漏**：
  - Wi-Fi 直连 DNS / 漫游移动数据 DNS / 代理远程 TCP DNS（可缓存的响应最多保留 30 秒）；
  - 纯 IPv4 直连物理网自动对 `AAAA` 返回空 `NOERROR`，消除异构双网下的 Happy Eyeballs 延迟与撞墙超时。
- **物理网络绑定与本地加密**：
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
# 现代 64 位真机专用包（仅 arm64-v8a）
.\scripts\build-apk.ps1 -Release -Arm64Only

# 双架构通用包（arm64-v8a + x86_64，含桌面模拟器）
.\scripts\build-apk.ps1 -Release
```

### 4. 本地 Release 签名配置（可选）
如需使用自定义 Release 签名密钥，可在 `%USERPROFILE%\.dualroute-diagnostic-signing\signing.properties`（不纳入版本控制）配置：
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
