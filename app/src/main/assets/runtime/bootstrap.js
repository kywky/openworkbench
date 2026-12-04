/* OpenWorkbench authored bootstrap. No repository strings are inserted into this source. */
(() => {
  'use strict';
  const stringify = JSON.stringify.bind(JSON);
  const parse = JSON.parse.bind(JSON);
  const native = globalThis.NativeRuntime;
  if (!native || typeof native.postMessage !== 'function') return;
  const send = native.postMessage.bind(native);
  const ROOT = globalThis;
  const WorkerClass = typeof Worker === 'function' ? Worker : null;
  const define = Object.defineProperty.bind(Object);
  const descriptorOf = Object.getOwnPropertyDescriptor.bind(Object);
  const prototypeOf = Object.getPrototypeOf.bind(Object);
  const ownKeys = Reflect.ownKeys.bind(Reflect);
  const has = Function.call.bind(Object.prototype.hasOwnProperty);
  const apply = Reflect.apply.bind(Reflect);
  // Separate from the 1 MiB RESULT bound. 48 KiB code + 128 KiB files can escape 6x.
  const MAX_START_MESSAGE_BYTES = 2 * 1024 * 1024;
  function utf8Length(text) {
    let bytes = 0;
    for (let i = 0; i < text.length; i++) {
      const value = text.charCodeAt(i);
      if (value >= 0xd800 && value <= 0xdbff) {
        const low = text.charCodeAt(++i);
        if (!(low >= 0xdc00 && low <= 0xdfff)) throw new Error('Malformed runtime message');
        bytes += 4;
      } else if (value >= 0xdc00 && value <= 0xdfff) throw new Error('Malformed runtime message');
      else bytes += value < 0x80 ? 1 : (value < 0x800 ? 2 : 3);
    }
    return bytes;
  }
  function preventPublicSpawn() {
    const deny = () => { throw new Error('Only the trusted bootstrap may start a worker'); };
    function disable(owner, name) {
      const descriptor = descriptorOf(owner, name);
      if (!descriptor) return;
      if (!descriptor.configurable && !(has(descriptor, 'value') && descriptor.writable)) {
        if (has(descriptor, 'value') && (descriptor.value === deny || descriptor.value == null)) return;
        throw new Error('Provider cannot disable public worker spawning');
      }
      define(owner, name, {value: deny, writable: false, configurable: false, enumerable: descriptor.enumerable});
    }
    function chain(target, names) {
      for (let owner = target; owner; owner = prototypeOf(owner)) for (const name of names) disable(owner, name);
    }
    const shared = typeof ROOT.SharedWorker === 'function' ? ROOT.SharedWorker : null;
    const constructors = [WorkerClass, shared].filter(value => value !== null);
    for (const klass of constructors) {
      for (let owner = klass.prototype; owner; owner = prototypeOf(owner)) {
        const descriptor = descriptorOf(owner, 'constructor');
        if (!descriptor) continue;
        const value = has(descriptor, 'value') ? descriptor.value : (descriptor.get ? apply(descriptor.get, owner, []) : undefined);
        if (constructors.includes(value)) disable(owner, 'constructor');
      }
    }
    for (let owner = ROOT; owner; owner = prototypeOf(owner)) {
      for (const name of ownKeys(owner)) {
        const descriptor = descriptorOf(owner, name);
        if (descriptor && has(descriptor, 'value') && constructors.includes(descriptor.value)) disable(owner, name);
      }
    }
    const navigator = ROOT.navigator;
    if (navigator) {
      // Get the container before disabling any own/prototype WebIDL getter.
      const serviceWorker = navigator.serviceWorker;
      chain(serviceWorker, ['register','getRegistration','getRegistrations','startMessages']);
      chain(navigator, ['serviceWorker']);
    }
    for (const name of ['Navigator','WorkerNavigator']) {
      const klass = ROOT[name];
      if (klass && klass.prototype) chain(klass.prototype, ['serviceWorker']);
    }
    const container = ROOT.ServiceWorkerContainer;
    if (container && container.prototype) chain(container.prototype, ['register','getRegistration','getRegistrations','startMessages']);
    chain(ROOT, ['Worker','SharedWorker']);
    for (const name of ['Worker','SharedWorker']) define(ROOT, name, {value: deny, writable: false, configurable: false});
  }
  let spawnSealed = false;
  try { preventPublicSpawn(); spawnSealed = true; } catch (_) {}
  let structuredCloneSupported = false;
  let webAssemblySupported = false;
  try {
    structuredCloneSupported = typeof globalThis.structuredClone === 'function' && globalThis.structuredClone({check: 1}).check === 1;
  } catch (_) {}
  try {
    webAssemblySupported = typeof globalThis.WebAssembly === 'object' &&
      typeof WebAssembly.instantiate === 'function' && typeof WebAssembly.Memory === 'function' &&
      typeof WebAssembly.validate === 'function' && WebAssembly.validate(new Uint8Array([0,97,115,109,1,0,0,0]));
  } catch (_) {}
  const capabilities = {kind: 'ready', worker: WorkerClass !== null && spawnSealed,
    structuredClone: structuredCloneSupported, webAssembly: webAssemblySupported};
  let task = null;
  let worker = null;
  let finished = false;
  let timer = null;
  let trustedWorkerStarted = false;
  function createTrustedWorker() {
    if (trustedWorkerStarted || !spawnSealed || !WorkerClass) throw new Error('Trusted worker already used or unavailable');
    trustedWorkerStarted = true;
    // This pristine constructor is private. The main CSP permits this ONE classic worker;
    // /worker.js response CSP must prohibit all further spawning with worker-src 'none'.
    return new WorkerClass('/worker.js', {name: 'offline-runtime'});
  }
  const envelope = (kind, result) => {
    const data = {kind, nativeToken: task.nativeToken, workerToken: task.workerToken};
    if (result !== undefined) data.result = result;
    return stringify(data);
  };
  function terminate() {
    if (worker) { worker.terminate(); worker = null; }
    if (timer !== null) { clearTimeout(timer); timer = null; }
  }
  function finish(result) {
    if (finished || !task) return;
    finished = true;
    // Terminate before acknowledging completion, even if user code scheduled more work.
    terminate();
    send(envelope('result', result));
  }
  function failure(status, message) {
    finish({id: task.request.id, status, stdout: '', stderr: '', result: null,
      exitCode: null, changedFiles: [], message, untrusted: true});
  }
  native.onmessage = event => {
    if (typeof event.data !== 'string' || event.data.length > MAX_START_MESSAGE_BYTES) return;
    let data, messageBytes;
    try { messageBytes = utf8Length(event.data); data = parse(event.data); } catch (_) { return; }
    if (!data || typeof data !== 'object') return;
    if (data.kind === 'stop' && task && data.nativeToken === task.nativeToken && data.workerToken === task.workerToken) {
      finished = true;
      terminate();
      send(envelope('terminated'));
      return;
    }
    if (data.kind !== 'start' || task || typeof data.nativeToken !== 'string' || typeof data.workerToken !== 'string' ||
        !data.request || typeof data.request.id !== 'string') return;
    task = data;
    if (messageBytes > MAX_START_MESSAGE_BYTES) {
      failure('REJECTED', 'Runtime START message exceeds limit');
      return;
    }
    if ((task.request.language !== 'JAVASCRIPT' && task.request.language !== 'PYTHON') ||
        typeof task.request.code !== 'string' || !task.request.files || typeof task.request.files !== 'object' ||
        !Number.isInteger(task.request.timeoutMs) || task.request.timeoutMs < 100 || task.request.timeoutMs > 60000) {
      failure('REJECTED', 'Invalid runtime START request');
      return;
    }
    if (!capabilities.worker || (task.request.language === 'PYTHON' && (!capabilities.structuredClone || !capabilities.webAssembly))) {
      failure('UNAVAILABLE', 'Provider lacks required offline Worker/Python WASM capabilities');
      return;
    }
    try {
      worker = createTrustedWorker(); // Classic, not a module; only one trusted start.
      worker.onmessage = event => {
        const response = event.data;
        if (!response || response.workerToken !== task.workerToken || response.kind !== 'result') return;
        finish(response.result);
      };
      worker.onerror = event => {
        event.preventDefault();
        failure('ENGINE_ERROR', 'Offline worker failed to load or execute');
      };
      worker.onmessageerror = () => failure('ENGINE_ERROR', 'Invalid worker message');
      timer = setTimeout(() => failure('TIMED_OUT', 'Runtime wall timeout exceeded'), task.request.timeoutMs);
      // The native nonce remains ONLY in this trusted main page. User code runs only in worker.
      worker.postMessage({kind: 'start', workerToken: task.workerToken, request: task.request});
    } catch (_) { failure('ENGINE_ERROR', 'Could not create isolated worker'); }
  };
  send(stringify(capabilities));
})();
