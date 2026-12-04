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

const isTopFrame = window === window.top;
let lastItems = [];
let aspectPort;
let aspectMode;
let adjustedVideo;
let savedStyles = [];
const aspectProperties = [
  "position", "left", "top", "width", "height", "max-width", "max-height",
  "transform", "object-fit", "object-position",
];

// A fullscreen container may include a preview or an advert alongside the player.
// Only use a single unambiguous video, including players in accessible iframes.
function fullscreenVideo(element) {
  if (!element) return null;
  if (element.localName === "video") return element;

  const frame = element.localName === "iframe" ? element.contentDocument : null;
  if (frame) {
    return fullscreenVideo(frame.fullscreenElement || frame.documentElement);
  }

  const videos = element.querySelectorAll("video");
  if (videos.length !== 1 || element.querySelector("iframe")) return null;
  return videos[0];
}

function restoreAspect() {
  if (!adjustedVideo) return;
  for (const [property, value, priority] of savedStyles) {
    if (value) adjustedVideo.style.setProperty(property, value, priority);
    else adjustedVideo.style.removeProperty(property);
  }
  adjustedVideo = null;
  savedStyles = [];
}

function applyAspect() {
  restoreAspect();
  const video = fullscreenVideo(document.fullscreenElement);
  if (!video || !aspectMode || !innerWidth || !innerHeight) return;

  const ratio = aspectMode === "wide" ? 16 / 9 : aspectMode === "classic" ? 4 / 3 : innerWidth / innerHeight;
  const width = Math.min(innerWidth, innerHeight * ratio);
  const fit = aspectMode === "zoom" ? "cover" : aspectMode === "fit" ? "contain" : "fill";
  const values = [
    "fixed", "50%", "50%", width + "px", width / ratio + "px", "none", "none",
    "translate(-50%, -50%)", fit, "center",
  ];
  adjustedVideo = video;
  savedStyles = aspectProperties.map(property => [
    property, video.style.getPropertyValue(property), video.style.getPropertyPriority(property),
  ]);
  aspectProperties.forEach((property, index) => video.style.setProperty(property, values[index], "important"));
}

function updateFullscreen() {
  const element = document.fullscreenElement;
  // The frame that owns the player handles aspect changes itself.
  if (fullscreenVideo(element) && element.localName !== "iframe") {
    if (!aspectPort) {
      try {
        const port = browser.runtime.connectNative(NATIVE_APP);
        aspectPort = port;
        port.onMessage.addListener(message => {
          if (message?.type === "aspect" && ["fit", "fill", "zoom", "wide", "classic"].includes(message.mode)) {
            aspectMode = message.mode;
            applyAspect();
          }
        });
        port.onDisconnect.addListener(() => {
          if (aspectPort === port) aspectPort = null;
        });
      } catch (_) {
        // The browser may still be attaching the extension to this tab.
      }
    }
  } else {
    aspectPort?.disconnect();
    aspectPort = null;
    aspectMode = null;
  }
  applyAspect();
  if (isTopFrame) forward(lastItems);
}

function forward(items) {
  lastItems = items || [];
  browser.runtime
    .sendNativeMessage(NATIVE_APP, {
      type: "media",
      page: location.href,
      title: document.title || "",
      items: lastItems,
      fullscreenSource: fullscreenVideo(document.fullscreenElement)?.currentSrc || "",
    })
    .catch(() => {});
}

document.addEventListener("fullscreenchange", updateFullscreen, true);
document.addEventListener("loadedmetadata", () => {
  if (document.fullscreenElement) updateFullscreen();
}, true);
window.addEventListener("resize", () => {
  if (aspectMode) applyAspect();
});

if (isTopFrame) {
  browser.runtime.onMessage.addListener(message => {
    if (message?.type === "media") forward(message.items);
  });

  function requestItems() {
    browser.runtime.sendMessage({ type: "get" })
      .then(reply => forward(reply?.items))
      .catch(() => {});
  }

  requestItems();
  // The title usually becomes available after document_start.
  window.addEventListener("load", requestItems);
}
