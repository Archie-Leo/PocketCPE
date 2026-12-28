# PocketCPE v0.1.0-beta (Draft — Not Yet Published)

> **Status**: Private pre-release candidate (`io.github.archieleo.pocketcpe`). Do **not** publish until formal release signing and final owner sign-off.

## English

**Turn your spare Android phone into a smart, remotely managed CPE.**

### Highlights
- Automatic Wi-Fi hotspot guard & boot recovery
- Dedicated CPE mode (restores prior display settings on exit)
- Tailscale-only remote HTTPS/HTTP Web dashboard (port `8787`, no public ports)
- Cellular traffic usage, monthly plan progress & 80% warning
- Isolated WebRTC `:media` process (live view, two-way video call, voice-only)
- StandBy desktop display (planet & landscape themes, lunar calendar, Open-Meteo weather)
- Night soft-sleep & low-power display policies
- Optional **Experimental** smart charging protection (default **OFF**, 60%–80% hysteresis, persistent fault lockout & manual reset)

### Important Notices & Known Limitations
- Core features require **no Root**.
- Primary validated device: **Redmi 9A** (`M2006C3LC` / `dandelion`, LineageOS 20 / Android 13). Other devices are not yet fully verified.
- Smart charging is **experimental** and **disabled by default**. It is **not** physical bypass charging.
  - Completed on Redmi 9A: active pause & short wall-charger load test.
  - Not yet verified on hardware: real 60% resume threshold, permanent Magisk deployment, P8.3.1 fault lockout acceptance, and long-term unattended stability.
- No separate Web login page is included in `v0.1.0-beta`; restrict access with Tailscale ACLs/Grants and never expose port `8787` to the public internet.
- Home intercom features require explicit consent from device users.

### Artifacts (Pending Formal Release Signing)
- `PocketCPE-v0.1.0-beta.apk` (sign with external release keystore via `scripts/release-build.ps1`)
- `pocketcpe-charge-helper-magisk-experimental.zip` (optional, experimental)
- `SHA256SUMS.txt`

---

## 简体中文

**让闲置安卓手机成为可远程管理的智能网络终端。**

### 主要特性
- 自动热点守护与开机恢复
- CPE 专用运行模式（退出后恢复原显示策略）
- 仅限 Tailnet 的远程 Web 管理后台（端口 `8787`，不开放公网）
- 移动流量统计、套餐进度与 80% 预警
- 独立 `:media` 进程 WebRTC 音视频通信（实时查看、双向视频、纯语音）
- StandBy 桌面显示（星球/山河主题、农历、Open-Meteo 自动天气）
- 夜间自动软熄屏与低功耗显示策略
- 可选**实验性**智能充电保护（**默认关闭**，60%～80% 迟滞、持久化故障锁存与人工复位）

### 重要提示与已知限制
- 核心功能**无需 Root**。
- 当前主要验证设备：**Redmi 9A**（`M2006C3LC` / `dandelion`，LineageOS 20 / Android 13）；其他机型尚未完成全面兼容性验证。
- 智能充电为**实验性功能且默认关闭**，且**不等同于物理旁路供电**。
  - Redmi 9A 已完成：主动停充与墙充短时带载验证。
  - 尚未完成实机验证：60% 真实恢复、Magisk 永久部署、P8.3.1 新版故障锁存专项验收及长期无人值守运行。
- `v0.1.0-beta` 不包含独立 Web 登录页；请使用 Tailscale ACL / Grants 限制访问，禁止直接暴露公网。
- 家庭音视频功能必须取得设备使用者明确同意。
