# Curio TV

一个为遥控器从头写的 Android TV 浏览器。全屏暗色、一根遥控器看完整个网页，自带屏幕键盘、标签页、书签历史，以及一条真正能用的 VPN 隧道（Xray 内核 + 自己实现的 tun ↔ SOCKS5 转发）。

- 包名 `com.curio.tv`，minSdk 21 / targetSdk 34
- Android TV（Leanback）与普通 Android 设备都能装
- 当前版本 1.3（versionCode 4）
- 安装包在 [Releases](https://github.com/chenqwe779/CurioTV2/releases)，完整使用说明见 [docs/USAGE.md](docs/USAGE.md)

![首页](docs/screenshots/home.png)

## 它解决什么问题

电视浏览器大多是把手机浏览器塞进电视：字体小、点不动、没光标、地址栏要一根一根按方向键选字符。CuRio TV 的做法反过来：

- **屏幕上有真实箭头光标**（很小，不遮字）。方向键或手柄推动光标，确定键在光标位置点击，所以网页里任何位置的链接、按钮、输入框都能点到，不用为电视重排网页。
- **一套大按键键盘**。点输入框弹的是应用自己画的键盘（数字 / 字母 / 符号 / 空格 / 退格 / 清空），不弹系统输入法，遥控器走得动。键盘顶部有一行青色回显，实时显示你在打什么。
- **工具条自动收起**。`MENU` 键或长按确定呼出，闲置 6 秒自动隐去，不挡页面。
- **手柄插上就能用**。左摇杆 / 十字键推动光标，A 单击、长按呼菜单，B 返回，X 开关光标，Y 回首页，L1 / R1 和扳机翻页，START 呼出工具条。不用映射、不用设置。
- **VPN 是内置的**。不是让你另装代理 App，而是在应用里选节点、建隧道、分流（国外走节点、国内直连），浏览器流量真的从节点出去。

## 装哪个包

| 文件 | 架构 | 适用 |
| --- | --- | --- |
| `CurioTV-arm64.apk` | 64 位 ARM | 大多数电视 / 盒子（S905X4、T982、RK3588…） |
| `CurioTV-arm32.apk` | 32 位 ARM | TCL / 雷鸟等老机型（S905、S905W、MT9652） |
| `CurioTV-universal.apk` / `CurioTV.apk` | 三合一 | 不确定架构时装这个 |
| `CurioTV-x86_64.apk` | x86_64 | 模拟器（电视用不上） |

装错架构会直接 `INSTALL_FAILED_NO_MATCHING_ABIS` / 「应用未安装」。

## 自己编译

需要 JDK 17 和 Android SDK（`platforms;android-34`、`build-tools;34.0.0`）。

**1. 先把原生核心放好。** 仓库里没有提交 `libxray.so`（单文件 33–36 MB，三个加起来约 100 MB），需要自己编一份放进 `app/src/main/jniLibs/<abi>/`：

```bash
git clone https://github.com/XTLS/Xray-core.git
cd Xray-core
GOOS=android GOARCH=arm64 CGO_ENABLED=0 go build -trimpath -o build/libxray.so ./main
```

`GOARCH` 按目标架构换成 `arm64` / `arm` / `amd64`，产物一律命名 `libxray.so`。细节与「从 APK 里直接取」的偷懒办法见 [app/src/main/jniLibs/README.md](app/src/main/jniLibs/README.md)。

**2. 编译。**

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
./gradlew assembleRelease
```

Windows：

```powershell
$env:JAVA_HOME="C:\path\to\jdk17"
$env:ANDROID_HOME="C:\path\to\android-sdk"
.\gradlew.bat assembleRelease
```

产物在 `app/build/outputs/apk/release/`：

| 文件 | 架构 |
| --- | --- |
| `app-armeabi-v7a-release.apk` | 32 位 ARM |
| `app-arm64-v8a-release.apk` | 64 位 ARM |
| `app-x86_64-release.apk` | x86_64（模拟器） |
| `app-universal-release.apk` | 三合一 |

## 源码结构

```
app/src/main/
├── AndroidManifest.xml
├── assets/
│   └── geoip.dat                 Xray 的 geoip 资源，供 geoip:cn 分流用
├── java/com/curio/tv/
│   ├── MainActivity.java         首页、工具条、菜单、标签、键盘、各面板（主文件，约 2600 行）
│   ├── Prefs.java                SharedPreferences("curio") 的读写封装
│   ├── PointerView.java          屏幕箭头光标（13dp，推着走）
│   ├── AdBlock.java              按域名黑名单的极简广告拦截
│   ├── SubServer.java            局域网填表页（8899~8903），手机上给电视加节点
│   ├── Updater.java              清单拉取、APK 下载、sha256 校验、拉起安装器
│   └── vpn/
│       ├── Node.java             节点模型 + vless / trojan / ss / socks5 链接解析
│       ├── XrayCore.java         生成 config.json、拉起 / 收掉 libxray.so
│       ├── CurioVpnService.java  VpnService：建 tun、读 tun、分流
│       ├── TunLoop.java          tun ↔ SOCKS5 的 TCP/UDP 转发（自实现）
│       ├── Packets.java          IPv4 / TCP / UDP 包头构造与校验和
│       └── Socks5.java           最小 SOCKS5 客户端（CONNECT + 域名 ATYP）
└── res/
    ├── layout/activity_main.xml  全部界面（首页 / 工具条 / 各面板 / 键盘）
    ├── drawable/                 背景、按钮、卡片、字段的 selector
    └── values/                   颜色、样式、字符串
```

几个值得一说的地方：

- **`TunLoop` 是手写的**。没有用 tun2socks，而是自己从 tun 读 IP 包、解析 TCP/UDP、按五元组建流、走 SOCKS5 CONNECT 到 `127.0.0.1:10808`（Xray 的 socks inbound），再把回来的数据切成不超过 MTU 的片写回 tun。里面的校验和、序号推进、SYN-ACK 重传处理都在 `Packets.java` / `TunLoop.java` 的两个文件里。
- **`XrayCore` 把核心当子进程拉**。`libxray.so` 通过 jniLibs 打包，安装时系统会解到 `nativeLibraryDir` 并带上可执行位，所以可以直接 `ProcessBuilder` exec，不需要 `chmod`、也不占额外的私有存储。切换节点 = 换配置重启进程。
- **`SubServer` 是个极小的 HTTP 服务器**。电视上打字太痛苦，所以开一个只监听表单的页面，手机浏览器打开、贴订阅地址或链接、提交，电视上立刻更新节点列表；页面还能列节点、删节点。

## 打包发布

`publish.ps1` 把四个包传成 GitHub Release 附件，并把 `update.json` 提交到仓库根目录：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File publish.ps1 -Token ghp_xxx
```

- 默认 `-Owner chenqwe779 -Repo CurioTV2 -Tag v1.3 -Dist dist16`，都可用参数覆盖。
- token 权限：Classic 勾 `repo`；Fine-grained 给 `Contents: Read and write`（Release 附件算 Contents）。
- 新仓库要先有一次提交（README 就行），否则建 Release 会报 `Repository is empty`。

完整的发布链路（版本号、清单格式、每个架构为什么必须分开给 sha256）见 [docs/RELEASE.md](docs/RELEASE.md) 与 [docs/GITHUB-RELEASE.md](docs/GITHUB-RELEASE.md)。

## 在线更新

应用启动时读一份 JSON 清单，比对 `versionCode`：

```json
{
  "versionCode": 4,
  "versionName": "1.3",
  "notes": "1.3 修两件事……",
  "arm64": "https://.../CurioTV-arm64.apk",
  "sizeArm64": 15804532,
  "sha256Arm64": "716ef4259e54cae4ce5ceabab659d60f54014cd4dbc2595e1ec3a864ed312c70"
}
```

**每个架构的 size / sha256 必须分开给。** 只给全局值时，arm32 电视会拿 arm64 的哈希校验自己下的包，必然「校验失败」。样例见 [docs/update-manifest.example.json](docs/update-manifest.example.json)。

## 许可证

本项目以 MIT 授权，见 [LICENSE](LICENSE)。

随包分发的第三方组件（Xray-core 的 MPL-2.0、AndroidX 与 Gradle Wrapper 的 Apache-2.0）
各自的条款同样适用，逐条列在 [NOTICE.md](NOTICE.md)。

`libxray.so` 是以独立进程（`ProcessBuilder` exec）方式使用的，没有链接进本项目代码，
所以它的 MPL-2.0 传染范围不涉及本项目其余部分；再分发二进制时保留其声明并提供上述
源码获取方式即可。
