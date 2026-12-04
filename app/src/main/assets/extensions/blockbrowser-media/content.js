/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

"use strict";

/*
 * Block Browser video finder, content part: passes the tab's list of videos from the background script to the app.
 * Messages sent from a content script reach the app tagged with the tab they came from, which the background
 * script can't do. The whole list is sent each time, so a message that gets lost is made up for by the next one.
 */

const NATIVE_APP = "blockbrowserMedia";

let lastItems = [];

// A fullscreen container may include a preview or an advert alongside the player.
// Only use a single unambiguous video, including players in accessible iframes.
function fullscreenVideoSource(element) {
  if (!element) return "";
  if (element.localName === "video") return element.currentSrc || "";

  const frame = element.localName === "iframe" ? element.contentDocument : null;
  if (frame) {
    return fullscreenVideoSource(frame.fullscreenElement || frame.documentElement);
  }

  const videos = element.querySelectorAll("video");
  if (videos.length !== 1 || element.querySelector("iframe")) return "";
  return videos[0].currentSrc || "";
}

function forward(items) {
  lastItems = items || [];
  browser.runtime
    .sendNativeMessage(NATIVE_APP, {
      type: "media",
      page: location.href,
      title: document.title || "",
      items: lastItems,
      fullscreenSource: fullscreenVideoSource(document.fullscreenElement),
    })
    .catch(() => {});
}

browser.runtime.onMessage.addListener(message => {
  if (message && message.type === "media") {
    forward(message.items);
  }
});

browser.runtime
  .sendMessage({ type: "get" })
  .then(reply => forward(reply && reply.items))
  .catch(() => {});

document.addEventListener("fullscreenchange", () => forward(lastItems), true);
document.addEventListener("loadedmetadata", () => {
  if (document.fullscreenElement) forward(lastItems);
}, true);

// The page title usually arrives after document_start; send it along once the page has loaded.
window.addEventListener("load", () => {
  browser.runtime
    .sendMessage({ type: "get" })
    .then(reply => forward(reply && reply.items))
    .catch(() => {});
});
