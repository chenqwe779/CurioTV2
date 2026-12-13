# 第三方组件

本仓库以 MIT 授权发布，但构建出来的 APK 里含有下列第三方组件，它们各自的授权条款同样适用。

## Xray-core — MPL-2.0

- 项目主页：<https://github.com/XTLS/Xray-core>
- 许可证全文：<https://github.com/XTLS/Xray-core/blob/main/LICENSE>
- 在本项目里以 `app/src/main/jniLibs/<abi>/libxray.so` 的形式作为独立可执行文件分发
  （运行时作为子进程被 `XrayCore.java` 拉起），另有 `app/src/main/assets/geoip.dat`
  为其分流规则的数据文件。
- 本项目没有修改 Xray-core 的源码。`libxray.so` 的使用、复制、修改与再分发，
  按 MPL-2.0 第 3、4 条执行；再分发二进制时须同时提供其源码获取方式（即上面的项目主页）。
- 由于是独立进程而非链接进本项目的代码，MPL-2.0 的传染范围不涉及本项目其余部分。

## AndroidX AppCompat / AndroidX WebKit — Apache-2.0

- <https://developer.android.com/jetpack/androidx>
- 许可证全文：<https://www.apache.org/licenses/LICENSE-2.0>
- 通过 Gradle 依赖引入，未做修改。

## Gradle Wrapper — Apache-2.0

- `gradlew`、`gradlew.bat`、`gradle/wrapper/*` 由 Gradle 官方生成，
  许可证见 <https://github.com/gradle/gradle/blob/master/LICENSE>。
