# 开源工作台（开发中）

安卓原生的 GitHub 项目发现、个人仓库管理与自由对话 Agent 客户端。

**当前仍在实现阶段，不是功能已完成的产品。HTML 设计原型不计入正式实现。**

## 产品基线

- 默认发现首页，分“好用的工具 / 值得开发的项目”。
- 快速搜索与 Agent 深度搜索并列。
- 自有仓库 / Fork / Star 的整理、文件与分支、提交、上游同步和 Actions。
- 助手默认自由对话，不要求先填任务表单；工具结果和必要确认按需出现。
- 用户配置 OpenAI 兼容地址、模型与 Key。
- GitHub 授权登录 + Token。OAuth Device Flow 必须使用自己注册并启用 Device Flow 的 OAuth App client ID；没有借用其他客户端的身份，也不内置客户端密钥。
- 私有仓库内容发给模型前按仓库与模型服务授权。
- 手机本地执行按工具链兼容性支持，不将独立目录或 PRoot 宣称为安全沙箱。
- 不包含独立完整 Issue/PR 模块；创建 PR 作为开发任务交付方式保留。

## 当前实现状态

| 部分 | 当前状态 |
|---|---|
| 原生 Kotlin + Compose 工程、Android Manifest | 开发版已构建，v2 签名与资源/DEX 完整性已核查 |
| GitHub REST 核心 | 真实接口和仓库工具已连接；本轮274项核心回归通过（含目录读取、Responses、错误诊断和授权），真实账号仍待验收 |
| OAuth Device Flow | 请求与轮询已连接，开发版需配置自己的 client ID |
| OpenAI 兼容聊天 | 渠道可选Chat Completions/Responses，JSON/SSE及基础函数工具已连接；部分推理工具续跑/多模态等未覆盖，真实服务待验收 |
| Agent 工具授权与状态机 | 主机工具、准确范围确认卡、草稿与账本已连接 |
| 推荐与高级搜索 | 使用真实公开元数据与兴趣，不主动调用模型 |
| Keystore 加密存储 | 多渠道地址/模型/独立Key与schema2对话一次加密原子保存；旧版迁移策略已回归，系统Keystore真机迁移仍待验收 |
| 原生页面 | 真机已观察启动、发现加载、助手与任务/解释器页面；不等于全屏幕/全部操作验收 |
| App 管理的本地运行环境 | API33/WebView103真机已观察JS、Python中文/虚拟文件、无限循环超时与后续恢复；手动取消/后台/完整隔离仍待验收，非Node或Android SDK |
| 批量整理 / Actions原始日志 / 核查界面 | 0.2已接入真实功能；未知写入只读检查，不盲目重发 |
| APK | 0.8.2-dev 开发包与独立 UI 预览包已构建（versionCode 30），签名和 ZIP 完整性已核查；新环境开发签名与历史包不同，预览包可独立安装 |
| 全App外观布局 | Android 12+ Material You 动态配色；页面边距、卡片、助手输入区和设置分类已优化，日夜模式保留，真机布局仍待验收 |
| 助手会话与模型渠道 | 当前/默认模型分开，独立历史/上下文/草稿，准确能力声明与reasoning控制，审批job交接/取消/恢复及流式脱敏已回归；真机交互与真实模型仍待验收 |
| 集中补齐 | 详情/列表过期响应保护、分支分页、提交/上游Diff、Agent个人集合、深搜条件核对、长任务独立聊天、完整有界结果查看 |

基础构建环境已经验证：ARM64 Ubuntu、OpenJDK 17、Gradle 8.11.1、Android SDK 36，以及通过 QEMU 运行的官方 aapt2。这里是**开发 APK 的环境**，不等于 App 内运行环境已经实现。

## 结构

- [core](core/)：GitHub、模型协议、授权、任务状态与推荐，可在 JVM 单独测试。
- [app](app/)：正式 Android 应用、Compose 页面、Keystore 存储与控制层。
- [构建工具准备脚本](bootstrap-build-tools.py)：官方构建包哈希校验与受限路径解压。

## 构建

普通电脑安装 JDK 17、Android SDK 36 后，为 `local.properties` 配置 SDK 路径：

```properties
sdk.dir=/your/android/sdk
```

然后运行：

```sh
./gradlew :core:test :app:assembleDebug
```

手机 ARM64 Ubuntu 的当前构建环境使用：

```sh
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-arm64
export OPENWORKBENCH_TOOLCHAINS="/path/to/toolchains"
export GRADLE_USER_HOME="$OPENWORKBENCH_TOOLCHAINS/gradle-user-home"
"$OPENWORKBENCH_TOOLCHAINS/gradle-8.11.1/bin/gradle" \
  -Pandroid.aapt2FromMavenOverride="$OPENWORKBENCH_TOOLCHAINS/aapt2-compat/aapt2" \
  -PphoneProot=true :core:test :app:assembleDebug
```

`/path/to/toolchains` 是示例路径，请替换为自己的工具链目录。构建工具准备脚本默认使用仓库内的 `.toolchains/`，也可通过 `OPENWORKBENCH_TOOLCHAINS` 指定已有目录。

`aapt2` 启动器经 QEMU 调用官方 SDK 资源编译器；AGP 要求启动器路径以 `aapt2` 结尾。并非下载或使用来历不明的资源编译器。

构建使用 HTTPS Maven 镜像与官方仓库，Gradle Wrapper 固定官方发布的 SHA-256。不要关闭 TLS 校验来处理下载问题。

参考：[AGP 8.10 说明](https://developer.android.com/build/releases/agp-8-10-0-release-notes)、[Gradle 8.11.1 校验值](https://downloads.gradle.org/distributions/gradle-8.11.1-bin.zip.sha256)。

## 凭据与安全边界

- GitHub Token 和模型 Key 只在 App 设置中填写，不应提交进 Git 仓库或发到聊天里。
- 本地协作笔记可放在已忽略的 `.local-notes/`；公开文档只保留项目事实、验证结果和通用路径，不记录对话摘录、内部任务标识或个人目录。
- 配置、凭据和私有对话使用 App 私有目录中的加密存储，系统自动备份禁用。
- GitHub API 凭据不进入模型上下文；第三方模型服务的保留政策由服务商决定。
- 工具授权绑定准确资源、分支、路径与操作字节，不凭模型文本授予权限。
- 结果未知的写入只读核查，不自动重试。
- Fork 和 Actions 的 Accepted 不等于最终完成。
- REST Git 引用接口不提供严格原子 compare-and-swap；代码使用前后 SHA 检查与非强制更新，不能夸大为完整事务。
- 仓库内容、工具输出和 README 均为外部数据，不能覆盖授权策略。
- 进程死亡后不能凭旧批准记录自动续跑远端写入。

## 0.8.2-dev Material You 界面优化

Android 12 及以上默认跟随系统动态配色，旧版本保留固定日夜主题。发现、仓库与详情页统一边距和卡片层次，助手输入区增加表面区分，发送/停止与共享按钮保持 48dp 高度，设置页突出当前类别，宽窗口中的主要内容居中。业务请求、凭据存储、工具授权和任务执行源码保持原样，没有新增 UI 运行依赖。

本轮核心 274 项、App 180 项单元测试全部通过；21 项 Compose 仪器测试已编译但未设备执行。开发 APK 与独立 UI 预览 APK 均已构建，预览包可与原 App 同时安装。详细变化和安装边界见 [0.8.2说明](docs/INSTALL_0.8.2.md)，实际构建与验证结果见 [0.8.2报告](docs/verification-0.8.2.json)。

## 0.7.0-dev 全 App B日间 / C夜间布局改版（历史）

这不是仅改助手：发现、仓库、固定导航详情、助手、任务/审批/草稿/本机、设置、渠道/模型/历史和长表单均已重新整理。统一暖白茶绿与深海靛蓝，单行顶栏/轻卡片/单层多行输入；关键未知写入警告和准确审批不能折叠绕过。设置 → 关于 → 外观可选跟随系统、日间、夜间，再保存；模式不改系统或模型连接。

完整页面覆盖、切换与升级说明见 [0.7.0说明](docs/INSTALL_0.7.0.md)，实际测试/保护源码/最终APK证据见 [0.7.0报告](docs/verification-0.7.0.json)。旧凭据、聊天和账本保留；AppData仅加可缺省themeMode，核心与10个关键授权/执行源文件未变。

## 0.6.1-dev 模型列表拉取（沿用）

渠道编辑器新增显式「拉取模型列表」：读取同服务OpenAI兼容GET /models，可筛选勾选，导入只追加编辑草稿，仍需保存渠道并主动切换当前对话。已有手填模型/名称/能力保留；新导入模型默认关闭工具和思考参数。最多500候选/512KiB，后续页或截断会标明不完整，未兼容服务保留手填。Key仅本渠道原地址或用户新输入值；地址/Key/协议变化、重拉、停止或关闭使旧结果失效。

操作与安全边界见 [0.6.1说明](docs/INSTALL_0.6.1.md)，实际验证见 [0.6.1报告](docs/verification-0.6.1.json)。

## 0.6.0-dev 全局字体、失败原因与 Responses（沿用）

全应用统一紧凑字号，助手失败原因显示在对应消息下方并保存在任务详情。模型错误保留安全的HTTP/网络类别，不显示服务敏感原文；未知写入仍只读核查。渠道可明确选择Chat Completions或Responses，旧渠道缺省不变。Responses使用store:false、可见历史、准确call_id函数回传及完整completed核验；部分要求内部reasoning项目的推理工具续跑不保证兼容，不包含多模态/托管工具/后台轮询。

升级、API协议选择和边界见 [0.6.0说明](docs/INSTALL_0.6.0.md)，真实验证结果见 [0.6.0报告](docs/verification-0.6.0.json)。

## 0.5.1-dev 助手布局整理（沿用）

助手正文/输入统一13sp，标题小一档，系统字号缩放保留。输入框独占全宽，默认3行、最多8行增长并受动态高度上限约束，发送/停止移到下方工具栏。三个开场提示默认隐藏，点击「灵感」才打开选择面板；只追加当前草稿、不自动发送、不覆盖已有文字。其他页面主题与账号/审批协议不改。

升级和设备排版检查见 [0.5.1说明](docs/INSTALL_0.5.1.md)，实际构建证据见 [0.5.1验证报告](docs/verification-0.5.1.json)。

## 0.5.0-dev 模型渠道与独立对话（沿用）

新增多渠道/独立Key、对话历史管理、每段对话的模型和上下文、输入草稿与滚动记忆、思考能力控制及停止回复。旧数据迁移到schema2，原历史保留展示但不自动转发，私有授权重新确认。审批交接绑定job所有权，取消/失败保留未知写入事实；流式预览先脱敏，节流允许安全占位重写。不是通用秘密检测器，不保证识别任意编码。

本轮新增21项会话门禁/审批调度/恢复/安全预览回归。完整升级变化与真实验收步骤见 [0.5.0安装说明](docs/INSTALL_0.5.0.md)，实际证据见 [0.5.0验证报告](docs/verification-0.5.0.json)。不要卸载或清除数据。此版切换对话会中断旧模型续跑，不支持多段对话同时保留活动回复；草稿/滚动仅为页面实例内存状态。

## 0.4.0-dev 界面改版与登录（沿用）

蓝青主题、统一顶栏、发现搜索区、仓库卡片、助手输入区与设置分类已重排。设置中的 GitHub 登录分类可直接点选；支持限定仓库的个人访问 Token，以及需自行注册 OAuth App 的 Device Flow。没有内置 Client ID，不接收 GitHub 密码或 Client Secret。

请优先覆盖升级，不要卸载或清除数据。完整步骤、权限范围与验证边界见 [0.4.0 安装和 GitHub 登录说明](docs/INSTALL_0.4.0.md)。新版没有修改账号存储或工具审批协议；界面仪器回归需要测试专用运行器，不能启动真实控制器读取凭据或发起网络请求。

## 验证说明

核心测试包含真实 HTTP 协议的本机 MockWebServer 测试，不需要真实 Token/Key，也不会操作用户仓库。

0.8.2-dev 本轮核心 274/274、原生辅助单测 180/180 通过，均 0 失败/错误/跳过。最终 App 构建使用单 worker 和受限 JVM 内存；未变核心使用本轮先前完成的通过结果。主 APK、21 项仪器测试 APK 和独立 UI 预览 APK 构建成功，APK 签名、ZIP、运行时 assets 与源码一致性已核验；预览包的 DEX 与已测试开发包逐字节一致。仪器测试和真机视觉未执行，见 [0.8.2报告](docs/verification-0.8.2.json)。

0.7.0-dev 最终178/178原生单测通过，0失败/错误/跳过；未变核心274项沿用0.6.1，52个核心源文件和10个关键App源文件逐字节比对。主APK与18项Compose仪器APK构建成功，仪器尚未设备执行。固定语义文字色对最低日间4.61/夜间5.33，不等于完整无障碍认证，见 [0.7.0报告](docs/verification-0.7.0.json)。

0.6.1-dev 上一轮274/274核心、169/169原生单测全部通过，主APK与14项Compose仪器APK构建成功；仪器只编译未设备执行，真实目录拉取仍待验收，见 [0.6.1报告](docs/verification-0.6.1.json)。

0.6.0-dev 上一轮262/262核心、160/160原生辅助单测通过，均0失败/错误/跳过；主APK和12项Compose仪器APK构建成功，仪器未设备执行。含24项Responses与6项安全错误传递回归；用户实际新模型请求失败原因仍缺脱敏界面证据，见 [0.6.0报告](docs/verification-0.6.0.json) 和 [无回复排查](docs/MODEL_NO_REPLY_TRIAGE.md)。

0.5.1-dev 上一轮147/147原生辅助单测通过，开发APK和含10项Compose回归的仪器APK构建成功，仪器未设备执行；未变核心232项结果沿用0.5.0，worker/Python本轮未重跑，见 [0.5.1验证报告](docs/verification-0.5.1.json)。

0.5.0-dev 上一轮通过 **232/232核心测试、144/144原生辅助单元测试、27/27离线JS worker测试（0失败、0错误、0跳过）**。Core在首轮强制重跑后成功，最终构建沿用相同源码结果；App在最终稳定源码下全部重跑。开发APK和包含8项Compose回归的仪器测试APK构建成功，仪器回归尚未在设备执行。新增审批/取消调度测试使用生产pure reducer/owner与可控挂起点，不启动真实Android控制器或保险库。初始版本的113项结果保留在 [历史核心测试报告](docs/core-test-report.json)，不能当作新版报告。手机proot仅在显式`-PphoneProot=true`时给测试JVM启用官方套接字兼容实现，没有删除HTTP或授权断言。这不等于真实账号、模型服务、Keystore迁移或本地运行隔离已验收。

最早开发版的7项原生辅助测试与安装记录仅作历史参考，见 [初版安装与试用说明](docs/INSTALL_DEVELOPMENT.md)；本版以 [0.7.0验证报告](docs/verification-0.7.0.json) 为准。

没有连接实际账号和模型服务前，不能宣称线上集成测试通过；没有安装 APK 进行检查前，也不能宣称真机 UI 或后台能力已验证。
