/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.fenix.bookmarks

import android.text.TextUtils
import mozilla.components.concept.storage.BookmarkNode
import mozilla.components.concept.storage.BookmarkNodeType
import java.io.Writer

internal fun Writer.writeBookmarksHtml(root: BookmarkNode) {
    write("<!DOCTYPE NETSCAPE-Bookmark-file-1>\n")
    write("<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n")
    write("<TITLE>Bookmarks</TITLE>\n<H1>Bookmarks</H1>\n")
    writeBookmarkList(root.children.orEmpty())
}

private fun Writer.writeBookmarkList(nodes: List<BookmarkNode>) {
    write("<DL><p>\n")
    for (node in nodes) {
        val title = TextUtils.htmlEncode(node.title.orEmpty())
        when (node.type) {
            BookmarkNodeType.FOLDER -> {
                write("<DT><H3>$title</H3>\n")
                writeBookmarkList(node.children.orEmpty())
            }
            BookmarkNodeType.ITEM -> {
                val url = node.url ?: continue
                write("<DT><A HREF=\"${TextUtils.htmlEncode(url)}\">$title</A>\n")
            }
            BookmarkNodeType.SEPARATOR -> write("<DT><HR>\n")
        }
    }
    write("</DL><p>\n")
}
