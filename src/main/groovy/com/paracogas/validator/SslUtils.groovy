package com.paracogas.validator

import groovy.util.logging.Slf4j

import javax.net.ssl.*
import java.security.SecureRandom
import java.security.cert.X509Certificate

/**
 * SSL utility for handling self-signed certificates in local/dev environments.
 *
 * WARNING: This disables certificate validation entirely. Only use for
 * local development with self-signed certs. Never use in production.
 */
@Slf4j
class SslUtils {

    private static boolean initialized = false

    /**
     * Creates an SSLContext that trusts all certificates (including self-signed).
     */
    static SSLContext createTrustAllContext() {
        def trustAllCerts = [
            new X509TrustManager() {
                X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0] }
                void checkClientTrusted(X509Certificate[] certs, String authType) {}
                void checkServerTrusted(X509Certificate[] certs, String authType) {}
            }
        ] as TrustManager[]

        def sslContext = SSLContext.getInstance('TLS')
        sslContext.init(null, trustAllCerts, new SecureRandom())
        return sslContext
    }

    /**
     * Creates a HostnameVerifier that accepts any hostname.
     */
    static HostnameVerifier createTrustAllHostnameVerifier() {
        return { String hostname, SSLSession session -> true } as HostnameVerifier
    }

    /**
     * Applies trust-all SSL settings globally to HttpsURLConnection.
     * Call once at application startup when ssl.trust.all=true.
     */
    static synchronized void applyGlobalTrustAll() {
        if (initialized) return

        log.warn("╔══════════════════════════════════════════════════════════════╗")
        log.warn("║  SSL CERTIFICATE VALIDATION DISABLED (ssl.trust.all=true)   ║")
        log.warn("║  This is intended for local development only.               ║")
        log.warn("╚══════════════════════════════════════════════════════════════╝")

        def sslContext = createTrustAllContext()
        HttpsURLConnection.setDefaultSSLSocketFactory(sslContext.socketFactory)
        HttpsURLConnection.setDefaultHostnameVerifier(createTrustAllHostnameVerifier())

        initialized = true
        log.info("Global trust-all SSL applied to HttpsURLConnection")
    }
}
