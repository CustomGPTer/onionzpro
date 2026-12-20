// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
'use strict';
const fs = require('node:fs');
const vm = require('node:vm');
const assert = require('node:assert/strict');

const base = 'app/src/main/assets/onion-guard/';
const onion = 'http://' + 'a'.repeat(56) + '.onion/';
const other = 'http://' + 'b'.repeat(56) + '.onion/';
const torus = 'https://torusapps.com/onionzpro/';
const callbacks = {};
let configured = {online: false, scope: 'OFF', version: 5, generation: 1, jsOrigins: []};
let browserOrigin = new URL(onion).origin;
let acknowledged = 0;
let heartbeat;
let time = 20;
let decline = false;
let readyDuringAcknowledgement = false;

async function allowed(url, options = {}) {
  return !(await callbacks.requests({url, type: 'main_frame', tabId: 1, method: 'GET', ...options})).cancel;
}

const engine = {
  URL, performance: {now: () => time}, setTimeout, clearTimeout,
  setInterval: callback => { heartbeat = callback; },
  browser: {
    webRequest: {
      onBeforeRequest: {addListener: callback => { callbacks.requests = callback; }},
      onHeadersReceived: {addListener: callback => { callbacks.headers = callback; }},
    },
    runtime: {sendNativeMessage: async (_name, message) => {
      if (message.type === 'admit') return {
        generation: configured.generation,
        allowed: configured.online && message.generation === acknowledged &&
          message.generation === configured.generation && message.scope === configured.scope &&
          message.origin === browserOrigin,
      };
      if (message.type === 'ack' && decline) return {...configured, generation: configured.generation + 1};
      if (message.type === 'ack') {
        assert.equal(message.online, configured.online);
        acknowledged = message.generation;
      }
      if (message.type === 'ack' && configured.online && configured.scope === 'ONION') {
        readyDuringAcknowledgement = await allowed(onion);
      }
      return {...configured};
    }},
  },
};

(async () => {
  vm.createContext(engine);
  vm.runInContext(fs.readFileSync(base + 'policy.js', 'utf8'), engine);
  vm.runInContext(fs.readFileSync(base + 'background.js', 'utf8'), engine);
  await new Promise(resolve => setImmediate(resolve));
  assert(!await allowed(onion));
  assert(!await allowed(torus));

  configured = {...configured, scope: 'ONION', online: true, generation: 2};
  await heartbeat();
  assert(await allowed(onion));
  assert(readyDuringAcknowledgement);
  assert(!await allowed(torus));
  assert(!await allowed('https://example.invalid/'));
  assert(!await allowed(onion, {type: 'script', documentUrl: onion}));
  assert(!await allowed(onion, {type: 'websocket', documentUrl: onion}));
  assert(!await allowed('http://' + 'a'.repeat(56) + '.onion:85/'));
  assert(!await allowed(onion.replace('http://', 'http://user@')));
  assert(await allowed(onion, {type: 'image', documentUrl: onion}));
  assert(!await allowed(other, {type: 'image', documentUrl: onion}));
  assert(!await allowed(other, {type: 'sub_frame', documentUrl: onion}));
  assert(!await allowed(other));
  assert(!await allowed(onion, {type: 'other', tabId: -1}));
  browserOrigin = new URL(other).origin;
  assert(!await allowed(onion));
  assert(!await allowed(onion, {type: 'image', documentUrl: onion}));
  assert(await allowed(other));
  browserOrigin = '';
  assert(!await allowed(other));
  browserOrigin = new URL(onion).origin;

  configured = {...configured, blockMedia: true, generation: 3};
  assert(!await allowed(onion));
  await heartbeat();
  assert(!await allowed(onion, {type: 'image', documentUrl: onion}));
  assert(await allowed(onion));

  configured = {...configured, scope: 'ABOUT', generation: 4};
  browserOrigin = new URL(torus).origin;
  await heartbeat();
  assert(await allowed(torus));
  assert(!await allowed(onion));
  assert(!await allowed(torus, {type: 'script', documentUrl: torus}));
  assert(!await allowed(torus, {type: 'sub_frame', documentUrl: torus}));
  assert(!await allowed('http://torusapps.com/'));
  assert(!await allowed('https://torusapps.com:444/'));
  assert(!await allowed('https://torusapps.com.external.invalid/'));
  const headers = await callbacks.headers({url: torus, type: 'main_frame'});
  assert(headers.responseHeaders.some(header => header.name === 'Referrer-Policy' && header.value === 'no-referrer'));
  assert(headers.responseHeaders.some(header => header.name === 'Content-Security-Policy' && header.value.includes("img-src 'self'")));
  time += 2100;
  assert(!await allowed(torus));
  decline = true;
  await heartbeat();
  assert(!await allowed(torus));
  console.log('PASS browser origin binding, installed-before-ack policy, unowned request denial, route revocation and expiry');
})().catch(error => { console.error(error); process.exitCode = 1; });
