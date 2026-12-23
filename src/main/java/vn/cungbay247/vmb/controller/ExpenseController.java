package vn.cungbay247.vmb.controller;

import vn.cungbay247.common.response.ApiResponse;
import vn.cungbay247.tools.ToolsException;
import vn.cungbay247.tools.config.ToolsAuthContext;
import vn.cungbay247.vmb.entity.ExpenseEntry;
import vn.cungbay247.vmb.service.ExpenseService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/**
 * Chi tiêu cá nhân (tab "Chi tiêu" ẩn trong Tiện ích). Scope theo user đăng nhập.
 *
 *   GET    /api/tools/vmb/expenses?categoryId&labelId&from&to&q   — list + card tổng
 *   POST   /api/tools/vmb/expenses                 — thêm { labelId, categoryId, amount, spentAt?, note? }
 *   PUT    /api/tools/vmb/expenses/{id}            — sửa
 *   DELETE /api/tools/vmb/expenses/{id}            — xóa
 *
 *   GET    /api/tools/vmb/expenses/categories      — danh mục (seed 6 mục lần đầu)
 *   POST   /api/tools/vmb/expenses/categories      — thêm { name }
 *   PUT    /api/tools/vmb/expenses/categories/{id} — đổi tên { name }
 *   DELETE /api/tools/vmb/expenses/categories/{id} — xóa (chặn nếu đang dùng)
 *
 *   GET    /api/tools/vmb/expenses/labels          — nhãn
 *   POST   /api/tools/vmb/expenses/labels          — thêm { name }
 *   PUT    /api/tools/vmb/expenses/labels/{id}     — đổi tên { name }
 *   DELETE /api/tools/vmb/expenses/labels/{id}     — xóa (chặn nếu đang dùng)
 */
@RestController
@RequestMapping("/api/tools/vmb/expenses")
@RequiredArgsConstructor
@Log4j2
public class ExpenseController {

    private final ExpenseService service;

    // ══════════════ KHOẢN CHI ══════════════

    @GetMapping
    public ResponseEntity<ApiResponse<Map<String, Object>>> list(
            @RequestParam(required = false) Long categoryId,
            @RequestParam(required = false) Long labelId,
            @RequestParam(required = false) Long from,
            @RequestParam(required = false) Long to,
            @RequestParam(required = false) String q,
            HttpServletRequest request) {
        try {
            String owner = ToolsAuthContext.username(request);
            List<ExpenseEntry> rows = service.search(owner, categoryId, labelId, from, to, q);
            Map<Long, String> labels = service.labelNames(owner);
            Map<Long, String> cats = service.categoryNames(owner);
            List<Map<String, Object>> items = rows.stream()
                    .map(e -> service.entryToMap(e, labels, cats)).toList();
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("items", items);
            out.put("total", service.sum(rows));            // tổng theo bộ lọc hiện tại
            out.put("count", rows.size());
            out.put("monthlyTotal", service.monthlyTotal(owner));  // card "tổng tháng này"
            return ResponseEntity.ok(ApiResponse.success(out, "OK"));
        } catch (Exception e) {
            log.error("[VMB][Expense] list", e);
            return ResponseEntity.ok(ApiResponse.error(500, "Không tải được chi tiêu."));
        }
    }

    @PostMapping
    public ResponseEntity<ApiResponse<Map<String, Object>>> create(
            @RequestBody Map<String, Object> body, HttpServletRequest request) {
        try {
            String owner = ToolsAuthContext.username(request);
            ExpenseEntry e = service.create(owner,
                    toLong(body.get("labelId")), toLong(body.get("categoryId")),
                    str(body.get("amount")), toLong(body.get("spentAt")), str(body.get("note")),
                    toDouble(body.get("lat")), toDouble(body.get("lng")));
            return ResponseEntity.ok(ApiResponse.success(
                    service.entryToMap(e, service.labelNames(owner), service.categoryNames(owner)),
                    "Đã thêm khoản chi"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB][Expense] create", e);
            return ResponseEntity.ok(ApiResponse.error(500, "Thêm khoản chi thất bại."));
        }
    }

    @PutMapping("/{id}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> update(
            @PathVariable Long id, @RequestBody Map<String, Object> body, HttpServletRequest request) {
        try {
            String owner = ToolsAuthContext.username(request);
            ExpenseEntry e = service.update(owner, id,
                    toLong(body.get("labelId")), toLong(body.get("categoryId")),
                    str(body.get("amount")), toLong(body.get("spentAt")), str(body.get("note")));
            return ResponseEntity.ok(ApiResponse.success(
                    service.entryToMap(e, service.labelNames(owner), service.categoryNames(owner)),
                    "Đã cập nhật"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB][Expense] update {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Cập nhật thất bại."));
        }
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<Void>> delete(@PathVariable Long id, HttpServletRequest request) {
        try {
            service.delete(ToolsAuthContext.username(request), id);
            return ResponseEntity.ok(ApiResponse.success(null, "Đã xóa khoản chi"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB][Expense] delete {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Xóa thất bại."));
        }
    }

    // ══════════════ DANH MỤC ══════════════

    @GetMapping("/categories")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> categories(HttpServletRequest request) {
        try {
            String owner = ToolsAuthContext.username(request);
            var list = service.listCategories(owner).stream().map(service::catToMap).toList();
            return ResponseEntity.ok(ApiResponse.success(list, "OK"));
        } catch (Exception e) {
            log.error("[VMB][Expense] categories", e);
            return ResponseEntity.ok(ApiResponse.error(500, "Không tải được danh mục."));
        }
    }

    @PostMapping("/categories")
    public ResponseEntity<ApiResponse<Map<String, Object>>> createCategory(
            @RequestBody Map<String, String> body, HttpServletRequest request) {
        try {
            var c = service.createCategory(ToolsAuthContext.username(request), body.get("name"));
            return ResponseEntity.ok(ApiResponse.success(service.catToMap(c), "Đã thêm danh mục"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB][Expense] create category", e);
            return ResponseEntity.ok(ApiResponse.error(500, "Thêm danh mục thất bại."));
        }
    }

    @PutMapping("/categories/{id}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> renameCategory(
            @PathVariable Long id, @RequestBody Map<String, String> body, HttpServletRequest request) {
        try {
            var c = service.renameCategory(ToolsAuthContext.username(request), id, body.get("name"));
            return ResponseEntity.ok(ApiResponse.success(service.catToMap(c), "Đã đổi tên danh mục"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB][Expense] rename category {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Đổi tên thất bại."));
        }
    }

    @DeleteMapping("/categories/{id}")
    public ResponseEntity<ApiResponse<Void>> deleteCategory(@PathVariable Long id, HttpServletRequest request) {
        try {
            service.deleteCategory(ToolsAuthContext.username(request), id);
            return ResponseEntity.ok(ApiResponse.success(null, "Đã xóa danh mục"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB][Expense] delete category {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Xóa thất bại."));
        }
    }

    // ══════════════ NHÃN ══════════════

    @GetMapping("/labels")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> labels(HttpServletRequest request) {
        try {
            String owner = ToolsAuthContext.username(request);
            Map<Long, String> cats = service.categoryNames(owner);
            var list = service.listLabels(owner).stream().map(l -> service.labelToMap(l, cats)).toList();
            return ResponseEntity.ok(ApiResponse.success(list, "OK"));
        } catch (Exception e) {
            log.error("[VMB][Expense] labels", e);
            return ResponseEntity.ok(ApiResponse.error(500, "Không tải được nhãn."));
        }
    }

    @PostMapping("/labels")
    public ResponseEntity<ApiResponse<Map<String, Object>>> createLabel(
            @RequestBody Map<String, Object> body, HttpServletRequest request) {
        try {
            String owner = ToolsAuthContext.username(request);
            var l = service.createLabel(owner, str(body.get("name")), toLong(body.get("categoryId")));
            return ResponseEntity.ok(ApiResponse.success(service.labelToMap(l, service.categoryNames(owner)), "Đã thêm nhãn"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB][Expense] create label", e);
            return ResponseEntity.ok(ApiResponse.error(500, "Thêm nhãn thất bại."));
        }
    }

    @PutMapping("/labels/{id}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> renameLabel(
            @PathVariable Long id, @RequestBody Map<String, Object> body, HttpServletRequest request) {
        try {
            String owner = ToolsAuthContext.username(request);
            var l = service.updateLabel(owner, id, str(body.get("name")), toLong(body.get("categoryId")));
            return ResponseEntity.ok(ApiResponse.success(service.labelToMap(l, service.categoryNames(owner)), "Đã cập nhật nhãn"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB][Expense] update label {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Cập nhật nhãn thất bại."));
        }
    }

    @DeleteMapping("/labels/{id}")
    public ResponseEntity<ApiResponse<Void>> deleteLabel(@PathVariable Long id, HttpServletRequest request) {
        try {
            service.deleteLabel(ToolsAuthContext.username(request), id);
            return ResponseEntity.ok(ApiResponse.success(null, "Đã xóa nhãn"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB][Expense] delete label {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Xóa thất bại."));
        }
    }

    // ── helpers ──
    private static Long toLong(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return n.longValue();
        String s = String.valueOf(o).trim();
        if (s.isEmpty()) return null;
        try { return Long.parseLong(s); } catch (NumberFormatException e) { return null; }
    }
    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
    private static Double toDouble(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return n.doubleValue();
        String s = String.valueOf(o).trim();
        if (s.isEmpty()) return null;
        try { return Double.parseDouble(s); } catch (NumberFormatException e) { return null; }
    }
}
