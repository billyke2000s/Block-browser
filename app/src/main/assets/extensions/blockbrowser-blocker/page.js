/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

"use strict";

/*
 * Block Browser ad blocker, page part: passes how many requests this page had blocked from the background script to
 * the app, for the site information panel. Messages from a content script reach the app tagged with the tab they
 * came from, which the background script can't do.
 */

const NATIVE_APP = "blockbrowserBlockerPage";

function forward(count) {
  browser.runtime
    .sendNativeMessage(NATIVE_APP, { type: "page", page: location.href, count: Number(count) || 0 })
    .catch(() => {});
}

browser.runtime.onMessage.addListener(message => {
  if (message?.type === "count") forward(message.count);
});

browser.runtime.sendMessage({ type: "count" })
  .then(reply => forward(reply?.count))
  .catch(() => {});
