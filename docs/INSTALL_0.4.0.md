# 0.4.0-dev · 清爽现代界面版

## 安装与数据

这是开发版，不是已完成全部真机验收的生产发行。请优先用同包名、同签名的新 APK 覆盖升级；不要先卸载或清除应用数据。若系统提示签名冲突，请停止，不要为安装而删除旧应用。卸载或清除数据可能丢失本机配置、聊天、草稿和操作记录。

本次没有修改凭据存储格式、GitHub API、模型协议、工具审批或私有上下文授权。没有替用户登录、安装应用或修改已保存配置。原有明确保存的壁纸取色偏好保留；新配置默认使用蓝青主题。想看到固定蓝青色，可在设置 → 关于 → 外观关闭「跟随壁纸取色」并保存。

## 界面变化

- 蓝青强调色、浅灰底与中性色卡片，同时适配系统深色模式；统一字重、行高、圆角和边框。
- 统一顶栏标题与返回入口，删除详情、设置、任务页重复的标题或返回按钮。
- 发现页分开关键词搜索、筛选和 Agent 深搜，支持键盘搜索；修复深搜按钮未执行回调的问题。
- 仓库卡片区分名称、所属账号、描述、元数据、Topic、推荐理由与操作区。所有信息来自真实状态，不添加演示仓库或虚构统计。
- 助手空白页增加三个引导入口，只填入输入草稿，不自动发送；输入区的操作和隐私提示分行，避免小屏挤压。
- 设置分类可以直接横向点选；模型、GitHub、发现、私有授权和关于仍独立保存。
- GitHub 登录区拆分连接状态、浏览器授权和可折叠 Token 登录，保留原有密码视觉隐藏、权限确认和停止授权入口。

## GitHub 怎么登录

本应用支持个人访问 Token（PAT）和 OAuth Device Flow，不接收 GitHub 密码，不需要 Client Secret。密码、验证码和设备 User Code 仅在 GitHub 官方页面输入，不要发到聊天中。

### 推荐试用方式：限定仓库的细粒度 Token

此方式不需要注册 OAuth App，也不需要填写 Client ID。

1. 在浏览器进入 GitHub → Settings → Developer settings → Personal access tokens → Fine-grained tokens → Generate new token。也可进入 https://github.com/settings/personal-access-tokens 。
2. 设置较短有效期；选择 Resource owner，使用 Only select repositories，仅勾选要试用的仓库。组织可能需要审批。
3. 先使用最小权限：仅查看指定仓库代码时，Metadata 为读取，Contents 选 Read-only。不需要为了登录就授权管理、删除或工作流写入。
4. 回到工作台，点顶栏账号入口 → 设置 → GitHub 登录。滚动到「个人访问 Token」，展开「使用个人访问 Token 登录」。
5. 只在「新的 GitHub Token」字段粘贴，点「连接此 Token」。应用读取本人资料验证后保存；显示已连接不代表全部仓库操作都有权限。

按要执行的功能逐项增加权限，而不是一次全开：

| 用途 | 细粒度 Token 中按需授予的权限 |
| --- | --- |
| 读取所选仓库文件、README、分支和提交 | Contents: Read-only（Metadata 读取） |
| 修改代码、创建分支、推送或同步 | Contents: Read and write |
| 创建 PR | 另加 Pull requests: Read and write |
| 查看 Actions 运行和日志 | Actions: Read-only |
| 触发、重跑或取消 Actions | Actions: Read and write |
| 修改 `.github/workflows` 文件 | 按需增加 Workflows: Read and write |
| 修改仓库管理属性 | 按具体操作增加 Administration 权限，不是登录必需 |
| 个人 Star 列表 / Star 和 Unstar | Account permissions → Starring 读取 / 读写 |

细粒度 Token 的仓库清单、Resource owner、组织策略和 GitHub 的功能限制可能使某些 Fork 或跨账号操作不可用。新 Fork 不会因为登录成功自动加入所选仓库清单。经典 PAT 也可输入，但 `repo` 是很宽的公私仓库读写范围，不建议作为最小权限试用方案。

### 浏览器授权：先注册自己的 OAuth App

当前开发版没有内置 Client ID，因此不是点按钮即可直接登录。

1. 打开 https://github.com/settings/developers → OAuth Apps → New OAuth App。不是 GitHub Apps。
2. 填写应用名称及有效 HTTPS 主页，按 GitHub 表单要求填写回调 URL，并启用 **Enable Device Flow**。本应用的 Device Flow 不使用 redirect_uri、不需要部署回调服务；不要填写 DSH 回调地址或把 Client Secret 交给应用。
3. 复制注册结果中的公开 **Client ID**，填入工作台「OAuth Client ID（公开值）」，点「先保存 GitHub 配置」。
4. 按需选择私有仓库或 workflow 范围，再点「浏览器登录（Device Flow）」。
5. 点「打开 GitHub 验证页（HTTPS）」，在官方网页自行登录，输入应用显示的 User Code，仔细确认请求权限。
6. 返回工作台等待轮询结果，直到应用显示实际账号资料和已连接状态。

**权限提醒：** 默认请求 `read:user + public_repo`，其中 `public_repo` 包含公开仓库写入和 Star，不是只读。开启私有仓库范围后使用 `repo`，涵盖公私仓库读写。`workflow` 用于修改工作流文件，不等于所有 Actions 操作都必须开启。GitHub 登录不是把私有代码发送给模型的许可，模型读取仍需另行按仓库与模型授权。

当前实现不自动刷新过期 OAuth Token。如果 GitHub 注册页提供用户访问令牌自动过期选项，需考虑过期后手动重新登录。断开本机连接不会撤销 GitHub 网站上的 Token 或 OAuth 授权；远端撤销须在 GitHub 设置中操作。

## 验证边界

本轮已强制重新运行并通过 220 项核心测试和 87 项原生辅助单元测试：0 失败、0 错误、0 跳过。开发 APK 与仪器测试 APK 构建成功，开发 APK 的 v2 签名、包名与版本已核验。新增 4 项 Compose 回归覆盖深搜点击、设置分类、Client ID 条件和助手草稿行为，已编译但未在设备执行；仪器测试运行器使用空 Application，避免启动真实控制器读取用户凭据或自动请求 GitHub。固定主题主要正文、辅助文字和强调文字的颜色对比度也进行了数值检查（不等于完整无障碍或真机验收）。

本轮没有安装新 APK、没有运行真机仪器测试，也没有真实账号或模型服务联调。不能用编译通过代替真机显示、键盘、Keystore 或后台验收。

## 官方参考

- PAT 创建、权限和限制：https://docs.github.com/en/authentication/keeping-your-account-and-data-secure/managing-your-personal-access-tokens
- OAuth App 创建：https://docs.github.com/en/apps/oauth-apps/building-oauth-apps/creating-an-oauth-app
- Device Flow：https://docs.github.com/en/apps/oauth-apps/building-oauth-apps/authorizing-oauth-apps#device-flow
- OAuth 范围：https://docs.github.com/en/apps/oauth-apps/building-oauth-apps/scopes-for-oauth-apps
