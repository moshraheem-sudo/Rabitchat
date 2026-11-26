package com.example

import android.content.Context
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.example.crypto.KeystoreCryptoManager
import com.example.p2p.DirectHandshakePayload
import com.example.p2p.ParsedRabitLink
import com.example.p2p.PeerInvitePayload
import com.example.p2p.WireProtocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RabitCoreSecurityTest {

    @Test
    fun `identity keys and peer ID generation are deterministic and valid`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val crypto = KeystoreCryptoManager(context)
        val keys1 = crypto.createOrLoadIdentityKeys()
        val keys2 = crypto.createOrLoadIdentityKeys()

        assertTrue(keys1.peerId.startsWith("RBT-"))
        assertEquals(keys1.peerId, keys2.peerId)
        assertEquals(keys1.publicKeyBase64, keys2.publicKeyBase64)
        assertEquals(keys1.fingerprint, keys2.fingerprint)
    }

    @Test
    fun `p256 public key compression roundtrips identically and short invite link stays ultra compact`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val crypto = KeystoreCryptoManager(context)
        val keys = crypto.createOrLoadIdentityKeys()

        val x509 = Base64.decode(keys.publicKeyBase64, Base64.NO_WRAP)
        val compressed = KeystoreCryptoManager.compressP256PublicKey(x509)
        assertEquals(33, compressed.size)

        val restoredX509 = KeystoreCryptoManager.decompressP256PublicKeyToX509(compressed)
        assertArrayEquals(x509, restoredX509)

        val invite = PeerInvitePayload(
            peerId = keys.peerId,
            displayName = "أحمد",
            publicKeyBase64 = keys.publicKeyBase64
        )
        val shortLink = WireProtocol.encodeInvite(invite)
        assertTrue(shortLink.startsWith(WireProtocol.PREFIX_SHORT_INVITE))
        assertTrue("Expected short link < 95 chars, got ${shortLink.length}", shortLink.length < 95)

        val parsed = WireProtocol.parseLink(shortLink)
        assertTrue(parsed is ParsedRabitLink.Invite)
        val decoded = (parsed as ParsedRabitLink.Invite).payload
        assertEquals(keys.peerId, decoded.peerId)
        assertEquals(keys.publicKeyBase64, decoded.publicKeyBase64)
        assertEquals("أحمد", decoded.displayName)
    }

    @Test
    fun `encrypted backup archive roundtrips with correct passphrase and rejects wrong passphrase`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val crypto = KeystoreCryptoManager(context)
        val secretPayload = """{"peer":"RBT-1234","msg":"مرحباً بالعالم المشفر"}""".toByteArray(Charsets.UTF_8)

        val archive = crypto.encryptBackupArchive(secretPayload, "StrongPass#2026")
        assertNotEquals(String(secretPayload), String(archive))

        val restored = crypto.decryptBackupArchive(archive, "StrongPass#2026")
        assertEquals(String(secretPayload), String(restored))

        val wrongResult = runCatching {
            crypto.decryptBackupArchive(archive, "WrongPass123")
        }
        assertTrue(wrongResult.isFailure)
    }

    @Test
    fun `wire protocol encodes and decodes compact serverless offer links`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val crypto = KeystoreCryptoManager(context)
        val keys = crypto.createOrLoadIdentityKeys()

        val offer = DirectHandshakePayload(
            kind = "offer",
            peerId = keys.peerId,
            displayName = "سارة",
            publicKeyBase64 = keys.publicKeyBase64,
            sdp = "v=0\r\no=- 12345 2 IN IP4 127.0.0.1\r\ns=-\r\n"
        )
        val encodedOffer = WireProtocol.encodeHandshake(offer)
        assertTrue(encodedOffer.startsWith(WireProtocol.PREFIX_OFFER))
        val parsedOffer = WireProtocol.parseLink(encodedOffer)
        assertNotNull(parsedOffer)
        assertTrue(parsedOffer is ParsedRabitLink.Offer)
        val payload = (parsedOffer as ParsedRabitLink.Offer).payload
        assertEquals(keys.peerId, payload.peerId)
        assertEquals(offer.sdp, payload.sdp)
    }

    @Test
    fun `reaction toggling adds and removes peer reactions accurately`() {
        val afterAdd = WireProtocol.toggleReaction("{}", "👍", "RBT-1")
        val afterSecond = WireProtocol.toggleReaction(afterAdd, "👍", "RBT-2")
        val map = WireProtocol.parseReactions(afterSecond)
        assertEquals(listOf("RBT-1", "RBT-2"), map["👍"])

        val afterRemove = WireProtocol.toggleReaction(afterSecond, "👍", "RBT-1")
        assertEquals(listOf("RBT-2"), WireProtocol.parseReactions(afterRemove)["👍"])
    }
}
