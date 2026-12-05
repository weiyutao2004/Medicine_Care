package com.medicinecare.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.math.BigDecimal
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.time.LocalDateTime
import java.util.Base64
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

class ArchiveRelayAndroidTest {
    @Test
    fun twoLocalProfilesCanPairRefreshRevokeAndRotateThroughHttps() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        val url = arguments.getString("relayUrl")
        val publish = arguments.getString("relayPublishCode")
        val ca = arguments.getString("relayTestCertificate")
        assumeTrue("Requires the private HTTPS relay fixture", url != null && publish != null && ca != null)
        requireNotNull(url)
        requireNotNull(publish)
        requireNotNull(ca)

        val originalTls = HttpsURLConnection.getDefaultSSLSocketFactory()
        HttpsURLConnection.setDefaultSSLSocketFactory(relayFixtureSocketFactory(ca))

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sender = RelayFixtureProfile(context)
        val receiver = RelayFixtureProfile(context)
        val store = CareStore.get(context)
        val original = store.load()
        check(original.attachments().isEmpty()) { "Run relay tests on a test installation." }
        val now = LocalDateTime.of(2026, 12, 5, 8, 0)
        val sample = exampleState(now).copy(remindersEnabled = false)
        try {
            store.update { sample }
            val publishApp = ArchiveSyncRepository(sender)
            val readApp = ArchiveSyncRepository(receiver)
            val received = SharedArchiveRepository(receiver)
            publishApp.test(url)
            publishApp.configure(url, publish, "联网测试档案")
            assertFalse(publishApp.upload(automatic = true))

            val first = ArchivePairing.parseQr(publishApp.issueInvite().qr)
            val sourceId = readApp.join(first, "测试接收手机")
            assertEquals(first.sourceId, sourceId)
            assertEquals(ArchiveRefresh.NO_UPLOAD, readApp.refresh(sourceId))
            try {
                readApp.join(first, "相同邀请码")
                fail("An invitation was accepted twice")
            } catch (expected: RelayResponseError) {
                assertEquals(403, expected.status)
            }

            assertTrue(publishApp.upload())
            assertEquals(ArchiveRefresh.UPDATED, readApp.refresh(sourceId))
            assertEquals(1L, received.open(sourceId).info.revision)
            assertEquals(ArchiveRefresh.CURRENT, readApp.refresh(sourceId))

            val newState = sample.take(sample.tasksOn(now.toLocalDate()).first(), BigDecimal.ONE, now, now)
            store.update { newState }
            assertTrue(publishApp.upload())
            assertEquals(ArchiveRefresh.UPDATED, readApp.refresh(sourceId))
            val updated = received.open(sourceId)
            assertEquals(2L, updated.info.revision)
            assertEquals(newState.doses, updated.state.doses)
            assertEquals(newState, store.load())

            val device = publishApp.devices().single()
            assertEquals("测试接收手机", device.label)
            publishApp.revoke(device.id)
            try {
                readApp.refresh(sourceId)
                fail("A revoked device could still read")
            } catch (expected: RelayResponseError) {
                assertEquals(401, expected.status)
            }
            assertEquals(updated.state, received.open(sourceId).state)

            publishApp.rotate()
            val next = ArchivePairing.parseQr(publishApp.issueInvite().qr)
            assertEquals(first.sourceId, next.sourceId)
            assertNotEquals(first.key, next.key)
            assertEquals(first.epoch + 1, next.epoch)
            readApp.join(next, "已重新配对")
            assertEquals(ArchiveRefresh.NO_UPLOAD, readApp.refresh(sourceId))
            assertTrue(publishApp.upload())
            assertEquals(ArchiveRefresh.UPDATED, readApp.refresh(sourceId))
            assertEquals(3L, received.open(sourceId).info.revision)
            assertEquals(newState.doses, received.open(sourceId).state.doses)
            assertEquals(newState, store.load())

            publishApp.configure(url, "", "修改后的档案", edit = true)
            val renamed = publishApp.overview().publisher!!
            assertEquals("修改后的档案", renamed.displayName)
            try {
                publishApp.configure("$url/missing", publish, "错误服务器", edit = true)
                fail("An unavailable replacement server was accepted")
            } catch (expected: RelayResponseError) {
                assertEquals(404, expected.status)
            }
            assertEquals(renamed, publishApp.overview().publisher)

            publishApp.disconnect()
            assertNull(publishApp.overview().publisher)
            assertEquals(renamed.shareId, publishApp.overview().disconnected.single().shareId)
            assertEquals(ArchiveRefresh.CURRENT, readApp.refresh(sourceId))
            publishApp.reconnect(renamed.address, renamed.shareId)
            assertEquals(renamed.shareId, publishApp.overview().publisher?.shareId)
            publishApp.endPublishing(renamed.address, renamed.shareId) {}
            assertNull(publishApp.overview().publisher)
            assertTrue(publishApp.overview().disconnected.isEmpty())
            try {
                readApp.refresh(sourceId)
                fail("A reader could access an ended share")
            } catch (expected: RelayResponseError) {
                assertEquals(401, expected.status)
            }
            assertEquals(3L, received.open(sourceId).info.revision)
        } finally {
            store.update { original }
            sender.clean()
            receiver.clean()
            HttpsURLConnection.setDefaultSSLSocketFactory(originalTls)
        }
    }

}

internal class RelayFixtureProfile(private val base: Context) : ContextWrapper(base) {
    private val identity = "relay-test-${UUID.randomUUID()}"
    private val files = File(base.cacheDir, identity).also { check(it.mkdir()) }

    override fun getNoBackupFilesDir(): File = files

    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
        base.getSharedPreferences(if (name == "shared-archive-sender") identity else name, mode)

    fun clean() {
        base.deleteSharedPreferences(identity)
        files.deleteRecursively()
    }
}

internal fun relayFixtureSocketFactory(ca: String): javax.net.ssl.SSLSocketFactory {
    val trustStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
        load(null)
        val data = Base64.getDecoder().decode(ca)
        val certificate = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(data))
        setCertificateEntry("local fixture", certificate)
    }
    val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trustStore) }
    return SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }.socketFactory
}
