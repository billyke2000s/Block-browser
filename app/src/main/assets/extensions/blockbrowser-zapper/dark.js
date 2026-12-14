/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

"use strict";

/*
 * Block Browser "Dark websites", as on the old Block Browser: pages without their own dark design are shown dark by
 * inverting their colours, then inverting pictures, video and embedded frames back so they look normal. Pages that
 * are already dark (their background is dark) are left alone, so sites with a dark mode keep their own design.
 *
 * The app sends the setting over content.js's port. It is also kept in storage.local so a page can be darkened
 * before it first paints, without a white flash.
 */

const Dark = {
  wanted: false,
  fromApp: false,
  style: null,
  checked: false,
  /** The inverting filter, also put on the element remover's toolbar so it is not inverted with the page. */
  filter: "invert(1) hue-rotate(180deg)",

  css: `
    html { filter: invert(1) hue-rotate(180deg) !important; background-color: #fff !important; }
    img, picture, video, canvas, iframe, embed, object, svg image, [style*="background-image"] {
      filter: invert(1) hue-rotate(180deg) !important;
    }
    [style*="background-image"] img, [style*="background-image"] picture, picture img { filter: none !important; }
  `,

  set(on) {
    this.fromApp = true;
    this.wanted = Boolean(on);
    try {
      browser.storage.local.set({ dark: this.wanted });
    } catch (_) {
      // Storage isn't essential: the app sends the setting to every page.
    }
    this.update();
  },

  update() {
    // Before the page has styles of its own, assume it is light so it doesn't flash white.
    const apply = this.wanted && !(this.checked && this.pageIsDark());
    if (apply && !this.style) {
      this.style = document.createElement("style");
      this.style.setAttribute("data-blockbrowser-dark", "");
      this.style.textContent = this.css;
      (document.head || document.documentElement).appendChild(this.style);
    } else if (!apply && this.style) {
      this.style.remove();
      this.style = null;
    }
    const toolbar = document.querySelector("[data-blockbrowser-zapper]");
    if (toolbar) toolbar.style.setProperty("filter", this.style ? this.filter : "none", "important");
  },

  /** Whether the page's own background is dark (computed colours aren't affected by the filter). */
  pageIsDark() {
    // Look at the page's own colours, without the background this script gives <html>.
    if (this.style) this.style.disabled = true;
    try {
      return this.pageColoursAreDark();
    } finally {
      if (this.style) this.style.disabled = false;
    }
  },

  pageColoursAreDark() {
    const colour = element => element && getComputedStyle(element).backgroundColor;
    let rgba = parse(colour(document.body));
    if (!rgba || rgba[3] < 0.5) rgba = parse(colour(document.documentElement));
    if (!rgba || rgba[3] < 0.5) {
      // No background set: the canvas colour, which is dark only when the page asked for a dark colour scheme.
      const scheme = getComputedStyle(document.documentElement).colorScheme || "";
      return scheme.includes("dark") && !scheme.includes("light");
    }
    const [r, g, b] = rgba.map(v => v / 255);
    return 0.2126 * r + 0.7152 * g + 0.0722 * b < 0.4;

    function parse(text) {
      const m = /rgba?\(([^)]+)\)/.exec(text || "");
      if (!m) return null;
      const parts = m[1].split(/[\s,/]+/).filter(Boolean).map(Number);
      return [parts[0], parts[1], parts[2], parts.length > 3 ? parts[3] : 1];
    }
  },

  check() {
    this.checked = true;
    this.update();
  },
};

if (window === window.top) {
  try {
    browser.storage.local.get("dark").then(result => {
      // The app's own message, if it came first, is newer.
      if (!Dark.fromApp && result && typeof result.dark === "boolean" && result.dark !== Dark.wanted) {
        Dark.wanted = result.dark;
        Dark.update();
      }
    }, () => {});
  } catch (_) {
    // Wait for the app's message instead.
  }
  document.addEventListener("DOMContentLoaded", () => Dark.check());
  addEventListener("load", () => Dark.check());
}
