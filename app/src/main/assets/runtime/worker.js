/* OpenWorkbench authored classic worker. Pyodide package files are unmodified, installed separately. */
(() => {
  'use strict';
  const ROOT = globalThis;
  const stringify = JSON.stringify.bind(JSON);
  const keys = Object.keys.bind(Object);
  const create = Object.create.bind(Object);
  const freeze = Object.freeze.bind(Object);
  const define = Object.defineProperty.bind(Object);
  const has = Function.call.bind(Object.prototype.hasOwnProperty);
  const string = String;
  const ErrorClass = Error;
  const getOwnDescriptor = Object.getOwnPropertyDescriptor.bind(Object);
  const getPrototype = Object.getPrototypeOf.bind(Object);
  const apply = Reflect.apply.bind(Reflect);
  const ownKeys = Reflect.ownKeys.bind(Reflect);
  const encoder = new TextEncoder();
  const encode = encoder.encode.bind(encoder);
  const Decoder = TextDecoder;
  const bytes = text => encode(text).length;
  const MAX_FILES = 30, MAX_INPUT = 131072, MAX_OUTPUT = 131072, MAX_CODE = 49152;
  const forbidden = new Set(['secrets','secret','credentials','credential','vault','keys','keystore','id_rsa','id_ed25519','authorized_keys','passwd','shadow','token','tokens']);
  const sensitiveSuffixes = ['.pem','.key','.p12','.pfx','.jks','.keystore','.env'];
  function validText(text) {
    if (typeof text !== 'string') throw new Error('Expected UTF-8 text');
    for (let i = 0; i < text.length; i++) {
      const n = text.charCodeAt(i);
      if (n >= 0xd800 && n <= 0xdbff) {
        const low = text.charCodeAt(++i);
        if (!(low >= 0xdc00 && low <= 0xdfff)) throw new Error('Malformed text');
      } else if (n >= 0xdc00 && n <= 0xdfff) throw new Error('Malformed text');
    }
    return text;
  }
  function validatePath(path) {
    validText(path);
    if (bytes(path) < 1 || bytes(path) > 240) throw new Error('Invalid virtual path length');
    const parts = path.split('/');
    if (parts.length > 12) throw new Error('Virtual path is too deep');
    for (const part of parts) {
      const lower = part.toLowerCase();
      if (!/^[A-Za-z0-9_][A-Za-z0-9_.-]{0,79}$/.test(part) || part.endsWith('.') || part.includes('..') ||
          forbidden.has(lower) || lower.includes('secret') || lower.includes('credential') ||
          sensitiveSuffixes.some(suffix => lower.endsWith(suffix))) throw new Error('Invalid or sensitive virtual path');
    }
    return path;
  }
  function validateSnapshot(files) {
    const paths = keys(files);
    if (paths.length > MAX_FILES) throw new Error('Too many virtual files');
    let size = 0;
    for (const path of paths) {
      validatePath(path); validText(files[path]);
      size += bytes(path) + bytes(files[path]);
      if (size > MAX_INPUT) throw new Error('Virtual workspace exceeds limit');
      if (paths.some(other => other !== path && other.startsWith(path + '/'))) throw new Error('Conflicting virtual paths');
    }
  }
  function createVirtualFs(input) {
    validateSnapshot(input);
    const files = create(null);
    for (const path of keys(input)) files[path] = input[path];
    return freeze({
      readText(path) { validatePath(path); if (!has(files, path)) throw new Error('Virtual file not found'); return files[path]; },
      writeText(path, text) {
        validatePath(path); validText(text);
        const next = create(null);
        for (const old of keys(files)) next[old] = files[old];
        next[path] = text; validateSnapshot(next); files[path] = text;
      },
      deleteFile(path) { validatePath(path); delete files[path]; },
      listFiles() { return keys(files).sort(); },
      // Snapshot stays in the trusted harness closure; do not expose this object to user code.
      snapshot() { const copy = create(null); for (const path of keys(files)) copy[path] = files[path]; return copy; }
    });
  }
  function diffFiles(before, after) {
    validateSnapshot(after);
    const changes = [];
    for (const path of keys(before).sort()) if (!has(after, path)) changes.push({path, operation: 'DELETE', content: null});
    for (const path of keys(after).sort()) if (!has(before, path) || before[path] !== after[path]) changes.push({path, operation: 'WRITE', content: after[path]});
    if (changes.length > MAX_FILES) throw new Error('Too many changed files');
    return changes;
  }
  // Pure helpers can be loaded by a Node test. Production never requires Node or a shell.
  if (typeof module === 'object' && module.exports) {
    module.exports = {validatePath, validateSnapshot, createVirtualFs, diffFiles};
    return;
  }
  const pristinePost = ROOT.postMessage.bind(ROOT);
  const pristineImport = ROOT.importScripts.bind(ROOT);
  const addListener = ROOT.addEventListener.bind(ROOT);
  const removeListener = ROOT.removeEventListener.bind(ROOT);
  // Capture before the interpreter loader/seal; use the real WebIDL constructors, not proxies.
  const pristineMessageChannel = capabilityValue(ROOT, 'MessageChannel');
  const pristineMessagePort = capabilityValue(ROOT, 'MessagePort');
  const indirectEval = eval; // Calling this variable evaluates in global scope, NOT this token-bearing closure.
  let started = false;
  let completed = false;
  let workerToken;
  let request;
  let stdout = '', stderr = '', outputBytes = 0;
  let outputExceeded = false;
  function result(status, value, changedFiles, message) {
    return {id: request.id, status, stdout, stderr, result: value === undefined ? null : value,
      exitCode: null, changedFiles: changedFiles || [], message: message || null, untrusted: true};
  }
  function complete(answer) {
    if (completed) return;
    completed = true;
    // Captured pristine native messaging function; the nonce is never a user global/property.
    const message = create(null);
    message.kind = 'result'; message.workerToken = workerToken; message.result = answer;
    pristinePost(message);
  }
  function append(channel, text) {
    validText(text);
    const size = bytes(text);
    if (outputBytes + size > MAX_OUTPUT) {
      outputExceeded = true;
      // Do not let retained text consume the bounded diagnostic/result budget.
      stdout = ''; stderr = '';
      // Send immediately, so even code which catches this exception cannot continue unbounded.
      complete(result('OUTPUT_LIMIT', null, [], 'Runtime output exceeds limit'));
      throw new Error('Runtime output exceeds limit');
    }
    outputBytes += size;
    if (channel === 'stdout') stdout += text; else stderr += text;
  }
  function display(value) {
    if (value === undefined) return null;
    if (typeof value === 'string') return validText(value);
    if (typeof value === 'bigint') return string(value);
    let rendered = stringify(value);
    if (rendered === undefined) rendered = string(value);
    return validText(rendered);
  }
  function lock(name, value) {
    try { define(ROOT, name, {value, writable: false, configurable: false}); } catch (_) {
      throw new Error('Worker capability could not be disabled');
    }
  }
  function freezeShadowablePrototype(prototype) {
    // Freezing inherited data properties normally forbids benign own shadows, breaking PyProxy.
    // Preserve only ORIGINAL configurable+writable DATA slots as shadow-safe accessors.
    for (const key of ownKeys(prototype)) {
      const descriptor = getOwnDescriptor(prototype, key);
      if (!descriptor || !descriptor.configurable || !descriptor.writable || !has(descriptor, 'value')) continue;
      const pristineValue = descriptor.value;
      define(prototype, key, {
        get() { return pristineValue; },
        set(value) {
          if (this === prototype || this === null || (typeof this !== 'object' && typeof this !== 'function')) {
            throw new ErrorClass('Protected runtime prototype mutation denied');
          }
          // This defines ONLY the descendant's own property, never changes the protected root.
          // Captured defineProperty also rejects frozen targets and invalid Proxy invariants.
          define(this, key, {value, writable: true, enumerable: true, configurable: true});
        },
        enumerable: descriptor.enumerable,
        configurable: false,
      });
    }
    freeze(prototype);
  }

  function unsupportedCapability() {
    const error = new ErrorClass('Provider exposes a worker capability that cannot be disabled');
    error.name = 'UnsupportedProviderError';
    throw error;
  }
  function capabilityValue(target, name) {
    for (let owner = target; owner; owner = getPrototype(owner)) {
      const descriptor = getOwnDescriptor(owner, name);
      if (!descriptor) continue;
      try { return has(descriptor, 'value') ? descriptor.value :
        (descriptor.get ? apply(descriptor.get, target, []) : undefined); }
      catch (_) { unsupportedCapability(); }
    }
  }
  function disableSlot(owner, name, deny) {
    const descriptor = getOwnDescriptor(owner, name);
    if (!descriptor) return;
    // A nonconfigurable but writable data method CAN be replaced; an original getter or
    // readonly capability cannot. Never continue to user code with such an exposed original.
    if (!descriptor.configurable && !(has(descriptor, 'value') && descriptor.writable)) {
      if (has(descriptor, 'value') && (descriptor.value === deny || descriptor.value == null)) return;
      unsupportedCapability();
    }
    try { define(owner, name, {value: deny, writable: false, configurable: false, enumerable: descriptor.enumerable}); }
    catch (_) { unsupportedCapability(); }
  }
  function disableChain(target, names, deny) {
    if (!target || (typeof target !== 'object' && typeof target !== 'function')) return;
    for (let owner = target; owner; owner = getPrototype(owner)) {
      for (const name of names) disableSlot(owner, name, deny);
    }
  }
  function sealLocalChannels() {
    // These ports connect only to each other in this worker. They cannot find a parent,
    // named channel, native bridge or vault; transferring a port out still requires a
    // denied global postMessage/Worker/network path. Pyodide's browser webloop needs them.
    for (const [name, klass] of [['MessageChannel', pristineMessageChannel], ['MessagePort', pristineMessagePort]]) {
      if (typeof klass === 'function' && klass.prototype) {
        // Preserve native receiver branding and event accessors (onmessage/start). Do not
        // freeze instances or proxy/bind port functions: native dispatch and FFI need them.
        // Include EventTarget ancestors so inherited event methods cannot be replaced.
        for (let prototype = klass.prototype; prototype && prototype !== Object.prototype; prototype = getPrototype(prototype)) {
          const constructor = getOwnDescriptor(prototype, 'constructor');
          freezeShadowablePrototype(prototype);
          if (constructor && typeof constructor.value === 'function') freeze(constructor.value);
        }
        freeze(klass);
      }
      lock(name, typeof klass === 'function' ? klass : undefined);
    }
  }
  function sealCapabilities() {
    // Network/CSP/WebStorage switches do NOT prevent IDB/OPFS/Cache disk effects. Deny
    // exposed storage entrypoints themselves, including original WebIDL prototype slots.
    // WebIDL globals may be own properties: ancestor getter placement is not assumed.
    const deny = () => { throw new ErrorClass('Offline worker capability denied'); };
    const globals = ['postMessage','close','importScripts','fetch','XMLHttpRequest','WebSocket','EventSource',
      'Worker','SharedWorker','BroadcastChannel','indexedDB','caches','cookieStore',
      'localStorage','sessionStorage','openDatabase','webkitStorageInfo','requestFileSystem','webkitRequestFileSystem',
      'resolveLocalFileSystemURL','webkitResolveLocalFileSystemURL'];
    const interfaces = [
      ['IDBFactory', ['open','deleteDatabase','databases']],
      ['CacheStorage', ['open','match','has','delete','keys']],
      ['CookieStore', ['get','getAll','set','delete']],
      ['CookieStoreManager', ['subscribe','unsubscribe','getSubscriptions']],
      ['Storage', ['getItem','setItem','removeItem','clear','key']],
      ['StorageManager', ['getDirectory','persist','persisted','estimate']],
      ['StorageBucketManager', ['open','delete','keys']],
      ['StorageBucket', ['getDirectory','indexedDB','caches']],
      ['ServiceWorkerContainer', ['register','getRegistration','getRegistrations','startMessages']],
      ['DeprecatedStorageQuota', ['requestQuota','queryUsageAndQuota']],
    ];
    // Capture only trusted interface objects before removing getters; no originals are
    // published to user globals, and no storage/spawn method is invoked here.
    const navigator = capabilityValue(ROOT, 'navigator');
    const targets = [
      [capabilityValue(ROOT, 'indexedDB'), interfaces[0][1]],
      [capabilityValue(ROOT, 'caches'), interfaces[1][1]],
      [capabilityValue(ROOT, 'cookieStore'), interfaces[2][1]],
      [capabilityValue(ROOT, 'webkitStorageInfo'), interfaces[9][1]],
    ];
    if (navigator) {
      targets.push([capabilityValue(navigator, 'storage'), interfaces[5][1]],
        [capabilityValue(navigator, 'storageBuckets'), interfaces[6][1]],
        [capabilityValue(navigator, 'serviceWorker'), interfaces[8][1]],
        [capabilityValue(navigator, 'webkitTemporaryStorage'), interfaces[9][1]],
        [capabilityValue(navigator, 'webkitPersistentStorage'), interfaces[9][1]]);
    }
    for (const [name, methods] of interfaces) {
      const klass = capabilityValue(ROOT, name);
      if (klass && klass.prototype) targets.push([klass.prototype, methods]);
    }
    for (const name of ['WorkerNavigator','Navigator']) {
      const klass = capabilityValue(ROOT, name);
      if (klass && klass.prototype) targets.push([klass.prototype, ['storage','storageBuckets','serviceWorker','webkitTemporaryStorage','webkitPersistentStorage']]);
    }
    const spawnConstructors = ['Worker','SharedWorker'].map(name => capabilityValue(ROOT, name)).filter(value => typeof value === 'function');
    for (const klass of spawnConstructors) {
      for (let owner = klass.prototype; owner; owner = getPrototype(owner)) {
        const descriptor = getOwnDescriptor(owner, 'constructor');
        if (descriptor && spawnConstructors.includes(capabilityValue(owner, 'constructor'))) disableSlot(owner, 'constructor', deny);
      }
    }
    // Also neutralize directly exposed constructor aliases on the global/prototype chain.
    for (let owner = ROOT; owner; owner = getPrototype(owner)) {
      for (const name of ownKeys(owner)) {
        const descriptor = getOwnDescriptor(owner, name);
        if (descriptor && has(descriptor, 'value') && spawnConstructors.includes(descriptor.value)) disableSlot(owner, name, deny);
      }
    }
    for (const [target, methods] of targets) disableChain(target, methods, deny);
    disableChain(navigator, ['storage','storageBuckets','serviceWorker','webkitTemporaryStorage','webkitPersistentStorage'], deny);
    disableChain(ROOT, globals, deny);
    for (const name of globals) lock(name, deny);
  }
  function sealUserEnvironment() {
    // Worker response CSP must separately set worker-src 'none' at the browser boundary.
    sealCapabilities();
    sealLocalChannels();
    // Pyodide 0.27.7 temporarily assigns Error.stackTraceLimit (including Infinity) while
    // preparing tracebacks. Keep the constructor frozen but preserve ONLY numeric assignment
    // through a private-backed accessor. Object.freeze does not disable accessor setters.
    const stackDescriptor = getOwnDescriptor(ErrorClass, 'stackTraceLimit');
    if (!stackDescriptor || stackDescriptor.configurable) {
      let stackLimit = stackDescriptor && typeof stackDescriptor.value === 'number' ? stackDescriptor.value : 10;
      define(ErrorClass, 'stackTraceLimit', {
        get() { return stackLimit; },
        set(value) { if (typeof value === 'number' && value >= 0) stackLimit = value; },
        enumerable: stackDescriptor ? stackDescriptor.enumerable : false,
        configurable: false,
      });
    } else if (!(typeof stackDescriptor.get === 'function' && typeof stackDescriptor.set === 'function')) {
      throw new ErrorClass('Provider cannot support hardened Pyodide stack trace limits');
    }
    lock('Error', ErrorClass);
    // Avoid root prototype/toJSON poisoning while allowing normal descendant shadows needed by FFI.
    const primordials = [['Object', Object], ['Array', Array], ['String', String], ['Number', Number],
      ['Boolean', Boolean], ['Function', Function], ['RegExp', RegExp], ['Map', Map], ['Set', Set],
      ['Promise', Promise], ['Error', ErrorClass], ['TextEncoder', TextEncoder], ['TextDecoder', TextDecoder]];
    for (const [name, klass] of primordials) {
      freezeShadowablePrototype(klass.prototype);
      freeze(klass);
      lock(name, klass);
    }
    freeze(JSON); freeze(Reflect);
    lock('JSON', JSON); lock('Reflect', Reflect);
  }
  async function runJavaScript(markEngineReady) {
    const fs = createVirtualFs(request.files);
    const workspace = freeze({readText: fs.readText, writeText: fs.writeText, deleteFile: fs.deleteFile, listFiles: fs.listFiles});
    lock('workspace', workspace);
    const consoleObject = create(null);
    for (const name of ['log','info','debug','warn','error']) consoleObject[name] = (...values) => {
      const texts = values.map(value => display(value) ?? 'undefined');
      append(name === 'warn' || name === 'error' ? 'stderr' : 'stdout', texts.join(' ') + '\n');
    };
    lock('console', freeze(consoleObject));
    sealUserEnvironment();
    markEngineReady();
    const value = await indirectEval(request.code);
    return {value: display(value), files: fs.snapshot()};
  }
  function snapshotMemFs(FS) {
    const files = create(null);
    let budget = 0, entries = 0;
    const decoder = new Decoder('utf-8', {fatal: true});
    function visit(dir, relative, depth) {
      if (depth > 12) throw new Error('Virtual workspace is too deep');
      const children = FS.readdir(dir);
      for (const name of children) {
        if (name === '.' || name === '..') continue;
        if (++entries > 360) throw new Error('Too many workspace entries');
        const path = relative ? relative + '/' + name : name;
        validatePath(path);
        const full = dir + '/' + name;
        const info = FS.lstat(full);
        if (FS.isLink(info.mode)) throw new Error('Workspace symlinks are not artifacts');
        if (FS.isDir(info.mode)) visit(full, path, depth + 1);
        else if (FS.isFile(info.mode)) {
          if (keys(files).length >= MAX_FILES || info.size > MAX_INPUT || budget + info.size + bytes(path) > MAX_INPUT) throw new Error('Workspace exceeds limit');
          const buffer = FS.readFile(full);
          files[path] = decoder.decode(buffer); // Artifacts are UTF-8 only, never binary or host files.
          budget += buffer.length + bytes(path);
        } else throw new Error('Nonregular workspace artifact denied');
      }
    }
    // Reject replacing the workspace root with a symlink as well as symlink descendants.
    const root = FS.lstat('/workspace');
    if (!FS.isDir(root.mode) || FS.isLink(root.mode)) throw new Error('Invalid workspace root');
    visit('/workspace', '', 0);
    validateSnapshot(files);
    return files;
  }
  async function runPython(markEngineReady) {
    // Check in the worker too: main-frame APIs alone are not proof of worker API support.
    if (typeof ROOT.structuredClone !== 'function' || typeof ROOT.WebAssembly !== 'object' ||
        typeof ROOT.WebAssembly.instantiate !== 'function' || typeof ROOT.WebAssembly.Memory !== 'function') {
      const unsupported = new Error('Provider lacks structuredClone/WebAssembly required by pinned Pyodide');
      unsupported.name = 'UnsupportedProviderError';
      throw unsupported;
    }
    // Baseline WASM/clone support alone does not prove the browser callback scheduler.
    // Do not misclassify a missing provider API as a Python user-code exception.
    if (typeof pristineMessageChannel !== 'function') {
      const unsupported = new ErrorClass('Provider lacks MessageChannel required by pinned Pyodide browser scheduling');
      unsupported.name = 'UnsupportedProviderError';
      throw unsupported;
    }
    // 0.27.7 uses classic pyodide.js + pyodide.asm.js. No module/latest loader.
    pristineImport('/python/pyodide.js');
    const load = ROOT.loadPyodide;
    if (typeof load !== 'function') throw new Error('Pinned Pyodide loader is unavailable');
    const base = ROOT.location.origin + '/python/';
    const pyodide = await load({indexURL: base, lockFileURL: base + 'pyodide-lock.json', stdLibURL: base + 'python_stdlib.zip',
      stdin: () => null, stdout: text => append('stdout', text + '\n'), stderr: text => append('stderr', text + '\n')});
    if (pyodide.version !== '0.27.7') throw new Error('Python runtime version mismatch');
    const FS = pyodide.FS;
    FS.mkdirTree('/workspace'); FS.chdir('/workspace');
    for (const path of keys(request.files)) {
      const slash = path.lastIndexOf('/');
      if (slash >= 0) FS.mkdirTree('/workspace/' + path.slice(0, slash));
      FS.writeFile('/workspace/' + path, request.files[path], {encoding: 'utf8'});
    }
    const outDecoder = new Decoder('utf-8');
    const errDecoder = new Decoder('utf-8');
    pyodide.setStdout({write(buffer) { append('stdout', outDecoder.decode(buffer, {stream: true})); return buffer.length; }});
    pyodide.setStderr({write(buffer) { append('stderr', errDecoder.decode(buffer, {stream: true})); return buffer.length; }});
    pyodide.setStdin({stdin: () => null});
    sealUserEnvironment();
    markEngineReady();
    // import js can see worker globals, NOT a DOM or native listener, tokens or app data.
    let value = await pyodide.runPythonAsync(request.code, {filename: '<runtime>'});
    let rendered;
    try {
      rendered = value && typeof value.destroy === 'function' ? string(value) : display(value);
    } finally { if (value && typeof value.destroy === 'function') value.destroy(); }
    append('stdout', outDecoder.decode()); append('stderr', errDecoder.decode());
    return {value: rendered, files: snapshotMemFs(FS)};
  }
  async function start(event) {
    if (started) return;
    const data = event.data;
    if (!data || data.kind !== 'start' || typeof data.workerToken !== 'string' || !data.request) return;
    started = true;
    removeListener('message', start);
    workerToken = data.workerToken; request = data.request;
    let engineReady = false;
    try {
      if (!/^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$/.test(request.id) || bytes(validText(request.code)) > MAX_CODE ||
          request.timeoutMs < 100 || request.timeoutMs > 60000) throw new Error('Invalid runtime request');
      validateSnapshot(request.files);
      if (request.language !== 'JAVASCRIPT' && request.language !== 'PYTHON') throw new Error('Unsupported runtime language');
      // Interpreter exceptions are CODE_ERROR; infrastructure errors are not fabricated successes.
      let answer;
      if (request.language === 'JAVASCRIPT') answer = await runJavaScript(() => { engineReady = true; });
      else {
        // A setup failure is ENGINE_ERROR; after setup, code errors are marked by Pyodide's PythonError.
        answer = await runPython(() => { engineReady = true; });
      }
      if (completed) return;
      const changes = diffFiles(request.files, answer.files);
      let finalBytes = outputBytes + bytes(answer.value || '');
      for (const change of changes) finalBytes += bytes(change.path) + bytes(change.content || '');
      if (finalBytes > MAX_OUTPUT) {
        // Retained stdout must leave room for the fixed diagnostic message.
        stdout = ''; stderr = '';
        complete(result('OUTPUT_LIMIT', null, [], 'Runtime output exceeds limit'));
      } else complete(result('SUCCESS', answer.value, changes));
    } catch (error) {
      if (completed) return;
      let message = 'Offline runtime execution failed';
      // Error strings are also untrusted and bounded; never include a host/native exception.
      try { message = validText(string(error && error.message ? error.message : error)).slice(0, 2048); } catch (_) {}
      if (outputBytes + bytes(message) > MAX_OUTPUT) { stdout = ''; stderr = ''; }
      const status = outputExceeded ? 'OUTPUT_LIMIT' : (!engineReady && error && error.name === 'UnsupportedProviderError' ? 'UNAVAILABLE' :
        (engineReady || (error && error.name === 'PythonError') ? 'CODE_ERROR' : 'ENGINE_ERROR'));
      complete(result(status, null, [], message));
    }
  }
  addListener('message', start);
})();
