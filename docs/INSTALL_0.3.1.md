# 0.3.1-dev 设置分区版

覆盖升级同签名的0.3.0开发版，不要卸载或清除数据。

设置页已拆成互不混写的三个区域：

## 模型配置

Base URL、Model ID、API Key、工具调用开关、保存模型配置、测试模型、清除模型 Key。模型区保存不会提交 GitHub OAuth Client ID、兴趣或 GitHub Token。

## GitHub 配置

OAuth Client ID、Device Flow、私有仓库/Workflow登录范围、个人访问 Token、连接/断开 GitHub、保存 GitHub 配置。GitHub区保存不会提交模型 Key。

## 发现与后台

兴趣 Topic、允许后台继续、并行读取/构建策略，单独保存。这里不会写模型 Key或GitHub Token。

原有安全世代失效、Keystore加密保存、私有模型上下文单独授权仍保留。真实 GitHub/模型账号连接与后台行为仍需用户明天验收；本开发版不能据自动测试称真实服务全部通过。
