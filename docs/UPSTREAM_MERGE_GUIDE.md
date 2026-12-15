# Homedroid 上游智能合并与自定义补丁维护指南

本文档用于指导**人工开发者**或 **AI 编程助手**，在后续拉取上游 [`sudiptacmd/homedroid`](https://github.com/sudiptacmd/homedroid) 新版本时，**智能合并上游更新、精准解决冲突，并持续保留本 Fork 的全部安全加固、Bug 修复与性能优化**。

---

## 1. 分支与仓库拓扑约定

| 名称 | 指向 | 角色与规则 |
| :--- | :--- | :--- |
| `upstream` | `https://github.com/sudiptacmd/homedroid.git` | 上游官方仓库（只读拉取） |
| `origin` | `https://github.com/sjnhnp/homedroid.git` | 个人 Fork 仓库（推送与触发 Actions 构建） |
| `main` | 仅本地跟踪 `upstream/main` | **保持纯净上游镜像**，仅在本地执行 `git merge --ff-only upstream/main`（**不要推送到 `origin/main`**，避免触发上游 `main` 的自动构建与 Artifacts） |
| `custom/audit-fixes` | 本 Fork 默认与长期维护分支 | 承载所有自定义安全修复、稳定性补丁、性能优化与手动 Release 构建；每次同步上游时将本地 `main` 合并到此分支后仅推送 `origin custom/audit-fixes` |

### 首次初始化 `upstream` Remote（仅需执行一次）

```bash
git remote add upstream https://github.com/sudiptacmd/homedroid.git
git fetch upstream
```

---

## 2. 自定义改动清单（Patch Registry）与冲突决策规则

合并上游时，对每个冲突文件按以下三类规则决策：
- **KEEP（保留自定义）**：上游未修复该问题，保留本 Fork 防护逻辑，同时吸收上游同文件的其他功能改动。
- **ADAPT（跟随上游版本联动更新）**：上游升级了基础版本（如 Alpine、Caddy、Cloudflared、Tailscale），**必须采用上游新版本号，并同步刷新本 Fork 固定的 SHA-256 / Commit SHA**，不可盲目回退版本号。
- **DROP-IF-EQUIVALENT（上游已等价修复则采用上游）**：若上游用更官方的方式彻底修复了同类问题且通过 `AuditFixesTest.kt` 验证，则优先采用上游实现，减小长期维护分叉。

### 2.1 供应链、归档、OCI 与自更新

| 文件 | 补丁编号 | 核心防线（Invariant） | 合并策略 |
| :--- | :--- | :--- | :--- |
| `app/src/main/java/dev/homedroid/Tar.kt` | `S-01`, `B-03`, `S-27` | 1) `extract()` 入口 `added.clear()` 修复 OCI `.wh..wh..opq`；2) 禁止 `rel.isEmpty()` / `target.path == rootPath` 被 `deleteHost` 或替换为符号链接；3) 校验 whiteout 名称非空/非 `.`/`..`；4) 限制条目数（500k）、总字节数（8 GiB）与 base-256 溢出。 | `KEEP` / `DROP-IF-EQUIVALENT` |
| `app/src/main/java/dev/homedroid/Oci.kt` | `S-01`, `S-07`, `S-27` | 1) `requireDigest` 校验所有 `sha256:` 格式；2) `fetchJson` 校验 `@sha256:` 清单、架构清单及 `configDigest` 摘要；3) 重定向与 `token()` 强制 `https://`、URL 编码并关闭连接；4) 失败清理 `.partial` 并原子替换 `.old` 回滚；5) 限制尾部排空字节数。 | `KEEP` |
| `app/src/main/java/dev/homedroid/LlamaRuntime.kt` | `S-08` | 独立临时文件 `File.createTempFile`（消除 TOCTOU）、伴生锁 `INSTALL_LOCK`、`MAX_RUNTIME_BYTES` 下载上限、不跟随符号链接清理、替换失败回滚 `runtime.old`。 | `KEEP` |
| `app/src/main/java/dev/homedroid/AlpineBranchCore.kt`, `Alpine.kt`, `AlpineTrustCore.kt` | `S-12`, `S-18`, `B-28` | 1) `AlpineBranchCore.MINIROOTFS_SHA256` 内置 3 架构官方校验和；2) `isApkMirrorTlsError` 防止外部 `wget`/`uv` TLS 失败永久降级 `/etc/apk/repositories`；3) `shellQuote` 保护含空格路径；4) `removeTree` 使用 `NOFOLLOW_LINKS` 清理悬空符号链接；5) 总是 `disconnect()`。 | **`ADAPT`**（若上游升级 `AlpineBranchCore.TARGET_VERSION`，必须同步核对并更新 `MINIROOTFS_SHA256`） |
| `app/src/main/java/dev/homedroid/Updater.kt` | `B-13`, `B-14`, `FORK` | `REPO = "sjnhnp/homedroid"`（让内置更新器检测个人 Fork 的已签名 Release）；`ours.isNotEmpty() && theirs == ours`、`finally` 删 `update.apk`、512 MB 下载上限、锁内赋值 `total`、`CHECK_LOCK`、SemVer 预发布逐段比较。 | `KEEP` |
| `.github/workflows/build.yml` & `app/build.gradle.kts` | `FORK-RELEASE` | `build.yml` 仅保留 `workflow_dispatch` 手动触发（移除 `push`/`pull_request` 自动运行与 Artifacts），强制校验 4 个签名 Secret（`HOMEDROID_KEYSTORE_*`）、注入 `-PhomedroidVersionName`/`-PhomedroidVersionCode` 并直接发布到 GitHub Release（含 `SHA256SUMS`）；`app/build.gradle.kts` 保留上游原版 `versionCode`/`versionName` 行，仅在下方追加可选属性覆盖行。 | `KEEP`（上游升级 `versionCode`/`versionName` 时直接接受上游版本号，保留下方 2 行覆盖与 `build.yml` 仅手动 Release 发布逻辑） |
| `app/src/main/java/dev/homedroid/AppArchive.kt` | `S-19` | 禁止根目录符号链接、`'D'` 条目拒绝符号链接、最大字节/条目限制。 | `KEEP` |
| `app/src/main/java/dev/homedroid/AppUpdates.kt` & `AppUpdatesCore.kt` | `B-13` | `generation` 防旧检查覆盖新缓存、`recheckRequested`、`APK_LOCK`；PEP 440 epoch / pre / post / dev 正确排序并校验 `releases[infoVer]` 文件兼容性。 | `KEEP` |
| `app/src/main/res/xml/network_security_config.xml` & `AndroidManifest.xml` | `S-07` | 对 GitHub / Alpine / PyPI / GHCR / Docker / PaperMC / Home Assistant 公共域名强制禁用明文 HTTP，同时保留局域网/Loopback 明文兼容。 | `KEEP` |
| `native/sshd/main.go`, `terminal.go`, `go.mod`, `go.sum` | `S-10`, `S-12`, `S-24` | 1) 读取后 `os.Unsetenv("HOMEDROID_TERMINAL_TOKEN")`；2) 支持 `unix:<path>` 私有套接字（`0700`/`0600`）；3) `checkKey` 逐行跳过坏行不中断；4) `hangup()` 用 done channel 消除数据竞态；5) 通道上限 32 + 拨号超时 10s；6) `golang.org/x/crypto >= v0.59.0`。 | `KEEP` / `ADAPT`（若上游升级更高版本 `x/crypto`，取更高版本） |
| `native/versions.env`, `native/prepare-go-sources.sh`, `native/build.sh`, `tools/build-go-native.ps1`, `native/security-check.sh` | `S-12` | 在 `native/versions.env` 锁定 `caddy`/`cloudflared`/`tailscale` 的 40 位 Commit SHA，在 `native/prepare-go-sources.sh` 校验 Commit SHA 并对 `cloudflared` 应用 `native/patches/cloudflared-android-dns.patch`，并将 `API` 统一为 `26`。 | **`ADAPT`**（若上游升级三者版本号，需运行 `git ls-remote --tags` 更新 `*_COMMIT`） |
| `native/patches/cloudflared-android-dns.patch`, `Paths.kt`, `Alpine.kt`, `ClusterCore.kt`, `Services.kt`, `ServerService.kt` | `B-29`, `B-30` | 1) 修复 Android 下 Go `net.LookupSRV` 永远回退 `[::1]:53` 导致 `cloudflared` 无限重启的官方 Bug：同步 Android 活跃网络与自定义 `appsDns` 到 `etc/resolv.conf`（`Alpine.refresh()` + 网络变更实时刷新），通过 `HOMEDROID_RESOLV_CONF` 让 `cloudflared` 使用真实 DNS + `1.1.1.1`/`8.8.8.8`/`223.5.5.5`/`2606:4700:4700::1111` 解析 SRV 并在系统 `net.LookupIP` 失败时兜底；2) `ClusterCore.writeDurably` 改用 `Files.createTempFile` 消除多线程写入 `.tmp` 竞态并清理失败临时文件。 | `KEEP` / `DROP-IF-EQUIVALENT` |
| `app/src/main/assets/apps.json` | `S-26`, `B-31` | `qbittorrent` 使用 `--form-string`、`adguard` `.initial-password` 用 `umask 077` + `chmod 600`、`stalwart`/`filex` 使用 `mktemp -d` + `trap`、`homeassistant` 先装 `.new` 再原子替换；`immich`/`romm` 在 Alpine 3.25（Valkey 9.2）补装并加载 `valkey-lua`（`/etc/valkey/modules/lua.conf` / `/usr/lib/valkey/modules/lua.so`），兼容旧版 Valkey 与存量安装自愈。 | `KEEP` / `DROP-IF-EQUIVALENT`（保留上游新增/更新的应用） |

### 2.2 网络安全、鉴权、防注入与 AppLock

| 文件 | 补丁编号 | 核心防线（Invariant） | 合并策略 |
| :--- | :--- | :--- | :--- |
| `app/src/main/java/dev/homedroid/Domains.kt` | `S-03`, `S-20` | `HEADER_NAME` 禁止反引号（仅 `-?[A-Za-z0-9-]{1,100}`），header 值禁止 `` ` ``/`{`/`}`；`verify()` 禁用重定向并限制 256 字节读取。 | `KEEP` |
| `app/src/main/java/dev/homedroid/Firewall.kt` & `FirewallCoreTest.kt` | `S-06`, `S-25` | 移除 Caddy `caddyRules` 中无条件的 `127.0.0.0/8 ::1` 豁免；`parseIp` 严格校验方括号与 zone；`firewall.json` 损坏时 fail-closed。 | `KEEP` |
| `app/src/main/java/dev/homedroid/Cluster.kt` & `ClusterCore.kt` | `S-04`, `S-14`, `S-20`, `S-21`, `S-23` | `isPeerOnlyApi` + `X-Homedroid-Forwarded: 1` 阻断跨机代理访问 `/deploys/*/config` 等内部端点；`onDiscovered` 经固定指纹 mTLS `/cluster/hello` 验证后再更新地址；`PeerResponse.text()` 限制 4 MB；`attempts` 清理与 IPv6 `/64` 聚合；开启 AppLock 时通知隐藏直接 Approve 按钮。 | `KEEP` |
| `app/src/main/java/dev/homedroid/Solver.kt` | `S-02`, `B-08` | 覆写 `shouldInterceptRequest` 对所有重定向与子资源做 DNS 私网拦截；覆写 `onRenderProcessGone` 防整进程崩溃；增加主线程硬超时与超时清理防 WebView 泄漏。 | `KEEP` |
| `app/src/main/java/dev/homedroid/Http.kt` | `S-09`, `S-22` | `Request.body`/`bodyTo` 增加总截止时间防 Slow-Body DoS；单 IP 并发连接上限（16）；响应头防 CRLF 注入。 | `KEEP` |
| `app/src/main/java/dev/homedroid/Terminal.kt`, `Paths.kt`, `Services.kt` | `S-10` | Web 终端改走私有 Unix Socket（`run/terminal.sock` + `android.net.LocalSocket`）；`Caddyfile`/`mkshrc`/`.shell_history` 使用原子写入 `writeDurably`。 | `KEEP` |
| `app/src/main/java/dev/homedroid/Dashboard.kt`, `AuthSecurity.kt` | `S-11`, `S-16` | `sessionForPhone()` 复用单一手机端会话；`/api/login` 限制 16 KB；`/api/logout` 补齐 `; Secure`；`AuthSecurity` 豁免 `"panel"` 受全局锁定并容忍 5 分钟 NTP 回调；`Dashboard.stop()` 关闭 `mail`。 | `KEEP` |
| `app/src/main/java/dev/homedroid/AppLock.kt`, `DockActivity.kt`, `DashboardActivity.kt`, `MobileUi.kt`, `StatusWidget.kt` | `S-11`, `S-23`, `B-20` | AppLock 使用单调时钟 `elapsedRealtime()` + `BOOT_COUNT` 并排除 `DockActivity` 计数；`.DockSettings` 忽略外部 `EXTRA_CHARGER` 并接入 AppLock；`DashboardActivity.connect()` 移至 `onResumeUnlocked()`；启用 AppLock 时 `MobileActivity` 设置 `FLAG_SECURE`；`StatusWidget` 补齐 `FLAG_UPDATE_CURRENT` 且锁定时不直接起服。 | `KEEP` |
| `app/src/main/java/dev/homedroid/DirectShareCore.kt`, `DirectShare.kt`, `DesktopLink.kt`, `FileBrowser.kt`, `Mcp.kt`, `McpCore.kt`, `SecretStore.kt`, `Tailscale.kt`, `ProxyServer.kt`, `RepeaterCore.kt`, `Deploys.kt`, `SshAdmin.kt`, `DiagnosticsCore.kt` | `S-13`, `S-15`, `S-17`, `S-21`, `S-22`, `B-10` | DirectShare 单 IP 限流；DesktopLink 配对防跨站 + 懒调度过期定时器；FileBrowser 唯一临时文件 + 拒符号链接 + 64 MB 预留；MCP SSE `onClose`/`streamAuthorized` 防泄漏 + `matches` 拒换行；SecretStore 拒静默降级明文；Tailscale `finally` 删 `authkey`；ProxyServer UDP 回包策略/空闲超时/有界线程池；Deploys `branch` 校验 + `--`；SshAdmin OpenSSH key 前缀校验与原子写；Diagnostics 补充 `hdm_`/`hd_`/`whsec_` 脱敏。 | `KEEP` |

### 2.3 运行时稳定性、并发、前端与性能优化

| 文件 | 补丁编号 | 核心防线（Invariant） | 合并策略 |
| :--- | :--- | :--- | :--- |
| `CameraService.kt`, `DesktopWebcamService.kt`, `MotionRecorder.kt`, `Microphone.kt`, `CaptureStore.kt` | `B-01`, `B-02`, `B-07`, `B-20` | 满足 Android 12–16 `startForeground()` 契约防崩溃；`DesktopWebcamService` 同步停止防 `CameraOwnership` 永久锁死；`CameraService.onDestroy()` 用 `finally` 释放 `WakeLock`/`HandlerThread` 并消除 `viewerCheck` 叠加；`MotionRecorder` 仅在 `samplesWritten > 0` 时 `stop()`；启动清理孤儿 `.partial`；`Microphone` 容忍 `n == 0` 并同步释放。 | `KEEP` |
| `Mail.kt`, `Supervisor.kt`, `ServerService.kt`, `BootReceiver.kt`, `DeployOps.kt`, `DeployCore.kt` | `B-04`~`B-06`, `B-09`, `B-18`, `B-22`, `O-02` | `Mail` 拆分 `checkPool`/`dohPool` + `stop()`；`Supervisor.runOnce()` 在 `finally` 回收进程组并支持唤醒 `BACKOFF`；`ServerService` `WIFI_MODE_FULL_LOW_LATENCY`、`runMoveApp` 与 `stageUpload` 先备后切、`alpineZstdStream` 有界清理与强杀、`autoDeploy` 30s 超时、后台启动捕获异常、`PipelineRuns` 全局锁 `RUNS_LOCK`。 | `KEEP` |
| `Ai.kt`, `Config.kt`, `Databases.kt`, `Routines.kt`, `RoutinesCore.kt`, `Device.kt`, `BatteryGuard.kt`, `Ddns.kt`, `WifiRepeater.kt`, `Storage.kt` | `B-09`, `B-15`~`B-20` | 懒生成密钥加锁；`Ai.job()` 走 `ServerService.submitJob` + HTTP 416 重下；`Databases` 统一 `docsLock` 与空值防护；`Routines` RMW 同步 + IMAP 连接超时 + 十六进制实体范围检查 + `Speaker.shutdown()`；`Device` 电池 `EXTRA_SCALE` 归一化；`BatteryGuard.stop()` 等待释放插座；`WifiRepeater` 动态刷新 `ownAddresses()`。 | `KEEP` |
| `Metrics.kt`, `MainActivity.kt`, `AppsActivity.kt`, `MacroLook.kt`, `MacroPadActivity.kt` | `O-01`, `O-02` | `Metrics` 缓存 CPU thermal zone；`MainActivity` OLED 待机降频至 30s + 复用 `cachedIps`；`AppsActivity` 1s 刷新 I/O 全量移至后台线程；`MacroLook` 缓存模糊背景 + 防 0px 崩溃 + 回收临时位图。 | `KEEP` |
| `app/src/main/assets/dashboard.html`, `direct-share.js` | `B-11`, `B-12`, `S-23`, `O-03` | `showLogin()` 完整关闭弹窗/终端/视频流并清空敏感缓存；`visibilitychange` 检查 `authed`；`links` 改用事件委托 `data-fallback` 修复 `onerror` 引号语法错；外链经 `safeUrl` 校验；`embed` 阻止同源 `allow-same-origin`；`mpShrink` 释放 `ImageBitmap`；`waitForNewVersion` 绑定节点与超时；`direct-share.js` 隐藏暂停/传输降频。 | `KEEP`（严格保留所有 `// ---- ...` 区块标记！） |
| `app/src/test/java/dev/homedroid/AuditFixesTest.kt` | 哨兵测试 | 独立测试文件，专门回归校验上述核心安全与 Bug 防线。 | `KEEP`（每次合并后必须 100% 通过） |

---

## 3. 标准智能合并流程（手动 / 配合 AI 助手）

### 步骤 1：同步本地上游 `main`（不推送 `origin/main`）

```bash
git fetch upstream
git checkout main
git merge --ff-only upstream/main
```

### 步骤 2：在自定义分支上执行合并

```bash
git checkout custom/audit-fixes
git merge --no-commit --no-ff main
```

### 步骤 3：查看变更与冲突，并按「ADAPT 清单」联动检查

```bash
git status -s
git diff --name-only main...HEAD
```

**三项必查版本联动项**（即使没有字面冲突也要核对）：
1. 检查 `AlpineBranchCore.kt` 中的 `TARGET` / `TARGET_VERSION` 是否被上游修改：若变了，执行下面命令拉取新版本 SHA-256 并核对/更新 `AlpineBranchCore.MINIROOTFS_SHA256`：
   ```bash
   for arch in aarch64 armv7 x86_64; do
     curl -fsSL "https://dl-cdn.alpinelinux.org/alpine/v<BRANCH>/releases/$arch/alpine-minirootfs-<VERSION>-$arch.tar.gz.sha256"
   done
   ```
2. 检查 `native/versions.env` 中的 `CADDY_VERSION` / `CLOUDFLARED_VERSION` / `TAILSCALE_VERSION` 是否被上游修改：若变了，执行 `git ls-remote --tags <repo> "refs/tags/<tag>*"` 取 `^{}` 对应的 40 位 Commit SHA 同步更新 `native/versions.env` 与 `tools/build-go-native.ps1`。
3. 检查 `native/sshd/go.mod` 与 `native/go-security-deps.txt`：确保 `native/sshd` 的 `golang.org/x/crypto` 版本不低于 `native/go-security-deps.txt`。

### 步骤 4：提交前完整验证

```bash
# 1. Node 测试（Linux / WSL / GitHub Actions 跑全量；Windows 可排除 POSIX 脚本测试）
node --test tests/*.test.cjs

# 2. Go 服务端静态检查
(cd native/sshd && GOOS=linux GOARCH=arm64 go vet ./...)

# 3. Android Kotlin 编译、单元测试与 Lint
./gradlew testDebugUnitTest compileDebugKotlin lintDebug
```

确认 `AuditFixesTest` 与上游全部测试通过后提交并推送：

```bash
git commit -m "Merge upstream main (<upstream-version>) and retain audit fixes"
git push origin custom/audit-fixes
```

---

## 4. 给 AI 编程助手的「一键智能合并 Prompt 模板」

下次需要更新上游版本时，直接把下面这段指令发给 AI 助手即可：

> 请阅读 `docs/UPSTREAM_MERGE_GUIDE.md` 并执行智能上游合并：
> 1. 执行 `git fetch upstream`，将 `main` 快进到 `upstream/main`；
> 2. 切回 `custom/audit-fixes` 分支并合并 `main`；
> 3. 逐个分析冲突文件：参照 `docs/UPSTREAM_MERGE_GUIDE.md` 的 Patch Registry，若上游已经用等价或更优方案修复某项则采用上游，若未修复则保留我们的安全/稳定性/性能防线并完整吸收上游新功能；
> 4. 即使未产生字面冲突，也检查 `AlpineBranchCore.kt` 的 `TARGET_VERSION`、`native/versions.env` 与 `tools/build-go-native.ps1` 的 Go 组件版本号以及 `native/sshd/go.mod` 依赖，按文档要求同步刷新固定校验和/Commit SHA；
> 5. 运行 `AuditFixesTest`、全量单元测试、Lint、Node 测试和 `GOOS=linux go vet ./...` 验证无回归，然后推送到 `origin` 并通过手动触发 GitHub Actions 编译新 APK。

---

## 5. 手动使用 Fork 的 GitHub Actions 编译并发布签名 Release

本仓库的 `.github/workflows/build.yml` 已改造为**不使用 Artifacts**，在手动触发（`workflow_dispatch`）时自动完成：
- `checks` 任务：运行 `node --test tests/*.test.cjs` 与 `./gradlew testDebugUnitTest lintDebug`；
- `apk` 任务（依赖 `checks` 通过）：使用 Android NDK 30 + Go 编译原生组件（`arm64-v8a` 与 `armeabi-v7a`），从仓库 `Settings -> Secrets and variables -> Actions` 读取固定签名密钥完成 Release 签名（若密钥缺失会直接失败，杜绝误发 debug 签名包），并直接发布为 **GitHub Release**（附带 `homedroid-<version>-arm64-v8a.apk`、`homedroid-<version>-armeabi-v7a.apk`、`homedroid-<version>-universal.apk` 与 `SHA256SUMS`）。

### 已配置的签名密钥（支持直接覆盖升级、免卸载重装）
- 仓库 `Settings -> Secrets and variables -> Actions` 中已配置 4 个固定签名 Secret：`HOMEDROID_KEYSTORE_B64`、`HOMEDROID_KEYSTORE_PASSWORD`、`HOMEDROID_KEY_ALIAS`、`HOMEDROID_KEY_PASSWORD`。
- 本地原始密钥备份位于项目根目录（已被 `.gitignore` 严格忽略，不会提交到 Git）：`homedroid-release.jks` 与 `keystore.properties`（请妥善另行备份到密码管理器或网盘，丢失后将无法覆盖安装旧版）。
- `Updater.kt` 已指向 `sjnhnp/homedroid`，安装本 Fork 签名 APK 后，后续在网页端 Dashboard 也可直接检测并一键覆盖更新到自己发布的新 Release。

### 首次开启与手动触发步骤
1. **首次开启（每个 Fork 仅需点一次）**：打开 `https://github.com/sjnhnp/homedroid/actions`，点击绿色按钮 **"I understand my workflows, go ahead and enable them"**。
2. **手动触发构建**：
   - 打开 `https://github.com/sjnhnp/homedroid/actions/workflows/build.yml`；
   - 点击右上角 **Run workflow**；
   - **Use workflow from** 选择 **`custom/audit-fixes`**；
   - `tag` 可留空（默认自动生成 `v<baseVersion>.<run_number>`，例如 `v1.2.1.1`、`v1.2.1.2`），也可手填版本号（如 `v1.2.1.1`）；
   - 点击 **Run workflow** 等待 `checks` 与 `apk` 全部变绿。
3. **下载 APK**：直接打开 `https://github.com/sjnhnp/homedroid/releases` 下载最新 Release 中的 `homedroid-<version>-arm64-v8a.apk`（现代手机首选）即可安装，后续更新全部直接覆盖安装无需卸载。

### 命令行手动触发（可选）
```bash
gh workflow run build.yml --repo sjnhnp/homedroid --ref custom/audit-fixes
# 或指定自定义 tag：
gh workflow run build.yml --repo sjnhnp/homedroid --ref custom/audit-fixes -f tag=v1.2.1.1
```
