package vn.cungbay247.config;

import dev.samstevens.totp.code.CodeGenerator;
import dev.samstevens.totp.code.CodeVerifier;
import dev.samstevens.totp.code.DefaultCodeGenerator;
import dev.samstevens.totp.code.DefaultCodeVerifier;
import dev.samstevens.totp.code.HashingAlgorithm;
import dev.samstevens.totp.secret.DefaultSecretGenerator;
import dev.samstevens.totp.secret.SecretGenerator;
import dev.samstevens.totp.time.NtpTimeProvider;
import dev.samstevens.totp.time.SystemTimeProvider;
import dev.samstevens.totp.time.TimeProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * TOTP (RFC 6238) beans for samstevens totp library.
 *
 * Dùng bởi:
 *   - {@code LookupService} (vmb) — verify TOTP code 6 số (2FA tools user)
 *   - Các luồng 2FA khác (reveal password, sensitive actions)
 */
@Configuration
public class TotpConfig {

    /** Sinh secret key base32 cho mỗi user. */
    @Bean
    public SecretGenerator secretGenerator() {
        return new DefaultSecretGenerator();
    }

    /** Sinh/verify code 6 số từ secret (HMAC-SHA1 — chuẩn Google Authenticator). */
    @Bean
    public CodeGenerator codeGenerator() {
        return new DefaultCodeGenerator(HashingAlgorithm.SHA1);
    }

    /** Dùng giờ hệ thống (nhanh, không cần NTP). */
    @Bean
    public TimeProvider timeProvider() {
        return new SystemTimeProvider();
    }

    /**
     * Verifier — cho phép lệch ±1 window (30s) để tolerance clock drift.
     * Bean này chính là cái LookupService inject.
     */
    @Bean
    public CodeVerifier codeVerifier(CodeGenerator codeGenerator, TimeProvider timeProvider) {
        DefaultCodeVerifier verifier = new DefaultCodeVerifier(codeGenerator, timeProvider);
        verifier.setAllowedTimePeriodDiscrepancy(1);   // ±30s
        return verifier;
    }
}