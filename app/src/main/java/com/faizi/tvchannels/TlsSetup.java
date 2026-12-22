package com.faizi.tvchannels;

import android.content.Context;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.ArrayList;
import java.util.Collection;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;

/**
 * KitKat (API 19) ships an outdated CA store and disables TLS 1.2 by default.
 * This installs a trust store built from bundled modern root CAs (res/raw/roots.pem)
 * and forces TLS 1.1/1.2 on every socket, so HTTPS CDNs (Let's Encrypt, DigiCert,
 * Sectigo, Akamai) work WITHOUT disabling certificate validation.
 */
public final class TlsSetup {

    public static volatile String lastError = null;
    public static volatile String cipherInfo = "unknown";

    public static void install(Context ctx) {
        try {
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
            ks.load(null, null);
            InputStream in = ctx.getResources().openRawResource(R.raw.roots);
            Collection<? extends Certificate> certs = cf.generateCertificates(in);
            in.close();
            int i = 0;
            for (Certificate c : certs) {
                ks.setCertificateEntry("ca" + (i++), c);
            }
            TrustManagerFactory tmf =
                    TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(ks);
            SSLContext sc = SSLContext.getInstance("TLS");
            sc.init(null, tmf.getTrustManagers(), null);
            HttpsURLConnection.setDefaultSSLSocketFactory(
                    new Tls12SocketFactory(sc.getSocketFactory()));
            lastError = null;  // Success
        } catch (Exception e) {
            // Fall back to platform default; some HTTPS streams may fail.
            lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
            Log.e("TlsSetup", "Failed to install custom TLS", e);
        }
    }

    private TlsSetup() {}
}

/** Wraps a socket factory so every SSL socket enables TLS 1.1/1.2. */
class Tls12SocketFactory extends SSLSocketFactory {
    private static final String[] PROTOCOLS = {"TLSv1.2", "TLSv1.1", "TLSv1"};
    private final SSLSocketFactory delegate;

    Tls12SocketFactory(SSLSocketFactory delegate) {
        this.delegate = delegate;
        inspectCiphers();
    }

    private void inspectCiphers() {
        Socket sample = null;
        try {
            sample = delegate.createSocket();
            if (!(sample instanceof SSLSocket)) {
                TlsSetup.cipherInfo = "GCM: KHONG HO TRO";
                return;
            }
            String[] supported = ((SSLSocket) sample).getSupportedCipherSuites();
            String[] wanted = {
                    "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256",
                    "TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384",
                    "TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256",
                    "TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384"
            };
            int count = 0;
            StringBuilder names = new StringBuilder();
            for (int i = 0; i < wanted.length; i++) {
                if (contains(supported, wanted[i])) {
                    count++;
                    if (count <= 2) {
                        if (names.length() > 0) names.append(", ");
                        names.append(shortCipherName(wanted[i]));
                    }
                }
            }
            TlsSetup.cipherInfo = count == 0 ? "GCM: KHONG HO TRO" : "GCM: OK (" + count + ") " + names;
        } catch (Exception e) {
            TlsSetup.cipherInfo = "GCM: probe lỗi " + e.getClass().getSimpleName();
            Log.w("TlsSetup", "Could not inspect supported GCM ciphers", e);
        } finally {
            if (sample != null) {
                try {
                    sample.close();
                } catch (IOException e) {
                    Log.w("TlsSetup", "Could not close sample TLS socket", e);
                }
            }
        }
    }

    private static boolean contains(String[] values, String wanted) {
        if (values == null) return false;
        for (String value : values) {
            if (wanted.equals(value)) return true;
        }
        return false;
    }

    private static String shortCipherName(String name) {
        if (name.indexOf("ECDHE_RSA") >= 0) return name.indexOf("AES_128") >= 0 ? "RSA128" : "RSA256";
        return name.indexOf("AES_128") >= 0 ? "ECDSA128" : "ECDSA256";
    }

    private Socket enable(Socket s) {
        if (s instanceof SSLSocket) {
            SSLSocket ssl = (SSLSocket) s;
            try {
                String[] supportedProtocols = ssl.getSupportedProtocols();
                ArrayList<String> enabledProtocols = new ArrayList<String>();
                for (String protocol : PROTOCOLS) {
                    if (contains(supportedProtocols, protocol)) enabledProtocols.add(protocol);
                }
                if (!enabledProtocols.isEmpty()) {
                    ssl.setEnabledProtocols(enabledProtocols.toArray(new String[enabledProtocols.size()]));
                }

                // Preserve every currently enabled cipher, then prepend supported GCM suites.
                String[] current = ssl.getEnabledCipherSuites();
                String[] supported = ssl.getSupportedCipherSuites();
                String[] gcm = {
                        "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256",
                        "TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384",
                        "TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256",
                        "TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384"
                };
                ArrayList<String> merged = new ArrayList<String>();
                for (String cipher : gcm) {
                    if (contains(supported, cipher) && !contains(current, cipher)) merged.add(cipher);
                }
                for (String cipher : current) {
                    if (!merged.contains(cipher)) merged.add(cipher);
                }
                ssl.setEnabledCipherSuites(merged.toArray(new String[merged.size()]));
            } catch (Exception e) {
                Log.w("TlsSetup", "Could not configure TLS protocols/ciphers", e);
            }
        }
        return s;
    }

    @Override public String[] getDefaultCipherSuites() { return delegate.getDefaultCipherSuites(); }
    @Override public String[] getSupportedCipherSuites() { return delegate.getSupportedCipherSuites(); }

    @Override public Socket createSocket() throws IOException {
        return enable(delegate.createSocket());
    }
    @Override public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
        return enable(delegate.createSocket(s, host, port, autoClose));
    }
    @Override public Socket createSocket(String host, int port) throws IOException {
        return enable(delegate.createSocket(host, port));
    }
    @Override public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
        return enable(delegate.createSocket(host, port, localHost, localPort));
    }
    @Override public Socket createSocket(InetAddress host, int port) throws IOException {
        return enable(delegate.createSocket(host, port));
    }
    @Override public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) throws IOException {
        return enable(delegate.createSocket(address, port, localAddress, localPort));
    }
}
