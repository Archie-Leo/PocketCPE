# PocketCPE

> 规划首发版本：`v0.1.0-beta`（**P8.1～P8.3 开源候选工程**，尚未正式发布）

将闲置安卓手机改造成集 **移动网络共享、远程管理、智能桌面显示、家庭音视频通信及可选电池保护** 于一体的家庭网络终端。

## 项目状态与许可说明

- **当前阶段**：开源前工程整理与安全/版权审计候选版（`D:\PocketCPE`）。
- **拟采用许可证**：Apache-2.0（待许可证兼容性确认并由项目所有者最终决定，见 [`LICENSE.PROPOSED`](LICENSE.PROPOSED) 与 [`docs/LICENSE_AUDIT.md`](docs/LICENSE_AUDIT.md)）。
- **第三方声明**：见 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)。

## 功能概览

- **热点守护与 CPE 专用模式**：事件驱动守护、异常关闭恢复、双进程隔离（UI 与 `:core`）。
- **流量统计、套餐管理与预警**：基于 `UsageStatsManager` 的移动流量统计、套餐进度与 80% 预警。
- **Tailscale 远程管理与 HTTPS Web 后台**：仅绑定 Tailnet `100.64.0.0/10` 地址、默认不开放公网端口、移动端友好管理界面。
- **家庭音视频通信**（`:media` 独立进程）：WebRTC 实时查看、双向视频通话、纯语音通话、自适应画质与弱网重连。
- **StandBy 壁纸模式**：星球/山河双主题（24 张壁纸）、五种排版、30 分钟 Shuffle Bag 轮播、自动天气（Open-Meteo）与农历。
- **显示与亮度管理**：默认/始终常亮/定时熄屏/按需唤醒、夜间自动软熄屏与亮度滑块。
- **智能充电保护（实验性、默认关闭）**：独立可选模块 [`modules/smart-charging/`](modules/smart-charging/README.md)，无 Root 可安全降级运行其他功能。

## 目录结构

```text
PocketCPE/
├── app/                 # Android 应用（core/ 核心与界面 + media/ WebRTC 媒体服务 + assets/）
├── web/                 # 移动端 Web 管理后台前端（HTML/CSS/JS/PWA manifest）
├── modules/
│   └── smart-charging/  # 独立可选的特权充电模块（实验性，默认关闭）
├── assets/              # 公开品牌资源占位目录
├── tests/               # 纯 Java / JS 离线单元测试
├── scripts/             # 构建、测试、敏感信息扫描、APK 审计及配置模板脚本
├── docs/                # 架构、安全审计、许可证审计、兼容性及 P8 交付报告
├── .github/workflows/   # CI（秘密扫描 + 离线单元测试）
├── .gitleaks.toml
├── .gitignore
├── README.md
├── CHANGELOG.md
├── LICENSE.PROPOSED
└── THIRD_PARTY_NOTICES.md
```

## 快速构建

依赖环境：
- **JDK 17+**（推荐 JDK 21，编译目标 `--release 8`）
- **Android SDK**：`platforms/android-33`（或 34/35）与 `build-tools/34.x+`
- 设置环境变量 `ANDROID_SDK_ROOT`（或 `ANDROID_HOME`）

### Windows (PowerShell)

```powershell
# 开发签名构建（自动在 build/ 下生成临时 debug keystore）
powershell -ExecutionPolicy Bypass -File scripts/build.ps1

# 正式发布签名构建（密钥须由用户自行保管，不入库）
powershell -ExecutionPolicy Bypass -File scripts/build.ps1 -Keystore <path/to/release.p12> -KeystorePassFile <path/to/pass.txt>
```

### Linux / macOS

```bash
export ANDROID_SDK_ROOT=/path/to/android-sdk
bash scripts/build.sh
```

### 离线单元测试

```powershell
powershell -ExecutionPolicy Bypass -File scripts/run-tests.ps1
```

## 安全与隐私原则

- 不内置私人证书、私钥、签名密钥、Auth Key、Token 或个人域名。
- Web 管理服务仅绑定 Tailnet 地址，POST 接口强制校验同源 `Origin` 与 `X-CPE-Action: 1`。
- 详情及已知发布阻塞项请阅读 [`docs/SECURITY_AUDIT.md`](docs/SECURITY_AUDIT.md)。
