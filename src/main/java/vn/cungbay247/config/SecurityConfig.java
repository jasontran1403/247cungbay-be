package vn.cungbay247.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

/**
 * Cấu hình bảo mật tối giản cho 247cungbay.
 *
 * ── Tại sao ─────────────────────────────────────────────────────────
 * Project có {@code spring-boot-starter-security} dependency nhưng
 * không dùng JWT/role-based như originaltaste. Toàn bộ auth cho khu
 * Tiện ích (tools) và Vé máy bay (vmb) được xử lý bởi
 * {@link vn.cungbay247.tools.config.ToolsAuthFilter} (custom, dùng
 * header {@code Authorization: Bearer <token>} với
 * {@link vn.cungbay247.tools.service.ToolsAuthTokenService}).
 *
 * Nếu không khai báo SecurityFilterChain riêng, Spring Boot
 * auto-config sẽ bật Basic Auth mặc định cho MỌI endpoint ⇒
 * request (kể cả OPTIONS preflight) bị trả 401
 * {@code WWW-Authenticate: Basic realm="Realm"} trước khi tới
 * ToolsAuthFilter.
 *
 * ── Cấu hình ────────────────────────────────────────────────────────
 *   • Disable CSRF (stateless API).
 *   • Enable CORS (cho FE Flutter Web + mobile gọi từ domain khác).
 *   • Session STATELESS (không giữ session server-side).
 *   • Disable httpBasic + formLogin (để tránh ăn 401 default).
 *   • Permit ALL request — việc chặn đi qua ToolsAuthFilter.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .headers(headers -> headers.frameOptions(frame -> frame.disable()))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(req -> req.anyRequest().permitAll());
        return http.build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOriginPatterns(List.of("*"));
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS", "HEAD"));
        configuration.setAllowedHeaders(List.of("*"));
        configuration.setExposedHeaders(List.of("Authorization", "Content-Disposition"));
        configuration.setAllowCredentials(true);
        configuration.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }
}