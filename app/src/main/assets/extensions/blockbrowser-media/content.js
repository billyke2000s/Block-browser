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
let playerPort;
let activeVideo;
let playerId;
let reportedSource;
let aspectMode;
let adjustedVideo;
let savedStyles = [];
let fullscreenRoot;
let refreshQueued = false;
const fullscreenObserver = new MutationObserver(queueFullscreenRefresh);

function collectVideos(root, videos) {
  if (root.localName === "video") videos.push(root);
  if (root.shadowRoot) collectVideos(root.shadowRoot, videos);
  for (const child of root.children) collectVideos(child, videos);
}

function fullscreenVideo(root) {
  if (!root) return null;
  if (root.localName === "video") return root;
  if (root.shadowRoot?.fullscreenElement) return fullscreenVideo(root.shadowRoot.fullscreenElement);
  if (root.localName === "iframe") {
    // A frame that entered fullscreen itself will report its own player.
    const frame = root.contentDocument;
    return frame && !frame.fullscreenElement ? fullscreenVideo(frame.documentElement) : null;
  }

  const videos = [];
  collectVideos(root, videos);
  const visible = videos.filter(video => {
    const rect = video.getBoundingClientRect();
    const style = video.ownerDocument.defaultView.getComputedStyle(video);
    return rect.width > 0 && rect.height > 0 && style.visibility === "visible";
  });
  if (visible.length === 1) return visible[0];
  const playing = visible.filter(video => !video.paused && !video.ended && video.videoWidth > 0);
  return playing.length === 1 ? playing[0] : null;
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
  const video = activeVideo;
  if (!video || !aspectMode) return;
  const { innerWidth, innerHeight } = video.ownerDocument.defaultView;
  if (!innerWidth || !innerHeight) return;

  const ratio = aspectMode === "wide" ? 16 / 9 : aspectMode === "classic" ? 4 / 3 : innerWidth / innerHeight;
  const width = Math.min(innerWidth, innerHeight * ratio);
  const fit = aspectMode === "zoom" ? "cover" : aspectMode === "fit" ? "contain" : "fill";
  const values = { "object-fit": fit, "object-position": "center" };
  const height = width / ratio;
  if (video.matches(":fullscreen")) {
    // Gecko pins the fullscreen element to the viewport with its user-agent stylesheet.
    values.scale = `${width / innerWidth} ${height / innerHeight}`;
    values["transform-origin"] = "center";
  } else {
    Object.assign(values, {
      position: "fixed", left: "50%", top: "50%", width: width + "px", height: height + "px",
      "max-width": "none", "max-height": "none", transform: "translate(-50%, -50%)",
    });
  }
  adjustedVideo = video;
  savedStyles = Object.keys(values).map(property => [
    property, video.style.getPropertyValue(property), video.style.getPropertyPriority(property),
  ]);
  for (const [property, value] of Object.entries(values)) {
    video.style.setProperty(property, value, "important");
  }
}

function connectPlayer() {
  try {
    const port = browser.runtime.connectNative(NATIVE_APP);
    playerPort = port;
    playerId = undefined;
    reportedSource = undefined;
    port.onMessage.addListener(message => {
      if (port !== playerPort) return;
      if (message?.type === "identify") {
        playerId = message.id;
        reportSource();
      } else if (message?.type === "aspect" &&
          ["fit", "fill", "zoom", "wide", "classic"].includes(message.mode)) {
        aspectMode = message.mode;
        applyAspect();
      }
    });
    port.onDisconnect.addListener(() => {
      if (playerPort === port) playerPort = null;
    });
  } catch (_) {
    // The browser may still be attaching the extension to this tab.
  }
}

function updateFullscreen() {
  const root = document.fullscreenElement;
  if (root !== fullscreenRoot) {
    fullscreenObserver.disconnect();
    fullscreenRoot = root;
    if (root) fullscreenObserver.observe(root, { childList: true, subtree: true });
  }

  // Restore before measuring a replacement player and before dropping the old one.
  restoreAspect();
  activeVideo = fullscreenVideo(root);
  if (!activeVideo) {
    const port = playerPort;
    playerPort = null;
    port?.disconnect();
    if (!root) aspectMode = null;
    return;
  }

  if (!playerPort) connectPlayer();
  reportSource();
  applyAspect();
}

function reportSource() {
  const source = activeVideo?.currentSrc || "";
  if (!playerPort || !playerId || reportedSource === source) return;
  try {
    playerPort.postMessage({ type: "fullscreen-player", id: playerId, source });
    reportedSource = source;
  } catch (_) {
    playerPort = null;
  }
}

function queueFullscreenRefresh() {
  if (!document.fullscreenElement || refreshQueued) return;
  refreshQueued = true;
  requestAnimationFrame(() => {
    refreshQueued = false;
    updateFullscreen();
  });
}

function forward(items) {
  browser.runtime
    .sendNativeMessage(NATIVE_APP, {
      type: "media",
      page: location.href,
      title: document.title || "",
      items: items || [],
    })
    .catch(() => {});
}

document.addEventListener("fullscreenchange", updateFullscreen, true);
for (const event of ["loadedmetadata", "playing", "pause", "emptied", "load"]) {
  document.addEventListener(event, queueFullscreenRefresh, true);
}
window.addEventListener("resize", queueFullscreenRefresh);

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
