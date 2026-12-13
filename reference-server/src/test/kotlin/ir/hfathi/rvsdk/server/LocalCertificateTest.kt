package ir.hfathi.rvsdk.server

import ir.hfathi.rvsdk.server.policy.AudioOptions
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.tls.HandshakeCertificates
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import kotlin.test.*

class LocalCertificateTest {
    @TempDir lateinit var temp: Path

    private fun setup(directory: Path): Int {
        val process = ProcessBuilder("sh", Path.of(System.getProperty("rvsdk.serverRoot"), "scripts/setup-local-tls.sh").toString())
        process.environment()["RVSDK_TLS_DIR"] = directory.toString()
        process.environment()["RVSDK_TLS_PASSWORD"] = "test-generated-key"
        return process.redirectErrorStream(true).redirectOutput(temp.resolve("setup.log").toFile()).start().waitFor()
    }

    @Test fun `documented certificate script produces a trusted TLS server and safely reuses its keys`() = runBlocking {
        val directory = temp.resolve("tls")
        assertEquals(0, setup(directory))
        val original = Files.readAllBytes(directory.resolve("server.p12"))
        assertEquals(0, setup(directory))
        assertContentEquals(original, Files.readAllBytes(directory.resolve("server.p12")))
        fun certificate(name: String): X509Certificate = Files.newInputStream(directory.resolve(name)).use {
            CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate
        }
        val ca = certificate("ca.pem")
        val leaf = certificate("server.pem")
        ca.checkValidity()
        leaf.checkValidity()
        leaf.verify(ca.publicKey)
        assertTrue(ca.basicConstraints >= 0)
        assertEquals(-1, leaf.basicConstraints)
        assertTrue(leaf.extendedKeyUsage.contains("1.3.6.1.5.5.7.3.1"))
        for (cert in listOf(ca, leaf)) {
            assertNotNull(cert.getExtensionValue("2.5.29.14"))
            assertNotNull(cert.getExtensionValue("2.5.29.35"))
        }
        val password = "test-generated-key".toCharArray()
        val store = KeyStore.getInstance("PKCS12").apply {
            Files.newInputStream(directory.resolve("server.p12")).use { load(it, password) }
        }
        val server = tlsServer(AudioOptions(), byteArrayOf(0, 1), store, password, 0)
        server.start()
        val port = server.engine.resolvedConnectors().single().port
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(ca).build()
        val client = OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build()
        try {
            client.newCall(Request.Builder().url("https://localhost:$port/health").build()).execute().use {
                assertEquals(200, it.code)
            }
        } finally {
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdownNow()
            server.stop(500, 2000)
        }
    }

    @Test fun `partial existing key setup is never overwritten`() {
        val directory = Files.createDirectory(temp.resolve("partial"))
        Files.writeString(directory.resolve("ca.key"), "existing-key-marker")
        assertNotEquals(0, setup(directory))
        assertEquals("existing-key-marker", Files.readString(directory.resolve("ca.key")))
        assertFalse(Files.exists(directory.resolve("server.p12")))
    }
}
