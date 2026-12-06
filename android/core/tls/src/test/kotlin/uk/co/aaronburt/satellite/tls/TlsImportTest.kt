package uk.co.aaronburt.satellite.tls

import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.co.aaronburt.satellite.testing.TlsFixtures

class TlsImportTest {

    private fun errorOf(result: Result<*>): TlsImportError {
        val failure = result.exceptionOrNull()
        assertTrue("expected a TlsImportException but got $failure", failure is TlsImportException)
        return (failure as TlsImportException).error
    }

    @Test
    fun `a valid PKCS#12 archive imports and is labelled with its subject and expiry`() {
        val identity = TlsImport.parseIdentity(TlsFixtures.CLIENT_P12, TlsFixtures.PASSWORD).getOrThrow()

        assertTrue(identity.label.startsWith(TlsFixtures.CLIENT_COMMON_NAME))
        assertTrue(
            "label shows the expiry year: ${identity.label}",
            Regex("expires 21\\d\\d-").containsMatchIn(identity.label),
        )
        assertEquals(TlsFixtures.PASSWORD, identity.password)
    }

    @Test
    fun `the label and toString never reveal the password or key bytes`() {
        val identity = TlsImport.parseIdentity(TlsFixtures.CLIENT_P12, TlsFixtures.PASSWORD).getOrThrow()

        assertFalse(identity.toString().contains(TlsFixtures.PASSWORD))
        assertFalse(identity.label.contains(TlsFixtures.PASSWORD))
    }

    @Test
    fun `a wrong password is reported as such`() {
        val result = TlsImport.parseIdentity(TlsFixtures.CLIENT_P12, "not-the-password")

        assertEquals(TlsImportError.WRONG_PASSWORD, errorOf(result))
    }

    @Test
    fun `a file that is not PKCS#12 is rejected`() {
        val result = TlsImport.parseIdentity("definitely not a certificate".toByteArray(), "")

        assertEquals(TlsImportError.NOT_PKCS12, errorOf(result))
    }

    @Test
    fun `an empty file is rejected`() {
        assertEquals(TlsImportError.NOT_PKCS12, errorOf(TlsImport.parseIdentity(ByteArray(0), "")))
    }

    @Test
    fun `an archive without a private key cannot authenticate and is rejected`() {
        val result = TlsImport.parseIdentity(TlsFixtures.NO_KEY_P12, TlsFixtures.PASSWORD)

        assertEquals(TlsImportError.NO_PRIVATE_KEY, errorOf(result))
    }

    @Test
    fun `an expired certificate is rejected at import, not at connect time`() {
        val farFuture = ZonedDateTime.of(2300, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()

        val result = TlsImport.parseIdentity(TlsFixtures.CLIENT_P12, TlsFixtures.PASSWORD, nowMillis = farFuture)

        assertEquals(TlsImportError.CERTIFICATE_EXPIRED, errorOf(result))
    }

    @Test
    fun `a certificate that is not valid yet is rejected`() {
        val past = ZonedDateTime.of(2000, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()

        val result = TlsImport.parseIdentity(TlsFixtures.CLIENT_P12, TlsFixtures.PASSWORD, nowMillis = past)

        assertEquals(TlsImportError.CERTIFICATE_EXPIRED, errorOf(result))
    }

    @Test
    fun `a PEM CA imports and is labelled with its common name`() {
        val ca = TlsImport.parseCaBundle(TlsFixtures.CA_PEM.toByteArray()).getOrThrow()

        assertEquals("Satellite Test CA", ca.label)
        assertTrue(ca.pem.startsWith("-----BEGIN CERTIFICATE-----\n"))
        assertTrue(ca.pem.trimEnd().endsWith("-----END CERTIFICATE-----"))
    }

    @Test
    fun `a DER encoded CA is accepted and normalised to PEM`() {
        val der = java.security.cert.CertificateFactory.getInstance("X.509")
            .generateCertificate(TlsFixtures.CA_PEM.byteInputStream()).encoded

        val ca = TlsImport.parseCaBundle(der).getOrThrow()

        assertEquals("Satellite Test CA", ca.label)
        assertTrue(ca.pem.contains("BEGIN CERTIFICATE"))
    }

    @Test
    fun `a bundle with several certificates keeps them all`() {
        val bundle = (TlsFixtures.CA_PEM + TlsFixtures.OTHER_CA_PEM).toByteArray()

        val ca = TlsImport.parseCaBundle(bundle).getOrThrow()

        assertEquals("2 certificates", ca.label)
        assertEquals(2, Regex("BEGIN CERTIFICATE").findAll(ca.pem).count())
    }

    @Test
    fun `a normalised bundle imports again unchanged`() {
        val once = TlsImport.parseCaBundle(TlsFixtures.CA_PEM.toByteArray()).getOrThrow()
        val twice = TlsImport.parseCaBundle(once.pem.toByteArray()).getOrThrow()

        assertEquals(once, twice)
    }

    @Test
    fun `text that is not a certificate is rejected as a CA`() {
        val result = TlsImport.parseCaBundle("hello".toByteArray())

        assertEquals(TlsImportError.NOT_A_CERTIFICATE, errorOf(result))
    }

    @Test
    fun `an empty CA file is rejected`() {
        assertEquals(TlsImportError.NOT_A_CERTIFICATE, errorOf(TlsImport.parseCaBundle(ByteArray(0))))
    }
}
