# 设置分区说明

设置页现在明确分为三个保存区域：

## 模型配置

- HTTPS Base URL
- Model ID
- API Key
- 工具调用开关
- 保存模型配置
- 测试已保存模型配置
- 清除模型 Key

保存模型区不会提交 GitHub OAuth Client ID、兴趣、后台策略或 GitHub Token。

## GitHub 配置

- GitHub OAuth Client ID
- 私有仓库/Workflow 登录范围
- Device Flow
- 高级个人访问 Token
- 连接/断开 GitHub
- 保存 GitHub 配置

GitHub 登录和写入权限不等于模型读取私有仓库权限；私有模型上下文仍须单独按仓库与模型范围授权。

## 发现与后台

- 兴趣 Topic
- 允许后台继续
- 并行读取/构建策略
- 保存发现与后台配置

这部分不会保存模型 Key 或 GitHub Token。所有敏感凭据仍只进入加密宿主存储，不进入聊天历史。
