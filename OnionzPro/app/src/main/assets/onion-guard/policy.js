// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
'use strict';

(function(scope) {
  const label = '[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?';
  const onion = new RegExp('^(?:' + label + '\\.)*[a-z2-7]{56}\\.onion$');
  const url = raw => {
    if (typeof raw !== 'string' || raw.length > 4096 || /[\x00-\x20\\\x7f]/.test(raw)) return null;
    const authority = raw.match(/^https?:\/\/([^/?#]+)/i);
    if (!authority || authority[1].includes('@')) return null;
    try { return new URL(raw); } catch { return null; }
  };
  const valid = (raw, mode) => {
    const parsed = url(raw);
    if (!parsed || parsed.username || parsed.password || parsed.port) return false;
    const host = parsed.hostname.toLowerCase();
    if (mode === 'ABOUT') return parsed.protocol === 'https:' && host === 'torusapps.com';
    return mode === 'ONION' && host.length <= 253 && onion.test(host);
  };
  const origin = raw => {
    const parsed = url(raw);
    return parsed ? parsed.origin : '';
  };
  const csp = (raw, permitted, mode) => {
    const destinations = "'self'";
    const script = mode === 'ONION' && permitted.has(origin(raw))
      ? origin(raw) + " 'unsafe-inline'" : "'none'";
    return "default-src 'none'; img-src " + destinations + "; media-src " + destinations +
      "; script-src " + script + "; style-src " + destinations + " 'unsafe-inline'; font-src 'none'; " +
      "object-src 'none'; worker-src 'none'; frame-src " + (mode === 'ONION' ? destinations : "'none'") +
      "; connect-src " + (mode === 'ONION' ? destinations : "'none'") +
      "; base-uri 'self'; form-action " + (mode === 'ONION' ? destinations : "'none'");
  };
  scope.OnionGuard = {valid, origin, csp};
})(globalThis);
