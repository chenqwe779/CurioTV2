# 用 GitHub 做免费更新服务器

不需要服务器、域名、证书，一分钱不花。整个方案只用两个 GitHub 直链：

| 用途 | 地址形式 |
|---|---|
| 放清单 `update.json` | `https://raw.githubusercontent.com/<用户名>/<仓库>/main/update.json` |
| 放安装包 | `https://github.com/<用户名>/<仓库>/releases/download/<tag>/CurioTV-arm32.apk` |

「清单」就是一个小 JSON，告诉 App 最新版本号是多少、四个架构的包各在哪、多大、sha256 是多少。App 每 2 秒静默查一次（只在启动时一次），有新版才在首页「软件更新」格子亮起来。

---

## 一、建仓库

1. 注册 GitHub（已有就跳过），新建仓库，名字随意，比如 `curio-release`。
2. 可见性选 **Public**（私有仓库的 raw 直链需要 token，App 里没做 token，别选私有）。
3. 勾上 `Add a README file`，创建。

仓库里只需要一个文件：根目录的 `update.json`。

---

## 二、生成清单

工程里已经有脚本，它会自己读 APK 目录、算大小和哈希、拼好完整 JSON：

```powershell
$py="C:\Users\ocean\.dsh\dsh-runtimes\dsh-primary-runtime\dependencies\python\python.exe"

& $py "D:\deepseek\1\tools_mkmanifest.py" `
    --repo chenqwe779/CurioTV `
    --tag v1.9 `
    --version-code 10 `
    --version-name 1.9 `
    --notes "1.9 更新：`n1. 加了可编辑清单地址`n2. 加了从 U 盘本地装`n3. 下载断点续传" `
    --out "D:\deepseek\1\tvbrowser\dist6\update.json"
```

跑完 `D:\deepseek\1\tvbrowser\dist6\` 里就是可以直接上传的一整套：

```
dist6/
├── update.json          ← 传到仓库根目录（不是 Release）
├── CurioTV-arm32.apk    ← 传到 Release 当附件
├── CurioTV-arm64.apk
├── CurioTV-x86_64.apk
└── CurioTV-universal.apk
```

`--tag` 必须和第三步建 Release 时填的 tag 一字不差，否则下载地址 404。

---

## 三、发 Release（传安装包）

网页操作：

1. 进仓库 → 右侧 **Releases** → **Create a new release**。
2. **Choose a tag** 填 `v1.9` → 点 `Create new tag: v1.9 on publish`。
3. Release title 填 `1.9`。
4. **Attach binaries**：把 `dist6` 里四个 apk 全部拖进去。文件名必须原样，别改。
5. Publish release。

发布后这四个地址立刻可用（把用户名换成你的）：

```
https://github.com/chenqwe779/CurioTV/releases/download/v1.10/CurioTV-arm32.apk
```

命令行操作（有 gh 的话更快）：

```powershell
gh release create v1.14 D:\deepseek\1\tvbrowser\dist6\*.apk --title "1.13" --notes "1.13"
```

---

## 四、把 update.json 传上去

网页：仓库首页 → `Add file` → `Upload files` → 拖入 `update.json` → `Commit changes`。

或者命令行：

```powershell
cd D:\deepseek\1\tvbrowser\dist6
git init
git add update.json
git commit -m "manifest 1.9"
git branch -M main
git remote add origin https://github.com/chenqwe779/CurioTV.git
git push -u origin main
```

传完验证一下（浏览器能直接打出 JSON 就对了）：

```
https://raw.githubusercontent.com/chenqwe779/CurioTV/main/update.json
```

---

## 五、让 App 用上你的地址

**现在默认地址已经指向 `chenqwe779/CurioTV`**（`Updater.java` 第 58 行的 `DEFAULT_URL`），开箱即用，不用手动填。将来换仓库才需要改。

要改的话有两条路：

**办法一（不用重编译）**：电视上打开 App → 首页「软件更新」→ 面板里那行「清单地址」→ 点一下弹出键盘 → 打字输入你自己的 raw 地址 → 「完成并前往」。清空则恢复默认。

地址存在 `SharedPreferences("curio")` 的 `updateUrl` 里，重启 App 还在。

**办法二（打包时写死）**：改 `app/src/main/java/com/curio/tv/Updater.java` 第 58 行的

```java
public static final String DEFAULT_URL =
        "https://raw.githubusercontent.com/chenqwe779/CurioTV/main/update.json";
```

换成你的地址，重新编译。这样电视用户开箱即用，不用手动填。

改完记得 `assembleRelease` 重新出包并把新包也传上去。

---

## 五半、一条命令发布（推荐）

仓库建好之后，剩下的（建 Release、传四个 apk、推 update.json）用 `D:\deepseek\1\publish.ps1` 一把做完：

```powershell
# 交互式，会让你粘 token
powershell -ExecutionPolicy Bypass -File D:\deepseek\1\publish.ps1

# 或者
powershell -ExecutionPolicy Bypass -File D:\deepseek\1\publish.ps1 -Token ghp_xxxx -Tag v1.10
```

token 从 `Settings → Developer settings → Personal access tokens` 生成，Classic 勾 `repo` 就够；Fine-grained 需要 `Contents: Read and write`。

脚本会：认 token → 仓库不存在就建公开仓库 → 建/复用 tag 的 Release → 逐个上传四个 apk（重名先删，避免 422）→ 把 `dist6\update.json` 推到 `main` 根目录 → 打印清单地址。

**注意代理**：本机若开着 Clash（`127.0.0.1:7897`），脚本默认走它。`github.com` 直连在这台机器上是 20 秒超时，必须走代理。端口不是 7897 就加 `-Proxy http://127.0.0.1:端口`；直连顺畅就 `-Proxy ""`。

---

## 六、发下一版

每次只有四步：

1. `app/build.gradle` 里 `versionCode` +1、`versionName` 改号。
2. `assembleRelease` 出四个包，拷进 `dist6`（或新建 dist 目录）。
3. 跑 `tools_mkmanifest.py` 生成新 `update.json`（`--tag` 换成新 tag，`--repo chenqwe779/CurioTV`）。
4. 跑 `publish.ps1 -Tag v新号`，一步传完 apk 和清单。

旧 Release 别删——已经装在别人电视上的老版本会按自己的清单来查，删了旧包会 404。

---

## 七、国内网络的现实问题

`raw.githubusercontent.com` 和 `github.com` 在国内被干扰得很厉害，电视上大概率连不上。三条对策，从易到难：

**1. 先用 jsDelivr 挂清单**

jsDelivr 是 GitHub 的免费 CDN，国内能通，也不用改 App 代码——照样是静态 JSON。

```
https://cdn.jsdelivr.net/gh/chenqwe779/CurioTV@main/update.json
```

`tools_mkmanifest.py` 加 `--cdn jsdelivr` 可以让 apk 也走 jsDelivr，但**jsDelivr 对大文件有限制**（单文件 20MB 左右），三个分架构包（15.7MB / 16.1MB）勉强，通用包 40MB 会被拒。所以推荐：清单走 jsDelivr，apk 留在 GitHub。

**2. 同时挂 Gitee 做镜像**

Gitee 的 raw 直链国内很稳：`https://gitee.com/用户名/仓库/raw/master/update.json`。把同一份 JSON 两边都放，App 里填 Gitee 那个地址就行。

**3. 干脆不用网：U 盘 / 局域网**

面板里的「从 U 盘 / 本地装」就是为这个准备的——选一个 apk 直接从本地装，完全不碰网络。局域网也行：电脑上跑 `python -m http.server 8000`，清单地址填 `http://192.168.1.x:8000/update.json`。

---

## 八、常见问题

**面板说「检查失败：HTTP 404」**
清单地址打错了，或者 tag 写错了。浏览器先把 raw 地址打开确认能出 JSON。

**检查成功但点下载报「清单里没有这个架构的下载地址」**
`update.json` 里 `arm32` / `arm64` / `x86` 缺了对应项。用脚本生成就不会有这问题。

**下载到一半报 sha256 不符**
传上去的 apk 和清单里的哈希不是同一个文件——最常见是改了 apk 名字但清单没重生成。删掉旧文件重新跑一遍脚本。

**装的时候弹「Do you want to update this app?」点 Update 报版本降级**
清单里的 `versionCode` 比已装的小。App 自动更新走 `ACTION_VIEW`，系统会拦降级，这是对的——把清单里的 versionCode 改对。

**电视上根本没有「软件更新」格子**
首页往下滚一屏，「设置」那一排共有五个格子，第 5 个就是。

**老电视（Android 7 以下）能不能用**
minSdk 21，Android 5.0 起。但 Android 7 以下没有「安装未知来源应用」的分应用授权，系统直接允许装，反而省一步。

## 七、gh-proxy 的拼接规则（踩过坑）

镜像地址 = `https://gh-proxy.com/` + **完整原始 URL**，也就是`https://gh-proxy.com/https://github.com/用户/仓库/releases/download/v1.10/x.apk`。

剥掉 `https://github.com/` 前缀再拼（`https://gh-proxy.com/用户/仓库/...`）会 404 —— 1.10 就是这么错的，1.11 修好了。

