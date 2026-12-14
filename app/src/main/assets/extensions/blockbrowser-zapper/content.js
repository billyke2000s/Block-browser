/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

"use strict";

/*
 * Block Browser element remover (dark.js, loaded first, shares this port for Dark websites). The "Remove elements" menu item asks this script (through the native port) to
 * show a toolbar over the page. The user then taps what is in the way (a pop-up, a sign-up wall, a cookie banner,
 * a dark backdrop) and removes it, or lets "Clear overlays" find full-screen overlays by itself.
 *
 * Nothing is deleted from the page: removed elements are hidden with an inline `display: none !important`, so
 * Undo can bring them back and the site's own scripts keep working. Removing something also unlocks scrolling
 * when the page had disabled it, which is what most pop-ups do. Changes last until the page is reloaded.
 */

const NATIVE_APP = "blockbrowserZapper";
const MAX_RETRIES = 5;

let port = null;
let retries = 0;

function connect() {
  if (port) return;
  let p;
  try {
    p = browser.runtime.connectNative(NATIVE_APP);
  } catch (_) {
    // The browser may still be attaching the extension to this tab.
    retry();
    return;
  }
  port = p;
  p.onMessage.addListener(message => {
    retries = 0;
    if (message?.type === "pick") Picker.start();
    else if (message?.type === "dark") Dark.set(message.on);
  });
  p.onDisconnect.addListener(() => {
    if (port === p) port = null;
    retry();
  });
}

function retry() {
  if (retries >= MAX_RETRIES) return;
  retries++;
  setTimeout(connect, 500 * retries);
}

/** Style changes made by one action, so Undo can put each property back exactly as it was. */
class Change {
  constructor() {
    this.entries = [];
  }

  set(element, property, value) {
    this.entries.push([
      element, property, element.style.getPropertyValue(property), element.style.getPropertyPriority(property),
    ]);
    element.style.setProperty(property, value, "important");
  }

  undo() {
    for (const [element, property, value, priority] of this.entries.reverse()) {
      if (value) element.style.setProperty(property, value, priority);
      else element.style.removeProperty(property);
    }
  }

  get isEmpty() {
    return this.entries.length === 0;
  }
}

const Picker = {
  host: null,
  ui: null,
  selected: null,
  /** The elements "Bigger" stepped out of, so "Smaller" can go back. */
  narrower: [],
  /** One Change per Remove or Clear overlays, newest last. Kept after Done, until the page is left. */
  history: [],
  frame: 0,
  /** Toolbar at the top of the screen instead of the bottom, so things under it can be tapped. */
  barOnTop: false,

  start() {
    if (this.host) return;
    this.build();
    this.select(null);
    this.say("Tap what's in the way, or Clear overlays.");
    addEventListener("scroll", this.onViewportChange, true);
    addEventListener("resize", this.onViewportChange);
    addEventListener("keydown", this.onKey, true);
  },

  stop() {
    if (!this.host) return;
    removeEventListener("scroll", this.onViewportChange, true);
    removeEventListener("resize", this.onViewportChange);
    removeEventListener("keydown", this.onKey, true);
    cancelAnimationFrame(this.frame);
    this.host.remove();
    this.host = null;
    this.ui = null;
    this.selected = null;
    this.narrower = [];
  },

  build() {
    const host = document.createElement("div");
    host.setAttribute("data-blockbrowser-zapper", "");
    host.style.cssText =
      "all: initial !important; position: fixed !important; inset: 0 !important; " +
      "z-index: 2147483647 !important; pointer-events: none !important; display: block !important; " +
      // Dark websites inverts the page; invert the toolbar back so it looks the same.
      `filter: ${Dark.style ? Dark.filter : "none"} !important;`;
    const root = host.attachShadow({ mode: "closed" });
    root.innerHTML = `
      <style>
        * { box-sizing: border-box; font: 14px/1.3 system-ui, sans-serif; }
        .layer { position: fixed; inset: 0; pointer-events: auto; cursor: crosshair; touch-action: auto;
                 background: rgba(0, 0, 0, 0.04); }
        .box { position: fixed; display: none; pointer-events: none; border: 2px solid #e5484d;
               background: rgba(229, 72, 77, 0.18); border-radius: 2px; }
        .bar { position: fixed; left: 8px; right: 8px; bottom: calc(8px + env(safe-area-inset-bottom));
               pointer-events: auto; background: #1f1f23; color: #fff; border-radius: 12px; padding: 10px;
               box-shadow: 0 4px 18px rgba(0, 0, 0, 0.45); }
        .bar.top { bottom: auto; top: calc(8px + env(safe-area-inset-top)); }
        .head { display: flex; align-items: center; gap: 8px; margin: 0 2px 8px; }
        .label { flex: 1; min-height: 18px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
        .head button { flex: none; min-height: 32px; padding: 0 10px; }
        .label b { color: #ff9592; font-weight: 600; }
        .buttons { display: flex; flex-wrap: wrap; gap: 6px; }
        button { flex: 1 1 auto; min-height: 40px; padding: 0 12px; border: 0; border-radius: 8px;
                 background: #3a3a40; color: #fff; }
        button.primary { background: #e5484d; }
        button:disabled { opacity: 0.4; }
      </style>
      <div class="layer"></div>
      <div class="box"></div>
      <div class="bar">
        <div class="head">
          <div class="label"></div>
          <button data-action="move" aria-label="Move toolbar to the other end of the screen">⇅</button>
        </div>
        <div class="buttons">
          <button class="primary" data-action="remove">Remove</button>
          <button data-action="bigger">Bigger</button>
          <button data-action="smaller">Smaller</button>
          <button data-action="auto">Clear overlays</button>
          <button data-action="undo">Undo</button>
          <button data-action="done">Done</button>
        </div>
      </div>`;
    const ui = {
      layer: root.querySelector(".layer"),
      box: root.querySelector(".box"),
      bar: root.querySelector(".bar"),
      label: root.querySelector(".label"),
      buttons: {},
    };
    for (const button of root.querySelectorAll("button")) ui.buttons[button.dataset.action] = button;
    ui.layer.addEventListener("click", event => {
      event.preventDefault();
      event.stopPropagation();
      this.pickAt(event.clientX, event.clientY);
    });
    ui.bar.addEventListener("click", event => {
      event.stopPropagation();
      const action = event.target.closest("button")?.dataset.action;
      if (action) this[action]();
    });
    // Keep the page from reacting to taps on the toolbar.
    for (const type of ["pointerdown", "mousedown", "touchstart"]) {
      ui.bar.addEventListener(type, event => event.stopPropagation(), { passive: true });
    }
    (document.documentElement || document).appendChild(host);
    this.host = host;
    this.ui = ui;
  },

  /** The page element under a point, looking inside open shadow roots, never the page itself or the toolbar. */
  elementAt(x, y) {
    let root = document;
    let element = null;
    for (;;) {
      const hit = root.elementsFromPoint(x, y).find(e => e !== this.host && !this.host.contains(e));
      if (!hit || hit === element) break;
      element = hit;
      if (!hit.shadowRoot) break;
      root = hit.shadowRoot;
    }
    if (!element || element === document.documentElement || element === document.body) return null;
    return element;
  },

  pickAt(x, y) {
    const element = this.elementAt(x, y);
    this.narrower = [];
    this.select(element);
    if (!element) this.say("Nothing to remove there. Tap something else.");
  },

  select(element) {
    this.selected = element;
    const b = this.ui.buttons;
    b.remove.disabled = !element;
    b.bigger.disabled = !element || !this.parentOf(element);
    b.smaller.disabled = this.narrower.length === 0;
    b.undo.disabled = this.history.length === 0;
    if (element) this.say(`<b>${escapeHtml(describe(element))}</b>`);
    this.place();
  },

  parentOf(element) {
    const parent = element.parentElement || element.getRootNode()?.host || null;
    if (!parent || parent === document.body || parent === document.documentElement) return null;
    return parent;
  },

  place() {
    const { box, bar } = this.ui;
    const element = this.selected;
    if (!element || !element.isConnected) {
      box.style.display = "none";
      bar.classList.toggle("top", this.barOnTop);
      return;
    }
    bar.classList.toggle("top", this.barOnTop);
    const r = element.getBoundingClientRect();
    Object.assign(box.style, {
      display: "block",
      left: r.left + "px",
      top: r.top + "px",
      width: Math.max(r.width, 2) + "px",
      height: Math.max(r.height, 2) + "px",
    });
    // Keep the toolbar off a selection that sits at one end of the screen.
    if (r.height < innerHeight * 0.6) {
      if (r.top > innerHeight / 2) bar.classList.add("top");
      else if (r.bottom < innerHeight / 2) bar.classList.remove("top");
    }
  },

  onViewportChange: () => {
    if (!Picker.host) return;
    cancelAnimationFrame(Picker.frame);
    Picker.frame = requestAnimationFrame(() => Picker.ui && Picker.place());
  },

  onKey: event => {
    if (event.key === "Escape") {
      event.preventDefault();
      Picker.stop();
    }
  },

  say(html) {
    this.ui.label.innerHTML = html;
  },

  remove() {
    const element = this.selected;
    if (!element) return;
    const change = new Change();
    change.set(element, "display", "none");
    unlockScrolling(change);
    this.history.push(change);
    this.narrower = [];
    this.select(null);
    this.say("Removed. Tap something else, or Done.");
  },

  bigger() {
    const parent = this.selected && this.parentOf(this.selected);
    if (!parent) return;
    this.narrower.push(this.selected);
    this.select(parent);
  },

  smaller() {
    const child = this.narrower.pop();
    if (child) this.select(child);
  },

  auto() {
    const change = new Change();
    const count = clearOverlays(change, this.host);
    unlockScrolling(change);
    if (change.isEmpty) {
      this.select(null);
      this.say("No overlays found. Tap what's in the way instead.");
      return;
    }
    this.history.push(change);
    this.narrower = [];
    this.select(null);
    this.say(count > 0
      ? `Removed ${count} overlay${count === 1 ? "" : "s"}. Undo if too much went.`
      : "Unlocked the page. Tap anything still in the way.");
  },

  undo() {
    const change = this.history.pop();
    if (!change) return;
    change.undo();
    this.narrower = [];
    this.select(null);
    this.say("Put back. Tap what's in the way, or Clear overlays.");
  },

  move() {
    this.barOnTop = !this.ui.bar.classList.contains("top");
    this.ui.bar.classList.toggle("top", this.barOnTop);
  },

  done() {
    this.stop();
  },
};

/** Lets the page scroll again and removes blur, when a pop-up had locked it. */
function unlockScrolling(change) {
  const root = document.documentElement;
  const body = document.body;
  for (const element of [root, body]) {
    if (!element) continue;
    const style = getComputedStyle(element);
    if (style.overflowY === "hidden" || style.overflowY === "clip") change.set(element, "overflow-y", "auto");
    if (style.touchAction === "none") change.set(element, "touch-action", "auto");
    if (style.pointerEvents === "none") change.set(element, "pointer-events", "auto");
  }
  if (body && getComputedStyle(body).position === "fixed") {
    // A common scroll lock: the body is pinned with `top: -<scroll position>px`. Unpin it and scroll back there.
    const offset = -parseFloat(getComputedStyle(body).top) || 0;
    change.set(body, "position", "static");
    change.set(body, "top", "auto");
    if (offset > 0) scrollTo(0, offset);
  }
}

/**
 * Hides fixed elements that cover a large part of the screen (pop-ups, walls, backdrops, big cookie banners) and
 * removes blur that paywalls put over the text. Skips anything holding most of the page's text, which is more
 * likely to be the page itself than something over it. Returns how many elements were hidden.
 */
function clearOverlays(change, host) {
  const body = document.body;
  if (!body) return 0;
  const screenArea = innerWidth * innerHeight;
  const pageText = (body.textContent || "").length;
  let hidden = 0;

  const walker = document.createTreeWalker(body, NodeFilter.SHOW_ELEMENT);
  let element = walker.nextNode();
  while (element) {
    let skipChildren = false;
    if (element === host) {
      skipChildren = true;
    } else {
      const style = getComputedStyle(element);
      if (style.display === "none") {
        skipChildren = true;
      } else if (style.position === "fixed" && style.visibility !== "hidden" && style.pointerEvents !== "none") {
        const r = element.getBoundingClientRect();
        const width = Math.max(0, Math.min(r.right, innerWidth) - Math.max(r.left, 0));
        const height = Math.max(0, Math.min(r.bottom, innerHeight) - Math.max(r.top, 0));
        const coversScreen = width * height >= screenArea * 0.3;
        const holdsPage = pageText > 1500 && (element.textContent || "").length > pageText * 0.5;
        if (coversScreen && !holdsPage) {
          change.set(element, "display", "none");
          hidden++;
          skipChildren = true;
        }
      }
      if (!skipChildren && /blur\(/.test(style.filter)) change.set(element, "filter", "none");
    }

    if (skipChildren) {
      // Move past this element's subtree.
      walker.currentNode = element;
      let next = walker.nextSibling();
      while (!next && walker.parentNode() && walker.currentNode !== body) {
        next = walker.nextSibling();
      }
      element = next;
    } else {
      element = walker.nextNode();
    }
  }
  return hidden;
}

function describe(element) {
  let text = element.localName;
  if (element.id) text += "#" + element.id;
  else if (typeof element.className === "string" && element.className.trim()) {
    text += "." + element.className.trim().split(/\s+/).slice(0, 2).join(".");
  }
  const r = element.getBoundingClientRect();
  return `${text}  ${Math.round(r.width)}×${Math.round(r.height)}`;
}

function escapeHtml(text) {
  return text.replace(/[&<>"']/g, c => `&#${c.charCodeAt(0)};`);
}

if (window === window.top) {
  connect();
  // A page restored from the back/forward cache starts with a fresh chance to connect.
  addEventListener("pageshow", event => {
    if (event.persisted) {
      retries = 0;
      connect();
    }
  });
  addEventListener("pagehide", () => Picker.stop());
}
