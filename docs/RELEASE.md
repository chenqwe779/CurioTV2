# 发布流程（打新版 → 上线 → 让电视自己升上来）

一次完整发布就四步：改版本号、打包、上传、改清单。全程不开编辑器也行，命令都在下面。

## 1. 改版本号

`app/build.gradle`：

```groovy
defaultConfig {
    versionCode 9          // 每发一次 +1，应用只比这个数字
    versionName "1.8"      // 给人看的，随便写但要能认出来
}
```

**`versionCode` 必须严格递增。** 应用里的比较是 `清单.versionCode > 本机.versionCode`，相等就认为已是最新。

## 2. 打包

```powershell
$env:JAVA_HOME="D:\deepseek\1\_tools\jdk-21.0.2"
$env:ANDROID_HOME="D:\deepseek\1\_tools\android-sdk"
$env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
$env:GRADLE_USER_HOME="D:\deepseek\1\_tools\gradle-home"
& "D:\deepseek\1\_tools\gradle-8.10.2\bin\gradle.bat" -p "D:\deepseek\1\tvbrowser" assembleRelease --console=plain
```

SDK 里只有 `platforms/android-35` 和 `build-tools/35.0.0`，所以 `app/build.gradle` 必须是 `compileSdk 35` + `buildToolsVersion "35.0.0"`；写 34 会报 `build-tools;34.0.0 … licences have not been accepted`。

以 `BUILD SUCCESSFUL` 为准（PowerShell 报 `[exit code: 1]` 是 gradle 往 stderr 写日志的老毛病）。

产物在 `app/build/outputs/apk/release/`：

| 文件 | 给谁 |
| --- | --- |
| `app-arm64-v8a-release.apk` | 64 位 ARM 电视 |
| `app-armeabi-v7a-release.apk` | 32 位 ARM 电视（TCL / 雷鸟） |
| `app-x86_64-release.apk` | 模拟器 |
| `app-universal-release.apk` | 三个架构都在里面 |

注意文件名是 `app-armeabi-v7a-release.apk`，**不是** `app-arm32-v8a-release.apk`。

## 3. 上传 + 算哈希

```powershell
$r="D:\deepseek\1\tvbrowser\app\build\outputs\apk\release"
$map=@{arm32="app-armeabi-v7a-release.apk";arm64="app-arm64-v8a-release.apk";x86_64="app-x86_64-release.apk";universal="app-universal-release.apk"}
foreach($f in $map.Keys){
    Copy-Item -Force (Join-Path $r $map[$f]) "D:\deepseek\1\updserver\CurioTV-$f.apk"
    $p="D:\deepseek\1\updserver\CurioTV-$f.apk"
    "{0} {1} {2}" -f $f,(Get-Item $p).Length,(Get-FileHash $p -Algorithm SHA256).Hash.ToLower()
}
```

把四个 apk 传到你的静态空间，然后照 `docs/update-manifest.example.json` 改出一份 `update.json`，把 `sizeXxx` / `sha256Xxx` 换成上面打印的实数，url 换成实际地址。

**每个架构的大小/哈希必须分开给。** 只给全局 `size` / `sha256` 时，arm32 电视会拿 arm64 的哈希校验自己下的包，必然报「校验失败」。

## 4. 让电视升上来

电视上：首页设置区 →「软件更新」→ 自动检查 →「下载并安装」→ 首次要去系统里给「安装未知来源应用」开权限 → 回来点「立即安装」。

也可以从电脑直接喂一个清单地址（不重编译）：

```powershell
adb shell "am start -n com.curio.tv/.MainActivity -e updateUrl https://example.com/curio/update.json"
```

## 本地演练

`D:\deepseek\1\updserver\server.py` 是带 Range 支持的静态服务器（断点续传要用）：

```powershell
$py="C:\Users\ocean\.dsh\dsh-runtimes\dsh-primary-runtime\dependencies\python\python.exe"
& $py "D:\deepseek\1\updserver\server.py" --port 8002 --dir "D:\deepseek\1\updserver"
```

- 模拟器访问宿主机要走 `10.0.2.2`，即 `http://10.0.2.2:8002/update.json`
- 模拟器的 `primaryCpuAbi` 必须真的是 `x86_64`（装 `app-x86_64-release.apk`），否则 `nativeLibraryDir` 里没有 `libxray.so`，VPN 核心起不来
- 只有 `8000/8002` 这类端口在模拟器里通，node 版 `server.js` 跑的 8001 连不到
- 验证坏包拦截：把清单里的 `sha256X86` 换成 64 个 0，重开面板点「下载并安装」，应当立刻停在「下载失败：校验失败（sha256 不符）」

## 签名

release 目前用 debug 签名（`signingConfig signingConfigs.debug`）。同一个签名才能覆盖安装、保留数据；换签名必须先卸载，用户的书签和历史会没。正式发布前可以做一个自己的 keystore，但**第一版装到用户电视上之后就不能再换**了。

```groovy
signingConfigs {
    release {
        storeFile file("curio.jks")
        storePassword "…"
        keyAlias "curio"
        keyPassword "…"
    }
}
buildTypes { release { signingConfig signingConfigs.release } }
```
