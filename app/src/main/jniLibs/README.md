# libxray.so

这三个二进制不是本仓库的源码，是从官方 Xray-core 打出来的 Android 可执行文件，原样放进
`app/src/main/jniLibs/<abi>/libxray.so`（jniLibs 方式打包，安装时由系统解到
`nativeLibraryDir` 并带上可执行权限位，运行时直接 exec）。

| 文件 | 架构 | 大小 |
| --- | --- | --- |
| `arm64-v8a/libxray.so` | 64 位 ARM（绝大多数电视盒子 / 电视） | 33,593,272 B |
| `armeabi-v7a/libxray.so` | 32 位 ARM（TCL、雷鸟等老机型） | 34,537,596 B |
| `x86_64/libxray.so` | 模拟器 / x86 设备 | 36,211,032 B |

## 它们从哪来

Xray-core（<https://github.com/XTLS/Xray-core>）以 MPL-2.0 授权发布。安卓上不能直接跑官方
release 里的 Linux 二进制，需要按 Android 目标架构自己交叉编译，再把产物改名成
`libxray.so` 塞进 jniLibs：

```bash
git clone https://github.com/XTLS/Xray-core.git
cd Xray-core
# GOOS=android，GOARCH 按目标架构选 arm64 / arm / amd64，关掉 CGO
GOOS=android GOARCH=arm64 CGO_ENABLED=0 go build -trimpath -o build/libxray.so ./main
```

仓库里这三个文件就是这么打出来的，没有改动上游源码。

## 为什么不提交进 git 历史

单文件 33–36 MB，三个加起来约 100 MB，会把克隆体积撑到几百兆。所以本仓库只放源码，
二进制请在本地按上面的步骤编出来放进 `app/src/main/jniLibs/<abi>/`，文件名保持
`libxray.so`。

想立刻能跑的话，从 Releases 下对应的 APK 解包，`lib/<abi>/libxray.so` 就是同一个文件，
复制过来即可。

## geoip.dat

`app/src/main/assets/geoip.dat` 是 Xray-core 的 `geoip.dat` 资源文件（同样来自官方仓库），
供 `geoip:cn` / `geoip:private` 分流规则使用，约 2.9 MB，已随源码一起提交。

## 许可证

libxray.so 的来源是 Xray-core，遵循 MPL-2.0。再分发时请保留其许可证声明，详见
<https://github.com/XTLS/Xray-core/blob/main/LICENSE>。
