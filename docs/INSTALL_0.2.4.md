# 0.2.4-dev 真机兼容修复

这版修复 Android WebView 103 上 Python/WASM 的真实错误：Pyodide 的异步事件循环需要本地 `MessageChannel` 调度；此前隔离层把它误判为外部通信能力，导致 `MessageChannel is not a constructor`。现在只保留浏览器本地 MessageChannel/MessagePort 的品牌和回调能力，同时继续拒绝父页面通信、BroadcastChannel、Worker/SharedWorker、Service Worker、网络和持久存储接口。

0.2.3 真机 JavaScript 自测已成功；0.2.3 真机 Python 自测曾返回 CODE_ERROR。安装本版后请重新执行同一 Python 自测：

```python
from pathlib import Path
print('Python 真机自测', 6 * 7)
Path('result.txt').write_text('你好，虚拟文件', encoding='utf-8')
print(Path('result.txt').read_text(encoding='utf-8'))
```

预期是 `SUCCESS`、输出 `42` 和中文，并看到 `result.txt` 的虚拟文件变化；这次不会自动写入 GitHub。若仍失败，请把错误文本或截图发来。

本版 Node/固定 Python 核心测试通过不等于 Android WebView 完整安全认证。设备上的后台、取消、Keystore、GitHub账号和模型服务仍需单独验证。不要在聊天中发送 Token 或 API Key。
