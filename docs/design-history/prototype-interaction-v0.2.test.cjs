'use strict';
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const assert = require('node:assert/strict');
const { JSDOM, VirtualConsole } = require('./prototype-check/node_modules/jsdom');
const html = fs.readFileSync(path.join(__dirname, 'github-android-prototype-v0.2.html'), 'utf8');
const source = html.match(/<script>([\s\S]*?)<\/script>/)[1];
new vm.Script(source);
const results = [];
function fixture() {
  let next = 1;
  const timers = new Map();
  const errors = [];
  let networkCalls = 0;
  const vc = new VirtualConsole();
  vc.on('jsdomError', e => errors.push(e.message));
  const dom = new JSDOM(html, {
    url: 'https://prototype.invalid/', runScripts: 'dangerously', pretendToBeVisual: true,
    virtualConsole: vc,
    beforeParse(w) {
      w.scrollTo = () => {};
      w.setTimeout = fn => { const id = next++; timers.set(id, fn); return id; };
      w.clearTimeout = id => timers.delete(id);
      const blocked = () => { networkCalls++; throw new Error('Unexpected network attempt'); };
      w.fetch = blocked; w.XMLHttpRequest = blocked; w.WebSocket = blocked; w.open = blocked;
    }
  });
  const w = dom.window, d = w.document;
  const s = w.eval('state');
  const click = selector => {
    const el = d.querySelector(selector);
    assert.ok(el, `Missing element: ${selector}`);
    el.click();
    assert.equal(errors.length, 0, errors.join('\n'));
  };
  const fill = (selector, value) => {
    const el = d.querySelector(selector); assert.ok(el, selector); el.value = value;
  };
  const flush = () => {
    let count = 0;
    while (timers.size) {
      if (++count > 100) throw new Error('Timer loop');
      const [id, fn] = timers.entries().next().value; timers.delete(id); fn();
    }
    assert.equal(errors.length, 0, errors.join('\n'));
  };
  assert.equal(errors.length, 0, errors.join('\n'));
  return { w, d, s, click, fill, flush, close: () => dom.window.close(), getNetworkCalls: () => networkCalls };
}
function test(name, fn) {
  let f;
  try { f = fixture(); fn(f); assert.equal(f.getNetworkCalls(), 0); results.push({ name, passed: true }); console.log('PASS ' + name); }
  catch (e) { results.push({ name, passed: false, error: e.stack }); console.error('FAIL ' + name + '\n' + e.stack); }
  finally { f?.close(); }
}
function showTaskPreview(f) {
  f.click('[data-act="nav-agent"]');
  f.click('[data-act="chat-tools"]');
  f.click('[data-act="chat-task-example"]');
  f.click('[data-tool-plan] summary');
}
function taskReady(f, delivery = 'local') {
  showTaskPreview(f);
  f.fill('#task-delivery', delivery);
  f.fill('#task-branch', 'work/readme-guide');
  f.click('[data-act="start-task"]');
  assert.equal(f.s.task.status, 'running');
  f.flush(); assert.equal(f.s.task.status, 'review');
}
test('默认发现页与虚构数据提示', f => {
  assert.equal(f.s.view, 'discover');
  assert.equal(f.d.querySelectorAll('#content article.card').length, 3);
  assert.match(f.d.querySelector('.notice').textContent, /不连接 GitHub、不调用模型、不执行代码/);
});
test('关键词、语言、Star、频道与重置', f => {
  f.fill('#search-query', 'offline'); f.click('[data-act="run-search"]');
  assert.equal(f.d.querySelectorAll('#content article.card').length, 1);
  f.fill('#filter-stars', '1000');
  f.d.querySelector('#filter-stars').dispatchEvent(new f.w.Event('change', { bubbles: true }));
  assert.equal(f.d.querySelectorAll('#content article.card').length, 0);
  f.click('[data-act="reset-search"]');
  assert.equal(f.d.querySelectorAll('#content article.card').length, 3);
  f.click('[data-act="channel-dev"]');
  assert.equal(f.s.channel, 'dev');
  f.fill('#filter-language', 'Python');
  f.d.querySelector('#filter-language').dispatchEvent(new f.w.Event('change', { bubbles: true }));
  assert.equal(f.d.querySelectorAll('#content article.card').length, 1);
});
test('深度搜索明确为预置演示且转义输入', f => {
  f.click('[data-act="mode-agent"]');
  const text = '<img src=x onerror="alert(1)">';
  f.fill('#search-query', text); f.click('[data-act="run-search"]');
  assert.equal(f.s.query, text);
  assert.equal(f.d.querySelectorAll('img').length, 0);
  assert.match(f.d.querySelector('#content').textContent, /与输入文本没有真实检索关联/);
});
test('项目默认概览、README、代码与弹窗焦点', f => {
  f.click('[data-act="detail"][data-id="offline-notes"]');
  assert.equal(f.s.detailTab, 'overview');
  f.click('[data-act="tab-readme"]'); assert.match(f.d.querySelector('pre').textContent, /虚构项目/);
  f.click('[data-act="tab-code"]');
  f.click('[data-act="file"][data-file="README.md"]');
  assert.ok(f.d.querySelector('[role="dialog"]'));
  assert.equal(f.d.querySelector('.app').inert, true);
  assert.equal(f.d.activeElement, f.d.querySelector('.sheet'));
  f.click('[data-act="close"]'); assert.equal(f.d.querySelector('.app').inert, false);
});
test('Fork 名称检查、异步反馈、保持原页面与重复检查', f => {
  f.click('[data-act="detail"][data-id="offline-notes"]');
  f.click('[data-act="fork"][data-id="offline-notes"]');
  f.fill('#fork-name', '..'); f.click('[data-act="confirm-fork"]');
  assert.equal(f.s.myForks.length, 0);
  f.fill('#fork-name', 'workbench-web'); f.click('[data-act="confirm-fork"]');
  assert.equal(f.s.myForks.length, 0);
  f.fill('#fork-name', 'offline-notes'); f.click('[data-act="confirm-fork"]');
  assert.equal(f.s.forkStatus.status, 'pending'); assert.equal(f.s.myForks.length, 0);
  f.flush(); assert.equal(f.s.myForks.length, 1);
  assert.equal(f.s.view, 'detail'); assert.equal(f.s.detail, 'offline-notes');
  assert.ok(f.d.querySelector('#feedback [data-act="agent-from"]'));
  f.click('#feedback [data-act="detail"]'); assert.equal(f.s.detail, 'fork-offline-notes');
  f.w.openDetail('offline-notes'); f.w.openFork('offline-notes');
  assert.match(f.d.querySelector('.sheet').textContent, /已有演示 Fork/);
  assert.equal(f.s.myForks.length, 1);
});
test('Fork 后交给 Agent 绑定正确目标', f => {
  f.click('[data-act="fork"][data-id="offline-notes"]');
  f.fill('#fork-name', 'offline-notes'); f.click('[data-act="confirm-fork"]'); f.flush();
  f.click('#feedback [data-act="agent-from"]');
  assert.equal(f.s.view, 'agent'); assert.equal(f.s.chatRepo, 'fork-offline-notes'); assert.equal(f.s.task, null);
});
test('Star 列表与详情数字一致', f => {
  f.click('[data-act="detail"][data-id="offline-notes"]');
  assert.equal(f.d.querySelector('.metric strong').textContent, '821');
  f.click('[data-act="star"][data-id="offline-notes"]');
  assert.equal(f.d.querySelector('.metric strong').textContent, '820');
});
test('项目对比最多三个且没有模型调用', f => {
  ['offline-notes', 'tiny-taskboard', 'py-file-organizer', 'compose-starter'].forEach(id => f.w.act('compare', id));
  assert.equal(f.s.compare.size, 3); f.w.act('show-compare');
  assert.equal(f.d.querySelectorAll('.compare th').length, 4);
  assert.match(f.d.querySelector('.sheet').textContent, /没有调用模型/);
});
test('Agent 输入转义、交付选择必填与主分支保护', f => {
  f.click('[data-act="nav-agent"]');
  const text = '<img src=x onerror="alert(1)">';
  f.fill('#chat-input', text); f.click('[data-act="send-message"]');
  assert.equal(f.d.querySelector('.bubble.user').textContent, text);
  assert.equal(f.d.querySelectorAll('img').length, 0);
  showTaskPreview(f);
  f.click('[data-act="start-task"]'); assert.equal(f.s.task.status, 'planned');
  f.fill('#task-delivery', 'local'); f.fill('#task-branch', 'a//b');
  f.click('[data-act="start-task"]'); assert.equal(f.s.task.status, 'planned');
  f.fill('#task-branch', 'main'); f.click('[data-act="start-task"]');
  assert.equal(f.s.task.status, 'planned'); assert.match(f.d.querySelector('.sheet').textContent, /主分支风险/);
});
for (const delivery of ['local', 'push', 'pr']) {
  test('任务双确认与演示交付：' + delivery, f => {
    taskReady(f, delivery);
    assert.match(f.d.querySelector('#content').textContent, /没有写入文件，没有运行检查或测试/);
    assert.equal(f.d.querySelectorAll('.diff .add').length, 3);
    assert.equal(f.s.task.status, 'review');
    f.click('[data-act="publish-dialog"]');
    assert.match(f.d.querySelector('.sheet').textContent, /不创建 Commit、不推送、不创建 PR/);
    f.click('[data-act="close"]'); assert.equal(f.s.task.status, 'review');
    f.click('[data-act="publish-dialog"]'); f.click('[data-act="simulate-publish"]');
    assert.equal(f.s.task.status, 'delivered');
    assert.match(f.d.querySelector('#content').textContent, /实际未创建 Commit、未推送、未创建 PR/);
  });
}
test('未到审阅状态不能提前演示发布', f => {
  showTaskPreview(f);
  f.w.act('simulate-publish'); assert.equal(f.s.task.status, 'planned');
});
test('取消任务后计时不会继续推进', f => {
  showTaskPreview(f);
  f.fill('#task-delivery', 'local'); f.fill('#task-branch', 'work/test'); f.click('[data-act="start-task"]');
  f.click('[data-act="cancel-task"]'); f.flush(); assert.equal(f.s.task.status, 'cancelled');
});
test('切换页面不会自动跳转到已完成的演示任务', f => {
  showTaskPreview(f);
  f.fill('#task-delivery', 'local'); f.fill('#task-branch', 'work/test'); f.click('[data-act="start-task"]');
  f.click('[data-act="nav-repos"]'); f.flush();
  assert.equal(f.s.view, 'repos'); assert.equal(f.s.task.status, 'review');
});
test('仓库分组、备注和置顶只改变演示状态', f => {
  f.click('[data-act="nav-repos"]'); f.click('[data-act="organize"][data-id="own-web"]');
  f.fill('#organize-group', '学习'); f.fill('#organize-note', '<script>secret()</script>');
  f.d.querySelector('#organize-pin').checked = false;
  f.click('[data-act="save-organize"]');
  assert.equal(f.s.groups['own-web'], '学习'); assert.equal(f.s.pinned.has('own-web'), false);
  assert.match(f.d.querySelector('#content').textContent, /<script>secret\(\)<\/script>/);
  assert.equal(f.d.querySelectorAll('#content script').length, 0);
});
test('Actions 与上游同步不伪造运行成功', f => {
  f.w.openDetail('own-web'); f.w.act('actions', 'own-web');
  assert.match(f.d.querySelector('.sheet').textContent, /不是实际 CI/);
  f.click('[data-act="actions-placeholder"]');
  assert.match(f.d.querySelector('#toast').textContent, /没有触发/);
  f.w.act('upstream', 'own-web'); assert.match(f.d.querySelector('.sheet').textContent, /未检查、未同步/);
});
test('模型和账号设置不收集真实凭据', f => {
  f.click('[data-act="settings"]');
  assert.match(f.d.querySelector('.sheet').textContent, /不要在此原型输入真实密钥/);
  assert.equal(f.d.querySelectorAll('.sheet input,.sheet textarea').length, 0);
  f.click('[data-act="demo-login"]'); f.click('[data-act="login-placeholder"]');
  assert.match(f.d.querySelector('#toast').textContent, /未发起 GitHub 授权/);
});
test('分支输入边界与图标按钮可访问名称', f => {
  ['work/readme', 'feature/a-b', '工作/说明'].forEach(x => assert.equal(f.w.validBranch(x), true, x));
  ['', '@', '.hidden', 'a/.hidden', 'a.lock', 'a//b', 'a@{b', 'a..b', 'a.', 'a b', 'a\\b', 'a/'].forEach(x => assert.equal(f.w.validBranch(x), false, x));
  for (const b of f.d.querySelectorAll('button')) assert.ok(b.textContent.trim() || b.getAttribute('aria-label'), 'Unnamed button');
});
test('离线网络边界与外部资源禁用', f => {
  const csp = f.d.querySelector('meta[http-equiv="Content-Security-Policy"]').content;
  assert.match(csp, /connect-src 'none'/);
  assert.equal(f.d.querySelectorAll('script[src],link[href],iframe,img[src]').length, 0);
  assert.ok(!/\b(fetch|XMLHttpRequest|WebSocket|localStorage|sessionStorage)\b/.test(source));
});
test('无需仓库或任务即可连续自由聊天', f => {
  f.click('[data-act="nav-agent"]');
  assert.equal(f.s.chatRepo, ''); assert.equal(f.s.task, null);
  assert.equal(f.d.querySelector('#task-branch'), null);
  assert.equal(f.d.querySelector('#task-delivery'), null);
  for (const text of ['你好，聊点别的', '帮我想想一个开源项目的方向']) {
    f.fill('#chat-input', text); f.click('[data-act="send-message"]');
  }
  assert.equal(f.s.messages.length, 4); assert.equal(f.s.task, null);
  assert.equal(f.d.querySelector('#chat-input').value, '');
});
test('等待授权不阻止聊天且保留工具卡草稿', f => {
  showTaskPreview(f);
  f.fill('#task-branch', 'work/custom'); f.fill('#task-delivery', 'pr');
  f.fill('#chat-input', '先讨论一下，不用马上执行'); f.click('[data-act="send-message"]');
  assert.equal(f.s.task.status, 'planned'); assert.equal(f.s.messages.length, 2);
  assert.equal(f.d.querySelector('#task-branch').value, 'work/custom');
  assert.equal(f.d.querySelector('#task-delivery').value, 'pr');
  assert.equal(f.d.querySelector('[data-tool-plan]').open, true);
});
test('运行中可聊天和换聊天上下文，不改变任务仓库', f => {
  showTaskPreview(f);
  f.fill('#task-delivery', 'local'); f.fill('#task-branch', 'work/test'); f.click('[data-act="start-task"]');
  f.fill('#chat-input', '继续聊另一个想法'); f.click('[data-act="send-message"]');
  assert.equal(f.s.task.status, 'running'); assert.equal(f.s.messages.length, 2);
  f.w.act('agent-from', 'compose-starter');
  assert.equal(f.s.chatRepo, 'compose-starter'); assert.equal(f.s.task.repo, 'own-web');
  f.flush(); assert.equal(f.s.task.status, 'review');
});
test('上下文可选且切换时保留输入', f => {
  f.click('[data-act="nav-agent"]'); f.fill('#chat-input', '还没发出的内容');
  f.click('[data-act="chat-context"]'); f.fill('#chat-repo-choice', 'offline-notes');
  f.click('[data-act="set-chat-context"]');
  assert.equal(f.d.querySelector('#chat-input').value, '还没发出的内容');
  f.click('[data-act="send-message"]'); assert.equal(f.s.messages[0].repo, 'offline-notes');
  f.click('[data-act="clear-context"]'); assert.equal(f.s.chatRepo, '');
  assert.equal(f.s.messages[0].repo, 'offline-notes');
});
test('中文输入法和换行不会误发送', f => {
  f.click('[data-act="nav-agent"]'); f.fill('#chat-input', '中文测试');
  let input = f.d.querySelector('#chat-input');
  input.dispatchEvent(new f.w.KeyboardEvent('keydown', { key: 'Enter', shiftKey: true, bubbles: true, cancelable: true }));
  assert.equal(f.s.messages.length, 0);
  input.dispatchEvent(new f.w.KeyboardEvent('keydown', { key: 'Enter', isComposing: true, bubbles: true, cancelable: true }));
  assert.equal(f.s.messages.length, 0);
  input.dispatchEvent(new f.w.KeyboardEvent('keydown', { key: 'Enter', bubbles: true, cancelable: true }));
  assert.equal(f.s.messages.length, 2);
});
test('搜索卡与对话共存，无固定任务类型要求', f => {
  f.click('[data-act="nav-agent"]'); f.click('[data-act="chat-tools"]');
  f.click('[data-act="chat-search-example"]');
  assert.equal(f.d.querySelectorAll('#chat-log article.card').length, 2);
  f.fill('#chat-input', '现在我想聊别的'); f.click('[data-act="send-message"]');
  assert.equal(f.s.messages.length, 3); assert.equal(f.s.task, null);
});
test('收起开发工具卡不会丢失聊天', f => {
  f.click('[data-act="nav-agent"]'); f.fill('#chat-input', '保留这句话'); f.click('[data-act="send-message"]');
  showTaskPreview(f); f.click('[data-act="new-task"]');
  assert.equal(f.s.task, null); assert.equal(f.s.messages.length, 2);
  assert.match(f.d.querySelector('#chat-log').textContent, /保留这句话/);
});
const report = { scope: 'JavaScript syntax and jsdom DOM interaction checks; not browser visual, Android, GitHub, model, or runtime validation', passed: results.filter(r => r.passed).length, total: results.length, results };
fs.writeFileSync(path.join(__dirname, 'prototype-check-v0.2-report.json'), JSON.stringify(report, null, 2) + '\n');
console.log('\n' + report.passed + '/' + report.total + ' passed. No real browser visual or Android validation performed.');
if (report.passed !== report.total) process.exitCode = 1;
