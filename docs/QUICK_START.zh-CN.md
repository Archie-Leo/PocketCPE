# 快速开始指南

本指南介绍如何在 **无需 Root** 的前提下安装和配置 **PocketCPE**。

## 准备工作

- 一台安卓手机（Android 8.0 / API 26 及以上，`arm64-v8a`），插入可上网的 SIM 卡。
- 在该手机以及用于远程管理的手机/电脑上安装并登录 [Tailscale](https://tailscale.com/)。

## 1. 安装 APK

下载或自行构建 APK（见 [`BUILD.md`](BUILD.md)）后安装：

```bash
adb install -r PocketCPE-v0.1.0-beta.apk
```

安装完成后从桌面打开一次 **PocketCPE** 以初始化后台服务。

## 2. 授予必要权限

- **修改系统设置**（`WRITE_SETTINGS`）：用于 CPE 模式下的亮度与显示策略管理。
- **使用情况访问权限**（`GET_USAGE_STATS`）：用于移动流量统计与套餐进度：
  ```bash
  adb shell appops set io.github.archieleo.pocketcpe GET_USAGE_STATS allow
  ```
- **可选权限**：
  - **粗略位置权限**：仅在需要 StandBy 自动天气定位时授予（也支持手动搜索城市）。
  - **摄像头与麦克风权限**：仅在取得使用者同意并使用家庭音视频功能时授予。

## 3. 配置热点与 Tailscale

1. 在安卓系统设置中配置你的热点名称（SSID）与密码，并先手动开启一次热点。
2. 启动 **Tailscale**，确认设备已分配 `100.64.0.0/10` 网段的 Tailnet 地址。
3. 建议在 Tailscale 控制台通过 **ACLs / Grants** 限制仅允许可信设备访问 `8787` 端口。

## 4. 访问远程 Web 管理后台

在同属一个 Tailnet 的其他设备上打开浏览器访问：

- HTTP（默认无自定义证书）：`http://<设备Tailnet-IP>:8787/`
- HTTPS（推荐，自行配置 TLS 证书，模板见 `scripts/tools/`）：`https://<你的域名>:8787/`

> **安全提示**：切勿将 `8787` 端口映射到公网。

## 5. 开启 CPE 模式

在手机端界面或 Web 管理后台打开 **CPE 模式**。退出 CPE 模式后，应用会自动恢复之前的显示与控制设置。

## 可选：智能充电保护（实验性）

智能充电保护 **不属于** 普通用户的默认安装流程，且 **默认关闭**。它需要兼容硬件（当前仅 `dandelion` / `SGM41513`）及独立特权模块，详情见 [`modules/smart-charging/README.md`](../modules/smart-charging/README.md)。

## 回滚与卸载

- 卸载前建议先关闭 **CPE 模式**，以便恢复原显示策略。
- 之后可在系统设置中正常卸载，或执行 `adb uninstall io.github.archieleo.pocketcpe`。
