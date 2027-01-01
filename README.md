# Smart Alarm (智能闹钟)

[![CI & Release Build](https://github.com/edompeng/alarm/actions/workflows/ci.yml/badge.svg)](https://github.com/edompeng/alarm/actions/workflows/ci.yml)
[![Platform](https://img.shields.io/badge/Platform-Android%2011%2B%20(API%2030--34)-green.svg)](https://developer.android.com)
[![Build System](https://img.shields.io/badge/Build%20System-Bazel%209-orange.svg)](https://bazel.build)
[![Language](https://img.shields.io/badge/Language-C%2B%2B20%20%7C%20Java%2017-blue.svg)](https://isocpp.org)

面向 Android 11 及以上版本的闹钟应用，支持简体中文、英文和跟随系统。可从 [GitHub Releases](https://github.com/edompeng/alarm/releases/latest) 下载文件名以 `-android-universal.apk` 结尾的安装包。已有同签名正式版可以覆盖升级；系统开启 Android 自动备份时可保留闹钟和设置，也可在 **设置 → 备份与恢复** 中手动导出或导入 JSON 备份文件。

## 版本与更新

点击首页左上角的应用名或版本号，也可以打开 **设置 → 版本与更新**。页面显示当前版本、Android 版本代码、本版本安装时间和上次成功检查时间。

1. 点击 **检查更新**，应用从本仓库最新正式版获取 `update.json`，仅在远端 `versionCode` 更高时提供下载。检查和下载均可取消。
2. 点击 **下载更新**。应用先核对大小、SHA-256、包名、版本和签名，校验通过后才将通用 APK 保存到系统下载目录。再次检查时，会重新验证本应用上次保存的同一安装包，文件丢失或损坏时可重新下载。
3. 点击 **打开下载目录**，选中页面提示的 APK，按系统提示覆盖安装。应用不会自动安装，也无需额外的存储权限。若无法访问 GitHub，请恢复网络后重试。

旧版若没有更新入口，请先从 [最新正式版](https://github.com/edompeng/alarm/releases/latest) 下载通用 APK 覆盖安装。测试签名与正式签名不一致时无法直接覆盖，请保留原应用和数据。

## 设置闹钟

- **重复日期**可选仅响一次、法定工作日或自定义星期。自定义支持一键选择周一至周五、周末或每天。法定工作日会按放假和补班规则调整，固定星期组合按所选星期响铃。保存前可查看下次响铃时间。
- **首页**按实际触发时间排列闹钟。点击卡片编辑，点击更多菜单或长按可设置休假日期。跳过一次性闹钟的唯一日期后，不会顺延到第二天。
- **快速小憩**默认提供 15、30、45 和 60 分钟四个预设。长按修改为 1 至 10080 分钟或 1 至 168 小时。关闭小憩开关会取消该次倒计时。
- **响铃和稍后提醒**支持锁屏页面、通知操作和音量键延后。默认间隔 10 分钟、最多 3 次，可关闭、修改上限或不限次数。电源键关闭功能可在设置中切换。响铃服务最多运行 10 分钟。
- **铃声和振动**可以单独设置。铃声来自设备提供的闹钟音，手动试听最长 5 秒，实际闹钟响起时会停止试听。取消选择会保留原来的铃声。
- **提前通知**可选择提前 15、30、45 或 60 分钟静音提醒。提前通知不发声、不振动，可在通知中跳过本次响铃。到点响铃仍按闹钟的铃声和振动设置执行。关闭“自动删除失效闹钟”可以保留已结束的一次性闹钟，小憩在结束或取消时仍会移除。

## 响铃条件

首次添加闹钟后，请查看首页的权限提示。应用优先使用 `AlarmManager.setAlarmClock()`，缺少精确闹钟权限时改用 `setAndAllowWhileIdle()`，此时可能延迟。通知和全屏提醒受系统权限、通知渠道、锁屏状态及厂商后台限制影响。听到响铃却看不到通知时，打开首页即可进入响铃页。若前台服务启动失败，应用会尝试发送带“稍后提醒”和“关闭”操作的备用通知。无法提醒或备用通知超时后，首页会提示错过的闹钟。应用不会主动提高设备音量。

闹钟和设置保存在设备加密存储（Direct Boot）的应用私有 `SharedPreferences`（`smart_alarm_prefs.xml`）中。设备重启后无需解锁即可通过 Direct Boot 恢复排程并在锁屏状态下响铃（若自定义铃声位于解锁后才可访问的存储中，将自动回退为系统默认闹钟铃声）；从旧版本升级后会在首次解锁运行时自动迁移一次。应用已启用范围受限的 Android 自动备份（仅备份 `smart_alarm_prefs.xml`，排除更新检查记录 `app_updates.xml` 和缓存目录），恢复后会自动清理过期投递状态并重新安排已启用的闹钟。离线换机时可在 **设置 → 备份与恢复** 通过系统文件选择器导出或导入 JSON 备份，无需额外的存储权限。系统设置中的“强行停止”会影响闹钟投递，请重新打开应用。首页问号提供相关说明及部分厂商设置入口。

## Android 代码结构

| 目录 | 用途 |
|---|---|
| `app/src/com/edom/alarm/` | 应用组装、列表、编辑器、锁屏响铃、铃声选择、日历和设置 |
| `core/src/com/edom/alarm/core/scheduler/` | Java 时间计算、状态持久化、系统调度、通知、广播和响铃服务 |
| `app/res/` | 布局、日夜配色、双语文案和离线日历 |
| `core/src/`、`data/src/` | 另有 C++20 调度、挑战、音频及 SQLite 等模块，单独通过 Bazel 构建和测试 |
| `tests/`、`scripts/` | 单元测试、资源检查、打包与设备验证脚本 |

当前 APK 由 Java 17 源码编译为 DEX，未加载 C++/JNI 模块。C++ 挑战策略、天气音效和在线音乐未接入 Android 的响铃流程。

## 法定节假日配置与同步

### 默认同步 URL
首次启动和距上次成功同步满 7 天后，打开应用会尝试同步。失败时继续使用本地规则，下次启动重试。也可在设置中手动同步。默认订阅地址如下。
```
https://raw.githubusercontent.com/edompeng/alarm/master/app/res/raw/statutory_holidays_baseline.json
```

离线日历与默认订阅共用同一份文件，依据国务院办公厅发布的 [2026 年安排](https://www.beijing.gov.cn/zhengce/zhengcefagui/202511/t20251104_4258873.html) 和 [2027 年安排](https://chinajob.mohrss.gov.cn/h5/c/2026-11-09/635850.shtml)。`rules` 中 `type=2` 表示放假，`type=3` 表示补班。未覆盖的年份按周一至周五处理。

订阅响应最大为 1 MiB。自定义 HTTPS 订阅支持下方单年格式、多年数组、`{"years": [...]}` 或 `{"rules": [...]}`。默认按日期合并，允许将原补班日改为休息日。只有在对象顶层声明 `"complete": true` 时，才会**完整替换返回年份**的放假和补班日期，其余年份保留。

### 单年增量示例
```json
{
  "year": 2026,
  "authority": "General Office of the State Council",
  "holidays": [
    "2026-01-01",
    "2026-01-02",
    "2026-01-03"
  ],
  "workdays": [
    "2026-02-14",
    "2026-02-28"
  ]
}
```

### 生成与校验节假日配置

```bash
# 生成 2026 年法定节假日与调休补班配置
python3 scripts/generate_holiday_config.py --year 2026 -o core/src/assets/holidays_2026.json
python3 scripts/generate_holiday_config.py --year 2027 -o core/src/assets/holidays_2027.json
python3 scripts/generate_holiday_config.py --baseline -o app/res/raw/statutory_holidays_baseline.json

# 执行节假日配置校验单元测试
python3 tests/test_holiday_config.py
```

## 本地构建与测试

使用 JDK 17、Android SDK Platform 34、Build-Tools 34.0.0 和 Python 3.10+。设置 `JAVA_HOME` 和 `ANDROID_HOME`，确保工具链在 `PATH` 中。Bazel 路径还需 [Bazelisk](https://github.com/bazelbuild/bazelisk) 或与 `.bazelversion` 一致的 Bazel，以及支持 C++20 的编译器。

```bash
# 本地调试包
bash scripts/build_apk.sh --debug --output build/alarm-debug.apk

# Python、Java 和 Bazel 测试
python3 -m unittest discover -s tests -p "test_*.py"
bash scripts/test_java.sh
bazel test --keep_going --action_env=JAVA_HOME="${JAVA_HOME}" //...

# 也可直接通过 Bazel 构建相应 APK
bazel build --action_env=JAVA_HOME="${JAVA_HOME}" //app:alarm_debug_apk
bazel build --action_env=JAVA_HOME="${JAVA_HOME}" //app:alarm_release_apk

# 本地测试发行包及校验清单会写入 dist/
bash scripts/package_releases.sh
(cd dist && shasum -a 256 -c SHA256SUMS.txt)
```

### 设备验证

仅在专用空白测试设备上运行 `bash scripts/verify_emulator.sh <模拟器序列号>` 或 `bash scripts/verify_device.sh <真机序列号>`。脚本会检查设备类型及所有用户的安装记录，遇到已有应用、卸载后保留的数据或无法确认的设备状态时退出。测试使用支持 `run-as` 的调试包。正式流水线禁止发布带调试标记的 APK。

在专用 Android 14 模拟器上检查提前通知时，先允许通知，保持默认提前 30 分钟，长按小憩按钮把时长改为 31 分钟并启动。等通知出现后执行 `python3 tests/android/verify_silent_advance.py <模拟器序列号>`。脚本只读检查通知卡片、跳过操作和系统提示事件。覆盖升级时先在旧版触发一次提醒，取消小憩后保留应用数据安装新版，再重复测试。

脚本可能操作屏幕、创建临时闹钟并强行停止测试应用。退出时会恢复本次调整的待机及精确闹钟设置，并核对用户、安装包 SHA-256 和版本号，仅移除本次成功安装的测试包。若连接中断或包被替换，请检查是否残留测试闹钟。

退出码 `0` 表示全部通过，`1` 表示存在失败，`2` 表示前置条件不足或有未验证项。设置 `ALARM_DELIVERY_BASELINE_ONLY=1` 仅采集基线，缺少已登记闹钟或等待时间的投递用例会标为未验证。验证定时唤醒时需核对系统登记时间、实际触发与前台服务，直接启动页面或广播不能证明定时唤醒成功。

## 签名和发布

[CI 工作流](.github/workflows/ci.yml) 将测试验证与正式签名隔离为独立任务：`build-android-and-linux` 仅运行 Python、Java、Bazel 测试及本地测试签名打包校验，不读取任何正式签名凭据。推送到 `master`、`main` 或 `v*` 标签时，测试通过后自动由 `sign-and-package-release` 和 `publish-release` 在受保护的 `production-release` GitHub Environment 中从源码重新构建、签名并发布正式包。手动触发（`workflow_dispatch`）提供布尔参数 `publish_release`（默认 `false`）：默认只执行代码检查与构建测试，跳过签名和发布；仅当在 `master`、`main` 或 `v*` 标签上将 `publish_release` 设为 `true` 时才执行正式签名和发布，非发布分支即使勾选 `publish_release` 也会跳过这两个任务。拉取请求跳过 `sign-and-package-release` 和 `publish-release`。只有 `publish-release` 具有仓库内容写权限。拉取请求推送新提交时会自动取消旧的运行；分支推送、`v*` 标签发布和手动触发不会中途取消正在运行的任务，同一分支的后续推送会在当前发布完成后排队执行（同一并发组最多保留一个运行中和一个排队中的任务）。

- 版本名由基准标签和东八区构建时间组成，版本代码取构建时的 Unix 秒数。工作流验证包名、版本、签名证书、对齐和校验和。
- 建议安装 `SmartAlarm-v<版本>-android-universal.apk`。当前没有按 CPU 架构区分的原生库，`arm64-v8a`、`armeabi-v7a`、`x86_64` 三个旧文件名提供相同的签名 APK。每次发布生成 [update.json](https://github.com/edompeng/alarm/releases/latest/download/update.json)，记录包名、版本名、Android 版本代码、通用 APK 字节数和 SHA-256。流水线逐项核对，`SHA256SUMS.txt` 覆盖四个 APK 和更新清单。如果引入原生库，打包脚本会停止并要求调整分包方式。
- 正式签名和发布任务（`sign-and-package-release` 与 `publish-release`）均绑定到 `production-release` GitHub Environment，正式签名依赖该环境作用域下的四个 Environment Secrets（而非仓库级 Secrets）。仓库管理员应在 **Settings → Environments → `production-release` → Deployment branches and tags** 中选择 **Selected branches and tags**，并仅添加分支规则 `master`、`main` 以及标签规则 `v*`，确保非发布引用无法读取签名密钥或发布正式版本。缺少任意一项或签名与已发布版本不符时，`sign-and-package-release` 会在上传前失败。公开证书 SHA-256 记录在 [scripts/release_certificate.sha256](scripts/release_certificate.sha256)，可用 `apksigner verify --print-certs` 对照历史正式包。密钥轮换前应先验证 [Android 签名升级兼容性](https://developer.android.com/studio/publish/app-signing)，避免仅替换摘要。
- 发布前，`publish-release` 会通过 `actions/attest-build-provenance` 为所有正式 APK 和 `update.json` 生成 SLSA 构建来源证明（build provenance attestation）；若证明生成失败，将阻止发布未经证明的 GitHub Release。下载任意 APK 或 `update.json` 后，除使用 `apksigner verify --print-certs` 核对签名和 `SHA256SUMS.txt` 校验摘要外，还可使用 GitHub CLI 运行 `gh attestation verify <file> --repo edompeng/alarm`（离线环境可下载对应证明包并附带 `--bundle <bundle.jsonl>`）验证文件确由本仓库工作流构建。
- 本地发行构建通过 `ALARM_RELEASE_KEYSTORE` 指向受保护的 keystore，并使用下表中的别名和口令变量。没有指定文件时脚本会使用或生成 `scripts/release.keystore`，该路径仅供本地调试。不要提交密钥或把口令写入命令行历史。

| `production-release` Environment Secret | 内容 |
|---|---|
| `ALARM_RELEASE_KEYSTORE_BASE64` | 现有发布签名文件的 Base64 文本 |
| `ALARM_RELEASE_KEY_ALIAS` | 已有私钥的别名 |
| `ALARM_RELEASE_KEYSTORE_PASSWORD` | 签名文件口令 |
| `ALARM_RELEASE_KEY_PASSWORD` | 私钥口令 |
