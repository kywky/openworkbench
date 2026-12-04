# 开源工作台实现进度（续作笔记）

用户已明确要求开始实现，存在 active goal，目标是完成真实安卓客户端，不是 HTML 原型。项目从零创建，工作名开源工作台。

## 最新：真机屏幕检查，用户接手测试（2026-12-04）

- 用户新授权“你自己测试我给权限”，新goal e4a9dae4做真机检查。已打开工作台，经受保护窗口handoff回到可读发现页。Android Shell工具started:false/errorCode:disabled，用户明确选“先只做屏幕检查”；目标已缩为屏幕验收，18项仪器未运行，不再请求开启/切ADB通道。
- 实际观察暖白发现页83个已加载项目与单层顶栏（s3/s4）；助手新顶栏、模型胶囊与旧503卡/随后已有成功回复（s8），后者不是本轮新发模型消息。
- 在原空输入框测试6行中文emoji、30行长草稿，回读一致；键盘下输入有界内滚、发送可见，底部导航隐藏，收键盘后恢复（s9–s14）。临时草稿已清空并回读确认，没有提交/模型请求。
- 任务页24任务/0审批/0草稿，任务/审批/草稿/本机可切，进入本机不自动执行，空代码运行按钮禁用（s15–s20）。只读任务收集9页18个去重文本，系统未接受最后滚动，不能确认到底；未观察置顶运行/排队，但不称完整后台验收。本机能力检查按钮已提交但未读取其异步结果，不能记能力检查通过。
- 仓库未连接GitHub，三集合空状态/连接提示可见，切Fork/Star后已恢复“我的仓库”（s24–s27）。公开morluto/rea详情元数据加载，固定标签栏可横滑看到Actions；README请求遇GitHub限流，未反复重试/继续数据请求（s29–s32）。未做Star/Fork/发布/登录等写入。
- 精确已安装版本尚未独立取得（About/设置受保护、Shell未启），只能说观察布局匹配新版；未读取或改Key。夜间切换需受保护外观页，handoff等待10分钟无回应，未获得夜间/持久化证据，不假称通过。
- 用户22:20明确“我自己来测试吧”，goal e4a9dae4已pause revision3/disarmed。停止所有手机动作，不再后台接管或请求Shell。夜间/版本/真实GitHub内容与仪器待用户自行验收，后续只按新指令恢复。

## 0.7.0-dev 全App B日间/C夜间改版（已交付历史）

- 用户明确不是只改助手，而是全App；已选B暖白茶绿+ C深海靛蓝夜间。新goal168f94bf active，范围全页面/弹窗/持久跟随系统/日夜切换、保留数据/协议/审批，不自动安装或真实账号操作。旧503报障用户报告已恢复，不再继续排查/归因。
- 基线从已校验0.6.1源码ZIP解到.ui-backups/before-0.7.0，不覆盖当前编辑。新增AppThemeMode SYSTEM/LIGHT/DARK，AppData只增可缺省themeMode；Theme完整B/C语义色和16/20圆角，旧壁纸字段保留但不覆盖B/C。Root按mode统一所有页、状态栏/导航图标；单行顶栏、助手历史/新建合并、去大头像、底栏紧凑且IME时让空间。
- 子77b2ce9e实际成功改并冻结SettingsScreens/AssistantPanels：5分区FlowRow，Token/Device授权分开但所有确认与停止保留；About主题三选一精准保存；渠道连接/模型两页与固定保存/取消栏；模型/历史固定搜索头及完整旧安全约束。
- 子006fa4ec误请求danger升级，第一次缺justification、第二次升级门禁拒绝，未实际写Repo。父停止该子，随后明确向人类申请主会话继续仅UI编辑，人类选“允许，仅修改UI”。父读完整883行后在主会话按重新授权重排Discovery/MyRepositories/Detail：独立搜索/筛选/深搜、集合前置/批量区、固定五tabs、overview三分区、条目/提交/Actions读写动作分层，保留全部callback和保护条件。
- 父完成Agent单层输入/模型胶囊/回复轻卡片；CompactFailureCard仅普通错误可折叠，unknown/inFlight始终完整警告。Tasks分任务/审批/草稿/本机，修复隐藏local_runtime记录，整合原检查/安装/运行确认与有界结果查看（既有RuntimeExecution不变）。WorkBench表单固定标题/按钮+滚动内容，仓库上下文搜索，DeepSearch与长Commit详情也统一布局。原生styles/day/night及launcher品牌色同步。
- 新AppThemeModeTest4/FailureCardPolicyTest2/RuntimeFormPolicyTest3共9单测；FullWorkbenchUiTest4新仪器，旧导航/协议/目录/模型Picker定位更新不删除行为断言。固定13语义色对最小日间4.61/夜间5.33；52 core源文件和10关键App凭据/权限/协议/执行文件逐字节不变，AppData仅加mode已比对。
- 首次job bash-e9b795eb32b84656 BUILD SUCCESSFUL4m24s/exit0已收。SDK核验脚本曾用sdkVersion断言失败，实际aapt2字段minSdkVersion，已查badging修正，26/35/包名/版本正常；首次APK/App178/原Core274核验通过。但之后DeepSearch/Commit细节已进一步统一，所以首次hash非最终交付。
- 最终job bash-651895dc3f5e4535 BUILD SUCCESSFUL/exit0已收，Gradle elapsed10h21m12s含会话暂停，不等实际计算耗时。最终App178/178无fail/error/skip；Core274未变源码沿用并52files哈希比对，18仪器只编译未设备执行。用户19:30“继续”时goal已active armed，resume提示already active，不改变目标；全部job已收无活动构建。只读Repo子恢复后已再次停止，不继续无关改动。
- 最终APK19484357bytes SHA83696e8c4f73ddaedf2a0cea05abebe4bdde616b50e9674e4a0011f1f11a67c8，v26/name0.7.0-dev/min26/target35、v2证书与0.6.1一致、真实日夜/全页/DeepSearch新类DEX、ZIP和5runtime assets源码字节核验通过。测试APK1053206bytes SHAe65ee5fb67f2d5b8f85f8a6612f0708852d8ec777dad15b6dc8a3b884c9c5f9f签名/测试类/ZIP核验。
- INSTALL0.7/verification0.7/README/验收清单已更新真实结果。新 `/sdcard/Download/DSH-Go/openworkbench-0.7.0-dev/` 导出主APK、212files源码ZIP、docs、仪器APK/校验清单；源码ZIP SHAdf0658df694aba86c59293582027e3ed201c15b3e298ec5d40efbf3104e26cb2逐文件回读一致，gradlew执行位保留，旧发布不覆盖。没有替用户安装/登录/真实模型或仓库写入；设备UI/键盘/持久主题/仪器仍待实际检查。开发/构建/交付scope完成，不声称全设备或线上验收通过。

## 用户报告回复恢复，转 UI 方案选择（2026-12-04，历史）

- 用户截图显示gpt-6.1-sol / any聊天HTTP503而目录可取；已说明目录可用不代表生成路由可用，未武断判Key错误。随后用户明确“现在好了，没事了”，要求停止该问题并给配色/布局方案。旧goal已complete（revision7）基于用户报告恢复与其结束排查，不宣称确认503根因或是App补丁修复上游。
- 本轮只做三套设计候选：A石墨极简（推荐，白灰+克制墨蓝，正文少套卡）、B暖白茶绿（柔和分区卡片）、C深海靛蓝（深色优先/代码层次）。共同合并双标题、单层输入区、小模型胶囊、保留3–8行增长和按需灵感，普通错误长解释可展开但关键未知写入/审批风险不隐藏。
- 已生成 `/sdcard/Download/DSH-Go/openworkbench-ui-proposals-20261204/`：UI方案对比.png、A/B/C独立图、方案说明.md。图片是概念/示例文案而非实际App或工具结果。PNG1800x1500已read_image核对；关键固定色对比度最低A4.99/B4.92/C5.96，不等于完整无障碍验收。
- Pillow只安装到新工作区.ui-proposal-tools-20261204用于绘制，AndroidCJK字体用于示意，未修改正式App/source、模型、凭据、安装或发新APK。用户选择后再实现；允许A布局+B配色等混搭。不自动继续改界面。

## 0.6.1-dev 模型目录拉取（已交付历史）

- 用户新增要求添加模型时能拉取服务模型列表，已明确实现显式拉取入口，不在开页/打字/保存时暗中发Key。目标已更新，仍包含实际无回复排查（模型页/失败记录尚未可读，不重复已取消导航）。
- 自动goal Round1先补AssistantFailurePipelineTest3，跨模块fake初轮/工具后失败持久显示及ds显示名不替代API ID；`bash-40d1f73108f2435f` App单测BUILD SUCCESSFUL58s/exit0已收。发布0.6 APK/源码哈希检查未改，不要求因测试重装。后用户新增列表功能。
- 尝试委派2fa499...失败无产出，glob确认core无ModelCatalog文件后父直接实现；该子无活动编辑。新OpenAiModelCatalogClient GET /models、HTTPS/512KiB/500候选、真boolhas_more/完整ID严格UTF8、顺序去重/无重定向auth retry和503重放/取消；12Mock tests。ModelCatalogSnapshot不可变，Keyecho ID拒绝，不猜能力。
- 新App ModelCatalogPolicy/Controller/Selection：临时请求toString脱敏、不借其他渠道Key，旧Key仅原地址且已绑定profile；新地址先填新Key或保存明确确认复用。模型列表只改编辑草稿，保留既有名称/能力，64项限额，导入工具/思考默认关闭。编辑URL/Key/协议、重拉/停止/关闭同步gate失效取消旧结果。核心/回调只返回ID与安全错误，目录不进模型聊天历史。
- MainActivity→SettingsCallbacks→ModelsSettingsPanel→ChannelEditorSheet实际接fetchModelCatalog；新增目录筛选/勾选/添加选中模型、停止，保存加载互斥。新增ModelCatalogPolicyTest6、ModelCatalogUiTest2（仪器只编译），App含新增Pipeline3预计169、Core预计274、仪器14，以实际结果为准。
- `bash-5a80d570e86145ed` BUILD SUCCESSFUL5m49s/exit0已收；实际Core274/App169全部0fail/error/skip，14项仪器只编译未设备执行。versionCode25/name0.6.1-dev，API和UI主链已实际编译。所有job已收，无活动构建。
- APK19418585bytes SHA4323bf36f4d18da87f5afc01656a5406a63a09628e1d67bf86bffd2f04498394，v2证书与0.6.0一致；版本25/包名、模型目录Core/Controller/Selection/Gate真实DEX、ZIP和5assets源码字节核查通过。测试APK1044714bytes SHA7b39c2d0e1deed3b5134c9e2e113a6e532723f2229e2eb9f1f51c057431ada29，测试类/签名/ZIP核查。
- 新 `/sdcard/Download/DSH-Go/openworkbench-0.6.1-dev/` 已导出主APK、201文件源码ZIP、docs和仪器APK/校验清单。源码ZIP SHAdffb9c76d462d19edabd3fe0df5aa793551f2c67f22e6a315c3ceebd1ce20c9a逐文件回读一致，旧发布不覆盖；README/INSTALL/verification/验收清单已更新。未安装或拉取真实服务，Agent未读真实Key。
- 交付后只读phone.screen返回本轮手机操作已被用户停止，没收到新界面内容；不再调用本轮手机工具，不换shell/ADB/vault绕过。实际ds模型无回复根因仍待用户开放可读助手/任务证据，不能以目录功能/离线测试称已解决。
- 自动Round2重新读goal/当前报告和校验清单，逐一确认44个交付文件、源码ZIP内201文件SHA全部一致，未新构建或发包。没有新的目标App模型/失败记录或恢复手机操作的人工消息，不重试旧取消导航、不反复索要手抄/Key。无活动job，goal仍active；缺少可读实际模型证据的条件已在Round1/2持续，尚未满足3连续goal轮次blocked要求。

## 0.6.0-dev 全局字体/失败原因/Responses（已交付历史，模型报障待证据）

- 用户依次要求全应用字体小一档、助手失败显示原因、实现Responses（用户写respond）、完成后排查新模型无回复直接结束。不应把旧版吞掉CLIENT_FAILED的表现当成已确诊某个服务/Key问题。
- 已将Theme统一正文13sp/辅助11sp/标题13–20sp，去除助手重复覆盖。AssistantFailurePresentation映射安全HTTP/网络/协议/服务失败/不完整分类；任务detail持久原因+unknown警告，聊天在对应用户消息下面展示失败卡，不把错误加入模型历史。guarded client保存脱敏localFailure覆盖宿主异常被Loop吞掉的情形。
- 606b32c2子代理core诊断已冻结：ChatNetworkIssue/ChatFailureDetails、Stopped.clientFailure与lastStop值传递、可信IOException类型映射；6新增core测试未构建。父新增PROVIDER_FAILED/INCOMPLETE_RESPONSE枚举。
- 859a431f子代理Responses已冻结：仅新OpenAiResponsesClient.kt、ClientTest12、StreamingTest12，共24Mock/fake测试，父已读417行生产和两份测试。store:false/完整可见input、平铺函数/exactcall_id、JSON/SSE、完整completed和一致性、限额/取消/无重试/stream参数明确拒绝后同协议兼容。某些推理模型需opaque reasoning续轮，本版明确不回传故不保证其工具续跑；不支持多模态/托管工具/后台/previous_response_id。官方参考见新说明。
- App新增ModelApiProtocol渠道缺省CHAT_COMPLETIONS、设置协议选择、ModelClientFactory，助手发送和模型测试实际接线；协议改变按connectionChanged轮换scope，旧授权失效。Responses禁thinking，Effort/默认可配。新增AppFailure7/Typography2/ModelApiProtocol4，共13单测；新增UI失败卡/显式协议保存2项，仪器总12只编译。
- 工程versionCode24/name0.6.0-dev；`bash-b522fd214e63488b` BUILD SUCCESSFUL5m53s/exit0已收集。实际Core262/App160全0fail/error/skip，12项仪器编译但未设备执行。两子代理inactive，所有job已收，无活动构建。
- APK19385821bytes SHAde8133a8eacf15098831fda81f6ba889453c9d41df9ce59429aabdd6f795d3ab，v2证书与0.5.1一致；版本24/包名/真实Responses+诊断+协议工厂DEX、ZIP和5runtime assets源码字节核查通过。测试APK1038141bytes SHAdc1ba8dfed8b1709c9366a833496a635fb0af640499b0b3cd551c16a2a96af9d验签/ZIP/测试类核查。
- 已更新README/INSTALL0.6/verification0.6/验收清单，新增MODEL_NO_REPLY_TRIAGE说明。新 `/sdcard/Download/DSH-Go/openworkbench-0.6.0-dev/` 交付主APK、191文件源码ZIP、docs、仅仪器测试APK与校验清单；源码ZIP SHA0e2a2af516578f849eab09955c24b8e081a60391e278cbed474a6bea57678c90，逐文件回读一致，旧包不覆盖。
- 按用户要求Responds后排查新模型：已证实旧Loop吞错误+聊天没失败卡并修；实际模型失败根因未确定。初始phone.screen无障碍未开，后用户明确打开并要求自己看；DSH界面不读，open工作台成功s2/s3均发现页。助手tap取消，handoff用户继续但仍发现页；更多菜单tap也取消。没有成功读取模型设置、失败任务或真实版本，停止进一步自动点击，不换shell/ADB/vault绕过。用户先说ds是显示名，后答准确ID也是ds，再要求自己看，所以不凭此猜官方DeepSeek或模型不存在。官网pricing已只读获取但未用于实际服务结论。
- 0.6全部产物已present，用户可覆盖安装但没有替其安装。当前需要用户手动进入助手/任务页后再读，读Key输入框禁止；不会继续让其反复手抄。goal仍含报障，尚未完成，不能宣称新模型根因解决；无活动buildjob、无真实模型请求/账号写入。

## 0.5.1-dev 助手布局（2026-12-03，已交付历史）

- 用户要求助手字体统一稍小、输入框更大且随内容增高、内置提示词默认不显示可展开。只改openworkbench原生助手，不是DSH自身UI。
- 已改AgentScreens局部Typography：正文/输入13sp、标题缩小，保留系统字体缩放和点击区；全宽OutlinedTextField默认3行最多8行，动态height cap按可用高度45%且96–240dp。模型上方、灵感/仓库/任务/发送或停止下方工具栏。空白页不再展示三张提示卡。
- 新AssistantPromptSheet按需底部展开，默认关闭且切对话重置；选择只追加当前草稿，保留原有文字，不触发宿主回调。新增AssistantComposerPolicyTest3，更新WorkbenchUiTest默认隐藏→展开→填草稿回归，AssistantInteractionTest新增2项灵感与输入框高度仪器回归。10项界面回归只编译，尚不运行真机。
- 工程versionCode23/name0.5.1-dev；`bash-1deaa8a9abc34083` BUILD SUCCESSFUL4m5s/exit0已收集，Core未变沿用232/App本轮147各0fail/error/skip，仪器10项编译但未设备执行。无活动job。
- 开发APK19353049bytes SHA256aed35e5451cb533de2c834696c3bb44fd0a444dfc4a1fb1036cf99f3bc4676da，v2证书与0.5.0一致，aapt2版本/包名、真实AssistantPromptSheetKt/ComposerPolicy等DEX定义、ZIP、5runtime assets源码字节核查通过。测试APK1034404bytes SHAbc1f133fdce9aecd87cc58ac8e1bde86503fdd466c9f84a17f7b13a4333fb097，签名/ZIP/测试类定义核查。worker和Python本轮未重跑。
- docs/INSTALL_0.5.1.md、verification-0.5.1.json、README和验收清单已更新真实结果。已新建 `/sdcard/Download/DSH-Go/openworkbench-0.5.1-dev/`：主APK、179文件源码ZIP、docs、仅仪器测试APK和SHA256SUMS。源码ZIP SHA91ea35d220eeee08e5ab4ec38e887d0c8ae32a4aa0b421947ad07c6727457385逐文件回读一致；旧发布不覆盖。没有安装、操作手机、读取真实凭据或请求真实服务，设备键盘/排版/增长/大字号和小窗仍待用户检查。

## 0.5.0-dev 助手收尾（2026-12-03，历史）

- 用户在新会话明确指定 `/root/workspace/openworkbench/` 继续，已读取本笔记全部、README、0.4安装说明、集中状态/验收清单和当前助手/控制层源码。未读取其他会话；项目 Git 尚无首个提交，全部源码为 untracked，不能用 git log 作为进度依据。现有 `.assistant-backups/before-0.5.0` 仅作对照，不覆盖当前源码。
- 当前工程 versionCode22/name0.5.0-dev，文档和旧APK停0.4。未交付改动：多渠道/准确模型ID/独立Key，schema1→2单一消息库迁移，独立对话/上下文/草稿/滚动，默认模型与当前选择分开，reasoning能力控制，同对话单续跑门禁和旧history provenance过滤。
- 首次强制回归 bash-a5618a8bafb84545 已收集 exit1：Core测试执行完成；App compile失败两处：saveModelChannel递归推断、AgentBridge旧DraftBundle?访问。已明确Unit返回与safe-call修复，不删校验。
- 只读审查子代理69b107f3发现并由父修复：审批handoff旧finally结束新resume/deny；native/deny取消不写终态；流式partial未脱敏。新增AssistantRunLifecycle/ContinuationJobOwner、StreamingCredentialPreview；全部finally有jobKey ownership，NonCancellable fail保unknown，startup/config invalidation结束悬空awaiting。进一步保留session.approvalIds覆盖remove-before-save取消窗口；cancel独立保存capturedIds，不覆盖已approved/rejected/invalidated。每轮stream独立throttle，新增acceptSafePreview允许脱敏缩短立即发布，原strict accept校验不删除。
- 第二次 bash-302d1128c8d14a0e exit1 已收集：App编译成功，140单测2失败（新fixture用了实时时钟、旧首用户标题fixture已经有A用户）。已固定fake createdAt100和首用户fixture前置条件，保完整相等/标题断言。期间代码被继续修正，所以此build不是最终稳定snapshot。
- 新增ConversationRunGateTest(5)、AssistantRunLifecycleTest(8)、StreamingCredentialPreviewTest(8)，覆盖真实pure reducer/owner与可控挂起点，不运行Android控制器/实际保险库。不是设备故障注入。Node worker27/27已本轮实际重跑exit0，不替代Android/Python烟测。
- `bash-fd50b1e6d64f4318` exit1已收集：正式APK生成成功，但仪器测试有无效assertDoesNotExist import。已仅移除import、保留断言。最终 `bash-5cfe85f0500d4244` BUILD SUCCESSFUL1m8s/exit0已收集：Core232/App144各23suite全部0fail/error/skip；Core沿用本轮首次强制重跑后的未变源码结果，App最终稳定源码全部重跑。Node27本轮重跑exit0。
- 开发APK19353049bytes，SHA256 d44f303eebd8408fa9bbd5b6271141b485f85361ae9a63598bdda6db277c2665；versionCode22/name0.5.0-dev/package核查，v2证书fee9603a39ae38bba928dbd2f96304265463f5b64550e65ad99fd980bf441517与0.4一致；真实DEX9新/关键类定义、ZIP和5runtime assets源码字节一致已核查。测试APK1032546bytes SHA f3220f23fe911990bd8a4a0f55b573226c32df4b1dd3e05fa95b7bde65114791，真实测试类/runner定义、签名和ZIP核查，含8项Compose回归但未设备执行。
- 已更新README、docs/INSTALL_0.5.0.md、docs/verification-0.5.0.json、验收清单；旧NIGHTLY归档标记。已创建新 `/sdcard/Download/DSH-Go/openworkbench-0.5.0-dev/` 交付主APK、175文件源码ZIP、完整docs、仅仪器测试APK和SHA256SUMS。源码ZIP SHA25678d68824ec30305b13f2bc31c6a9ba35b4c049f22bdeefcf433fb7ffbae62847；排除build/cache/local.properties/所有备份与真实凭据，ZIP逐文件回读一致。旧发布不覆盖。
- 所有buildjobs已收集，无活动job；只读子代理已完成，无编辑代理。没有安装/登录/远端操作；本轮未重跑固定Python烟测，不能把旧结果说成新增。0.5实现+离线验证+交付scope已完成，下一步待用户实际升级验收，不自动索要Key/Token或无限小修发包。
- 当前本会话goal目标只收尾0.5助手+离线验证+开发APK交付，不把真实模型/GitHub、Keystore迁移、手动cancel/background/完整隔离未验收说成全产品完成。

## 最新0.3.0集中交付完成（历史）

- 最终稳定源码job bash-de7db2cdfad34e1e Node27/27+固定Python生产worker smoke通过，GradleCore/App/assemble BUILD_SUCCESSFUL4m43s exit0已收集。XML汇总Core211/App70全部0fail/error/skip。
- versionCode11/name0.3.0-dev、v2证书SHA fee960...1517、ZIP/DEX新类+Runtime5assets source-byte equality+sixmanifestpins核查。新目录 /sdcard/Download/DSH-Go/openworkbench-0.3.0-dev/ 已交付APK19140057bytes SHA25673ca47aab7a19c716d552ca3ee87c5ba75fb3db48e9e5aa5071a5c7d3cb1974a，源码145files+SHAmanifest、功能升级说明、明日验收清单、验证JSON。所有旧产物不覆盖。
- 用户要求睡觉期间自主做实现已按scope完成集中夜间缺口收尾与交付；无phone/handoff/notify/账号索取。原todo四项已接近complete，最后根据goalread确认实现交付objective，不将真实服务/设备未验收误说全pass。
- docs/verification-0.3.0.json是真实新证据；NIGHTLY_IMPLEMENTATION_STATUS.md仍字面整合中（归档前未改，升级说明/验证报告优先），无需覆盖immutable源码包。次日新UI、真实模型/GitHub写、manualcancel/background/完整隔离仍待验收，明确不支持Node/shell/完整AndroidSDK。
- 目前所有代理inactive、无运行job。不要再无限循环小改发包或反复催用户测试；若人类要求继续测试则恢复相应goal/新验收scope。原完整客户端最初目标已缩为夜间实现+交付，真实验收不强行complete。

## 最新0.3.1设置分区版交付

- 用户要求 GitHub 与模型设置完全分开，SettingsScreen 已拆模型/GitHub/发现后台三块独立保存。模型保存只保留githubOauthClientId外的模型字段，GitHub保存只写OAuthID，发现保存只写兴趣/后台/并行；加密存储与安全世代失效仍保留。
- bash-52935d3b9b69447d BUILD SUCCESSFUL1m16s exit0；Core211/App70先前全部通过，设置源码 compile/test 编译成功。versionCode12/name0.3.1-dev，APK v2验签。首次导出脚本因非ASCII bytes literal语法错误未产生交付，第二次已成功。
- 已交付 /sdcard/Download/DSH-Go/openworkbench-0.3.1-dev/：APK19140057bytes SHA256 e40be3ae8e7f0bb5ab9c481098c1813607b651749e2b0e07c6ffb4828de277f4、源码、设置分区说明、升级说明、验证报告。旧版不覆盖。真实模型/GitHub未验收。

## 统一0.3dev最终构建

- bash-3d2bedae90584ba0 App整合test/assemble BUILD_SUCCESSFUL5m2s exit0已收集；所有子代理均freeze。Nativechild最后补forkcache atomic scopecheck、starclientcapture，父实际read过304lines；旧testbuild成功不是新版本号产物。
- 已升versionCode11/name0.3.0-dev。当前唯一job bash-de7db2cdfad34e1e：Node27全过、真实pinnedPython生产worker smoke通过（只宿主，不替代设备），随后Gradle core/appTests/assemble运行中。Core211稳定结果UPTODATE沿用，App新结果需XML实际汇总（预计70）。不能提前发旧0.2.8标签APK。
- docs/INSTALL_0.3.0.md已写集中整合功能/明确unsupported/明日验收，docs/NIGHTLY_IMPLEMENTATION_STATUS.md仍整合中需最终改。等jobexit0->metadata/v2certificate/ZIP/DEX新类/runtimeasset pins/testcounts/源码hashsnapshot->新0.3目录交付不覆盖旧。
- 原todo前两项completed，最后自动验证+交付inprogress。用户睡觉不phone/asks/notify/handoff。目标不是安全认证/真实服务验收，sourceimplementedfeature与pendingtest清单保持honest。

## 夜间原生收尾已落地

- child98e41已handoff并freeze，NativeOps remote/toggleStar/fork/rerun+newSnapshotPolicy/Test2。实际remote冻结authenticatedclient/account/epoch、repoID、branchbaseSHA前/后读取验证ref.name/typecommit/sha40，cancelrethrow。rerunprepare读取actualrunAttempt before_attempt；fork用frozenclient boundedGET poll+scopeguard，star后读取scopeguard，persistOperation新增expectedepoch/account/ui参数。
- 父阅读发现nativeIntent新prepare参数放call之后会把旧trailinglambda绑定错，于是已交换参数顺序 prepare默认在前、call最后，所有命名reruncall/prepare兼容。没有改远端语义/不删父comparemanual修复。
- 唯一当前job bash-3d2bedae90584ba0 :app:testDebugUnitTest :app:assembleDebug待收。所有子代理源码稳定。Core211已全过不用重复旧4fail。
- 索引counts预计App70（之前56+detailGate6+runtimepages2+manualdraft2+chatGeneration2+snapshot2，以XML实际统计为准），待编译结果可能漏别的。生产version仍0.2.8不能覆盖旧发布，统一0.3dev在稳定后升。
- 用户睡觉不phone/asks/handoff/notify，最终交付需功能矩阵、已知限制、明日真实服务验收。当前不宣称全部通过。

## 夜间Core211全部通过

- bash-b7d6f144468148ad :core:test BUILD_SUCCESSFUL3m26s exit0已收集；实际20个XML汇总211tests/0fail/error/skip，6collection+2commitdetailtests通过。生产core/models/tools已稳定。不要重复重跑旧4fail，已解决。
- 唯一仍编辑的child98e41nativeops已落remote冻结repo/account/client/epoch+repo_id/baseSHA前后读取，但toggleStar/fork/rerun还finalizing。父指出catchException吞cancel、ref需要targetcommit+40sha、unusedvar，已通知其修；子代理禁止Gradle/CLI，父负责最终compile。其handoff前不build其文件，勿覆盖父已改compare/manualvalidate。
- 当前无buildjobs；下一步child稳定后单个 :app:testDebugUnitTest :app:assembleDebug（所有App新tests包含DetailGate/RuntimePages/ManualDraft/ChatGeneration/NativeSnapshot），修失败再0.3dev完整checkpoint。
- 用户在睡觉，不phone/handoff/notify/账号配置。Goalrev26max70active，priority产品实现+自动验证+统一交付。文档NIGHTLY_IMPLEMENTATION_STATUS仍写整合中，不能提前称完成。

## 夜间App编译通过/Core重跑

- bash-76df6bdd072a43fd :app:compileDebugKotlin/:app:compileDebugUnitTestKotlin BUILD SUCCESSFUL6m30s exit0已收集（首轮跨module smartcast2处已修），但新Native子代理未handoff所以不是最终snapshot。
- 唯一当前job bash-b7d6f144468148ad :core:test，重跑已修的4collectiontest；生产Corefilesstable，预期211tests。先收，不重复。
- 父新增SettingsScreens页面底部显示当前PackageManager已安装versionName+package，避免只凭apps包列表猜版本，未另build；生产build仍version0.2.8，统一0.3dev未发布。
- 98e41nativeoperation子代理仍running，已催bounded稳定handoff，父不动NativeOps remote/rerun/fork/star。其完成后全套core/app+Node+Python smoke+assemblefinal，做产物/功能矩阵再交付，不逐小修发包。
- 用户睡觉不phone/notify/handoff/asks；目标rev26max70active。不要用缺真机当实现阶段block。

## 夜间状态更新

- 7f27仅测试修复已freeze：4newcollectionroute断言现在exact2GET validate+execute相同route/query，不取消重验证；当前coretools/models source稳定，待全套rerun。
- f73已freeze，最后recommendation rerank真实UI更新也加了。父手动editoldstringnotfound是因为child已改，不是未修；现Controller744lines，detail+library/discoverygates原子cacheguard都在。
- 当前唯一buildjob bash-76df6bdd072a43fd compileDebugKotlin/compileDebugUnitTestKotlin仍进行中。子98e41nativeops修复仍running，其他childinactive。父不能改其Native remote/toggleStar/createFork/rerun。Corefirst211/4fail旧结果别当final。
- 已新增docs/NIGHTLY_IMPLEMENTATION_STATUS.md作为整合中功能矩阵，不称自动验证通过；最终统一0.3dev不每小修发包，用户休息零phone/asks/notify。

## 夜间首编译失败已定位

- bash-c46a44fe959f4224全套buildexit1已收集：Core211测试4NEWcollectionfail，其他207通过；Appcompile2跨模块nullable smartcast失败CommitDetails.patch/RuntimeScreen.file.content。父已localval修2处，未删功能/断言。
- Corecollectionfail原因：forkraw_pagination当次build源码动态旧artifact（source已新增要rerun）；owned/starred/privateStarred tests用single()期待1GET但validate+execute原有重验证设计真实2GET。已让7f27只修tests断言确切2相同route+page/header，不弱化executor重验证或只last。child在改测试，等stable后全套rerun。
- f73Controller全量已freeze，setCollection现在changed会invalidate+清对应cursor+refresh第一page，query/filterloadingflags已重置，rerank后真正repaintdiscoveryItems guarded。父不改其代码，详情/分支/列表racegates原子cachechecks要后review。
- 唯一当前job bash-76df6bdd072a43fd :app:compileDebugKotlin :app:compileDebugUnitTestKotlin，验证2smartcastfix+全部app测试编译。别重复compile。源码仍0.2.8未发夜间改。
- 新child98e41a3f...ownsNativeOperations remote/toggleStar/createFork/rerun ONLY，修nativeverificationrepoID/beforeAttempt/finalBranchSHA/postaccountchangeguard及NEWpolicytests，preserveparentcompare/manualpatch；暂不改其文件。其他childd682/f73stableinactive，7f27只newtests修复。
- 用户睡觉不phone/handoff/notify/asks，目标rev26max70active。最终统一0.3dev待全部稳定/回归，旧产物不覆盖。

## 夜间首次整合build

- 当前唯一buildjob bash-c46a44fe959f4224 :core:test :app:testDebugUnitTest :app:assembleDebug，正compileCore。先收结果，不重复。父已要求7f27freeze，d682freeze。
- d682CommitDetails已补showCommitDetails(repo,sha) frozen40sha/responseexactsha/epoch/initialdialog+cancelrethrow，LazyColumn所有返回files可查看，无永久take12/300cap。CoreGithubCommit.files additive +2fixturetests，父UI已wireMain/Repo/WorkbenchDialogs。
- 7f27Core list_my_repositories.collection新增owned/forks/starred+6tests已stable，forkrawpage元信息加raw_pagination。build开始后minorrefinement发生，下一轮需确保compile对应最新source再rerunup-to-date验证，别称一遍已严格stable。
- f73Controllerdiscovery/library仍在修：父指出setCollection invalidate(library)却retainedcursor旧token导致后续loadmore拒绝（需rebind或freshrefresh）；recommendationsrerank没发UI；query/filterinvalidate loadingflags已改false。等child实际修改stable后再收编译/重跑（第一次build可能source动态，不作为最终交付证据）。父不覆盖其ownedfunc。
- 所有新增不升版/不交付小包，用户睡觉不phone/asks/notify。最终统一0.3dev，旧0.2.8保留。新DeepSearchReview/RuntimeArtifactViewer/ManualDraftPolicy/ChatHistoryGeneration等父完成未验证，可能compileerrors要先修。

## 夜间整合补充

- childf73详情+branchpagination完成后已追加collection/discovery reqgatefix，仍running不动Controller该段；parent新WorkbenchDialog.DeepSearchReview type用fullyqualifiedSearchFilters，CommitDetail variant已加。
- childd682CommitDetails初稿没fetch且只前12files/不准确300cap，父已要求补showCommitDetails exactsha/epoch/initialdialog guard、全部返回files可见、去掉未证实数值cap，仍待stable。CoreModels.files已加/2fixturetestsourcewritten未跑。
- child7f27Coretoolscollectionowned/forks/starred implementedwaitingtestsstable；forkscanpartialrawpage需明确扫描metadata，privatewithholdingpreserve；父不改toolsource。
- 父新增ChatHistoryGeneration+2tests接AgentBridge begin/accepts/committed/invalidate，网络looprun锁外，新send supersedes旧pending历史但UI保留；需编译+整合并发review（sharedmemory mainDispatcher，不全局blocking）。
- 上游Comparisonviewer已加API返回files/patch可读，明确可能省略/截断；Nativecomparecapturebranch+initialdialog+epochguard已fix。RuntimeTextPages+2tests/ManualDraftPolicy+2tests新增。未导出/自动应用虚拟文件。
- 当前全部夜间code仍未build，尚无job，等3childstable然后单次Gradle完整验证。用户休息别phone/handoff/notify；最终统一发0.3dev。

## 夜间实现进展

- 用户睡觉“不打扰完成可实现部分”仍最高要求，无phone/asks/notify；Goalrev26active max70。当前不发小包，统一完成功能后0.3dev。
- 需求audit132df已完readonly。关键缺口已分工：f73e...完成详情requestgate+BranchPagination并交接后又接Controller DISCOVERY/LIBRARY staleepoch/query/collection/cache/cursor+个性化rerank fix（正在做，父不动这些func）；7f27db5a...正在Coretools实现list_my_repositories.collection owned/forks/starred+tests（只tools文件）；d682a0da...正在CoreModels GithubCommit.files+GitHubfixture tests+NEWAppCommitDetails（只这些）。不要多个代理覆盖同文件。
- 父已加WorkbenchDialog.CommitDetail(repo,sha,value?,loading,error)、DeepSearchReview(query,filtersFullyQualified,epoch)。RepoScreens.onLoadMoreBranches/onOpenCommit hooks已接MainActivity;HistoryBranches PageFooter实button;CommitEntry Diffbutton. WorkbenchDialogs新CommitDetailContent/dialog +DeepSearchReview调用，等待NEWfile子代理完成才可编译。
- 新RuntimeArtifactViewer.kt paged全有界文本及RuntimeTextPages split unicode安全+2tests；RuntimeScreen支持完整stdout/returnvalue与每个虚拟变化file.content查看，不再只列路径。没有自动应用/export/push。
- AgentBridgechatMutex已缩到组装会话历史，loop.run在锁外；每个send ++historyVersion占世代，旧completion不覆盖新history，避免长tool/blockmodel阻塞普通聊天。尚未编译/新增并发unitpolicy覆盖待补。
- ActionLogs成功/error currentDialog===initial &&securityEpochguard，Nativecompare也initialidentity+epoch+frozenbranch/取消rethrow，关闭窗口不再late reopen。ManualDraftPolicy+2tests提前30KiB before/after严格UTF8/NUL/title校验已接NativeOperations.saveManualDraft，knowncredentials guard保留Core仍authoritative。
- 新DeepSearchReview.kt实现可编辑需求/lang/stars/topic/license/date/fork/archive/sort条件预览，确认后调用模型，不影响普通freechat；controllerchild将deepSearch改为打开Dialog无立即发送。模型真实conditionenforcement依然工具host/readscope，不能声称已验证搜索结果。
- 所有夜间新改未编译/未发布，version仍0.2.8（切勿overwrite已交付目录）。无buildjob；等各childstable后单个Gradle core/appTests/assemble，修compile失败再全统计。父可继续独立有用工作但避开ownedfiles。

## 用户睡觉/无人介入实现（最高优先）

- 人类明确“能做的都做完，明天再测试，要睡了”。Goal已actionedit rev26 activearmed,max70：无需用户介入的实现/缺口修复/编译/自动回归/统一交付，绝不phone/handoff/索要凭据/通知/反复安装，待真机测试留明天。不要再因为phone没开而blocked。
- Round28job bash-d09213ca14d94b8b BUILD_SUCCESSFUL59s exit0已收集；ModelCredentialClientTest7/7（initialzero/clienterror/cancel passthrough/actualAgentLoop）报告已read，App总56预计。生产0.2.8未改的当时无需小包。
- 现两子任务：132df307-b107-4d90-8d02-c4c8ec1262ad read-only requirement/productgap audit（不改）；f73e0b82-396c-45ed-be21-02f559fb93e0 owns ONLY WorkbenchController DETAIL openRepo/selectBranch/readme/contents/history/actions+newDetailRequestGate/Test，修过期响应/branch/path/account/ABA+pagination/errorguard。父不动其controller段，等handoff再编译。
- 父已改ActionLogs.kt：每次dialog捕获initial对象identity +securityEpoch，loadsuccess/error只在current===initial&&epoch不变才更新，避免dialogABA/账号后回写。尚未编译，可能nullable smartcast需编译修。
- 夜间新改未升版本（仍0.2.8），不覆盖已交付包，等功能整体完成再统一0.3dev+自动回归/交付，不每小修发APK。当前无buildjob，等子代理输出时继续独立有用工作。

## 之前Round28客户端失败路径

- 静态读实际controller确认revokePrivate -> invalidateSecurity -> epoch+agent.invalidate清history/取消会话，再撤scope，未发现需要改生产代码的私有授权缺口。
- phone.screen仍无障碍未连接（连续Round27/28），无真实模型配置可验证，未反复handoff/不换shell绕过。
- 仅ModelCredentialClientTest新增3方法initialSensitiveRequestNeverInvokesDelegate/transportFailurePropagatesWithoutRetry/cancellationPropagatesWithoutRetryOrFakeResponse，旧4方法完整AgentLoop/wrapper保持。expectedApp56。唯一job bash-d09213ca14d94b8b :app:testDebugUnitTest待收集，不重复构建；无需新APK，生产0.2.8未改。

## 之前Round27验收清单

- phone.screen实际返回无障碍服务未连接/系统关或启动中，不读屏不操作不换ADB/shell。不要反复handoff催赶确认。
- 新docs/ACCEPTANCE_CHECKLIST.md已写，分已观察证据与待验收：先无账号cancel，再用户自己配置模型两轮普通completion、公开tool、GitHub私有grant、用户指定测试仓库一次明确远端写、后台/网络存储隔离。每项写通过/失败准则和不可夸大边界。
- 生产代码和已交付0.2.8不变；无新APK无需升级。未获真实Key/账号验收，不称全部完成。目标activearmed；如后续同一设备阻断持续3轮且确实无独立实现剩余，按goal策略再报告blocked，当前不提前停。

## 之前Round26完整Agent循环回归

- 新增ModelCredentialClientTest两个真实AgentLoop集成测试（仅fake模型delegate，不是线上）：safe工具result保持tool_call配对并两轮完成；含已配置Key的toolresult在第二次实际clientdelegate前停止，sent1/executed1/CLIENT_FAILED，不自动重放。
- 前job bash-defb86b8fe944bf3恢复后unknown且XML仍只有旧2tests，没假称通过。ps确认无旧build后重跑 bash-a0323d39d3894513 :app:testDebugUnitTest BUILD SUCCESSFUL1m5s exit0收集；XML ModelCredentialClientTest4/4（包含2新AgentLoop测试）无fail/error/skip。
- 仅测试文件新增，App总预期53；生产源码/已交付0.2.8APK未变，无需发布另一个小包。当前无buildjob。0.2.8仍需真实模型completion和GitHub配置验收，手动cancel/后台未证实。

## 之前0.2.8交付

- bash-16fe6947e61243f3 BUILD SUCCESSFUL in7m19s exit0已收集。App51/51无fail/error/skip，v2签名、metadata code10/name0.2.8、ZIP/DEX ModelRequestCredentialGuard核对通过。
- 已交付 /sdcard/Download/DSH-Go/openworkbench-0.2.8-dev/：APK19058137bytes SHA256b3184c7346f9a3f46a97d6df169358a2babed89b17ad9c19049e2e159e33ab3a，源码、升级说明、验证报告。替代0.2.7非Serializable历史检查错误；逐字段检查+每次实际client.complete前wrapper重查。Core203/Worker27本次未改沿用前证据。
- Round24慢构建查ps/jps发现若干旧Java GradleDaemon资源占用，但未确认无任务/未杀。jcmd当前daemon5424线程报告 .toolchains/build-thread-5424.txt，诊断job bash-3fc45d41b5054fe8 exit0已收集。不自动pkill/结束其他任务。最新build已完成，无运行job。
- README实现状态已更新真实已观察device启动/Python虚拟文件/超时恢复；真实模型completion/GitHub账号写/后台/手动cancel仍NOTverified。目标保持active；别因App51测试称全端到端通过。

## 之前Round22客户端调用链

- Round21 job bash-77a27e4b15d444a1 BUILD SUCCESSFUL exit0已收集（新增3policytests阶段App49，没发包）。
- ModelRequestCredentialGuard.wrap(ChatClient,secretsProvider)接实际AgentBridge credentialClient，外层仍foreground/session.current；每次delegate.complete前读currentKeys并检查。新ModelCredentialClientTest2个suspendwrapper测试普通请求真调用delegate/secret工具followup不调用、动态Key变化重检，expectedApp51。NativeHeader不扫描（合法认证），仅payload数据。
- versionCode10/name0.2.8-dev替代0.2.7可能Completed运行时序列化错误；升级说明docs/INSTALL_0.2.8.md已写。当前唯一job bash-16fe6947e61243f3 :app:testDebugUnitTest :app:assembleDebug待收集，不重复build。0.2.8未交付，新包必须新目录不覆盖旧。
- 不读真实Key/不发真实线上请求；真实模型completion仍待验收，mockdelegate不称上线通过。手机手动cancel仍NOTverified，别无限重复handoff。

## 之前Round21模型发送路径修复

- ReadactualChatProtocol发现ChatMessage非@Serializable，0.2.7新增AgentBridge Completed调用appJson.encodeToString(result.messages)可能运行时抛Serializer notfound（编译/纯policy tests未覆盖）。已修为新ModelRequestCredentialGuard逐条检查messagecontent/toolcallId/approvalPayload +toolname/description/schema，不序列化ChatMessage。
- Guard也接每次guardedClient.complete BEFOREactualnetwork，对每轮工具调用后续上下文检查，防止仅完成后查history而遗漏同轮回传。providerAuthHeader不作为payload检查（合法modelkey要header认证），不读取/输出真实Key。
- 新3方法ModelRequestCredentialGuardTest，覆盖roles/escapedtoolhistory/definitions/普通协议不变，预计App49。唯一job bash-77a27e4b15d444a1 :app:testDebugUnitTest待收集，不重复。不发布/不覆盖0.2.7；当前源码version仍0.2.7，新修复如发布需0.2.8并提醒已有用户升级。
- 无手机新动作，手动cancel/真实模型completion仍未验证。后续应补入真实Agentbridgeguard integrationtest而非只policy，避免再漏runtime类型。不要把0.2.7当全部完成。

## 之前0.2.7凭据加固交付

- Round20用户说可以读后打开App、进入任务页s73：顶部completed/下方timed_out，无可见cancelled；不宣称cancel通过，不再重复让用户赶确认。设备安装版本不由apps推断。
- CredentialTextPolicy已有raw+decodedJSON keys/values/nestedJSON检查、短nonemptyKey、24层/10000节点预算和JSON parse前1MiB/语法深度预检；redact raw替换后还有encodedKey则整段隐藏。AgentBridge Completed.history含配置Key则清空wirehistory。不是通用secretscanner，不解任意base64/加密。
- bash-32f3720df56a4c5e :app:testDebugUnitTest/:app:assembleDebug BUILD SUCCESSFUL exit0收集；App46/46无fail/error/skip。Core203/Worker27本轮未改。versionCode9/name0.2.7-dev已v2验签/ZIP/DEXCredentialPolicy核对。
- 已交付新目录 /sdcard/Download/DSH-Go/openworkbench-0.2.7-dev/ APK19058137bytes SHA2564ad32bb6cbc97b2b98207735d8aeb0b5f7ca9a80be369c197fed1d7c91c689a7，源码/说明/报告齐。旧包不覆盖，无运行job。
- 未验证：手动cancel真实终态、后台、真实GitHub认证写入/模型completion、完整device隔离。真机Python/JS和超时后恢复已有证据。目标仍active，不应当作全部完成。

## 之前Round18与设备交接

- 用户已明确0.2.6安装；读屏可见发现81项目，精确安装版本仍未从系统独立确认。打开App偶有安全窗口必须handoff；随后更多操作被用户取消，未重试绕过，已handoff请手动进入离线解释器但returned仍发现页s66。60秒UI/cancel未验收，不虚构通过。
- 第一轮credential job bash-1b2f7dc1a1064902 BUILD_SUCCESSFUL exit0已收集（Contains/history3tests阶段）。随后补CredentialTextPolicy.redact：raw包括短Key替换，剩余escapedJSON含Key则整段隐藏；NativeOperations.redactKnownCredentials已统一。新增第4个redact测试，expectedApp45。
- 当前唯一job bash-3a7e862992944866 :app:testDebugUnitTest 在跑；先收结果，不重复。源码仍version0.2.6但交付APK不含credential新改动，后续如发布必须0.2.7新目录不覆盖。无已配真实Key被读/输入。

## 之前Round17凭据过滤

- 0.2.6已交付且暂无用户安装反馈，手动取消仍NOTverified。当前不再盲目重复手机确认。
- 新CredentialTextPolicy递归检查JSON解码字符串/键/嵌套encodedJSON，nonempty短Key也保护；超24层/10000节点failclosed。不泛解base64/任意编码，不称通用secret detector。
- NativeOperations.containsConfiguredCredential改调用新policy，覆盖工具参数/输出/草稿；AgentBridge Completed history若序列化后含已配Key则清空wire历史，避免下次模型调用带回凭据。显示文本redact原阈值还未统一（待review），不要宣称所有脱敏完成。
- 新CredentialTextPolicyTest3方法，expectedApp44。唯一job bash-1b2f7dc1a1064902 :app:testDebugUnitTest待收集；不重复build。尚未升版本/发新APK（现源码仍0.2.6但已交付APK不含新policy，不覆盖）。需看真实编译/测试结果修失败再发布。

## 之前0.2.6取消复测准备

- 用户已安装0.2.5，真机s49/s59已确认新记录在前、running条目置顶且只有running有取消按钮，timed_out无按钮。docs/device-cancel-attempt.json .sourceFixDeviceVerified=true；实际手动取消流程到了确认页但最后timed_out，不称取消通过。
- Round15新增RuntimeTimeoutChoice choices10/30/60秒，默认30秒，validate不接受其他值且受RuntimeLimits最大60秒限制；RuntimeScreen chips传到requestLocalRun frozen RuntimeRequest，确认页明确秒数。Agent工具上限/执行器机制未变。2个App回归写好，预计App41。
- versionCode8/name0.2.6-dev。bash-601ff0e3d74a4735 BUILD SUCCESSFUL exit0已收集；App41/41无fail/error/skip，metadata/DEXRuntimeTimeoutChoice/ZIP/v2签名核查通过。已交付 /sdcard/Download/DSH-Go/openworkbench-0.2.6-dev/ APK19041757bytes SHA2566e8c29f9e26b851f1d7626beb05eece167301c542b09731de5f24fbe89909958及源码/升级说明/报告。Core203/Worker27此次未改沿用先前通过。无运行buildjob，旧包不覆盖；新时限UI/手动cancel仍需用户升级真机复测。
- 使用60秒窗口继续真机cancel，phone confirmation必须handoff，不绕过。网络/持久存储/后台/真实账号及模型仍待验证。目标activearmed不complete。

## 之前0.2.5任务UI修复

- 真机Round13无限while循环实际TIMED_OUT id d67fa14bffdb；随后短脚本SUCCESS after-timeout42 id8f7b015e72de。docs/device-timeout-recovery.json已记录。没测准确时间/renderer机制，不称完整隔离认证。
- 手动取消尝试newPromise未及时取消，任务先timed_out；docs/device-cancel-attempt.json保留为NOTverified。真机发现任务最旧优先、新任务难找、timed_out还显示请求取消。
- 已新增TaskPresentationPolicy(.canRequestCancel白名单活动状态/.displayOrder活动优先+新任务优先)，AgentScreens两处任务列表绑定+不再用旧terminal黑名单。3个App测试已写，versionCode7/name0.2.5-dev。
- bash-119e9158ca244b21 BUILD SUCCESSFUL exit0已收集。App39/39无fail/error/skip；已核metadata code7/name0.2.5-dev、v2签名、ZIP/DEX TaskPresentationPolicy。0.2.5已交付新目录 /sdcard/Download/DSH-Go/openworkbench-0.2.5-dev/：APK19041753bytes SHA256080964d0359c1b79382fa555700c09f146225a984202ed079b405d0d7f8225e1、源码、说明、验证报告。Core203/Worker27此次未变沿用先前通过证据。taskUI与手动cancel仍待设备升级复测。无buildjob/代理在运行；旧文件不覆盖。
- goal activearmed，真机phone已可用但confirmation需handoff；不绕过安全窗口。当前手机任务列表旧数据保留，随后升级0.2.5才复测实际手动取消。

## 最新0.2.4与真机Python复测

- 0.2.4 code6修复真实WebView103中Pyodide browser scheduler需要MessageChannel而被seal拒绝。只恢复Worker内本地MessageChannel/MessagePort，锁定构造器/原型，继续拒绝parent post/BroadcastChannel/spawn/network/storage。Node27/27、Core203、App36以及固定Python smoke通过；0.2.4目录已交付，APK19041753bytes SHA256449cd1e9d46f50f8d9fb2b7c3e10eccf4777382a22d4e5cfaa3cbc33544ddd98。
- 真机已可操作：API33，com.google.android.webview103.0.5060.129；发现加载79公开项目，助手无需仓库可进入（模型未配置）。此前JS console1+1 SUCCESS输出2。
- Round12真正Python复测SUCCESS！s13结果a968e66013a0，stdout Python真机复测42 /你好，虚拟文件，WRITE result.txt变化1，未写GitHub无OSexitcode；任务页s17显示completed。证据docs/device-python-retest-0.2.4.json。旧CODE_ERROR仍保留不删。apps仅证实包存在，不可由apps宣称精确安装版本（此前模型误称确认0.2.4，证据已纠正）。
- 期间phone无障碍关闭/安全窗口曾阻断，用户已开启并handoff完成确认，不绕过安全页。运行确认仍phone工具要求handoff，需用户点一次后继续。
- 当前真机在任务页s17（可能过期先screen），后台/无限循环cancel/完整storage/network边界/真实GitHub认证和模型completion仍未验证。目标保持active，尚未完成。无buildjobs。后续继续具体设备测试，别再次只索要开启权限或重复已修MessageChannel。

## 之前0.2.3交付

- Core最终branchguard源已加：tracked()durableledger后、started前对sync_fork/dispatch_workflow再次GET准确branch/checkedRef/baseSHA+mayShare，变动则Rejected CONCURRENT_UPDATE无POST；读取失败在started前Rejected，记录拒绝结果失败conservativeUnknown。REST仍非atomicCAS。
- childa7只加16回归测试，初编译2assert JsonElement vsJsonObject?推断失败，已改expected.jsonObject vsassertNotNull(actual.body)精确比较，未删断言。
- 最新全套BUILD_SUCCESSFUL bash-d29afa35c7dc4d86 exit0已收集；Core203/203、App36/36全过，Worker24之前不变。APK版本code5/name0.2.3-dev已v2验签+ZIP+DEX final_branch_guard验证。已交付新目录 /sdcard/Download/DSH-Go/openworkbench-0.2.3-dev/：APK19041093bytes SHA256 ed31a9c199a64dfca121bec7baf5a0c6a3b4448e176af92b1eec79740bbfbde8、源码109files、说明、验证report docs/verification-0.2.3.json。所有旧包不覆盖。
- CurrentruntimeREADME已补真实cancelAndWait/terminal APIs、quarantine、own-viewproof、START2MiB和storage+CSP规则。未删除unused旧RuntimeLifecyclePolicy，别自动回退或覆写新RuntimeStopPolicy。
- 目标最新rev10active/armed（Round6），真机实际Keystore/Webview/runtime/cancel后台/真实GitHub模型仍未反馈，手机操控关闭不换ADB/shell绕过。源与开发包已完成上述功能和测试，不称全部验收完成。无运行buildjob/子代理active。

## 之前0.2.2交付

- 用户继续后已resume目标，最新goal rev10 active/armed，旧blocked条件是手机操控关闭、没有真机/真实服务反馈，未解决但仍做本机长期使用改善。
- 新LocalCleanupPolicy(+23测试)及Native cleanup入口已完成；App36/36全部通过，原Core187/187和Worker24/24未变。bash-9cbe4940be834bf3 BUILD SUCCESSFUL exit0已收集。
- 新Policy预览candidateIDs/entityHash/payloadHash/dependencyHash，apply状态锁内重验，只清预览中仍符合条件记录；活动/未知/待授权/未证实停止结果保留，operation归档只删完整内容不删ID/审计字段。RootController调用排除cleanup-preview/local-cleanup自身job，fresh agent.activeRunIds+activejobs+runtimeKeys。
- 已验签并交付 /sdcard/Download/DSH-Go/openworkbench-0.2.2-dev/：APK19041093字节 SHA256 9b9ba08771a8f8a6ded40eda5fa82ae89aa78056fdf07bf150e7966fc9622373、源码107文件、升级说明、验证报告。versionCode4/name0.2.2-dev。0.1/0.2/0.2.1产物都不覆盖。
- 新文件LocalCleanupPolicy/Test/Controller、Model?（先前Key复用已在0.2）；MainActivity/WorkbenchDialogs新清理入口、AgentBridge.activeRunIds getter。Runtime数据及原始仓库不自动删。源码尚未真机验收，不标Goal完成/安全认证。
- 原子旧子代理会因humancontinue自己恢复，已interrupt旧runtime3d817；旧GitHub3a072只read-only并已停。当前所有子代理inactive、无buildjob，不自动改其原ownedfiles。后续先检查实际文件/状态，不把旧notes成功/失败当现状。

## 目录与工具

- 工程：/root/workspace/openworkbench
- 需求基线：/sdcard/Download/DSH-Go/github-android-design-v0.2/需求与交互草案.md
- 本机 ARM64 Ubuntu；原本无 JDK/SDK。
- 已安装 OpenJDK17、curl/unzip/zip、qemu-user、libc6-amd64-cross/libstdc++6-amd64-cross。
- apt 的 JDK 后安装因缺少 /usr/share/man/man1 失败，已补目录并 dpkg --configure -a 成功；DNS 已核查可用，不需要再修改 /etc/resolv.conf。
- 已哈希校验安装 Gradle8.11.1 和官方 Android CLI12.0，SDK platforms;android-36/build-tools;36.0.0 安装完成。
- 工具目录：/root/workspace/.toolchains
- Gradle CLI：/root/workspace/.toolchains/gradle-8.11.1/bin/gradle
- SDK：/root/workspace/.toolchains/android-sdk
- JAVA_HOME=/usr/lib/jvm/java-17-openjdk-arm64
- GRADLE_USER_HOME=/root/workspace/.toolchains/gradle-user-home
- 官方 Gradle 大包重定向 GitHub TLS 超时，改用 Huawei mirror，仍强制官方 SHA256 f397b287023acdba1e9f6fc5ea72d22dd63669d59ed4a289a29b1a76eee151c6。
- 官方 aapt2 x86经QEMU运行已实测 version 成功。
- AGP对override路径要求以 aapt2 结尾（已 javap 核实），正确启动器 /root/workspace/.toolchains/aapt2-compat/aapt2。不要再用 aapt2-on-arm64 作为 override。
- GradleWrapper已从官方Gradle生成并放进项目。CLI正确参数是 --gradle-distribution-url，不是 --distribution-url。

## 当前构建命令

```sh
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-arm64
export GRADLE_USER_HOME=/root/workspace/.toolchains/gradle-user-home
/root/workspace/.toolchains/gradle-8.11.1/bin/gradle --no-daemon --max-workers=2 \
 -Pandroid.aapt2FromMavenOverride=/root/workspace/.toolchains/aapt2-compat/aapt2 -PphoneProot=true :core:test
```

所有bash需直接danger-full-access并中文理由；每个结果查exit code；不要用shell cat/grep/find代替read/grep/glob。文件搜索 glob basename *.kt 可正常使用。

## 已写源码

- Root/settings/core/app Gradle脚本，.gitignore、local.properties（排除提交）、GradleWrapper。
- App Manifest、主题、图标、network-security、禁用backup/extraction。
- AppData.kt：设置/凭据/仓库整理/聊天/私有授权/草稿/任务/待确认记录。
- EncryptedStore.kt现为单一VaultEnvelope加密原子保险库（vault-v1.enc），配置/模型地址/Key/状态共同提交；有旧版分文件校验迁移，损坏不会覆盖。Credentials新增随机modelProfileId，scope绑定连接代次。Controller同一锁提交GitHub凭据与验证账号、丢弃旧账号迟到响应；密码不入UiState或saved-state。仍需AndroidKeystore真机验证。
- core/github：真实REST/OAuth Device Flow，metadata分页，严格 Completed/Accepted/Unknown/Rejected，Fork只读验证，Git批量commit保留100644/755，拒绝symlink/submodule/truncated trees，nonforce refs、真实actions常用接口。
- core/agent：OpenAiChatClient真实非流式HTTP、消息/工具协议、AgentLoop可自由聊天/精确授权/独立pending continuation。
- core/safety：RepoPath/BranchName/ApprovalScope/Authority/PayloadHash/TaskLifecycle。
- core/discovery：SearchFilters、公开兴趣排序、维护指标pushedAt、分类、私有历史排除，5测试。
- 原生RepositoryScreens.kt + MarkdownContent.kt由子代理编写，见下一节。

## 已验证 / 未验证

- Core生产Kotlin源码已编译成功。
- 首次test compile失败仅GithubDeviceAuthTest.kt:59 listOf类型推断，父代理已修为 listOf<GithubDevicePollEvent>(...)，断言未删除。
- 首次完整执行74个测试：38通过，36个HTTP测试因MockWebServer关闭队列超时而失败（不是可忽略失败，仍须重测）。实际报告指出@After shutdown；独立SocketProbe复现默认JDK17 NioSocketImpl在proot关闭后accept线程不退出。-Djdk.net.usePlainSocketImpl=true独立实测关闭1ms成功。
- 已在core/build.gradle.kts添加显式 -PphoneProot=true 才启用测试JVM兼容模式，断言全部保留；新完整测试实际通过74/74（0失败、0错误、0跳过），Gradle exit0。已从9个JUnit XML核对统计并保存 openworkbench/docs/core-test-report.json。该参数不改变正式Android网络实现。
- 已新增 MainActivity、WorkbenchApplication、TaskService、WorkbenchController、NativeOperations、AgentBridge、WorkbenchDialogs；原生屏幕已绑定真实功能。修复WorkbenchDialogs.kt:48漏掉的FormDialog闭合后，:app:assembleDebug与:app:testDebugUnitTest实际成功（bash-3e0f13768eba40fa exit0）。
- Core tools39测试，总113/113核心测试通过；AppHelpersTest 7/7通过，0失败/错误/跳过。
- APK v2签名已用apksigner验证，包名dev.openworkbench.android，minSdk26,target35，0.1.0-dev；ZIP完整且DEX实际包含MainActivity/Application/TaskService/Controller/Bridge定义。
- APK源路径app/build/outputs/apk/debug/app-debug.apk，18681113字节，SHA256 cb1e56b5e402a10f759d225c6bddb940f2923dffb7a9272c0394426776e2d44d。
- 已发布不可覆盖的0.1开发版目录 /sdcard/Download/DSH-Go/openworkbench-0.1.0-dev/：APK、源码ZIP（62个源码文件，排除cache/build/local.properties/signing）、安装与试用说明、验证报告；docs/native-build-report.json记录证据。
- 真机启动/Keystore/后台与真实账号仍未验证；本地执行未实现，批量整理/完整Actions原始日志/方便核查界面待补齐。目标未完成，继续active。

## 活跃任务与子代理

- 当前没有运行的构建/下载job。旧bash-8cdd已失败且在恢复后unknown job，故以源码错误和新验证为准；新bash-3e0f13768eba40fa成功已收集。Python资源bash-4fc8dd5dec804666成功已收集。不要重复启动旧job。
- Core新增工具39测试，全体113/113已实际通过，bash-08338aacf6cf4cad exit0已收集；docs/core-test-report.json已从10个JUnit XML更新核对113/0/0/0。
- 构建自动安装了SDK build-tools35.0.0、platform-tools37.0.3；override仍用aapt2-compat/aapt2包装SDK36官方aapt2，成功通过资源处理阶段。
- Subagent f074ab49-8ee8-46c8-90fe-91886f33c40b已完成本地运行研究，未修改项目/执行任务；见对话完整交接，当前所有子代理inactive。
- 下一阶段本地执行建议Python/Pyodide WASM +浏览器JS，不冒充Node/shell/JDK。API30+确保WebView进程隔离（26–29部分低内存32位设备会in-process）；每task WebView不等于独立renderer，worker先terminate、API29+ renderer watchdog fallback须处理所有onRenderProcessGone。主AppVault不能暴露给JS，AssetLoader只给验证runtime文件，未知URL返回明确拒绝，不网络fallback；输入/输出只用有界消息/虚拟FS，结果不可信且文件应用再确认。
- Android target>=29禁止execve可写app-data ELF；不要用下载chmod/proot当安全解决。现代native方案须签名APK/JNI组件且separate UID，仍不能说proot或独立目录是真沙箱。
- 已从官方npm固定完整性值校验Pyodide0.27.7包到 /root/workspace/.toolchains/pyodide-0.27.7/，6核心文件总13863019字节；候选manifest含逐文件SHA256。该版本实际是pyodide.asm.js（不是最新asm.mjs），勿盲套最新载入方式。资源尚未入App，更未宣称运行能力。可用Node做可信静态smoke test，再实现浏览器安全worker与installer。
- 证据链接：https://developer.android.com/about/versions/10/behavior-changes-10.md ; https://raw.githubusercontent.com/chromium/chromium/main/android_webview/renderer/README.md ; https://pyodide.org/en/stable/usage/downloading-and-deploying.html ; https://registry.npmjs.org/pyodide/0.27.7 。Root .toolchains/prepare-pyodide-assets.py脚本只是构建缓存准备，metadata license MPL2需保留和源代码获取说明。
- 子代理 3a072229-d192-449d-884a-083de1d9d013：core/github完成，29测试。可send_message修Github专项编译/测试问题；已告知不要重复修改父代理修的测试行。
- 子代理 4f085ace-0ef7-471d-a14d-b65c39357c96：core/agent/safety完成40测试；原生 RepositoryScreens.kt（约710行）、MarkdownContent.kt（约297行）已完成源代码并交接，当前inactive；尚未进行app编译/真机验证。可send_message修UI专项编译问题，重新委派后不能同时编辑其文件。

## Repository UI 接口（阅读实际文件后连接）

- DiscoveryScreen(DiscoveryUiState,DiscoveryCallbacks,modifier)
- MyRepositoriesScreen(MyRepositoriesUiState,MyRepositoriesCallbacks,modifier)
- RepositoryDetailScreen(RepositoryDetailUiState,RepositoryDetailCallbacks,modifier)
- RepositoryCardUi(repository,reason,starred:Boolean?,decoration,channel?,busy)
- RepositoryLoadUi(loading,error,fromCache,fetchedAtLabel,hasMore,loadingMore,pageLabel,incompleteResults)
- Detail默认overview，支持README/code/history/actions，所有操作回调交由主机，不能把按钮回调未接线称成功。
- MarkdownContent(markdown,onOpenHttps,modifier,maxCharacters=100000)，CommonMark原生Compose，literal HTML、不自动图片、HTTPS回调。

## Round2 本轮最新追加（优先于上面旧状态）

- 源码versionCode=2/versionName=0.2.0-dev。已接上真实批量选择/本地分组备注置顶、Actions步骤/原始日志、单项只读核查/放弃跟踪。
- 新Core GitHub jobLogs安全两跳（token不入CDN、signed URL不公开）、ReconciliationResult只读证据已编译；原始日志8测试通过、reconciler12测试通过（修了JUnit表达式返回Unit）。
- RuntimeCore/Manager/Installer与app assets/runtime已实现，app-shipped6文件固定SHA，API30+真实provider/renderer和READY能力检查才运行；缺弃用MULTI_PROCESS bit时只作trusted probe，explicitfalse不fallback。
- 新RuntimeExecution队列/RuntimeTaskService specialUse、RuntimeScreen、RuntimeTools已接RootController/AgentBridge复合工具（run_javascript/run_python/install_python_core），get_runtime_capabilities实际检查不是固定false。虚拟输出不自动应用仓库、OSexitCode一直null，SUCCESS不是tests passed。后台关闭时停止虚拟执行；系统后台仍待真机验证。
- Node worker15/15实际通过；真实固定CPython3.12.7核心smoke通过；SAME-REALM production worker post-seal PyProxy/Unicode/MEMFS smoke通过，报告 .toolchains/pyodide-0.27.7/sealed-worker-smoke-report.json。
- 实际smoke发现Error.stackTraceLimit和冻结继承constructor阻断FFI，已用数字私有accessor+original writable prototype-slot shadow-safe accessor修复，prototype ROOT/ctor仍frozen，global refs与nonces保留。不要退回全freeze导致Python不能运行。原始伪浏览器VM补API后有一次进程exit0但异步未完成，没算通过；采用SAME-REALM Node bootstrap验证freeze，仍不证明Android加载/沙箱。
- 最近构建bash-bc3884506ec24e84 exit1已收集：Native app生产Kotlin编译成功，但Core149测试中RuntimeReadyParserTest.kt:21失败（serializer接受worker:"true"）。其他148通过；Apphelper10/assemble阶段因Core失败未完成。不要发布旧build outputs APK当0.2。
- 子代理3d817f91-775a-4163-bc7a-fda442bdbaf8已修Core RuntimeJsonChecks严格primitive：READY exact keys/真实boolean，Wire/Result actual scalar types，不移除断言。新增3测试，预计Core152。所有子代理inactive，源代码稳定。
- 最新唯一build job bash-7fc4a2f37a5a47df，:core:test :app:testDebugUnitTest :app:assembleDebug，正在完整复验0.2；先job_output收结果再修失败，不重复启动。
- app production上次已编译，Core旧149只有 quotedboolean test失败；新严格检查待此次结果。不要把仍在输出目录中的旧0.1 APK当成0.2，必须验证版本/签名。
- docs/LOCAL_RUNTIME.md已写真实使用/限制/验证说明；RuntimeNode worker15/15、CPython可信2个unittest+Unicode/VFS、实际SAME-REALM worker post-seal烟测已通过，都不等于Android运行/沙箱真机验证。
- Node15、Python成功smoke各job已job_output收集。当前没有运行build/downloadjob；上面旧job状态可能已恢复失效，以本段为准。
- mcp phone apps exact package查询被拒：手机操控在DSH设置关闭；不换Androidshell/Ubuntuadb绕过。用户可手动安装已发布0.1做启动检查，真机状态未验证，不当作Goal blocked（仍有可推进工作）。
- app新增：BatchOrganizePolicy(+3 tests)、OperationInspection、ActionLogs、RuntimeExecution/Screen/Tools/TaskService。源码读后测试。
- 必须注意后续核查：RuntimeTools install READ path只inspect，不能偷偷下载；runtime返回给模型preview限制2k每项，files<=24KB，真实完整有界结果加密本机存储。Loop RUN取消需用实际远端op账本判断，不要把仅虚拟任务说成远端已写/回滚。
- Core报告JSON目前仍113旧通过统计，等149全过再更新；0.1发布产物不可覆盖。0.2若成功需重新验签/DEX入口/包版本/资源pin、发布新目录及支持矩阵，仍需手机实测。

## Round4 最新（先读此段）

- 已发布0.2修正版仍不覆盖。现增加未发布的Agent原始CI日志工具read_action_log，由child68faf6c7...完成，仅Core tools definitions/executor+新GithubActionLogToolTest22tests。校验不下载日志，冻结repo/run/job成员身份read_log phase，执行重核身份后single jobLogs fetch，私有grant-only先行，单次16KiB UTF8输出且完整1MiB扫描凭据后再截断，保持总JSON60KiB。
- 当前Core187测试旧run186过1失败，bash-e8cc616dcf7c479f exit1已收集。新strictSchema... expected0requests actual5：确切疑因JsonPrimitive.long接受指数1e3后再通过HTTP身份验证才Denied（run2请求+job3请求），并非schema/分页完全缺失。
- child68已完成narrow修：read_action_log专用early positiveInteger，nonstring primitive [1-9][0-9]* +String.toLong+现有range，run/job/page/per_page BEFOREhost.resolve任何HTTP，断言保留并每invalidID即时0HTTP检查。source已stable，当前唯一build job bash-d33871ad548f4615重跑:core:test，先收集结果，不重复build。
- 上个完成日志工具source/22tests所有新功能都未入已交付0.2APK；全187通过后才app构建/0.2.1版本新目录发布。
- child完成后单个Gradle :core:test，实际全过才能 :app:assembleDebug；当前无运行buildjob。0.2已交付APK/source99files和proof不可覆盖，新小功能如发布用0.2.1版本新目录。
- README状态已从旧0.1更新0.2本地run/批量/日志，但Core旧113验证段仍需统一更新165已交付/187新结果；源代码版不可夸已真机认证。
- 手机操控依然在DSH关闭（上次policyerror），不切adb/androidshell绕过。仍未真实账号/模型服务/Keystore/Webview后台验收。目标保持active，不能因正在修newtests即block。

## 最新交付（优先于旧状态）

- 已将审查修复后0.2原生APK/源码/升级说明/验证报告发布到 /sdcard/Download/DSH-Go/openworkbench-0.2.0-dev/，不覆盖0.1。APK19666934字节，SHA256 59af87c5bf88c5d428d651aa3d7f4029c26ec1ef434aea9ae1125e20399c7455，源码99个文件。
- Core165/165、Apphelper13/13、Node24/24全部通过；实际固定Python post-seal worker烟测通过。apksigner v2、版本code2/name0.2.0-dev、ZIP/DEX入口、Runtime assets与源码字节一致已复核。docs/verification-0.2-post-review.json记录最新证据。
- 最近原生编译失败是savePreferences递归lambda推断，已显式Unit修复，之后app:testDebugUnitTest/assembleDebug成功。旧job在恢复后unknown，以JUnitXML、metadata和APK验证为准；目前无运行build/downloadjob。
- 用户问预计多久已说明修改本轮完成，真机跑稳还需1-2轮检查，不承诺具体完成时间。用户已收到0.2文件；目标仍active/armed，get_goal最近rev6。真机/实际Key/Github服务/后台仍未验收，手机操控关闭不切通道绕过。请后续以真实用户反馈继续，不把构建验证说成sandbox认证或完整Node/AndroidSDK。

## Round3 静态审查修复（旧详细状态，问题已修）

- 0.2上一完整构建成功：Core152/152、Apphelper10/10、Node15/15；APK18972257字节 SHA256 945734f9345fb76f7f104cfe5dcfccdf162cf9d1d50dd85fd4b510fdc0c4f359。docs/verification-0.2.json已写，但没有发布0.2（审查后需重建，旧报告SHA会过期）。
- Focused reviewer21cc5afa...发现4条需修：OPFS navigator.storage.getDirectory未关（IndexedDB原始祖先getter位置未Android验证，不称已证实）；renderer A丢失不能finish不同/未知renderer B；有效decoded输入转义后>1M被bootstrap静默丢弃；caller cancel不能无条件保存已停止而忽略manager实际终止结果。
- 原child3d817报告失败后又自行恢复编辑，已interrupt停止避免重叠。新独立child23dbcf7b...只管worker/bootstrap/Core RuntimeModels/tests，child0d298bbe...只管manager/RuntimeExecution/StopPolicy/tests，均完成handoff（23当前在修Node一条失败）。父不要同时编辑其ownedfiles。
- 23修存储/原型槽位、OPFS/IDB/cache/cookie/legacy和Worker/serviceworker原始入口，不可封闭原始描述符则执行前failclosed；worker RESPONSE CSP worker-src none由manager已加。保留原型shadow-safe freeze/数字Error.stacktrace；SAME-REALM实际固定Python修后smoke成功（bash-e645337792af4d54 exit0已收集）。
- START现在独立2MiB上限 RuntimeLimits.MAX_START_MESSAGE_BYTES +RuntimeValidation.validateStartMessage EXACT serialization。result仍1M。manager前dispatch检查，bootstrap边界同步。转义U+0001回归已过。
- 0d修Task.released/terminal不同于resultDeferred；只自身ACK/自然结果/自身onRenderProcessGone/没dispatch证明可destroy&free。terminate accepted非proof；unconfirmed quarantine sticky 保留view/listener/reservation。每个其他Sibling发自己的stop/watchdog不bulkfinish。新API suspend cancelAndWait(id,timeoutMs=2000)、hasPendingTermination、terminalResult、awaitTerminalResult；NativeCallerNonCancellable保存真实终止结果，未证实继续holdsemaphore/runtimeKeys等待晚到proof，不合成已停止。
- 新Core RuntimeStopPolicy+10测试，wire+3，App ModelConnectionPolicy+3tests，预期Core165+App13（以实际报告为准）。父Controller加新服务复用旧Key确认，现文件未再次编译。
- 新Node24测试实际23通过1失败：trusted main starts one private worker... worker.test.cjs:410 .every(denied) false；失败bash-0eea23d6342c42a4 exit1已调查/收集，已发child23修每个原始spawn/proto/serviceworker入口与errorprefix，断言不能删除。parent不得提前称Node全过或发布。
- 当前无运行build/downloadjobs，只有child23源代码小修。其handoff后Node24+SAME-REALMsmoke+单个Gradle :core:test :app:testDebugUnitTest :app:assembleDebug，随后重新验签/包版本/RuntimeCSP/测试/审查验证再0.2发布新目录；0.1保持不变。
- 当前permission最新danger-full-access且审批never，不要传sandbox_permissions/请求escalation（老AGENTS直接danger已被runtime新快照覆盖）。手机操控仍关闭，不切Androidshell/UbuntuADB绕过；真机需用户手动反馈或明确开启。

## 下一阶段重点

1. 收集并修core tests，查看JUnit XML统计实际通过数。
2. 阅读RepositoryScreens公开类型，编写WorkbenchController/WorkbenchApplication/MainActivity/TaskService并接真实数据。
3. 发现普通列表只能调用GitHub，不自动用模型；兴趣profile输入公开Star+Fork，排除private。
4. 自由聊天无需仓库/任务表单；OpenAI config需用户在App内填Key/model/baseURL，纯聊天先可工作。模型不支持工具时明确反馈。
5. 实现真正GitHub主机工具：schema参数验证、private repo/modelScope授权、local draft+Diff、单次精确发布确认、原生Fork/Star/settings/actions等。
6. 模型或GitHub账号变化必须使旧pending/私有上下文授权失效，保留历史展示也不能自动把旧私有工具内容发新服务。
7. 所有远端写请求先持久化操作ledger；取消/进程死/超时未知不得自动重放。Fork只读核查ready；Actions Accepted只是命令接受。batch commit有attemptedSha可只读核查，REST并非绝对CAS。
8. App本地工具链是独立难点。当前Ubuntu中的SDK只用于构建APK，绝非App已具备本地执行。不要把同UID独立目录/PRoot叫安全沙箱，必须保护主App凭据。
9. 构建与检查APK（apksigner/aapt2），最后才让用户安装/配置凭据进行真机核查，密钥不进聊天。

Goal保持active，尚未达成，不应complete或blocked；仍有大量可推进工作。不要忙轮询/睡眠，不重复正在运行的构建。最终产出放 /sdcard/Download/DSH-Go/，不要覆盖旧文件。
