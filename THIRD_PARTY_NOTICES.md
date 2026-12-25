# Third-Party Open-Source Notices

DualRoute's own Android application and Go direct-routing engine are licensed under the **Apache License 2.0**.
DualRoute incorporates zero GPL-3.0 source code. The following third-party libraries are used under their respective open-source licenses:

| Component | Repository / Artifact | License | Scope & Isolation |
| --- | --- | --- | --- |
| **gVisor (netstack)** | `gvisor.dev/gvisor` | Apache-2.0 | User-space TCP/UDP/IP stack for local TUN packet handling (`engine/stack.go`) |
| **XTLS / Xray-core** | `github.com/xtls/xray-core` (`v26.3.27`) | MPL-2.0 | Optional proxy protocol engine (`VLESS+REALITY`, `Hysteria2`, `Shadowsocks`, `Trojan`, `VMess`), strictly isolated behind Go build tag `-tags with_xray` (`engine/proxy_xray.go`); builds cleanly without Xray via `scripts/build-engine.ps1 -NoXray` |
| **Google Tink** | `com.google.crypto.tink:tink-android` | Apache-2.0 | Local AEAD (`AES256-GCM`) encryption backed by Android Keystore (`ProxyNodeStore.kt`) |
| **SnakeYAML** | `org.yaml:snakeyaml:2.2` | Apache-2.0 | Safe parsing (`SafeConstructor`) of Clash / Clash Meta (Mihomo) YAML subscriptions (`ProxyUriParser.kt`) |
| **ZXing Android Embedded** | `com.journeyapps:zxing-android-embedded` | Apache-2.0 | Local camera QR code import for proxy share links |
| **AndroidX / Jetpack Compose / Material 3 / DataStore** | `androidx.*` | Apache-2.0 | Native Android UI, preferences persistence, and lifecycle components |
| **Kotlin & Kotlinx Coroutines** | `org.jetbrains.kotlin*`, `org.jetbrains.kotlinx*` | Apache-2.0 | Language runtime and structured concurrency |

## MPL-2.0 Notice (XTLS / Xray-core)

When built with `-tags with_xray` (default release build), `libdualroute.so` links against unmodified `github.com/xtls/xray-core` packages under the Mozilla Public License 2.0 (MPL-2.0). Full source code of DualRoute's adapter (`engine/proxy_xray.go`) and dependency pins (`engine/go.mod`, `engine/go.sum`) are published in this repository.

The exact Xray-core source for the Beta APKs is [upstream commit d2758a0 (Go module v1.260327.0)](https://github.com/XTLS/Xray-core/tree/d2758a023cd7f4174a5a5fa4ff66e487d4342ba0). It is available under the [Mozilla Public License 2.0](https://www.mozilla.org/en-US/MPL/2.0/).

## github.com/miekg/dns v1.1.72

BSD 3-Clause License

Copyright (c) 2009, The Go Authors. Extensions copyright (c) 2011, Miek Gieben.
All rights reserved.

Redistribution and use in source and binary forms, with or without
modification, are permitted provided that the following conditions are met:

1. Redistributions of source code must retain the above copyright notice, this
   list of conditions and the following disclaimer.

2. Redistributions in binary form must reproduce the above copyright notice,
   this list of conditions and the following disclaimer in the documentation
   and/or other materials provided with the distribution.

3. Neither the name of the copyright holder nor the names of its
   contributors may be used to endorse or promote products derived from
   this software without specific prior written permission.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE
FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL
DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR
SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER
CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY,
OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE
OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
