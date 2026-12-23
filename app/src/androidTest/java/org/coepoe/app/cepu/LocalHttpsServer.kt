package org.coepoe.app.cepu

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.rules.ExternalResource
import java.util.concurrent.TimeUnit

/** A local HTTPS server that the app trusts for the length of one test. */
class LocalHttpsServer(private val app: CepuApp) : ExternalResource() {
    val server = MockWebServer()
    private val originalHttp = app.http

    override fun before() {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(certificate).build().sslSocketFactory())
        server.start()
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        app.http = originalHttp.newBuilder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build()
    }

    override fun after() {
        app.http = originalHttp
        server.close()
    }

    fun ok() = server.enqueue(MockResponse(body = "ok"))

    fun takeRequest(seconds: Long = 30): RecordedRequest? = server.takeRequest(seconds, TimeUnit.SECONDS)
}
