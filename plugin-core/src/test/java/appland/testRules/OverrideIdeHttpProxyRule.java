package appland.testRules;

import com.intellij.util.net.ProxyConfiguration;
import com.intellij.util.net.ProxySettings;
import com.intellij.util.net.ssl.CertificateManager;
import org.jetbrains.annotations.NotNull;
import org.junit.rules.TestRule;
import org.junit.runner.Description;
import org.junit.runners.model.Statement;
import org.mockserver.configuration.ConfigurationProperties;
import org.mockserver.junit.MockServerRule;

import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;

public final class OverrideIdeHttpProxyRule implements TestRule {
    private final @NotNull MockServerRule mockServerRule;

    public OverrideIdeHttpProxyRule(@NotNull MockServerRule mockServerRule) {
        this.mockServerRule = mockServerRule;
    }

    @Override
    public Statement apply(Statement statement, Description description) {
        return new Statement() {
            @Override
            public void evaluate() throws Throwable {
                var settings = ProxySettings.getInstance();
                var originalConfig = settings.getProxyConfiguration();

                // MockServer intercepts HTTPS with certificates signed by its own CA. Since 2026.3,
                // a headless IDE rejects untrusted certificates instead of accepting them, so the
                // CA has to be trusted explicitly for requests to pass through the proxy.
                var trustManager = CertificateManager.getInstance().getCustomTrustManager();
                var mockServerCA = loadMockServerCertificateAuthority();
                var addedMockServerCA = trustManager.addCertificate(mockServerCA);

                try {
                    settings.setProxyConfiguration(ProxyConfiguration.proxy(ProxyConfiguration.ProxyProtocol.HTTP, "127.0.0.1", mockServerRule.getPort(), ""));

                    statement.evaluate();
                } finally {
                    settings.setProxyConfiguration(originalConfig);
                    if (addedMockServerCA) {
                        trustManager.removeCertificate(mockServerCA);
                    }
                }
            }
        };
    }

    private static @NotNull X509Certificate loadMockServerCertificateAuthority() throws Exception {
        var path = ConfigurationProperties.certificateAuthorityCertificate();
        try (var stream = MockServerRule.class.getClassLoader().getResourceAsStream(path)) {
            if (stream == null) {
                throw new IllegalStateException("MockServer CA certificate not found: " + path);
            }
            return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(stream);
        }
    }
}
