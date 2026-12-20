// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
'use strict';

const assert = require('node:assert/strict');
const {execFileSync} = require('node:child_process');
const vm = require('node:vm');

const apk = process.argv[2];
if (!apk) throw new Error('Supply a composed Onionz Pro APK');
const actor = execFileSync('python3', ['-c', [
  'from io import BytesIO',
  'from sys import argv, stdout',
  'from zipfile import ZipFile',
  'with ZipFile(argv[1]) as package:',
  '    with ZipFile(BytesIO(package.read("assets/omni.ja"))) as engine:',
  '        stdout.buffer.write(engine.read("moz-src/toolkit/modules/TorAndroidIntegration.sys.mjs"))',
].join('\n'), apk], {encoding: 'utf8'});

let startCount = 0;
let cancelCount = 0;
let stopCount = 0;
let reconnectCount = 0;
let complete;
const tor = {
  stageName: 'Start',
  beginBootstrapping: () => {
    startCount += 1;
    tor.stageName = 'Bootstrapping';
    return new Promise(resolve => { complete = resolve; });
  },
  cancelBootstrapping: () => { cancelCount += 1; },
};
const provider = {
  stopBootstrap: async () => { stopCount += 1; },
  connect: async () => { reconnectCount += 1; },
};
const context = {
  ChromeUtils: {
    defineESModuleGetters: target => {
      target.TorConnect = tor;
      target.TorProviderBuilder = {currentState: () => 'Running', build: async () => provider};
    },
  },
  console: {createInstance: () => ({debug() {}, error() {}})},
};
vm.runInNewContext(actor.replace('export const TorAndroidIntegration=',
  'globalThis.TorAndroidIntegration='), context);
const event = action => new Promise((resolve, reject) => {
  context.TorAndroidIntegration.onEvent('GeckoView:Onionz:' + action, {}, {onSuccess: resolve, onError: reject});
});

(async () => {
  await event('Resume');
  await event('Resume');
  assert.equal(startCount, 1);
  const stopping = event('Suspend');
  assert.equal(cancelCount, 1);
  assert.equal(stopCount, 0);
  complete();
  await stopping;
  assert.equal(stopCount, 1);
  tor.stageName = 'Bootstrapped';
  await event('Resume');
  assert.equal(startCount, 1);
  assert.equal(reconnectCount, 1);
  await event('Suspend');
  assert.equal(stopCount, 2);
  provider.stopBootstrap = async () => { throw new Error('Tor provider stopped responding'); };
  await assert.rejects(event('Suspend'), /Tor provider stopped responding/);
  console.log('PASS engine resource overlay for bootstrap, suspend, resume and failure handling');
})().catch(error => {
  console.error(error);
  process.exitCode = 1;
});
