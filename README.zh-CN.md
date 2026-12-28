<div align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/branding/logo-dark.svg">
    <source media="(prefers-color-scheme: light)" srcset="assets/branding/logo.svg">
    <img alt="PocketCPE" src="assets/branding/logo.svg" width="380">
  </picture>

  <p><strong>让闲置安卓手机成为可远程管理的智能网络终端。</strong></p>

  <p>
    <a href="README.md">English</a> · <a href="README.zh-CN.md">简体中文</a>
  </p>

  <p>
    <img alt="计划版本" src="https://img.shields.io/badge/version-v0.1.0--beta-0281FD">
    <img alt="源码许可" src="https://img.shields.io/badge/license-Apache--2.0%20(source)-blue">
    <img alt="支持平台" src="https://img.shields.io/badge/platform-Android%208.0%2B-3DDC84">
    <img alt="Root 要求" src="https://img.shields.io/badge/root-核心功能无需-lightgrey">
  </p>
</div>

<p align="center">
  <img src="docs/images/overview.png" alt="PocketCPE 产品总览" width="880">
</p>

---

## 核心功能

- **自动热点守护与开机恢复** — 持续监测并自动恢复移动热点，支持开机自启。
- **CPE 专用运行模式** — 将“长期在线网络终端”与普通手机状态解耦，退出后恢复原有设置。
- **基于 Tailscale 的远程管理** — 仅绑定 Tailnet 私有地址（`100.64.0.0/10`），不开放公网端口。
- **移动端 Web 管理后台** — Apple 风格深色界面，支持状态查看、热点/CPE 开关与显示策略控制。
- **流量统计与套餐管理** — 统计移动流量消耗、显示月度套餐进度，并在达到 80% 时提示预警。
- **家庭实时查看与音视频通话** — 独立 `:media` 进程 WebRTC 通信，支持实时查看、双向视频与纯语音通话、自适应码率及弱网恢复。
- **StandBy 桌面时钟与壁纸** — 横屏时钟、农历、自动天气（Open-Meteo）及星球/山河壁纸主题。
- **夜间软熄屏与低功耗显示** — 支持始终常亮、定时熄屏、按需唤醒及夜间自动软熄屏窗口。
- **可选实验性智能充电保护** — 默认关闭；兼容设备可启用 60%～80% 迟滞控制，具备持久化故障锁存与人工复位机制。

## 界面展示

<table>
  <tr>
    <td width="50%"><img src="docs/images/web-dashboard.png" alt="Web 管理后台（演示）"></td>
    <td width="50%"><img src="docs/images/standby-mode.png" alt="StandBy 桌面模式（演示）"></td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/images/family-call.png" alt="家庭音视频通话（演示）"></td>
    <td width="50%"><img src="docs/images/smart-charging.png" alt="智能充电保护（演示）"></td>
  </tr>
</table>

<p align="center">
  <img src="docs/images/architecture.svg" alt="PocketCPE 系统架构" width="900">
</p>

## 快速开始

请阅读完整安装与配置说明：[`docs/QUICK_START.zh-CN.md`](docs/QUICK_START.zh-CN.md)（[English](docs/QUICK_START.md)），以及源码构建文档：[`docs/BUILD.md`](docs/BUILD.md)。

## 重要说明与使用边界

- **普通功能无需 Root** — 热点守护、CPE 模式、Tailscale 远程后台、流量统计、StandBy 显示及 WebRTC 通话均无需 Root。
- **智能充电为可选实验性功能** — 需要兼容硬件与独立特权模块（[`modules/smart-charging/`](modules/smart-charging/README.md)）；**默认关闭**，且**不等同于物理旁路供电**。
- **主要实机验证设备** — 当前主要在 **Redmi 9A**（`M2006C3LC` / `dandelion`，LineageOS 20 / Android 13）上完成验证，其他安卓机型尚未完成全面兼容性测试。
- **Magisk 长期部署** — 永久部署及多天无人值守稳定性尚未完成实机验收。
- **网络安全边界** — 远程管理仅面向可信 Tailnet 成员，不应直接暴露到公网；`v0.1.0-beta` 不提供独立应用层登录页，请使用 Tailscale ACL / Grants 限制访问范围。详见 [`docs/SECURITY.md`](docs/SECURITY.md)。
- **音视频隐私同意** — 使用家庭实时查看或通话功能前，必须取得设备所在环境使用者的明确同意。

## 文档索引

- [快速开始 (中文)](docs/QUICK_START.zh-CN.md) · [Quick Start (EN)](docs/QUICK_START.md)
- [从源码构建](docs/BUILD.md)
- [系统架构](docs/ARCHITECTURE.md)
- [兼容性与限制](docs/COMPATIBILITY.md)
- [安全说明](docs/SECURITY.md)
- [品牌规范](assets/branding/BRAND.md)
- [参与贡献](CONTRIBUTING.md)
- [第三方声明](THIRD_PARTY_NOTICES.md)

## 许可证

源代码拟采用 **Apache-2.0** 许可证（见 [`LICENSE.PROPOSED`](LICENSE.PROPOSED)，待正式发布前最终确认）。内置字体、Wikimedia Commons 山河壁纸、AI 生成星球壁纸及第三方依赖遵循各自的许可与条款，详见 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md) 与 [`docs/LICENSE_AUDIT.md`](docs/LICENSE_AUDIT.md)。
