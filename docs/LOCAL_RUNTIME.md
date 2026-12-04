# 本地运行：离线解释器，不是完整系统开发环境

本模块实际执行浏览器 JavaScript 与固定 Pyodide 0.27.7 的 CPython/WASM。它不提供 Node、shell、PRoot、Docker 或 Android SDK，也不因为打开了某种仓库就保证能构建它。

## 使用

从更多菜单进入“手机离线解释器”。先检查实际设备能力，Python 需要单独安装固定核心资源（13,863,019 字节）。安装文件会核对 App 内固定的大小与 SHA-256，不使用运行时可替换的同源哈希旁文件。

也可以在助手里直接提出运行需求。模型可调用 `run_javascript` / `run_python`，但执行前必须确认准确的代码、虚拟文件与超时范围。`install_python_core` 只安装资源，不授予脚本联网权限。

JavaScript 的虚拟文件 API：

```js
console.log(1 + 1);
const text = workspace.readText('input.txt');
workspace.writeText('output.txt', text.toUpperCase());
workspace.listFiles();
```

Python 的文件位于虚拟 `/workspace`，不是手机目录：

```python
from pathlib import Path
print(1 + 1)
text = Path('input.txt').read_text()
Path('output.txt').write_text(text.upper())
```

文件输入 JSON 示例：

```json
{"input.txt":"hello"}
```

执行后展示实际解释器状态、stdout/stderr 和明确的虚拟文件变化。变化不会自动写回 GitHub；应用到原始仓库仍需准备草稿、审阅并准确授权。`SUCCESS` 只表示解释器返回，不证明测试覆盖或测试通过；没有启动 OS 进程，所以退出码保持 null。

## 能力范围

初始支持：纯 JavaScript 表达式/脚本、Promise 最终表达式、虚拟 UTF-8 文本处理、Python 标准库与适用纯 Python 逻辑。

不支持：Node `require/process/child_process`、npm/pnpm 生命周期脚本、原生扩展、任意 C/C++/Rust/Go 构建、JVM/Gradle/aapt、Docker、POSIX 子进程/套接字、手机文件系统或任意网络。标准库也有 WASM 特有限制，错误必须按实际状态报告。

解释器输入有文件数量、UTF-8 大小和最长运行时间限制，输出也有界；超时/取消/代码错误不会自动应用部分文件变化。浏览器内存额度不是 OS 级硬隔离保证，内存过量仍可能造成 renderer 被系统终止。

## 隔离

- App 仍可在 Android 8+ 安装，但运行器只在 Android 11/API30+ 且通过实际来源消息、provider、renderer 与必要 Web API 检查的设备开启。旧 provider 缺少能力时拒绝运行，不冒充可用。
- 用户代码只在新 Worker 执行，不能访问主页面 DOM、Java 原生接口、App Key 或保险库。
- 原生资源拦截只提供准确的验证运行器文件，未知和外部地址返回明确拒绝，不回退联网。禁用文件/content URL、外部导航、权限请求、持久 DOM 存储等。
- 不把模型/GitHub Key 或环境秘密注入 Worker、Python globals、虚拟文件或 stdout。只有本次明确授权的 UTF-8 虚拟文件进入解释器。
- nonce、准确来源与一次结果约束防止混淆和重放，不证明用户程序输出可信。所有结果/文件变化仍是不可信数据，不能据其文字授予更多权限。
- Worker 终止优先；必要时结束 native renderer。多个 WebView 可能共享 renderer，结束它会取消相关兄弟任务，每个 view 都处理 renderer-gone，不能把 WebView.destroy 当作已停止恶意代码的证明。
- 用户选择后台继续时使用明确用途的离线 CPU 前台服务；系统仍可能中断。前台暂停模式离开 App 时停止虚拟执行，不影响已经发出的 GitHub 写入，也不自动重放。

## 已做验证与待验收

构建侧已校验官方固定包，可信 CPython/WASM 核心自测通过。实际固定核心经生产 Worker 的同一 JS 域冻结保护后，PyProxy 转换、Unicode、MEMFS 文件变化自测通过。生产 Worker 的 JS/VFS/消息/原型保护测试也已执行。

这些是构建侧测试，不等于 Android WebView 的实际加载、取消、后台或 sandbox 已真机验证。发布前仍需安装新版 APK 检查 provider、断网、无限循环、取消、renderer 崩溃、兄弟任务以及私有结果处理。

## 来源与许可

Pyodide 包未修改，MPL-2.0 与 Python PSF 等许可说明随运行器 `NOTICE.txt` 提供；App 自编 Worker/bridge 独立于包。固定包来源：

- [官方 0.27.7 包元数据](https://registry.npmjs.org/pyodide/0.27.7)
- [Pyodide 0.27.7 对应源码](https://github.com/pyodide/pyodide/tree/0.27.7)
- [Pyodide 部署说明](https://pyodide.org/en/stable/usage/downloading-and-deploying.html)
- [Python/WASM 能力限制](https://pyodide.org/en/stable/usage/wasm-constraints.html)
- [Chromium WebView renderer 模式](https://raw.githubusercontent.com/chromium/chromium/main/android_webview/renderer/README.md)
- [Android10 可执行文件限制](https://developer.android.com/about/versions/10/behavior-changes-10)

相邻目录或 PRoot 不是安全沙箱；target>=29 的 App 也不能把下载到可写数据目录的 ELF 改执行权限后直接当作现代本地环境。
