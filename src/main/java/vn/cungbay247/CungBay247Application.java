package vn.cungbay247;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Entry point cho 247 Cung Bay — vé máy bay + tools.
 *
 * Package layout:
 *   vn.cungbay247.common  — ApiResponse, StatusCode (copy từ originaltaste)
 *   vn.cungbay247.tools   — tools (printer, PDF sign, QR, media…)
 *   vn.cungbay247.vmb     — vé máy bay (sibling của tools, không còn nested)
 *
 * Endpoint giữ nguyên:
 *   /api/tools/*
 *   /api/tools/vmb/*   (dù code organize sibling, @RequestMapping giữ prefix cũ)
 */
@SpringBootApplication
public class CungBay247Application {

    public static void main(String[] args) {
        SpringApplication.run(CungBay247Application.class, args);
    }
}
