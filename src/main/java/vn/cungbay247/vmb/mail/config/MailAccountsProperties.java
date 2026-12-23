// src/main/java/vn/cungbay247/vmb/mail/config/MailAccountsProperties.java
package vn.cungbay247.vmb.mail.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Cấu hình các hộp thư cần đồng bộ — đọc từ application.yml.
 *
 * <pre>
 * tools:
 *   vmb:
 *     mail:
 *       enabled: true
 *       initial-days: 30
 *       fetch-interval-ms: 60000
 *       accounts:
 *         - label: 247cungbay
 *           email: 247cungbay@gmail.com
 *           app-password: ${MAIL_247_APP_PASSWORD:}
 *         - label: Kim Yến
 *           email: kimyen@gmail.com
 *           app-password: ${MAIL_KY_APP_PASSWORD:}
 *       fetch-interval-ms: 20000
 *       quiet-from: "23:00"
 *       quiet-to: "07:00"
 *       zone: Asia/Ho_Chi_Minh
 * </pre>
 *
 * {@code label} chính là badge hiển thị trước tên người gửi trên UI.
 * App Password lấy ở Google Account → Security → App passwords (phải bật
 * 2-Step Verification trước). KHÔNG dùng mật khẩu đăng nhập thường — Google
 * đã chặn basic auth cho IMAP, chỉ còn App Password là ngoại lệ.
 */
@Component
@ConfigurationProperties(prefix = "tools.vmb.mail")
@Getter @Setter
public class MailAccountsProperties {

    private boolean enabled = false;

    /** Lần đồng bộ đầu tiên kéo về bao nhiêu ngày gần đây. */
    private int initialDays = 30;

    private long fetchIntervalMs = 15_000L;

    /**
     * Khung giờ nghỉ: không đồng bộ, cũng không giữ kết nối. Đặt
     * {@code quiet-from} = {@code quiet-to} để tắt hẳn phần này.
     * Mặc định nghỉ từ 23:00 tới 07:00 — qua nửa đêm nên khoảng này là
     * "từ 23:00 đến hết ngày, rồi từ 00:00 tới 07:00".
     */
    private String quietFrom = "23:00";
    private String quietTo = "07:00";
    private String zone = "Asia/Ho_Chi_Minh";

    /** Giờ hiện tại có nằm trong khung nghỉ không. */
    public boolean inQuietHours() {
        if (quietFrom == null || quietTo == null || quietFrom.equals(quietTo)) return false;
        try {
            java.time.LocalTime now = java.time.LocalTime.now(java.time.ZoneId.of(zone));
            java.time.LocalTime from = java.time.LocalTime.parse(quietFrom);
            java.time.LocalTime to = java.time.LocalTime.parse(quietTo);
            // Khung vắt qua nửa đêm thì điều kiện là "hoặc", không phải "và"
            return from.isAfter(to)
                    ? (!now.isBefore(from) || now.isBefore(to))
                    : (!now.isBefore(from) && now.isBefore(to));
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Kết nối IMAP được giữ lại để dùng cho các vòng sau. Quá tuổi này thì
     * đăng nhập lại — chạy ở luồng nền, không rơi vào lần bấm "Lấy thư mới".
     */
    private long connectionMaxAgeMs = 1_500_000L;

    private String host = "imap.gmail.com";
    private int port = 993;

    /** Gửi thư: cùng tài khoản, cùng App Password với IMAP. */
    private String smtpHost = "smtp.gmail.com";
    private int smtpPort = 587;

    /** Bỏ qua thư > ngần này byte (phần thân) cho khỏi phình DB. */
    private int maxBodyChars = 400_000;

    private List<Account> accounts = new ArrayList<>();

    public List<Account> usableAccounts() {
        return accounts.stream().filter(Account::usable).toList();
    }

    public boolean hasUsableAccount() {
        return accounts.stream().anyMatch(Account::usable);
    }

    public List<String> unusableLabels() {
        return accounts.stream()
                .filter(a -> !a.usable())
                .map(a -> a.getLabel() != null && !a.getLabel().isBlank()
                        ? a.getLabel()
                        : (a.getEmail() != null ? a.getEmail() : "(không tên)"))
                .toList();
    }

    @Getter @Setter
    public static class Account {
        private String label;
        private String email;
        private String appPassword;

        public String getAppPassword() {
            return appPassword == null ? null : appPassword.replaceAll("\\s+", "");
        }

        public String getEmail() {
            return email == null ? null : email.trim();
        }

        public boolean usable() {
            String e = getEmail();
            String p = getAppPassword();
            return e != null && !e.isEmpty() && p != null && !p.isEmpty();
        }
    }
}
