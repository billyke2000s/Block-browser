/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

"use strict";

/*
 * Block Browser's ad blocker.
 *
 * Every request a page makes is checked against blocklist.txt (StevenBlack hosts + HaGeZi Multi PRO, one domain per
 * line; a listed domain also blocks all its subdomains). Matching requests are cancelled; a blocked page (the whole
 * tab navigating to a listed domain) shows blocked.html instead. Sites the user turned ad blocking off for are left
 * alone. Blocked requests are reported to the app in batches for the statistics on the home page; for private tabs
 * neither requests nor domains are reported.
 *
 * The app owns the list of sites with blocking turned off, and the switch that turns blocking off everywhere, and
 * sends them over the native port. How many requests each tab's current page had blocked is passed to that tab's
 * content script (page.js), which hands it to the app for the site information panel.
 */

const NATIVE_APP = "blockbrowserBlocker";
const FLUSH_MS = 2000;
const TAB_NOTIFY_MS = 500;

let domains = null;
let enabled = true;
let allowed = new Set();
let privateOverrides = new Map();
let port = null;
let retryMs = 1000;
const pendingHosts = new Map(); // host -> count, normal tabs
let flushTimer = null;
const topHost = new Map(); // tabId -> host of the page shown in it
const tabBlocked = new Map(); // tabId -> requests blocked on the page shown in it (private tabs too; never stored)
const tabTimers = new Map();

const loading = fetch(browser.runtime.getURL("blocklist.txt"))
  .then(r => r.text())
  .then(text => {
    const set = new Set();
    for (const raw of text.split("\n")) {
      const line = raw.trim();
      if (line && line[0] !== "#") {
        set.add(line);
      }
    }
    domains = set;
    send({ type: "ready", domains: set.size });
  })
  .catch(e => {
    console.error("Block Browser: could not load the blocklist", e);
    domains = new Set();
  });

function hostOf(url) {
  try {
    const u = new URL(url);
    return u.protocol === "http:" || u.protocol === "https:" ? u.hostname.toLowerCase() : "";
  } catch (e) {
    return "";
  }
}

/** The listed domain that blocks host (host itself or a parent), or null. */
function listed(host) {
  let h = host;
  for (;;) {
    if (domains.has(h)) {
      return h;
    }
    const dot = h.indexOf(".");
    if (dot < 0) {
      return null;
    }
    h = h.slice(dot + 1);
  }
}

/** Whether the user turned blocking off for this page's site (the host or any parent domain). */
function isAllowed(pageHost, incognito) {
  let h = pageHost;
  if (incognito) {
    while (h) {
      if (privateOverrides.has(h)) return !privateOverrides.get(h);
      const dot = h.indexOf(".");
      h = dot < 0 ? "" : h.slice(dot + 1);
    }
    h = pageHost;
  }
  while (h) {
    if (allowed.has(h)) {
      return true;
    }
    const dot = h.indexOf(".");
    h = dot < 0 ? "" : h.slice(dot + 1);
  }
  return false;
}

function count(host, incognito) {
  if (incognito) return;
  pendingHosts.set(host, (pendingHosts.get(host) || 0) + 1);
  if (!flushTimer) {
    flushTimer = setTimeout(flush, FLUSH_MS);
  }
}

function countTab(tabId) {
  if (tabId < 0) return;
  tabBlocked.set(tabId, (tabBlocked.get(tabId) || 0) + 1);
  notifyTab(tabId);
}

function notifyTab(tabId) {
  if (tabTimers.has(tabId)) return;
  tabTimers.set(tabId, setTimeout(() => {
    tabTimers.delete(tabId);
    browser.tabs.sendMessage(tabId, { type: "count", count: tabBlocked.get(tabId) || 0 }, { frameId: 0 })
      .catch(() => {
        // The page's content script isn't there yet; it asks for the count when it starts.
      });
  }, TAB_NOTIFY_MS));
}

function flush() {
  flushTimer = null;
  if (!pendingHosts.size) {
    return;
  }
  const hosts = {};
  for (const [h, n] of pendingHosts) {
    hosts[h] = n;
  }
  if (send({ type: "blocked", hosts })) {
    pendingHosts.clear();
  } else {
    flushTimer = setTimeout(flush, FLUSH_MS);
  }
}

function send(message) {
  if (!port) {
    return false;
  }
  try {
    port.postMessage(message);
    return true;
  } catch (e) {
    return false;
  }
}

function connect() {
  try {
    port = browser.runtime.connectNative(NATIVE_APP);
  } catch (e) {
    port = null;
    setTimeout(connect, retryMs);
    retryMs = Math.min(retryMs * 2, 30000);
    return;
  }
  port.onMessage.addListener(message => {
    retryMs = 1000;
    if (message && message.type === "allowed" && Array.isArray(message.hosts)) {
      allowed = new Set(message.hosts.map(h => String(h).toLowerCase()));
      privateOverrides = new Map(Object.entries(message.privateOverrides || {}));
      enabled = message.enabled !== false;
    }
  });
  port.onDisconnect.addListener(() => {
    port = null;
    setTimeout(connect, retryMs);
    retryMs = Math.min(retryMs * 2, 30000);
  });
  if (domains) {
    send({ type: "ready", domains: domains.size });
  }
}
connect();

async function onBeforeRequest(details) {
  if (!domains) {
    await loading;
  }
  const host = hostOf(details.url);
  if (!host) {
    return {};
  }
  if (details.type === "main_frame") {
    if (details.tabId >= 0) {
      topHost.set(details.tabId, host);
      tabBlocked.set(details.tabId, 0);
    }
    const hit = enabled && listed(host);
    if (!hit || isAllowed(host, details.incognito)) {
      return {};
    }
    count(hit, details.incognito);
    countTab(details.tabId);
    return {
      redirectUrl:
        browser.runtime.getURL("blocked.html") +
        "?host=" + encodeURIComponent(host) + "&url=" + encodeURIComponent(details.url),
    };
  }
  if (!enabled) {
    return {};
  }
  const page =
    (details.tabId >= 0 && topHost.get(details.tabId)) ||
    hostOf((details.frameAncestors && details.frameAncestors.length &&
      details.frameAncestors[details.frameAncestors.length - 1].url) || details.documentUrl || "");
  if (page && isAllowed(page, details.incognito)) {
    return {};
  }
  const hit = listed(host);
  if (!hit) {
    return {};
  }
  count(hit, details.incognito);
  countTab(details.tabId);
  return { cancel: true };
}

browser.webRequest.onBeforeRequest.addListener(onBeforeRequest, { urls: ["<all_urls>"] }, ["blocking"]);
browser.tabs.onRemoved.addListener(tabId => {
  topHost.delete(tabId);
  tabBlocked.delete(tabId);
  clearTimeout(tabTimers.get(tabId));
  tabTimers.delete(tabId);
});

// The blocked page's "Allow this site" button.
browser.runtime.onMessage.addListener((message, sender) => {
  // page.js asking how many requests its page had blocked so far.
  if (message?.type === "count" && sender.tab && sender.frameId === 0) {
    return Promise.resolve({ count: tabBlocked.get(sender.tab.id) || 0 });
  }
  if (sender.url?.split("?")[0] !== browser.runtime.getURL("blocked.html")) return undefined;
  if (message?.type !== "allow" || typeof message.host !== "string") return undefined;

  const incognito = sender.tab?.incognito === true;
  const host = message.host.toLowerCase();
  if (!send({ type: "allow", host, private: incognito })) return Promise.resolve({ ok: false });

  if (incognito) {
    privateOverrides.set(host, false);
  } else {
    allowed.add(host);
  }
  return Promise.resolve({ ok: true });
});
