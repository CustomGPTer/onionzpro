// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
'use strict';

let policy = {version: 5, online: false, generation: 0, scope: 'OFF', jsOrigins: []};
let lastContact = 0;
let permitted = new Set();
let registered = false;
const now = () => performance.now();
const live = current => registered && policy === current && current.online && now() - lastContact < 2000;
async function allowed(request) {
  const current = policy;
  if (!live(current) || !OnionGuard.valid(request.url, current.scope)) return false;
  if (['font', 'websocket', 'object', 'ping'].includes(request.type)) return false;
  if (current.blockMedia && ['media', 'image'].includes(request.type)) return false;
  if (current.scope === 'ABOUT' && ['sub_frame', 'script', 'xmlhttprequest', 'media'].includes(request.type)) {
    return false;
  }
  const target = OnionGuard.origin(request.url);
  const origin = request.type === 'main_frame' ? target :
    OnionGuard.origin(request.documentUrl || request.originUrl || '');
  if (origin !== target) return false;
  if (request.type === 'script' && !permitted.has(origin)) return false;
  try {
    const permit = await send({type: 'admit', version: 5, generation: current.generation,
      scope: current.scope, origin}, 1250);
    return live(current) && permit?.generation === current.generation && permit.allowed === true;
  } catch {
    return false;
  }
}
try {
  browser.webRequest.onBeforeRequest.addListener(async request => ({cancel: !await allowed(request)}),
    {urls: ['<all_urls>']}, ['blocking']);
  browser.webRequest.onHeadersReceived.addListener(async request => {
    if (!await allowed(request)) return {cancel: true};
    if (!['main_frame','sub_frame'].includes(request.type)) return {};
    const headers = request.responseHeaders || [];
    headers.push({name: 'Content-Security-Policy', value: OnionGuard.csp(request.url, permitted, policy.scope)});
    headers.push({name: 'Referrer-Policy', value: 'no-referrer'});
    return {responseHeaders: headers};
  }, {urls: ['<all_urls>']}, ['blocking', 'responseHeaders']);
  registered = true;
} catch {
  policy.online = false;
}

function send(payload, deadline = 1500) {
  return new Promise((resolve, reject) => {
    const timeout = setTimeout(() => reject(new Error('Local policy channel timed out')), deadline);
    Promise.resolve().then(() => browser.runtime.sendNativeMessage('onionz_guard', payload))
      .then(result => { clearTimeout(timeout); resolve(result); }, error => { clearTimeout(timeout); reject(error); });
  });
}

let busy = false;
async function heartbeat() {
  if (busy) return;
  busy = true;
  try {
    if (!registered) {
      await send({type: 'failure', version: 5});
      return;
    }
    const next = await send({type: 'hello', version: 5, registered: true});
    if (!next || next.version !== 5 || !['OFF', 'ONION', 'ABOUT'].includes(next.scope)) {
      throw new Error('Invalid policy');
    }
    if (policy.generation !== next.generation || policy.online !== next.online || policy.scope !== next.scope) {
      policy = next;
      permitted = new Set(policy.jsOrigins || []);
    }
    lastContact = now();
    // Native admission stays closed until this installed policy is acknowledged.
    const confirmation = await send({type: 'ack', version: 5, registered: true,
      generation: next.generation, online: next.online});
    if (!confirmation || confirmation.generation !== next.generation ||
        confirmation.online !== next.online) throw new Error('Policy changed');
  } catch {
    policy.online = false;
    lastContact = 0;
  } finally {
    busy = false;
  }
}
heartbeat();
setInterval(heartbeat, 650);
