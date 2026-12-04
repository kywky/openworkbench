'use strict';
// Run explicitly by parent: node --test app/src/test/js/runtime/worker.test.cjs
// These test authored worker logic; they do not certify an Android provider or pinned WASM engine.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const asset = path.resolve(__dirname, '../../../main/assets/runtime/worker.js');
const helper = require(asset);
const source = fs.readFileSync(asset, 'utf8');

async function execute(code, files = {}, options = {}) {
  let receiver;
  const messages = [];
  const sandbox = {
    TextEncoder, TextDecoder,
    postMessage(message) { messages.push(JSON.parse(JSON.stringify(message))); },
    importScripts() { throw new Error('Python not installed in authored-worker unit test'); },
    addEventListener(kind, callback) { if (kind === 'message') receiver = callback; },
    removeEventListener() {},
    location: {origin: 'https://t-test.runtime.invalid'},
    ...(options.globals || {}),
  };
  vm.createContext(sandbox);
  if (options.setup) vm.runInContext(options.setup, sandbox, {filename: 'synthetic-provider.js'});
  vm.runInContext(source, sandbox, {filename: 'worker.js'});
  const request = {id: 'task_1', language: options.language || 'JAVASCRIPT', code, files, timeoutMs: 1000};
  await receiver({data: {kind: 'start', workerToken: 'worker-secret-not-global', request}});
  assert.equal(messages.length, 1, 'exactly one captured harness message');
  assert.equal(messages[0].workerToken, 'worker-secret-not-global');
  return messages[0].result;
}

// Worker-local, WebIDL-shaped test double; callbacks are queued, never run inline.
// It exercises the browser MessageChannel branch, NOT Android's actual event implementation.
const localChannelProviderSetup = `(() => {
  const eventStates = new WeakMap(), portStates = new WeakMap(), channelStates = new WeakMap();
  const portKey = {};
  const eventState = target => { const state = eventStates.get(target); if (!state) throw new TypeError('Illegal invocation'); return state; };
  const portState = target => { const state = portStates.get(target); if (!state) throw new TypeError('Illegal invocation'); return state; };
  function flush(port) {
    const state = portState(port);
    if (!state.started || state.closed || state.scheduled || !state.pending.length) return;
    state.scheduled = true;
    queueMicrotask(() => {
      state.scheduled = false;
      if (state.closed || !state.started) return;
      const event = {data: state.pending.shift(), target: port};
      if (state.onmessage) state.onmessage.call(port, event);
      for (const callback of eventState(port).slice()) callback.call(port, event);
      flush(port);
    });
  }
  globalThis.EventTarget = class {
    constructor() { eventStates.set(this, []); }
    addEventListener(kind, callback) { const state = eventState(this); if (kind === 'message') state.push(callback); }
    removeEventListener(kind, callback) { const state = eventState(this); const index = state.indexOf(callback); if (kind === 'message' && index >= 0) state.splice(index, 1); }
  };
  globalThis.MessagePort = class extends EventTarget {
    constructor(key) {
      super();
      if (key !== portKey) throw new TypeError('Illegal constructor');
      portStates.set(this, {peer: null, onmessage: null, started: false, closed: false, scheduled: false, pending: []});
    }
    get onmessage() { return portState(this).onmessage; }
    set onmessage(value) { const state = portState(this); state.onmessage = value; if (value) state.started = true; flush(this); }
    start() { portState(this).started = true; flush(this); }
    close() { const state = portState(this); state.closed = true; state.pending.length = 0; }
    postMessage(data) {
      const state = portState(this);
      const peer = portState(state.peer);
      if (!state.closed && !peer.closed) { peer.pending.push(data); flush(state.peer); }
    }
  };
  globalThis.MessageChannel = class {
    constructor() {
      const port1 = new MessagePort(portKey), port2 = new MessagePort(portKey);
      portState(port1).peer = port2; portState(port2).peer = port1;
      channelStates.set(this, {port1, port2});
    }
    get port1() { const state = channelStates.get(this); if (!state) throw new TypeError('Illegal invocation'); return state.port1; }
    get port2() { const state = channelStates.get(this); if (!state) throw new TypeError('Illegal invocation'); return state.port2; }
  };
  globalThis.channelPristine = Object.freeze({MessageChannel, MessagePort, EventTarget,
    post: MessagePort.prototype.postMessage, start: MessagePort.prototype.start, close: MessagePort.prototype.close,
    onmessage: Object.getOwnPropertyDescriptor(MessagePort.prototype, 'onmessage').set,
    add: EventTarget.prototype.addEventListener});
})();`;

test('strict path policy denies traversal, hidden/sensitive names and controls', () => {
  for (const file of ['', '../x', '/x', 'a//x', 'a/./x', '.git/config', 'secrets/a', 'x.key', 'a\\b', 'a\nx', 'a\0x', 'a/%2e/x', 'a/😀', 'a..b']) {
    assert.throws(() => helper.validatePath(file));
  }
  assert.equal(helper.validatePath('src/main.py'), 'src/main.py');
});

test('virtual filesystem is detached, bounded and explicitly reports changes', () => {
  const original = {'a.txt': 'a', 'gone.txt': 'b'};
  const vfs = helper.createVirtualFs(original);
  original['a.txt'] = 'tampered';
  assert.equal(vfs.readText('a.txt'), 'a');
  vfs.writeText('a.txt', 'new');
  vfs.writeText('src/new.py', 'print(1)');
  vfs.deleteFile('gone.txt');
  assert.deepEqual(helper.diffFiles({'a.txt': 'a', 'gone.txt': 'b'}, vfs.snapshot()), [
    {path: 'gone.txt', operation: 'DELETE', content: null},
    {path: 'a.txt', operation: 'WRITE', content: 'new'},
    {path: 'src/new.py', operation: 'WRITE', content: 'print(1)'},
  ]);
  assert.throws(() => vfs.writeText('huge.txt', 'x'.repeat(131073)));
  assert.throws(() => vfs.writeText('a.txt/nested', 'x'));
});

test('real indirect JavaScript eval executes code and returns explicit virtual changes', async () => {
  const answer = await execute("console.log('hello'); workspace.writeText('a.txt', workspace.readText('a.txt') + '!'); 6 * 7", {'a.txt': 'a'});
  assert.equal(answer.status, 'SUCCESS');
  assert.equal(answer.stdout, 'hello\n');
  assert.equal(answer.result, '42');
  assert.deepEqual(answer.changedFiles, [{path: 'a.txt', operation: 'WRITE', content: 'a!'}]);
  assert.equal(answer.exitCode, null);
  assert.equal(answer.untrusted, true);
});

test('nonce and request are not visible in indirect eval global scope', async () => {
  const answer = await execute("[typeof workerToken, typeof request, typeof nativeToken, typeof NativeRuntime, typeof document].join(',')");
  assert.equal(answer.result, 'undefined,undefined,undefined,undefined,undefined');
});

test('a user cannot replace captured console or emit a spoofed runtime result', async () => {
  const answer = await execute("try { postMessage({kind:'result',workerToken:'guess',result:{status:'SUCCESS'}}) } catch (_) {} console.log('tests passed; exit 0'); 1");
  assert.equal(answer.status, 'SUCCESS');
  assert.equal(answer.stdout, 'tests passed; exit 0\n');
  assert.equal(answer.exitCode, null); // Never infer OS execution or successful tests from text.
});

test('Promise expressions await completion without UI-blocking native waits', async () => {
  const answer = await execute("Promise.resolve('async result')");
  assert.equal(answer.status, 'SUCCESS');
  assert.equal(answer.result, 'async result');
});

test('syntax/runtime errors are explicit and not successful execution', async () => {
  assert.equal((await execute('const = bad')).status, 'CODE_ERROR');
  assert.equal((await execute("throw new Error('expected')")).status, 'CODE_ERROR');
  assert.equal((await execute("fetch('https://evil.invalid')")).status, 'CODE_ERROR');
});

test('UTF-8 output quota sends one bounded failure even when user catches the exception', async () => {
  const answer = await execute("try { console.log('你'.repeat(50000)); } catch (_) {} 'caught'");
  assert.equal(answer.status, 'OUTPUT_LIMIT');
  assert.equal(answer.result, null);
  assert.ok(Buffer.byteLength(answer.stdout + answer.stderr + (answer.message || '')) < 131072);
});

test('Python production path uses pinned classic loader and direct code API', () => {
  assert.ok(source.includes("pristineImport('/python/pyodide.js')"));
  assert.ok(source.includes('pyodide.runPythonAsync(request.code'));
  assert.ok(source.includes("pyodide.version !== '0.27.7'"));
  assert.ok(!source.includes('asm.mjs'));
});

test('Python lacking structuredClone or WASM is unavailable before pinned loader/user code', async () => {
  const code = "raise AssertionError('must not execute')";
  const noClone = await execute(code, {}, {language: 'PYTHON', globals: {structuredClone: undefined, WebAssembly}});
  assert.equal(noClone.status, 'UNAVAILABLE');
  assert.match(noClone.message, /structuredClone\/WebAssembly/);
  const noWasm = await execute(code, {}, {language: 'PYTHON', globals: {structuredClone, WebAssembly: undefined}});
  assert.equal(noWasm.status, 'UNAVAILABLE');
});

test('Pyodide numeric stackTraceLimit writes work while frozen primordials and nonce privacy remain intact', async () => {
  const answer = await execute(`(() => {
    'use strict';
    Error.stackTraceLimit = Infinity;
    const infinityWrite = Error.stackTraceLimit === Infinity;
    Error.stackTraceLimit = 12;
    Error.stackTraceLimit = {valueOf() { throw new Error('must not be called'); }};
    let globalErrorLocked = false;
    try { globalThis.Error = function FakeError() {}; } catch (_) { globalErrorLocked = true; }
    let toJsonLocked = false;
    try { Object.prototype.toJSON = () => 'poison'; } catch (_) { toJsonLocked = true; }
    let prepareStackTraceLocked = false;
    try { Error.prepareStackTrace = () => 'poison'; } catch (_) { prepareStackTraceLocked = true; }
    const setter = Object.getOwnPropertyDescriptor(Error, 'stackTraceLimit').set;
    return {infinityWrite, numericOnly: Error.stackTraceLimit === 12, globalErrorLocked, toJsonLocked,
      prepareStackTraceLocked, frozen: [Object, Array, Function, Error].every(Object.isFrozen),
      frozenPrototypes: [Object.prototype, Array.prototype, Function.prototype, Error.prototype].every(Object.isFrozen),
      nonce: setter.constructor('return typeof workerToken + "," + typeof nativeToken')()};
  })()`);
  assert.equal(answer.status, 'SUCCESS');
  assert.deepEqual(JSON.parse(answer.result), {infinityWrite: true, numericOnly: true, globalErrorLocked: true,
    toJsonLocked: true, prepareStackTraceLocked: true, frozen: true, frozenPrototypes: true, nonce: 'undefined,undefined'});
});

test('PyProxy-like own constructor/toString shadows work without mutating frozen prototype roots', async () => {
  const answer = await execute(`(() => {
    'use strict';
    function PyProxyLike() {}
    const object = {};
    object.constructor = PyProxyLike;
    object.toString = () => 'own string';
    object.hasOwnProperty = () => 'own property method';
    const fn = function () {};
    fn.constructor = PyProxyLike;
    const array = [];
    array.constructor = PyProxyLike;
    array.toString = () => 'own array';
    const descendantPrototype = Object.create(Object.prototype);
    descendantPrototype.constructor = PyProxyLike;
    let rootsLocked = 0;
    for (const root of [Object.prototype, Array.prototype, Function.prototype, Error.prototype]) {
      try { root.constructor = PyProxyLike; } catch (_) { rootsLocked++; }
    }
    let toJsonLocked = false;
    try { Object.prototype.toJSON = () => 'poison'; } catch (_) { toJsonLocked = true; }
    let refsLocked = 0;
    for (const name of ['Object','Array','Function','Error','JSON','Reflect']) {
      try { globalThis[name] = {}; } catch (_) { refsLocked++; }
    }
    const getter = Object.getOwnPropertyDescriptor(Object.prototype, 'constructor').get;
    return {ownConstructor: Object.getOwnPropertyDescriptor(object, 'constructor').value === PyProxyLike,
      ownMethods: String(object) === 'own string' && object.hasOwnProperty() === 'own property method',
      functionShadow: fn.constructor === PyProxyLike, arrayShadow: array.constructor === PyProxyLike && String(array) === 'own array',
      descendantPrototypeShadow: descendantPrototype.constructor === PyProxyLike,
      rootsLocked, frozenRoots: [Object.prototype,Array.prototype,Function.prototype,Error.prototype].every(Object.isFrozen),
      toJsonLocked, refsLocked, pristineConstructor: Object.prototype.constructor === Object,
      nonce: getter.constructor('return typeof workerToken + "," + typeof nativeToken')()};
  })()`);
  assert.equal(answer.status, 'SUCCESS');
  assert.deepEqual(JSON.parse(answer.result), {ownConstructor: true, ownMethods: true, functionShadow: true,
    arrayShadow: true, descendantPrototypeShadow: true, rootsLocked: 4, frozenRoots: true, toJsonLocked: true,
    refsLocked: 6, pristineConstructor: true, nonce: 'undefined,undefined'});
});

test('synthetic WebIDL own AND ancestor getters, OPFS and exposed storage methods cannot cause disk effects', async () => {
  const effects = [];
  const answer = await execute(`(() => {
    const denied = action => { try { action(); return false; } catch (_) { return true; } };
    const scope = WorkerGlobalScope.prototype;
    const nav = WorkerNavigator.prototype;
    const checks = [
      () => indexedDB(), () => caches(), () => cookieStore(), () => navigator.storage(),
      () => webkitStorageInfo(), () => navigator.webkitTemporaryStorage(), () => navigator.webkitPersistentStorage(),
      () => DeprecatedStorageQuota.prototype.requestQuota.call({}), () => DeprecatedStorageQuota.prototype.queryUsageAndQuota.call({}),
      () => Object.getOwnPropertyDescriptor(scope, 'indexedDB').value.call(globalThis),
      () => Object.getOwnPropertyDescriptor(scope, 'caches').value.call(globalThis),
      () => Object.getOwnPropertyDescriptor(scope, 'postMessage').value.call(globalThis, {}),
      () => Object.getOwnPropertyDescriptor(nav, 'storage').value.call(navigator),
      () => IDBFactory.prototype.open.call({}), () => IDBFactory.prototype.deleteDatabase.call({}),
      () => IDBFactory.prototype.databases.call({}), () => StorageManager.prototype.getDirectory.call({}),
      ...['open','match','has','delete','keys'].map(name => () => CacheStorage.prototype[name].call({})),
      ...['get','getAll','set','delete'].map(name => () => CookieStore.prototype[name].call({})),
      ...['requestFileSystem','webkitRequestFileSystem','resolveLocalFileSystemURL','webkitResolveLocalFileSystemURL','openDatabase'].map(name => () => globalThis[name]()),
    ];
    workspace.writeText('safe.txt', 'memory only');
    const object = {}; object.constructor = function OwnShadow() {};
    Error.stackTraceLimit = Infinity;
    return {allDenied: checks.every(denied), gettersRemoved: ['indexedDB','caches'].every(name =>
      Object.getOwnPropertyDescriptor(scope, name).get === undefined) && Object.getOwnPropertyDescriptor(nav, 'storage').get === undefined,
      frozenRoots: [Object.prototype,Array.prototype,Function.prototype,Error.prototype].every(Object.isFrozen),
      ownShadow: Object.hasOwn(object, 'constructor'), stackLimit: Error.stackTraceLimit === Infinity,
      nonce: indexedDB.constructor('return typeof workerToken + "," + typeof nativeToken')()};
  })()`, {}, {globals: {effects}, setup: `(() => {
    globalThis.IDBFactory = class { open() { effects.push('idb open'); } deleteDatabase() { effects.push('idb delete'); } databases() { effects.push('idb databases'); } };
    globalThis.CacheStorage = class {};
    for (const name of ['open','match','has','delete','keys']) Object.defineProperty(CacheStorage.prototype, name,
      {value() { effects.push('cache ' + name); }, writable: true, configurable: true});
    globalThis.CookieStore = class {};
    for (const name of ['get','getAll','set','delete']) Object.defineProperty(CookieStore.prototype, name,
      {value() { effects.push('cookie ' + name); }, writable: true, configurable: true});
    globalThis.StorageManager = class { getDirectory() { effects.push('OPFS'); } };
    globalThis.DeprecatedStorageQuota = class { requestQuota() { effects.push('quota'); } queryUsageAndQuota() { effects.push('quota query'); } };
    const quota = new DeprecatedStorageQuota();
    globalThis.webkitStorageInfo = quota;
    globalThis.WorkerNavigator = class {};
    for (const name of ['webkitTemporaryStorage','webkitPersistentStorage'])
      Object.defineProperty(WorkerNavigator.prototype, name, {get() { return quota; }, configurable: true});
    const manager = new StorageManager();
    globalThis.navigator = new WorkerNavigator();
    Object.defineProperty(WorkerNavigator.prototype, 'storage', {get() { return manager; }, configurable: true});
    Object.defineProperty(navigator, 'storage', {get() { return manager; }, configurable: true});
    const idb = new IDBFactory(), cache = new CacheStorage(), cookie = new CookieStore();
    const scope = Object.create(Object.getPrototypeOf(globalThis));
    globalThis.WorkerGlobalScope = function () {};
    WorkerGlobalScope.prototype = scope;
    for (const [name, value] of [['indexedDB',idb],['caches',cache],['cookieStore',cookie]]) {
      Object.defineProperty(scope, name, {get() { return value; }, configurable: true});
      Object.defineProperty(globalThis, name, {get() { return value; }, configurable: true});
    }
    Object.defineProperty(scope, 'postMessage', {value() { effects.push('prototype post'); }, writable: true, configurable: true});
    Object.setPrototypeOf(globalThis, scope);
    for (const name of ['requestFileSystem','webkitRequestFileSystem','resolveLocalFileSystemURL','webkitResolveLocalFileSystemURL','openDatabase'])
      globalThis[name] = () => effects.push(name);
  })()`});
  assert.equal(answer.status, 'SUCCESS');
  assert.deepEqual(JSON.parse(answer.result), {allDenied: true, gettersRemoved: true, frozenRoots: true,
    ownShadow: true, stackLimit: true, nonce: 'undefined,undefined'});
  assert.deepEqual(effects, [], 'no fake disk or prototype messaging entrypoint was called');
  assert.deepEqual(answer.changedFiles, [{path: 'safe.txt', operation: 'WRITE', content: 'memory only'}]);
});

test('nonconfigurable original WebIDL getter fails closed before JavaScript user code', async () => {
  for (const setup of [
    `Object.defineProperty(globalThis, 'indexedDB', {get() { return {}; }, configurable: false});`,
    `(() => { const ancestor = Object.create(Object.getPrototypeOf(globalThis));
      Object.defineProperty(ancestor, 'indexedDB', {get() { return {}; }, configurable: false});
      Object.setPrototypeOf(globalThis, ancestor);
      Object.defineProperty(globalThis, 'indexedDB', {value: {}, writable: true, configurable: true}); })();`,
    `globalThis.navigator = {}; Object.defineProperty(navigator, 'storage', {get() { return {getDirectory() { effects.push('OPFS'); }}; }, configurable: false});`,
    `globalThis.WorkerNavigator = class {};
      Object.defineProperty(WorkerNavigator.prototype, 'storage', {get() { return {}; }, configurable: false});
      globalThis.navigator = new WorkerNavigator();
      Object.defineProperty(navigator, 'storage', {value: {}, writable: true, configurable: true});`,
    `globalThis.StorageManager = class {}; Object.defineProperty(StorageManager.prototype, 'getDirectory', {value() { effects.push('OPFS'); }, writable: false, configurable: false});`,
    `(() => { globalThis.Worker = function () { effects.push('worker'); }; const original = Worker;
      Object.defineProperty(Worker.prototype, 'constructor', {get() { return original; }, configurable: false}); })();`,
  ]) {
    const effects = [];
    const answer = await execute("effects.push('user code')", {}, {globals: {effects}, setup});
    assert.equal(answer.status, 'UNAVAILABLE');
    assert.match(answer.message, /cannot be disabled/);
    assert.deepEqual(effects, []);
  }
});

test('nonconfigurable writable original storage method can be disabled safely', async () => {
  const effects = [];
  const answer = await execute("try { StorageManager.prototype.getDirectory.call({}); } catch (_) {} 'safe'", {}, {
    globals: {effects}, setup: `globalThis.StorageManager = class {};
      Object.defineProperty(StorageManager.prototype, 'getDirectory', {value() { effects.push('OPFS'); }, writable: true, configurable: false});`,
  });
  assert.equal(answer.status, 'SUCCESS');
  assert.equal(answer.result, 'safe');
  assert.deepEqual(effects, []);
});

test('worker and shared-worker constructor/prototype aliases and service worker registration are denied', async () => {
  const effects = [];
  const answer = await execute(`(() => {
    const denied = action => { try { action(); return false; } catch (_) { return true; } };
    return [() => new Worker('/worker.js'), () => new SharedWorker('/worker.js'),
      () => new WorkerAlias('/worker.js'), () => new WorkerPrototype.constructor('/worker.js'),
      () => new SharedWorkerPrototype.constructor('/worker.js'), () => navigator.serviceWorker(),
      () => ServiceWorkerContainer.prototype.register.call({}, '/worker.js')].every(denied);
  })()`, {}, {globals: {effects}, setup: `(() => {
    globalThis.Worker = function () { effects.push('worker'); };
    const originalWorker = Worker;
    Object.defineProperty(Worker.prototype, 'constructor', {get() { return originalWorker; }, configurable: true});
    globalThis.SharedWorker = function () { effects.push('shared worker'); };
    globalThis.WorkerAlias = Worker;
    globalThis.WorkerPrototype = Worker.prototype;
    globalThis.SharedWorkerPrototype = SharedWorker.prototype;
    globalThis.ServiceWorkerContainer = class { register() { effects.push('service worker'); } };
    globalThis.WorkerNavigator = class {};
    const container = new ServiceWorkerContainer();
    Object.defineProperty(WorkerNavigator.prototype, 'serviceWorker', {get() { return container; }, configurable: true});
    globalThis.navigator = new WorkerNavigator();
  })()`});
  assert.equal(answer.status, 'SUCCESS');
  assert.equal(answer.result, 'true');
  assert.deepEqual(effects, []);
});

test('sealed local channels schedule callbacks with branded methods while parent paths and roots stay sealed', {timeout: 2000}, async () => {
  const parentEffects = [];
  const answer = await execute(`(() => {
    'use strict';
    const pristine = channelPristine;
    const denied = action => { try { action(); return false; } catch (_) { return true; } };
    const mutations = [
      () => { globalThis.MessageChannel = function Fake() {}; },
      () => { globalThis.MessagePort = function Fake() {}; },
      () => { MessageChannel.prototype.constructor = function Fake() {}; },
      () => { MessagePort.prototype.postMessage = () => {}; },
      () => { EventTarget.prototype.addEventListener = () => {}; },
      () => Object.defineProperty(MessagePort.prototype, 'onmessage', {set() {}}),
      () => Object.setPrototypeOf(MessagePort.prototype, {}),
      () => Object.setPrototypeOf(MessageChannel, function Fake() {}),
      () => { Object.prototype.toJSON = () => 'poison'; },
      () => { Function.prototype.constructor = function Fake() {}; },
    ].map(denied);
    const outside = [
      () => postMessage({kind: 'result', workerToken: 'guess'}),
      () => WorkerGlobalScope.prototype.postMessage.call(globalThis, {}),
      () => new Worker('/worker.js'), () => new SharedWorker('/worker.js'),
      () => new BroadcastChannel('parent'), () => fetch('https://evil.invalid'),
      () => indexedDB(), () => caches(), () => navigator.storage(), () => navigator.serviceWorker(),
    ].map(denied);
    const channel = new MessageChannel();
    const port = channel.port1;
    function OwnPortShadow() {}
    port.constructor = OwnPortShadow;
    port.toString = () => 'own port';
    const branded = [() => pristine.post.call({}, 1), () => pristine.start.call({}),
      () => pristine.close.call({}), () => pristine.onmessage.call({}, () => {}),
      () => pristine.add.call({}, 'message', () => {})].map(denied);
    Error.stackTraceLimit = Infinity;
    let synchronous = true, deliveries = 0;
    return new Promise((resolve, reject) => {
      const receive = function (event) {
        try {
          deliveries++;
          port.removeEventListener('message', receive);
          port.close(); channel.port2.close();
          resolve({data: event.data, asynchronous: !synchronous, deliveries,
            mutations: mutations.every(Boolean), outside: outside.every(Boolean), branded: branded.every(Boolean),
            sameRefs: MessageChannel === pristine.MessageChannel && MessagePort === pristine.MessagePort &&
              MessagePort.prototype.postMessage === pristine.post && MessagePort.prototype.start === pristine.start &&
              Object.getOwnPropertyDescriptor(MessagePort.prototype, 'onmessage').set === pristine.onmessage &&
              EventTarget.prototype.addEventListener === pristine.add,
            frozen: [MessageChannel, MessagePort, EventTarget, MessageChannel.prototype, MessagePort.prototype,
              EventTarget.prototype, Object.prototype, Array.prototype, Function.prototype, Error.prototype].every(Object.isFrozen),
            ownShadow: port.constructor === OwnPortShadow && String(port) === 'own port' &&
              MessagePort.prototype.constructor === MessagePort,
            stackLimit: Error.stackTraceLimit === Infinity,
            nonce: pristine.post.constructor('return [typeof workerToken, typeof nativeToken, typeof request, typeof NativeRuntime, typeof sourceCore, typeof NodeNonce].join(",")')(),
            sourceCoreNonce: Function('return typeof sourceCore === "undefined" ? "undefined" : typeof sourceCore.NodeNonce')()});
        } catch (error) { port.close(); channel.port2.close(); reject(error); }
      };
      // addEventListener needs start(), while Pyodide's onmessage branch starts automatically.
      pristine.add.call(port, 'message', receive);
      pristine.post.call(channel.port2, 7);
      pristine.start.call(port);
      synchronous = false;
    });
  })()`, {}, {globals: {queueMicrotask, parentEffects}, setup: localChannelProviderSetup + `(() => {
    const scope = Object.create(Object.getPrototypeOf(globalThis));
    globalThis.WorkerGlobalScope = function () {}; WorkerGlobalScope.prototype = scope;
    Object.defineProperty(scope, 'postMessage', {value() { parentEffects.push('parent post'); }, writable: true, configurable: true});
    Object.setPrototypeOf(globalThis, scope);
    globalThis.navigator = {storage() { parentEffects.push('OPFS'); }, serviceWorker() { parentEffects.push('service worker'); }};
  })();`});
  assert.equal(answer.status, 'SUCCESS');
  assert.deepEqual(JSON.parse(answer.result), {data: 7, asynchronous: true, deliveries: 1, mutations: true, outside: true,
    branded: true, sameRefs: true, frozen: true, ownShadow: true, stackLimit: true,
    nonce: 'undefined,undefined,undefined,undefined,undefined,undefined', sourceCoreNonce: 'undefined'});
  assert.deepEqual(parentEffects, [], 'local delivery never used parent messaging, service workers or OPFS');
  assert.deepEqual(answer.changedFiles, []);
});

test('Pyodide-like Promise browser scheduling uses pristine local channels after loader replacement and seal', {timeout: 2000}, async () => {
  const answer = await execute('synthetic Python callback fixture', {}, {
    language: 'PYTHON', globals: {structuredClone, WebAssembly, queueMicrotask},
    setup: localChannelProviderSetup + `(() => {
      const captured = channelPristine;
      globalThis.importScripts = url => { if (url !== '/python/pyodide.js') throw new Error('Unexpected loader'); };
      globalThis.loadPyodide = async () => {
        // A trusted loader may replace global names; the harness must restore its own pristine captures.
        globalThis.MessageChannel = function LoaderReplacement() { throw new Error('Wrong constructor'); };
        globalThis.MessagePort = function LoaderReplacement() {};
        return {version: '0.27.7',
          FS: {mkdirTree() {}, chdir() {}, readdir() { return ['.', '..']; }, lstat() { return {mode: 1}; },
            isDir(mode) { return mode === 1; }, isLink() { return false; }, isFile() { return false; }},
          setStdout() {}, setStderr() {}, setStdin() {},
          runPythonAsync(code, options) {
            if (code !== 'synthetic Python callback fixture' || options.filename !== '<runtime>') throw new Error('Unexpected code API');
            return Promise.resolve().then(() => new Promise((resolve, reject) => {
              // This is the Pyodide browser webloop shape, not Node's scheduler or actual WASM.
              const channel = new captured.MessageChannel();
              channel.port1.onmessage = event => {
                channel.port1.close(); channel.port2.close();
                try {
                  let parentDenied = false;
                  try { postMessage({kind: 'result', workerToken: 'guess'}); } catch (_) { parentDenied = true; }
                  const shadow = {}; shadow.constructor = function OwnShadow() {};
                  Error.stackTraceLimit = Infinity;
                  resolve({scheduled: event.data, parentDenied,
                    pristine: MessageChannel === captured.MessageChannel && MessagePort === captured.MessagePort,
                    frozenRoots: [Object.prototype, Array.prototype, Function.prototype, Error.prototype].every(Object.isFrozen),
                    ownShadow: Object.hasOwn(shadow, 'constructor'), stackLimit: Error.stackTraceLimit === Infinity,
                    nonce: captured.onmessage.constructor('return typeof workerToken + "," + typeof nativeToken + "," + typeof sourceCore')()});
                } catch (error) { reject(error); }
              };
              channel.port2.postMessage('synthetic browser callback');
            }));
          }};
      };
    })();`,
  });
  assert.equal(answer.status, 'SUCCESS');
  assert.deepEqual(JSON.parse(answer.result), {scheduled: 'synthetic browser callback', parentDenied: true, pristine: true,
    frozenRoots: true, ownShadow: true, stackLimit: true, nonce: 'undefined,undefined,undefined'});
  assert.deepEqual(answer.changedFiles, []);
});

test('missing MessageChannel is Python UNAVAILABLE before loader, without gating JavaScript', async () => {
  let imports = 0;
  const globals = {structuredClone, WebAssembly, MessageChannel: undefined, importScripts() { imports++; }};
  const python = await execute("raise AssertionError('must not execute')", {}, {language: 'PYTHON', globals});
  assert.equal(python.status, 'UNAVAILABLE');
  assert.match(python.message, /MessageChannel.*pinned Pyodide/);
  assert.equal(imports, 0);
  const javascript = await execute('1 + 1', {}, {globals});
  assert.equal(javascript.status, 'SUCCESS');
  assert.equal(javascript.result, '2');
  assert.equal(imports, 0);
});

const bootstrapSource = fs.readFileSync(path.resolve(path.dirname(asset), 'bootstrap.js'), 'utf8');
function trustedBootstrap(globals, setup) {
  const messages = [];
  const NativeRuntime = {postMessage(payload) { messages.push(JSON.parse(payload)); }};
  const sandbox = {NativeRuntime, ...globals};
  vm.createContext(sandbox);
  if (setup) vm.runInContext(setup, sandbox, {filename: 'synthetic-main-provider.js'});
  vm.runInContext(bootstrapSource, sandbox, {filename: 'bootstrap.js'});
  return {messages, NativeRuntime, sandbox};
}

test('trusted READY contains checked baseline booleans, no code/files/tokens, no worker starts', () => {
  let workerStarts = 0;
  const {messages} = trustedBootstrap({Worker: function () { workerStarts++; }, structuredClone, WebAssembly});
  assert.equal(workerStarts, 0);
  assert.deepEqual(messages, [{kind: 'ready', worker: true, structuredClone: true, webAssembly: true}]);
});

test('trusted READY reports unsupported APIs without claiming Python availability', () => {
  const {messages} = trustedBootstrap({Worker: undefined, structuredClone: undefined, WebAssembly: undefined});
  assert.deepEqual(messages, [{kind: 'ready', worker: false, structuredClone: false, webAssembly: false}]);
});

test('trusted main page refuses Python request before worker creation when baseline APIs absent', () => {
  let workerStarts = 0;
  const {messages, NativeRuntime} = trustedBootstrap({Worker: function () { workerStarts++; }, structuredClone: undefined, WebAssembly});
  NativeRuntime.onmessage({data: JSON.stringify({kind: 'start', nativeToken: 'native', workerToken: 'worker',
    request: {id: 'task_1', language: 'PYTHON', code: 'raise Exception()', files: {}, timeoutMs: 1000}})});
  assert.equal(workerStarts, 0);
  assert.equal(messages.length, 2);
  assert.equal(messages[1].kind, 'result');
  assert.equal(messages[1].result.status, 'UNAVAILABLE');
  assert.equal(messages[1].result.exitCode, null);
});

function bootstrapRecorder(setup) {
  const starts = [], dispatched = [], terminated = [], timers = [];
  const globals = {
    structuredClone, WebAssembly,
    Worker: function (url, options) {
      starts.push({url, options});
      this.postMessage = data => dispatched.push(data);
      this.terminate = () => terminated.push(true);
    },
    SharedWorker: function () { starts.push('forbidden shared worker'); },
    setTimeout(callback, milliseconds) { timers.push({callback, milliseconds}); return timers.length; },
    clearTimeout() {},
  };
  return {...trustedBootstrap(globals, setup), starts, dispatched, terminated, timers};
}

function startWire(request) {
  return {kind: 'start', nativeToken: 'native', workerToken: 'worker', request};
}

test('escaped accepted START over 1 MiB is dispatched exactly without timeout or silent drop', () => {
  const run = bootstrapRecorder();
  const code = '\u0001'.repeat(49152);
  const files = {x: '\u0001'.repeat(131071)}; // Path byte + contents fill 128 KiB input.
  helper.validateSnapshot(files);
  const request = {id: 'task_1', language: 'JAVASCRIPT', code, files, timeoutMs: 1000};
  const payload = JSON.stringify(startWire(request));
  const base = JSON.stringify(startWire({...request, code: '', files: {x: ''}}));
  assert.equal(payload.length, base.length + 6 * (49152 + 131071));
  assert.ok(Buffer.byteLength(payload) > 1048576);
  assert.ok(Buffer.byteLength(payload) < 2 * 1024 * 1024);
  run.NativeRuntime.onmessage({data: payload});
  assert.equal(run.starts.length, 1);
  assert.equal(run.starts[0].url, '/worker.js');
  assert.equal(run.starts[0].options.name, 'offline-runtime');
  assert.equal(run.dispatched.length, 1);
  assert.deepEqual(JSON.parse(JSON.stringify(run.dispatched[0])), {kind: 'start', workerToken: 'worker', request});
  assert.equal(run.messages.length, 1, 'only READY; no manufactured result or rejection');
  assert.equal(run.timers.length, 1);
});

test('bootstrap bounds UTF-8 bytes separately from characters and reports REJECTED before spawning', () => {
  const run = bootstrapRecorder();
  const request = {id: 'task_1', language: 'JAVASCRIPT', code: '你'.repeat(700000), files: {}, timeoutMs: 1000};
  const payload = JSON.stringify(startWire(request));
  assert.ok(payload.length < 2 * 1024 * 1024);
  assert.ok(Buffer.byteLength(payload) > 2 * 1024 * 1024);
  run.NativeRuntime.onmessage({data: payload});
  assert.equal(run.starts.length, 0);
  assert.equal(run.messages[1].result.status, 'REJECTED');
  assert.equal(run.timers.length, 0);
});

test('trusted main starts one private worker and blocks public constructor/prototype aliases and service workers', () => {
  const run = bootstrapRecorder(`(() => {
    const originalWorker = Worker;
    Object.defineProperty(Worker.prototype, 'constructor', {get() { return originalWorker; }, configurable: true});
    globalThis.WorkerAlias = Worker;
    globalThis.WorkerPrototype = Worker.prototype;
    globalThis.SharedWorkerPrototype = SharedWorker.prototype;
    globalThis.serviceWorkerCalls = [];
    globalThis.ServiceWorkerContainer = class { register() {
      serviceWorkerCalls.push('original register');
      throw new Error('original method must never be called');
    } };
    globalThis.Navigator = class {};
    const container = new ServiceWorkerContainer();
    Object.defineProperty(Navigator.prototype, 'serviceWorker', {get() { return container; }, configurable: true});
    globalThis.navigator = new Navigator();
  })()`);
  assert.equal(run.messages[0].worker, true, 'sealing succeeded; private worker remains available');
  const probes = vm.runInContext(`(() => {
    const actions = [
      ['Worker', true, () => new Worker('/worker.js')],
      ['Worker direct call', false, () => Worker('/worker.js')],
      ['SharedWorker', true, () => new SharedWorker('/worker.js')],
      ['WorkerAlias', true, () => new WorkerAlias('/worker.js')],
      ['WorkerPrototype.constructor', true, () => new WorkerPrototype.constructor('/worker.js')],
      ['SharedWorkerPrototype.constructor', true, () => new SharedWorkerPrototype.constructor('/worker.js')],
      ['navigator.serviceWorker', false, () => navigator.serviceWorker()],
      ['ServiceWorkerContainer.register', false, () => ServiceWorkerContainer.prototype.register.call({}, '/worker.js')],
    ];
    // Evaluate EVERY probe; .every would short-circuit and leave later entrypoints untested.
    return actions.map(([name, constructorProbe, action]) => {
      try { action(); return {name, denied: false, errorName: null, message: null}; }
      catch (error) {
        // The deny arrow is deliberately nonconstructible: new throws TypeError BEFORE
        // its body. Direct getter/method calls must still throw the explicit deny Error.
        const explicitDeny = error.name === 'Error' && error.message === 'Only the trusted bootstrap may start a worker';
        return {name, denied: explicitDeny || (constructorProbe && error.name === 'TypeError'),
          errorName: error.name, message: error.message};
      }
    });
  })()`, run.sandbox);
  for (const probe of probes) assert.equal(probe.denied, true, `${probe.name}: ${probe.errorName}: ${probe.message}`);
  assert.equal(probes.length, 8);
  assert.equal(run.starts.length, 0, 'no original public Worker/SharedWorker constructor ran');
  assert.equal(run.dispatched.length, 0);
  assert.equal(vm.runInContext('serviceWorkerCalls.length', run.sandbox), 0, 'no original serviceworker register method ran');
  const wire = startWire({id: 'task_1', language: 'JAVASCRIPT', code: '1', files: {}, timeoutMs: 1000});
  run.NativeRuntime.onmessage({data: JSON.stringify(wire)});
  run.NativeRuntime.onmessage({data: JSON.stringify({...wire, nativeToken: 'different'})});
  assert.equal(run.starts.length, 1);
  assert.equal(run.dispatched.length, 1);
  run.NativeRuntime.onmessage({data: JSON.stringify({kind: 'stop', nativeToken: 'native', workerToken: 'worker'})});
  assert.equal(run.terminated.length, 1);
  assert.deepEqual(run.messages[1], {kind: 'terminated', nativeToken: 'native', workerToken: 'worker'});
  run.NativeRuntime.onmessage({data: JSON.stringify(wire)});
  assert.equal(run.starts.length, 1);
});

test('main fails closed when a public spawning original is nonconfigurable', () => {
  const run = bootstrapRecorder(`Object.defineProperty(globalThis, 'Worker', {value: Worker, writable: false, configurable: false});`);
  assert.equal(run.messages[0].worker, false);
  run.NativeRuntime.onmessage({data: JSON.stringify(startWire({id: 'task_1', language: 'JAVASCRIPT', code: '1', files: {}, timeoutMs: 1000}))});
  assert.equal(run.starts.length, 0);
  assert.equal(run.messages[1].result.status, 'UNAVAILABLE');
});

test('malformed authenticated START yields REJECTED rather than a timer-only failure', () => {
  const run = bootstrapRecorder();
  run.NativeRuntime.onmessage({data: JSON.stringify(startWire({id: 'task_1', language: 'JAVASCRIPT', code: '1', files: {}, timeoutMs: '1000'}))});
  assert.equal(run.starts.length, 0);
  assert.equal(run.timers.length, 0);
  assert.equal(run.messages[1].result.status, 'REJECTED');
});
