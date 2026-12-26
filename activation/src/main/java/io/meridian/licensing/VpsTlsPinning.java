package io.meridian.licensing;

import android.net.http.X509TrustManagerExtensions;
import java.net.Socket;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import javax.net.ssl.X509TrustManager;

public final class VpsTlsPinning {
  private static final Set<String> PINNED_ROOT_SPKIS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
      "C5+lpZ7tcVwmwQIMcRtPbsQtWLABXhQzejna0wHFr8M=",
      "diGVwiVYbubAI3RW4hB9xU8e/CH2GnkuvVFZE8zmgzI=",
      "sCkq5UWXjg+7mKu9lMhhYF5bGLsy7VI/UNW3tccdR7w="
  )));

  private static volatile SSLSocketFactory cachedFactory;
  private static volatile X509TrustManager cachedTrustManager;

  private VpsTlsPinning() {}

  public static void apply(HttpsURLConnection connection) {
    if (connection == null) return;
    connection.setInstanceFollowRedirects(false);
    SSLSocketFactory factory = socketFactory();
    if (factory != null) {
      connection.setSSLSocketFactory(factory);
    }
  }

  public static SSLSocketFactory socketFactory() {
    SSLSocketFactory existing = cachedFactory;
    if (existing != null) return existing;
    synchronized (VpsTlsPinning.class) {
      if (cachedFactory != null) return cachedFactory;
      try {
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init((KeyStore) null);
        X509TrustManager base = null;
        for (TrustManager tm : tmf.getTrustManagers()) {
          if (tm instanceof X509TrustManager) {
            base = (X509TrustManager) tm;
            break;
          }
        }
        if (base == null) return null;
        PinnedTrustManager pinned = new PinnedTrustManager(base);
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, new TrustManager[] { pinned }, null);
        cachedTrustManager = pinned;
        cachedFactory = ctx.getSocketFactory();
        return cachedFactory;
      } catch (Exception e) {
        throw new IllegalStateException("Unable to initialize VPS TLS pinning", e);
      }
    }
  }

  public static X509TrustManager trustManager() {
    if (cachedTrustManager == null) {
      socketFactory();
    }
    return cachedTrustManager;
  }

  static String spkiSha256(X509Certificate cert) throws Exception {
    byte[] spki = cert.getPublicKey().getEncoded();
    byte[] digest = MessageDigest.getInstance("SHA-256").digest(spki);
    return Base64.getEncoder().encodeToString(digest);
  }

  static boolean matchesPin(List<X509Certificate> chain) {
    if (chain == null || chain.isEmpty()) return false;
    for (X509Certificate cert : chain) {
      try {
        if (PINNED_ROOT_SPKIS.contains(spkiSha256(cert))) {
          return true;
        }
      } catch (Exception ignored) {
      }
    }
    return false;
  }

  private static final class PinnedTrustManager extends X509ExtendedTrustManager {
    private final X509TrustManager delegate;
    private final X509TrustManagerExtensions extensions;

    PinnedTrustManager(X509TrustManager delegate) {
      this.delegate = delegate;
      this.extensions = new X509TrustManagerExtensions(delegate);
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
      delegate.checkClientTrusted(chain, authType);
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket) throws CertificateException {
      if (delegate instanceof X509ExtendedTrustManager) {
        ((X509ExtendedTrustManager) delegate).checkClientTrusted(chain, authType, socket);
      } else {
        delegate.checkClientTrusted(chain, authType);
      }
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine) throws CertificateException {
      if (delegate instanceof X509ExtendedTrustManager) {
        ((X509ExtendedTrustManager) delegate).checkClientTrusted(chain, authType, engine);
      } else {
        delegate.checkClientTrusted(chain, authType);
      }
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
      delegate.checkServerTrusted(chain, authType);
      verifyPins(chain, authType, null);
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) throws CertificateException {
      String host = null;
      if (socket instanceof SSLSocket) {
        javax.net.ssl.SSLSession session = ((SSLSocket) socket).getHandshakeSession();
        if (session != null) {
          host = session.getPeerHost();
        }
      }
      if ((host == null || host.isEmpty()) && socket != null && socket.getInetAddress() != null) {
        host = socket.getInetAddress().getHostAddress();
      }
      if (delegate instanceof X509ExtendedTrustManager) {
        ((X509ExtendedTrustManager) delegate).checkServerTrusted(chain, authType, socket);
      } else {
        delegate.checkServerTrusted(chain, authType);
      }
      verifyPins(chain, authType, host);
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine) throws CertificateException {
      String host = engine != null ? engine.getPeerHost() : null;
      if (delegate instanceof X509ExtendedTrustManager) {
        ((X509ExtendedTrustManager) delegate).checkServerTrusted(chain, authType, engine);
      } else {
        delegate.checkServerTrusted(chain, authType);
      }
      verifyPins(chain, authType, host);
    }

    private void verifyPins(X509Certificate[] chain, String authType, String host) throws CertificateException {
      if (chain != null && matchesPin(Arrays.asList(chain))) {
        return;
      }
      if (host != null && !host.isEmpty()) {
        List<X509Certificate> verified = extensions.checkServerTrusted(chain, authType, host);
        if (matchesPin(verified)) {
          return;
        }
      }
      throw new CertificateException("VPS TLS certificate pin mismatch");
    }

    @Override
    public X509Certificate[] getAcceptedIssuers() {
      return delegate.getAcceptedIssuers();
    }
  }
}
