package vn.cungbay247.vmb.controller;

import vn.cungbay247.common.response.ApiResponse;
import vn.cungbay247.tools.ToolsException;
import vn.cungbay247.tools.config.ToolsAuthContext;
import vn.cungbay247.vmb.service.PersonalLinkService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * Link cá nhân (tab "Link" ẩn trong Tiện ích). Scope theo user đăng nhập.
 *
 *   GET    /api/tools/vmb/links?q=            — danh sách (tìm theo tên)
 *   POST   /api/tools/vmb/links               — thêm { name, url, note? }
 *   PUT    /api/tools/vmb/links/{id}          — sửa
 *   DELETE /api/tools/vmb/links/{id}          — xóa
 */
@RestController
@RequestMapping("/api/tools/vmb/links")
@RequiredArgsConstructor
@Log4j2
public class PersonalLinkController {

    private final PersonalLinkService service;

    @GetMapping
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> list(
            @RequestParam(required = false) String q, HttpServletRequest request) {
        try {
            String owner = ToolsAuthContext.username(request);
            var list = service.list(owner, q).stream().map(service::toMap).toList();
            return ResponseEntity.ok(ApiResponse.success(list, "OK"));
        } catch (Exception e) {
            log.error("[VMB][Links] list", e);
            return ResponseEntity.ok(ApiResponse.error(500, "Không tải được danh sách link."));
        }
    }

    @PostMapping
    public ResponseEntity<ApiResponse<Map<String, Object>>> create(
            @RequestBody Map<String, String> body, HttpServletRequest request) {
        try {
            String owner = ToolsAuthContext.username(request);
            var l = service.create(owner, body.get("name"), body.get("url"), body.get("note"));
            return ResponseEntity.ok(ApiResponse.success(service.toMap(l), "Đã thêm link"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB][Links] create", e);
            return ResponseEntity.ok(ApiResponse.error(500, "Thêm link thất bại."));
        }
    }

    @PutMapping("/{id}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> update(
            @PathVariable Long id, @RequestBody Map<String, String> body, HttpServletRequest request) {
        try {
            String owner = ToolsAuthContext.username(request);
            var l = service.update(owner, id, body.get("name"), body.get("url"), body.get("note"));
            return ResponseEntity.ok(ApiResponse.success(service.toMap(l), "Đã cập nhật"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB][Links] update {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Cập nhật thất bại."));
        }
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<Void>> delete(@PathVariable Long id, HttpServletRequest request) {
        try {
            service.delete(ToolsAuthContext.username(request), id);
            return ResponseEntity.ok(ApiResponse.success(null, "Đã xóa link"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB][Links] delete {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Xóa thất bại."));
        }
    }
}
