package vn.cungbay247.vmb.service;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * ── 2026-11-15 ──────────────────────────────────────────────────────────
 * Cấu hình kết nối VinVoice Viettel (đọc từ application.yml, prefix
 * {@code vmb.vinvoice}). Username/password KHÔNG hardcode — đặt qua biến môi
 * trường (VINVOICE_USERNAME / VINVOICE_PASSWORD).
 *
 * application.yml:
 *   vmb:
 *     vinvoice:
 *       enabled: true
 *       base-url: https://api-vinvoice.viettel.vn/services/einvoiceapplication/api
 *       auth-url: https://api-vinvoice.viettel.vn/auth/login
 *       username: ${VINVOICE_USERNAME:}
 *       password: ${VINVOICE_PASSWORD:}
 *       supplier-tax-code: "3603357220"
 *       template-code: "1"
 *       invoice-series: "1C26MCB"
 *       invoice-type: "1"
 */
@Component
@ConfigurationProperties(prefix = "vmb.vinvoice")
@Getter @Setter
public class VmbVinvoiceProperties {
    private boolean enabled = false;
    /**
     * Base URL của VinVoice v2. Service nối "/InvoiceAPI/InvoiceUtilsWS/
     * createInvoiceDraftPreview/{MST}" vào sau (giống package einvoice).
     */
    private String baseUrl = "https://api-vinvoice.viettel.vn/services/einvoiceapplication/api";
    /** Chỉ để tham khảo — preview dùng Basic auth, KHÔNG gọi /auth/login. */
    private String authUrl = "https://api-vinvoice.viettel.vn/auth/login";
    private String username = "";
    private String password = "";
    private String supplierTaxCode = "3603357220";
    private String templateCode = "1";
    private String invoiceSeries = "1C26MCB";
    private String invoiceType = "1";

    /** Có đủ cấu hình để gọi VinVoice không. */
    public boolean isConfigured() {
        return enabled
                && username != null && !username.isBlank()
                && password != null && !password.isBlank()
                && baseUrl != null && !baseUrl.isBlank();
    }
}
