# ZigEditor — 安卓端 Zig 编辑器

[English](README.en.md) | **中文**

在 arm64 手机上完成「写 Zig → 编译 → 打包 APK → 签名 → 安装」。

## 项目类型

新建项目时四选一，记录在项目根 `config.json` 的 `kind` 字段：

| 类型 | kind | 说明 |
| --- | --- | --- |
| 应用 | `view` | 原生 Android View 承载界面，Zig 只输出绘制指令；不链接 SDL，启动快、体积小 |
| 游戏 | `game` | SDL3 + SDL_ttf 轻量游戏框架，提供清屏、矩形、文字、触摸与每帧 `dt` |
| 纯终端 | `console` | 只依赖 Zig 标准库，适合命令行工具与语法练习 |
| 原生 zig | `native` | 只建空目录，用 `zig init` 自行组织工程 |

应用与游戏都从 `app.zig` 写起，坐标单位为 dp，入口与框架在 `core/` 下；
编辑器侧滑栏「文档」的 API 页按项目类型展示对应接口。

## 模块

- `android-editor/`：代码编辑器、终端、包管理、项目与构建入口。
- `android-toolchain/`：proot、软件包、APK 重打包、签名与安装。
- `android-view/`：应用模板 APK（原生 View 壳，无 SDL / EGL）。
- `android/`：游戏模板 APK（SDLActivity + SDL3）。
- `src/` + `build.zig`：早期 microui 示例，保留作参考，新建项目已不再使用。

## 构建

```bash
cd android-editor
./gradlew assembleDebug        # → app/build/outputs/apk/debug/app-debug.apk
```

修改模板 APK 后重新生成内置资源：

```bash
powershell -ExecutionPolicy Bypass -File android-view/make_template.ps1
powershell -ExecutionPolicy Bypass -File android-toolchain/scripts/prepare_assets.ps1
```

主机需 JDK 17+、Android SDK 35 / NDK；游戏模板另需 SDL3 3.4.10 / SDL3_ttf 3.2.2
安卓构建产物（路径见 [build.zig](build.zig)）。端上依赖可在「包管理」安装、
本地导入或导入自定义包。

## 手机使用

1. 在「包管理」安装 Ubuntu 运行时与 Zig 工具链（也可本地导入官方工具链包）。
2. 新建项目，选择应用 / 游戏 / 纯终端 / 原生 zig。
3. 编辑页点 ▶ 编译：编译 `libmicrozig.so` → 替换模板 → 16KB 对齐 → apksig v2+v3 签名 → 安装。
4. 长按项目可配置独立签名，签名文件统一放在 `Download/keystore`。

验证与镜像见 [POC-REPORT.md](android-toolchain/POC-REPORT.md)。

## 支持作者

觉得项目有用，欢迎微信捐助：

![lovezig](docs/lovezig.png)

作者：鲲宝 · [Bilibili](https://search.bilibili.com/all?keyword=%E6%88%91%E4%B8%8D%E6%98%AF%E9%B2%B8%E5%AE%9D)

## 许可证

[MIT](LICENSE)。`src/` 中的 microui 部分基于 [rxi/microui](https://github.com/rxi/microui)。
第三方：SDL3/SDL3_ttf（zlib）、sora-editor（LGPL-2.1）、vscode-zig 语法（MIT）。
游戏模板内嵌的中易黑体已子集化，**公开分发前建议换成 OFL 字体**（如 Noto Sans SC）。
