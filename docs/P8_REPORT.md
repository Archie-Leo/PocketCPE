# PocketCPE P8.1～P8.3 工程整理交付报告

> 生成日期：2026-12-28 | 候选工程：`D:\PocketCPE` | 规划首发版本：`v0.1.0-beta`

## 1. 开源候选工程目录

- 独立候选目录：`D:\PocketCPE`
- 原项目保留不动：`D:\Redmi9A-CPE`（分支 `feature/p7.3-validation`，HEAD `1bb804f`，未修改、未重写历史）
- 独立资产备份：`D:\Redmi9A-CPE-backup-p8-20261228`（含完整 `Redmi9A-CPE-all.bundle`（17 refs）、全部 release APK/Magisk 产物、未追踪 `P7/verify/p73/*.json` 及 `BACKUP-SHA256.txt`）

## 2. 最终目录树及模块说明

```text
PocketCPE/
├── app/
│   ├── AndroidManifest.xml       # PocketCPE 主清单（allowBackup=false，三进程隔离）
│   ├── src/core/                 # 核心守护、CPE 模式、StandBy 壁纸、HTTPS 管理服务、充电状态机
│   ├── src/media/                # 独立 :media 进程（WebRTC、自适应画质、Tailnet 检测）
│   └── assets/wallpapers/        # 24 张 WebP 壁纸（星球+山河）、OFL 字体与许可文本、CREDITS.md
├── web/                          # 移动端 Web 管理后台前端（HTML/CSS/JS、PWA 清单、图标）
├── modules/smart-charging/       # 可选独立特权充电模块（实验性、默认关闭、dandelion 适配）
├── assets/                       # 公开品牌资源占位目录
├── tests/                        # 核心/媒体/壁纸/Web显示/智能充电 离线单元测试
├── scripts/                      # 跨平台构建、Helper 构建、测试、秘密扫描、APK 审计及配置模板
├── docs/                         # 架构、安全审计、许可证审计、兼容性及本交付报告
├── .github/workflows/ci.yml      # GitHub Actions CI（秘密扫描 + 离线单元测试）
├── .gitleaks.toml
├── .gitignore
├── README.md
├── CHANGELOG.md
├── LICENSE.PROPOSED              # 拟采用 Apache-2.0（待用户最终确认）
└── THIRD_PARTY_NOTICES.md
```

## 3. 原工程与开源工程差异说明

- 不复制 `.git`、历史分支、标签与远程仓库配置，改为全新独立本地 Git 仓库。
- 由 `P0`～`P7` 阶段性研发目录重组为按功能划分的长期维护结构。
- 移除个人签名密钥/证书、本地 SDK/`platform-tools`、`node_modules`、研发调试报告/截图、参考图、历史 APK 归档及个人版新年主题。
- 将硬编码的 `Redmi 9A`、个人 DuckDNS 域名及绝对路径替换为运行时 API 或占位符。
- 新增 `scripts/build.ps1`、`scripts/build.sh`、`scripts/run-tests.ps1`、`scripts/scan-secrets.py`、`scripts/audit-apk.py` 及 GitHub CI 配置。

## 4. 保留、删除及迁移文件统计

- **白名单迁移文件数**：124 个源码、资源、测试、配置模板与脚本文件（清单记录于审计日志）。
- **明确排除项**：
  - `app/assets/wallpapers/backgrounds/newyear/NY01.webp`（版权原因，仅保留个人版）
  - `.git/`、`sdk/`、`platform-tools/`、`P6/tools/node_modules/`
  - `local.p12`、`pass.local`、历史 `*.apk` / `*.idsig` / `*.jar` / `*.aar`
  - `P2/`、`P3/shots/`、`P5/screenshots/`、`P5/verify/`、`P6/screenshots/`、`P6/verify/`、`P7/verify/`、`research/`、`assets/Apricot Clock, Mint Hotspot StandBy.png`

## 5. 设备通用化改造说明

详见 [`docs/COMPATIBILITY.md`](COMPATIBILITY.md)。核心变更：`Panel.java` 动态读取 `Build.MODEL`、`PUBLIC_HOSTNAME` 默认置空、`AndroidManifest.xml` 标签改为 `PocketCPE`、Web 文案及脚本域名占位化、构建脚本改用 `ANDROID_SDK_ROOT` / 参数与临时开发签名。

## 6. 安全与隐私审计报告

详见 [`docs/SECURITY_AUDIT.md`](SECURITY_AUDIT.md)。自动化扫描 `0` 发现；APK 内容审计 `PASS`。发现 **BLK-01**（紧急安全恢复后自动重接管）与 **BLK-02**（Web 管理层依赖 Tailnet ACL 无独立登录态）。

## 7. 第三方许可证审计报告

详见 [`docs/LICENSE_AUDIT.md`](LICENSE_AUDIT.md)。WebRTC（BSD-3-Clause）、字体（SIL OFL 1.1）、山河壁纸（CC0/PD/CC BY/CC BY-SA）已核查；**零 ACC GPL 代码**；新年主题已排除；星球壁纸 `P01`～`P12` 标注为 **BLK-03** 待核查。

## 8. 第三方依赖及版权声明清单

详见 [`THIRD_PARTY_NOTICES.md`](../THIRD_PARTY_NOTICES.md)。

## 9. 独立构建及测试结果

- **APK 独立构建**：`PASS`（`scripts/build.ps1` 编译全部 50 个 Java 源文件，d8/aapt/zipalign/apksigner 全部成功）
- **智能充电 Helper 独立构建**：`PASS`（`pocketcpe-charge-helper.jar`、`pocketcpe-charge-helper-magisk-experimental.zip`）
- **离线单元测试**：`PASS`（`ModeTest`、`UiTest`、`PowerTest`、`CorePolicyTest`、`MediaPolicyTest`、`WallpaperModelTest`、`P51PolicyTest`、`P6PolicyTest 50/50`、`ChargeControlTest 94/94`）
- **秘密扫描**：`PASS: 0 secret/privacy findings.`
- **APK 内容审计**：`PASS: APK content audit clean.`

## 10. 候选 APK 及 SHA256

- 文件：`build/releases/PocketCPE-v0.1.0-beta-dev.apk`（开发签名，已通过 `.gitignore` 排除不入库）
- 大小：`12,587,520` 字节（54 条目，24 张壁纸，8 个 Web 资源，`arm64-v8a` WebRTC 库）
- SHA256：`3954792b1e855486c1f74bf646b2bba9a1169cd4582a238c8a00a40ea55d9cca`

## 11. 尚未解决的兼容性问题

- 包名仍为 `local.redmi.cpe`（未在功能冻结阶段重命名）。
- WebRTC 仅打包 `arm64-v8a` 原生库。
- 智能充电模块仅适配 `dandelion` / `SGM41513` / 内核 `4.19.127`。
- Magisk 永久部署与多机型/长期运行实机验证未完成。

## 12. 正式开源前的阻塞项清单

| ID | 级别 | 问题描述 | 建议处理方式 |
| --- | --- | --- | --- |
| **BLK-01** | 高 | `ChargeController` 在紧急安全恢复（≥50°C 或异常）后下一次周期自动清除故障并重新发起 `PAUSE` | 增加需人工确认/复位的锁存机制并补测；修复前严禁默认启用 |
| **BLK-02** | 中 | Web 后台安全依赖 Tailnet ACL + `Host`/`Origin`/`X-CPE-Action: 1`，无独立登录认证 | 文档强化 ACL 提示，后续版本评估增加配对口令/Token |
| **BLK-03** | 高 | 星球主题壁纸 `P01`～`P12` 缺少上游来源与许可证记录 | 补齐 Wikimedia/NASA/CC 合法来源或替换为已确认授权/原创素材 |
| **BLK-04** | 中 | 最终开源许可证（Apache-2.0 与 CC BY-SA 资源边界）及包名 `local.redmi.cpe` 尚待用户拍板 | 由用户在 P8.4 确认 |

## 13. P8.4～P8.6 后续工作建议

- **P8.4 阻塞项清零与拍板**：确认最终许可证（代码 Apache-2.0 + 素材分项声明）、决定是否重命名 `applicationId`、处理 `P01`～`P12` 素材来源、修复 `BLK-01` 锁存机制。
- **P8.5 开源文档与社区配置**：完善中英文 `README.md`、安装部署指南、安全策略 `SECURITY.md`、贡献指南 `CONTRIBUTING.md` 及 Issue/PR 模板。
- **P8.6 正式发布**：创建 GitHub 公开仓库、跑通 CI（含 Gitleaks）、使用正式签名密钥构建发布 APK、校验 `SHA256SUMS.txt` 并发布 `v0.1.0-beta` Release。
