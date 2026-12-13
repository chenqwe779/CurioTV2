# Curio TV — 电视上的浏览器

一个为遥控器从头写的 Android TV 浏览器。干净、暗色、一根遥控器就能看完整个网页。

- 包名：`com.curio.tv`
- minSdk 21 / targetSdk 34，Android TV（Leanback）+ 普通设备都能装
- 版本：1.4（versionCode 5），release 变体、demo 签名，可直接 `adb install`
- 仓库：<https://github.com/chenqwe779/CurioTV2>

**装哪个包**（三个架构各出一个，装错架构会直接「应用未安装」/ `NO_MATCHING_ABIS`）：

| 文件 | 大小 | 适用设备 |
| --- | --- | --- |
| `CurioTV-arm64.apk` | 15.1 MB | **大多数电视 / 盒子**：64 位 ARM（Amlogic S905X4、晶晨 T982、RK3588 等） |
| `CurioTV-arm32.apk` | 15.4 MB | **TCL / 雷鸟等老电视**：32 位 ARM（Amlogic S905、S905W、MT9652、老小米盒子） |
| `CurioTV-universal.apk` / `CurioTV.apk` | 40.7 MB | 不确定架构时用这个，三个架构都在里面，一定能装上 |
| `CurioTV-x86_64.apk` | 16.3 MB | 只给模拟器（x86_64）用，电视用不上 |

不确定电视是 32 位还是 64 位：先装 `CurioTV-universal.apk`（最稳）。

## 长什么样

深色（默认）：

![深色首页](docs/1.4-dark-home.png)

浅色（菜单 → 主题，一键换）：

![浅色首页](docs/1.4-light-home.png)

工具栏（菜单键弹出），深色 / 浅色同一套布局：

![深色工具栏](docs/1.4-dark-menu.png)

![浅色工具栏](docs/1.4-light-menu.png)

## 一眼看懂的几件事

| 需求 | 做法 |
| --- | --- |
| 界面干净整洁 | 全屏，无广告位、无侧栏、无渐变。首页只有一个居中的搜索框，其余什么都没有 |
| 黑白主题可切 | 菜单 → 「主题」，深色 / 浅色一键换，选择记在本机；两套色板分别是 `values/` 与 `values-notnight/` |
| 默认搜索引擎 Bing | 默认 `https://cn.bing.com/search?q=`，设置区可切 Google / DuckDuckGo / 百度 |
| 完美适配遥控器 | 方向键 = 移动光标，确定 = 鼠标左键，返回 = 后退，菜单键 = 工具栏，音量键 = 翻页 |
| 遥控器当鼠标 | 屏幕上有真实箭头光标，能点网页里任何位置的链接、按钮、输入框 |
| VPN 可切节点 | 内置 Xray 核心，VLESS + Reality、Trojan、Shadowsocks、SOCKS5 都认；**这一版不带内置节点**，自己贴订阅或单条链接，面板里点节点即换，浏览器流量真的从节点出去 |

## 遥控器操作表

| 按键 | 光标模式（默认开） | 光标关闭时 |
| --- | --- | --- |
| 方向键 | 推动屏幕箭头光标 | 上下翻页 |
| 确定（短按） | 在光标处点击 | 同左 |
| 确定（长按 0.6s） | 呼出工具条 | 呼出工具条 |
| 菜单键 MENU | 页内 / 首页：都是开关工具栏 | 同左 |
| 返回 BACK | 收键盘 → 收面板 → 收工具条 → 网页后退 → 回首页 → 退出 | 同左 |
| 音量 ↑ / ↓ | 上 / 下翻页 | 上 / 下翻页 |
| 频道 ↑ / ↓ | 上 / 下翻页 | 上 / 下翻页 |

## 功能清单

- **首页**：整屏只有一个居中的搜索框（胶囊形，右端一个 `→`），下面一行小字提示「按 MENU 打开工具栏」。**不预置任何站点**，要用的自己加。
- **搜索栏**：输入即搜，`a.com` 这种带点的直接当网址开，否则交给当前搜索引擎。
- **工具栏（菜单键）**：添加站点 / VPN 节点 / 切换引擎 / 网页模式 / 光标 / 广告拦截 / **主题（深色·浅色）** / 夜间护眼 / 亮度 / 书签历史 / 下载管理 / 网页全屏 / 清除数据 / 检查更新 / 说明与快捷键。十四格两列（第四行三列）。
- **工具条**：后退 / 前进 / 地址栏 / 收藏星 / 下载 / 刷新 / 回首页 / VPN / 菜单，闲置 6 秒自动收。
- **标签条**：`＋` 新建标签，点片子切页，长按片子关标签。
- **书签 / 历史 / 下载**：右侧滑出面板，`清空` 一键清。
- **屏幕键盘**：自带一套大按键键盘（不用系统输入法），顶上一行回显实时显示你打的字。
- **在线更新**：读 `update.json` 清单比对 versionCode，能直接下 APK 拉起系统安装器。

## 屏幕键盘

首页搜索框、地址栏、VPN 订阅框、更新清单地址框，点一下都会弹出**自带键盘**（不弹系统输入法，遥控器也按得动）。

- 字母 / 数字 / 符号三排 + 空格 / 退格 / 清空。
- 顶上 `kbEcho` 一行青色大字回显当前输入 —— 键盘比较高，会把上面的输入框盖住，靠这行看自己打了什么。
- 右边两个大按钮：`完成并前往`（在订阅框里是 `加进节点列表`，在更新地址框里是 `保存地址`）、`收起键盘`。
- 输入框里原有内容会**自动全选**，一按键盘就直接覆盖，不用先一格格删。
- 下方还有一行候选词（历史 / 书签里匹配的网址）。

## VPN

面板路径：工具条 → `VPN`，或首页设置卡片里的 `VPN · …`。

**这一版不带任何内置节点。** 装完打开面板，列表里只有一条「⚡ 本机中继」（回环自检，不出国），下面三个按钮「订阅链接」「粘贴节点」「手机添加」——节点靠自己加。

| 按钮 | 干什么 |
| --- | --- |
| 手机添加 | 在局域网开一个常驻页面，手机上能看当前节点、加订阅或单条链接、逐条删除，全程不用碰遥控器 |
| 订阅链接 | 填一个订阅地址（`http://…/sub`、`https://…`），电视会去拉、自动解析成节点列表；同时也会临时开一个手机填表页 |
| 粘贴节点 | 直接贴单条链接，一行一条，`vless://`、`trojan://`、`ss://`、`socks5://` 都认 |

### 手机添加（推荐）

点「手机添加」，面板里立刻显示：

```
手机打开  http://10.0.0.23:8899
和电视连同一个 WiFi，加完按 BACK 关掉这里
```

手机浏览器打开那个地址，页面上：

- 上半部是**当前节点列表**：名字 + `🌐 VLESS · Reality · TCP · host:port` 标签 + 一个「删除」按钮；
- 下半部是输入框：贴订阅地址或几条链接，点「发给电视」，电视那边立刻出现新节点；
- 提交完页面会告诉你现在一共几个节点，点「返回继续加」接着添。

这个页面**一直开着**，直到你再点一次按钮（文案变成「关闭手机添加」），或者关掉 VPN 面板。关掉后端口立刻释放，不占后台、不传文件、不做持久化。

### 订阅链接里那个临时表单

点「订阅链接」时键盘顶上会多出一行：

```
手机填：浏览器打开 10.0.0.23:8899  ｜ 或直接在这里打订阅地址 / 粘一条 vless:// 、trojan:// 、ss:// 链接
```

这个和「手机添加」是同一个页面，区别是**收起键盘就失效**（一次性的）。

加进去的节点排在列表最后，标签是 `🌐 VLESS · Reality · TCP · us1.example.com:443` 这种格式，**长按那一行就能删**。订阅里解析出来的节点同样支持 `ws` / `grpc` / `tls` / `reality`，按链接里的参数自动选。

面板底部两行：`国内直连分流：开`（点一下切换，开时国内站走直连、境外走节点）、`连接` / `断开`。首次连接会弹系统 VPN 授权。

节点链接示例：

```
vless://UUID@host:443?encryption=none&security=reality&sni=example.com&fp=chrome&pbk=PUBKEY&sid=SID&type=tcp&flow=xtls-rprx-vision#名称
trojan://password@host:443?sni=example.com&type=ws&path=/ws#名称
ss://BASE64(method:password)@host:8388#名称
socks5://user:pass@host:1080#名称
```

## 在线更新

App 启动后会读清单（默认 `https://raw.githubusercontent.com/chenqwe779/CurioTV2/main/update.json`），比对 `versionCode`，发现新版就在设置卡片里把 `软件更新 · 1.2` 染色。

- 更新面板里有当前版本、服务器版本与更新说明、清单地址（**点地址行可改**，方便调试自己的清单）、`立即更新` / `重新检查`。
- 下载走直连（大包经本地代理会坏），下完校验 sha256 再拉起系统安装器。
- 清单格式：

```json
{
  "versionCode": 1,
  "versionName": "1.0",
  "notes": "这一版改了什么",
  "arm32": "https://github.com/OWNER/REPO/releases/download/v1.0/CurioTV-arm32.apk",
  "sizeArm32": 16165568,
  "sha256Arm32": "…",
  "arm64": "…", "sizeArm64": 0, "sha256Arm64": "…",
  "x86": "…", "sizeX86": 0, "sha256X86": "…",
  "universal": "…", "sizeUniversal": 0, "sha256Universal": "…"
}
```

## 国内网络

- 默认搜索引擎是 Bing（国内可直连），不依赖 Google。
- 常用站点里百度 / 微博 / 知乎 / 豆瓣 / 哔哩哔哩都是国内直连。
- YouTube / GitHub 这类需要开 VPN：先加节点、连接、再点。
- VPN 不开也能用，只是墙外站点会出自家错误页「连不上。要是这个站在墙外，先开 VPN 再试。」

## 源码结构

```
app/src/main/
├── java/com/curio/tv/
│   ├── MainActivity.java       首页、工具条、菜单、标签、键盘、面板（2300+ 行，主文件）
│   ├── Prefs.java              SharedPreferences("curio") 的读写封装
│   ├── PointerView.java        屏幕箭头光标（方向键推、确定键点）
│   ├── AdBlock.java            极简广告拦截（按域名黑名单）
│   ├── SubServer.java          一次性局域网表单（8899~8903），手机填订阅用
│   ├── Updater.java            清单拉取、APK 下载、sha256 校验、拉起安装器
│   └── vpn/
│       ├── Node.java           节点模型 + vless/trojan/ss/socks5 链接解析
│       ├── XrayCore.java       生成 config.json、拉起 / 收掉 libxray.so
│       ├── CurioVpnService.java VpnService：建 tun、读 tun
│       ├── TunLoop.java        tun ↔ SOCKS5 的 TCP/UDP 转发
│       ├── Packets.java        IPv4 / TCP / UDP 包头构造与校验和
│       └── Socks5.java         最小 SOCKS5 客户端（CONNECT + 域名 ATYP）
└── res/
    ├── layout/activity_main.xml   全部界面（首页 / 工具条 / 各面板 / 键盘）
    ├── drawable/                  背景、按钮、卡片、字段的 selector
    └── values/                    颜色、样式、字符串
```

## 自己编译

需要 JDK 17+ 与 Android SDK（`build-tools 35.0.0`、`platforms;android-35`；`compileSdk` 就是 35）。

```bash
export JAVA_HOME=/path/to/jdk
export ANDROID_HOME=/path/to/android-sdk
gradle -p . assembleRelease
```

产物在 `app/build/outputs/apk/release/`：

| 文件 | 架构 |
| --- | --- |
| `app-armeabi-v7a-release.apk` | 32 位 ARM |
| `app-arm64-v8a-release.apk` | 64 位 ARM |
| `app-x86_64-release.apk` | x86_64（模拟器） |
| `app-universal-release.apk` | 三合一 |

Vulkan / Xray 内核在 `app/src/main/jniLibs/<abi>/libxray.so`，三套架构各一份；ABI 由 `build.gradle` 里的 `abiFilters` 控制。

## 打包发布

`publish.ps1` 一条命令把四个包传成 GitHub Release 附件，并把 `update.json` 提交到仓库根目录：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File publish.ps1 -Token ghp_xxx
```

- 默认 `-Owner chenqwe779 -Repo CurioTV2 -Tag v1.0 -Dist dist13`，可用参数覆盖。
- token 权限：Classic 勾 `repo`；Fine-grained 给 `Contents: Read and write`（Release 附件也算 Contents）。
- 新仓库要先有一次提交（README 就行），否则建 Release 会报 `Repository is empty`。

## 实测过的场景

- 光标推到网页链接，按确定成功跳转，返回键正常回退
- 工具条弹出与地址回显、菜单键切换、闲置自动收起
- 标签条：`＋` 建新标签落首页、点片子切回原页、长按片子关闭
- 地址栏点开自绘键盘 → 点键输入 `bilibili` → 完成并前往 → 命中 `https://cn.bing.com/search?q=bilibili` 并渲染结果
- 音量键翻页：连按两次，长结果页滚动到第二条结果
- 工具栏：切引擎 / 网页模式 / 光标 / 广告拦截 / 主题 / 夜间护眼（滤镜肉眼可见）/ 亮度 / 书签历史 / 下载管理 / 网页全屏 / 清除数据 / 说明
- 书签 `☆` 收藏、书签面板列项、历史面板、下载面板空态都正常

### 1.4 版实测（release 包，versionCode 5）—— 首页砍到只剩搜索框 + 黑白主题

| 改动 | 文件 | 说明 |
| --- | --- | --- |
| 首页只剩一个居中搜索框 | `res/layout/activity_main.xml`、`MainActivity.java` | 原来的「Curio \| 客厅浏览器」字标、两栏仪表盘、右侧设置卡全删。搜索框做成 60dp 胶囊（`bg_search`，999dp 圆角），内嵌 20sp 输入 + 46dp 圆形 `→`（`bg_go`，oval）。这是 Via 那种桌面浏览器的紧凑尺度，不再是电视三米外的大字版 |
| 不预置任何站点 | `Prefs.java` | `quickSites()` 不再回落到 `defaultQuickSites()`，后者直接返回空表。第一次装上是干净的，站点由用户自己加 |
| 站点增删都在工具栏里 | `MainActivity.java` | 新增 `addSite()`（取搜索框里的地址 → `normalize` → host 当标题 → 查重 → 上限 16 → `buildQuickTiles()`）、`removeQuickSite()`（站点格长按删）。空态时首页只显示一行「按 MENU 打开工具栏」 |
| 菜单键 = 工具栏 | `MainActivity.java` | `dispatchKeyEvent` 里 MENU 键简化成任何时候都 `toggleMenu()`；工具栏改成 620dp 宽两列 7 行（第四行三列），VPN / 主题 / 引擎 / 模式 / 光标 / 拦截 / 护眼 / 亮度 / 书签 / 下载 / 全屏 / 清数据 / 更新 / 说明全在这里 |
| 黑白主题切换 | `CurioApp.java`（新）、`values-notnight/colors.xml`（新）、`values/styles.xml`、`activity_main.xml`、`MainActivity.java`、`PointerView.java` | 两套色板：`values/` 是黑（默认），`values-notnight/` 是白。主题 parent 改 `Theme.AppCompat.DayNight.NoActionBar`，`CurioApp` 在进程起来时按 `Prefs.darkTheme()` 调 `AppCompatDelegate.setDefaultNightMode`。工具栏里「主题」按钮切完 `recreate()`，当前页地址存 `pendingUrl` 静态字段带回来，不会踹回首页 |
| 写死的十六进制色全清 | `MainActivity.java`、`PointerView.java`、`drawable/bg_go|bg_search|bg_site`、`color/site_text.xml` | 8 处 `Color.parseColor` 换成 `R.color.mark / web_bg / warn / text_mute / text`；`errorPage()` 的内联 HTML 改用 `hex(R.color.*)` 现取；光标 halo 按 `uiMode` 反色（深色黑衬、浅色白衬），fill 用 `accent`、描边用 `accent_ink`，浅色界面上不再消失 |

实测（模拟器 `emulator-5554`，release x86_64）：

- 冷启动：纯黑、正中一颗胶囊搜索框、右端 `→`、下方一行 12sp 暗字提示，无字标无网格
- 菜单键 → 工具栏 14 格两列，第四行「主题：深色 / 夜间护眼：关 / 亮度：100%」
- 点「主题」→ 整屏变白（首页、工具栏、VPN 面板、内建键盘、错误页、顶栏全部跟着换），按钮文案变「主题：浅色」
- 在 `example.com` 上切主题 → 重建后仍停在 `example.com`，没被首页盖掉
- 浅色下错误页：白底、`:)` 绿、标题黑、正文灰、「重试」按钮白底绿字

### 1.2 版实测（release 包，versionCode 3）—— 修三个毛病

| 毛病 | 文件 | 修法 |
| --- | --- | --- |
| 一个节点都没有时点「连接」，应用直接闪退 | `vpn/Node.java` + `vpn/CurioVpnService.java` | `BASE` 原来初始化成空表而不是 `null`，`base()` 永远返回空列表，「本机中继」那条根本没建出来；`startTunnel()` 又直接 `catalog().get(0)`。两处都补上保护，实在没节点就降级到本机中继、不建隧道 |
| VPN 面板三个按钮文字溢出、节点列表被挤成一条 | `res/layout/activity_main.xml` | 按钮加 `maxLines=1` + `ellipsize=end` + 13sp，节点列表外层 `ScrollView` 加 `minHeight=96dp`，手机地址行改单行省地 |
| 手机页贴订阅地址，回执永远显示旧节点数 | `MainActivity.java` | `Host.onLinks` 原来只等 2 秒，而订阅拉取另开线程，等不到就回执了。改成在 HTTP 线程里同步拉完再交给主线程 |

实测（模拟器 `emulator-5554`，release x86_64）：

- `pm clear` 后一个节点都没有，直接点「连接」→ 日志 `I CurioVpn: node direct state=已连接（本机中继）`，进程不死，面板显示「已连接 · ⚡ 本机中继」，`ip addr show tun0` 有 `inet 10.111.0.2/32`
- 点「手机添加」→ 按钮文案变「关掉」（不再溢出），下方青色地址行只占一行：`手机打开 http://10.0.2.15:8899  ·  加完按 BACK`，节点列表保留 `[1128,185][1872,448]` 的高度
- 手机 POST 一个订阅地址 → 回执「已收到 ✓」「电视上现在有 2 个节点」（不再是 0），面板同步变「自己的 2 个节点（长按可删）」

### 1.1 版实测（release 包，versionCode 2）—— 手机上就能加节点

| 改动 | 文件 | 说明 |
| --- | --- | --- |
| 面板多一个按钮 | `activity_main.xml` + `MainActivity.java` | 三个按钮并排「订阅链接 / 粘贴节点 / 手机添加」；点开后按钮文案变「关闭手机添加」，下面多一行青色地址 `手机打开 http://10.0.0.23:8899` |
| 服务改成能常驻 | `SubServer.java` | `startPersistent(Host)` 起一个不随键盘收起的页面；`Host` 接口比 `Cb` 多两个方法 `nodes()` / `onDelete(uri)`，页面能列节点、能删；`stopIfTransient()` 让「订阅链接」那条路仍然是收键盘即失效 |
| 手机页重做 | `SubServer.java` | 手机页从「只有一个 textarea」变成「节点卡片列表（名字 + 标签 + 删除按钮）+ 新增输入框」，提交后回执里写着「电视上现在有 N 个节点」和「返回继续加」 |
| 同步处理 | `MainActivity.java` | 手机提交/删除时用 `CountDownLatch` 等主线程处理完再回 HTTP，页面上的节点数立刻是对的（不是「正在解析」） |

实测（模拟器 `emulator-5554`，release x86_64）：

- 点「手机添加」→ 日志 `I CurioSubSrv: listening on 8899 ip=10.0.2.15 persistent=true`、`I CurioSub: phone add on http://10.0.2.15:8899`；面板出现青色地址行。
- `GET /` 返回 3063 字节，含 `已有 2 个`、两张节点卡片（`US-01-copy` / `JP-01-copy`）和对应的 `name="del"` 隐藏域。
- `POST links=ss://…example.com:8388#Phone-Added` → 200「已收到 ✓」「电视上现在有 3 个节点」；电视面板同步变成「自己的 3 个节点（长按可删）」；再刷新手机页显示 `已有 3 个` 且 `Phone-Added` 在列。
- `POST del=ss://…#Phone-Added` → 200「已删掉 1 个节点 ✓」「电视上现在有 2 个节点」；页面刷新后 `已有 2 个`、`Phone-Added` 消失。
- 再点一次「手机添加」→ 按钮回到「手机添加」、地址行消失、`accept end: Socket closed`（端口释放）。
- 面板整个关掉（BACK）时页面同样立刻失效。

### 1.0 版实测（release 包，versionCode 1）—— 全新开始，不带内置节点

这一版把工程清空重做：去掉全部 26 个内置节点和口令解锁机制，换一个公开仓库，版本号从 1.0 重新计。

| 改动 | 文件 | 说明 |
| --- | --- | --- |
| 删掉内置节点 | `vpn/Node.java` | 663 行 → 525 行：`BLOB`（密文 3572 字符）、`OWNER_HASH`、`OWNER_KEY`、`unlocked()` / `unlock()` / `lock()` / `builtinRows()` / `sha256()` 全部移除；`base()` 只建一条 `direct`「⚡ 本机中继」 |
| 删掉口令入口 | `activity_main.xml` + `MainActivity.java` | `vpnOwner` 一行与隐藏的 `vpnOwnerEdit` 删除；`editOwnerCode()` / `applyOwnerCode()` / `builtinCount()` 全部移除，`refreshVpnCount()` 的三态文案收成两态 |
| 删掉口令存储 | `Prefs.java` + `vpn/CurioVpnService.java` | `ownerCode()` / `applyOwner()` 删除，隧道侧不再调 `applyOwner()` |
| 换仓库 | `Updater.java` + `publish.ps1` | 默认清单地址改成 `https://raw.githubusercontent.com/chenqwe779/CurioTV2/main/update.json` |
| 顺手修错字 | `activity_main.xml` | 首页右上角「摇控器就是鼠标」→「遥控器就是鼠标」 |

实测（模拟器 `emulator-5554`，release x86_64）：

- 装完首次打开 VPN 面板：列表只有 `⚡ 本机中继`，下面是「订阅链接」「粘贴节点」，第三行文案「还没有节点，点上面的「订阅链接」或「粘贴节点」加一个」。**面板里已经没有口令行了。**
- 点「订阅链接」→ 局域网表单录入 `http://10.0.2.2:8006/sub.txt` → 面板出现 `🌐 US-01-copy` / `🌐 JP-01-copy` 两行，标签是 `🌐 VLESS · Reality · TCP · us1.oh-node.com:443`，计数「自己加了 2 个（本次 +2）」。
- 点 `US-01-copy` → 系统 VPN 授权弹窗 → `OK` → `tun0` 起来（`inet 10.111.0.2/32`），日志 `I CurioXray: accepted tcp:8.8.8.8:853 [socks -> proxy]`、`D CurioTun: flow 1.1.1.1:853 -> 203B`。
- `adb forward tcp:11808/11809` 后：`curl --socks5-hostname 127.0.0.1:11808 https://api.ipify.org` = **54.176.183.103**；`-x http://127.0.0.1:11809 https://www.youtube.com/` = **200 / 2.78s**。即自己加的节点真的出国了。
- 应用内更新面板：清单地址显示 `https://raw.githubusercontent.com/chenqwe779/CurioTV2/main/update.json`，拉到「已是最新版本（1.0）」「（清单来自 主地址）」，日志 `I CurioUpdate: manifest ok from https://raw.githubusercontent.com/chenqwe779/CurioTV2/main/update.json`。

### 1.22 版实测（release 包，versionCode 23）—— 首页换成两栏仪表盘

| 改动 | 文件 | 做了什么 |
| --- | --- | --- |
| 首页重排 | `res/layout/activity_main.xml` | 品牌行收成一行（`Curio` + 竖线 + 客厅浏览器 + 右对齐标语）；主体拆成两栏：左 1.6 权重放「常用站点」3 列网格，右 1 权重放一张 `bg_card` 设置卡片，五条设置改成 46dp 横向条状按钮 |
| 站点网格 | `MainActivity.java` `buildQuickTiles()` | `setColumnCount(3)`，宽度按 `(widthPixels - dp(112) - dp(16)) * 1.6f / 2.6f / 3` 算，格子 52dp 高 |
| 设置文案 | `updateTiles()` | 从 `"X\nY"` 改成 `"X · Y"` 单行 |
| 新背景 | `drawable/bg_home.xml`、`bg_card.xml` | 首页 `#080B10 → #121B26` 纵向渐变；卡片 `#10171F` + 1dp `#243040` 边 + 16dp 圆角 |

实测：首页一屏放下不用滚（`homeInput` y=234、`quickGrid` y=572、`tileEngine` y=464、`tileUpdate` y=838、`homeHint` y=1007）；点哔哩哔哩格正常渲染；点 `VPN · 未连接` 右侧面板正常；搜索框一次点击弹键盘、`kbEcho` 回显 `baidu.com`。

### 1.21 版实测（release 包，versionCode 22）—— 修三个看得见的毛病

| 毛病 | 现象 | 改法 |
| --- | --- | --- |
| 搜索框第一次点不弹键盘 | 首页点输入框要连点两次才出键盘 | `homeInput` / `addr` 从 `setOnClickListener` 换成 `setOnTouchListener`，在 `ACTION_UP` 里 `requestFocus()` 再 `showKeyboard()` —— 首次点击的 click 会被焦点变化吃掉，touch 不会 |
| 网页打不开却什么都不说 | 证书握手失败（`net_error -100`）时 WebView 默认「取消加载」，既不报错也不重绘，地址栏已经变成新地址、画面还停在上一页 | `WebViewClient` 补 `onReceivedSslError`：`handler.cancel()` 后走自家 `errorPage()`；`errorPage()` 的提示分支加了 `CLOSED` / `EMPTY_RESPONSE` / `SSL_ERROR` |
| 打字看不见自己打的字 | 自绘键盘顶边高 824px，把上面的搜索框整个盖住 | 键盘顶加一行 `kbEcho` 回显（青色 18sp，`ellipsize=start`），`showKeyboard` / `typeChar` / `backspace` / 清空 / 点候选词时同步刷新；顺手把 `about:blank` 挡在历史记录外 |

实测：`pm clear` 后点首页输入框**一次**就弹键盘，顶部青字逐键变成 `baidu.com`；断网输 `baidu.com` 立刻出「这个页面没打开 / 连不上…」而不是停在旧页；连上节点后 YouTube 桌面版完整加载。

### 1.19 版实测（release 包，versionCode 20）—— 内置节点对外隐藏（已废弃）

> ⚠️ 1.0 起已彻底删掉内置节点与口令机制（`Node.BLOB` / `OWNER_HASH` / `vpnOwner` 全部移除）。这一节只留作历史记录。

当时做法：26 行节点原文从 `RAW` 数组移到 `private static final String BLOB`（3572 字符 base64），`key = sha256(口令)`、`enc[i] = raw[i] ^ key[i % 32]`；包里只存 `sha256(口令)`。面板多一行 `vpnOwner`，点它走自绘键盘（`kbDone` 文案变「解锁」），长按上锁。隧道进程里 `startTunnel()` 也要 `applyOwner()`，否则 `byId("us-01")` 返回 null。

## 装不上怎么办

| 现象 | 原因 | 办法 |
| --- | --- | --- |
| 应用未安装 / `INSTALL_FAILED_NO_MATCHING_ABIS` | 架构不对 | 换 `CurioTV-universal.apk` |
| `INSTALL_FAILED_VERSION_DOWNGRADE` | 装的版本比已装的低 | 先 `adb uninstall com.curio.tv` 再装 |
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | 签名不一致（装过别人的包） | 先卸载旧包 |
| 装完打不开 / 闪退 | 电视 Android 版本低于 5.0 | minSdk 21，低于这个装不了 |
| VPN 起不来 | 没给系统 VPN 授权 | 面板里点「连接」，在系统弹窗里选 OK |

## TCL 电视装哪个

TCL / 雷鸟多数是 **32 位 ARM**（MT9652 等），装 `CurioTV-arm32.apk`；不确定就先装 `CurioTV-universal.apk`。

## 许可

个人项目，随意使用。
