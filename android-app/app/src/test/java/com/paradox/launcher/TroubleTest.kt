// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher

import com.paradox.launcher.data.Trouble
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class TroubleTest {
    @Test fun failuresAreToldInPlainWords() {
        assertEquals(Trouble.OFFLINE + " (UnknownHostException)", Trouble.why(IOException("x", UnknownHostException("Unable to resolve host \"example.org\""))))
        assertEquals(Trouble.SILENT + " (SocketTimeoutException)", Trouble.why(SocketTimeoutException("timeout")))
        assertEquals(Trouble.SILENT + " (HTTP 503)", Trouble.why(IOException("https://example.org/feed.json: HTTP 503")))
        assertEquals(Trouble.FULL + " (ENOSPC)", Trouble.why(IOException("write failed: ENOSPC (No space left on device)")))
        assertEquals("Not enough free space. It needs 1.2 GB, 300 MB free.", Trouble.why(IOException("Not enough space in /storage/emulated/0: needs 1.2 GB, 300 MB free")))
        assertEquals(Trouble.CHANGED + " (IOException)", Trouble.why(IOException("index.bin: checksum mismatch")))
        assertEquals("The connection was not safe, so it was stopped. (SSLHandshakeException)", Trouble.why(SSLHandshakeException("java.security.cert")))
    }

    @Test fun aListThatIsNotThereIsASilentServer() {
        assertEquals(Trouble.SILENT, Trouble.plain(IOException("https://name.example/updates/feed.json: HTTP 404")))
        assertTrue("not on the server" in Trouble.plain(IOException("https://name.example/games/a.paradox: HTTP 404")))
    }

    @Test fun ourOwnSentencesPassAndNothingElse() {
        assertEquals("Backup contains no save data.", Trouble.why(IOException("Backup contains no save data.")))
        for (e in listOf(null, NullPointerException(), FileNotFoundException("/data/user/0/secret/file (No such file or directory)"), IndexOutOfBoundsException("Index 5 out of bounds for length 3"),
            IllegalStateException("Attempt to invoke 'int java.lang.String.length()' on a null object."), IOException("Could not replace /storage/emulated/0/a.paradox."))) {
            assertEquals(Trouble.UNKNOWN, Trouble.plain(e)); assertFalse(Trouble.why(e).contains('/')); assertTrue(Trouble.why(e).startsWith(Trouble.UNKNOWN))
        }
    }
}
