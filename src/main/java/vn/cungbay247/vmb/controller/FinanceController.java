package vn.cungbay247.vmb.controller;

import vn.cungbay247.common.response.ApiResponse;
import vn.cungbay247.tools.ToolsException;
import vn.cungbay247.tools.config.ToolsAuthContext;
import vn.cungbay247.vmb.entity.BankStatement;
import vn.cungbay247.vmb.entity.FinanceAccount;
import vn.cungbay247.vmb.entity.FinanceTransaction;
import vn.cungbay247.vmb.service.BankStatementService;
import vn.cungbay247.vmb.service.FinanceService;
import vn.cungbay247.vmb.service.ExchangeRateService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.*;

/**
 * Endpoint cho tab "Tài chính".
 *   GET    /finance/accounts                       — list 5 tài khoản (kèm trạng thái sao kê HD/VCB)
 *   PUT    /finance/accounts/{id}/initial          — set số dư đầu kỳ { amount }
 *   GET    /finance/accounts/{id}/transactions     — lịch sử giao dịch
 *   POST   /finance/expense                        — tạo phiếu chi
 *
 * ── 2026-12-20: Sao kê ngân hàng (HD / VCB) ────────────────
 *   POST   /finance/accounts/{code}/statement      — tải sao kê .xlsx của hôm nay (multipart: file)
 *   GET    /finance/accounts/{code}/statement/latest — bản sao kê gần nhất (preview)
 */
@RestController
@RequestMapping("/api/tools/vmb/finance")
@RequiredArgsConstructor
@Log4j2
public class FinanceController {

    private final FinanceService service;
    private final ExchangeRateService rateService;
    private final BankStatementService statementService;

    // ══════════════ TỶ GIÁ (2026-11-19) ══════════════

    /** Panel tỷ giá: ngày hôm nay + danh sách tiền tệ + tỷ giá hôm nay + tỷ giá mới nhất. */
    @GetMapping("/rates")
    public ResponseEntity<ApiResponse<Map<String, Object>>> rates() {
        try {
            Map<String, Object> out = new LinkedHashMap<>();
            String today = rateService.today();
            out.put("date", today);
            out.put("currencies", rateService.currencies());
            out.put("today", rateService.ratesOn(today));
            out.put("latest", rateService.latestPerCurrency());
            return ResponseEntity.ok(ApiResponse.success(out, "OK"));
        } catch (Exception e) {
            log.error("[VMB][Finance] rates", e);
            return ResponseEntity.ok(ApiResponse.error(500, "Không tải được tỷ giá."));
        }
    }

    /** Cập nhật tỷ giá 1 ngày. body: { date?, rates: { USD: "25930", ... } }. */
    @PostMapping("/rates")
    @SuppressWarnings("unchecked")
    public ResponseEntity<ApiResponse<Map<String, String>>> saveRates(@RequestBody Map<String, Object> body) {
        try {
            String date = body.get("date") == null ? null : String.valueOf(body.get("date"));
            Map<String, String> rates = new LinkedHashMap<>();
            Object raw = body.get("rates");
            if (raw instanceof Map<?, ?> rm) {
                for (Map.Entry<?, ?> e : rm.entrySet()) {
                    rates.put(String.valueOf(e.getKey()), e.getValue() == null ? null : String.valueOf(e.getValue()));
                }
            }
            rateService.upsertDay(date, rates, resolveUsername());
            return ResponseEntity.ok(ApiResponse.success(
                    rateService.ratesOn(date == null || date.isBlank() ? rateService.today() : date.trim()),
                    "Đã cập nhật tỷ giá"));
        } catch (Exception e) {
            log.error("[VMB][Finance] save rates", e);
            return ResponseEntity.ok(ApiResponse.error(500, "Cập nhật tỷ giá thất bại."));
        }
    }

    /** Lịch sử tỷ giá — [{ date, rates:{cur:rate} }], mới nhất trước. */
    @GetMapping("/rates/history")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> ratesHistory() {
        try {
            return ResponseEntity.ok(ApiResponse.success(rateService.history(), "OK"));
        } catch (Exception e) {
            log.error("[VMB][Finance] rates history", e);
            return ResponseEntity.ok(ApiResponse.error(500, "Không tải được lịch sử tỷ giá."));
        }
    }

    /** Tỷ giá mới nhất 1 tiền tệ (cho lệnh /tygia & prefill booking). */
    @GetMapping("/rates/latest/{currency}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> latestRate(@PathVariable String currency) {
        try {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("currency", currency == null ? null : currency.toUpperCase());
            m.put("rate", rateService.latestRate(currency));
            return ResponseEntity.ok(ApiResponse.success(m, "OK"));
        } catch (Exception e) {
            log.error("[VMB][Finance] latest rate {}", currency, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Không tải được tỷ giá."));
        }
    }

    @GetMapping("/accounts")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> listAccounts() {
        try {
            // Trạng thái sao kê cho các tài khoản ngân hàng (HD/VCB) — gắn vào card.
            Map<String, Map<String, Object>> stmt = statementService.statusMap();
            var list = service.listAccounts().stream().map(a -> {
                Map<String, Object> m = accountToMap(a);
                Map<String, Object> st = stmt.get(a.getCode());
                if (st != null) {
                    m.put("hasStatement", true);
                    m.put("statementedToday", st.get("statementedToday"));
                    m.put("lastStatement", st.get("last"));
                } else {
                    m.put("hasStatement", false);
                }
                return m;
            }).toList();
            return ResponseEntity.ok(ApiResponse.success(list, "OK"));
        } catch (Exception e) {
            log.error("[VMB][Finance] list accounts", e);
            return ResponseEntity.ok(ApiResponse.error(500, "Không tải được tài khoản."));
        }
    }

    @PutMapping("/accounts/{id}/initial")
    public ResponseEntity<ApiResponse<Map<String, Object>>> setInitial(
            @PathVariable Long id, @RequestBody Map<String, String> body) {
        try {
            FinanceAccount acc = service.setInitialBalance(id, body.get("amount"), resolveUsername());
            return ResponseEntity.ok(ApiResponse.success(accountToMap(acc), "Đã cập nhật số dư"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB][Finance] set initial {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Cập nhật thất bại."));
        }
    }

    @GetMapping("/accounts/{id}/transactions")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> history(@PathVariable Long id) {
        try {
            var list = service.history(id).stream().map(FinanceController::txToMap).toList();
            return ResponseEntity.ok(ApiResponse.success(list, "OK"));
        } catch (Exception e) {
            log.error("[VMB][Finance] history {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Không tải được lịch sử."));
        }
    }

    // ══════════════ SAO KÊ NGÂN HÀNG (2026-12-20) ══════════════

    /** Tải sao kê .xlsx của HÔM NAY cho tài khoản ngân hàng (HD/VCB). Multipart: file. */
    @PostMapping(value = "/accounts/{code}/statement", consumes = "multipart/form-data")
    public ResponseEntity<ApiResponse<Map<String, Object>>> uploadStatement(
            @PathVariable String code, @RequestParam("file") MultipartFile file,
            @RequestParam(value = "detailMoment", required = false) String detailMoment,
            HttpServletRequest request) {
        try {
            BankStatement bs = statementService.upload(code, file, ToolsAuthContext.usernameOrNull(request), detailMoment);
            return ResponseEntity.ok(ApiResponse.success(statementService.toMap(bs), "Đã lưu sao kê hôm nay"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB][Finance] upload statement {}", code, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Tải sao kê thất bại."));
        }
    }

    /** Bản sao kê gần nhất (preview). Hôm nay nếu đã có, nếu chưa thì ngày trước đó. */
    @GetMapping("/accounts/{code}/statement/latest")
    public ResponseEntity<ApiResponse<Map<String, Object>>> latestStatement(@PathVariable String code) {
        try {
            var opt = statementService.latest(code);
            return ResponseEntity.ok(ApiResponse.success(
                    opt.map(statementService::toMap).orElse(null),
                    opt.isPresent() ? "OK" : "Chưa có sao kê nào"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB][Finance] latest statement {}", code, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Không tải được sao kê."));
        }
    }

    /** 2026-11-19: Đồng bộ sổ cái — body: { CASH, VCB, HD, HNH_DEBT, VJ_DEPOSIT } (số VND). */
    @PostMapping("/sync")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> sync(@RequestBody Map<String, String> body) {
        try {
            var list = service.syncLedger(body, resolveUsername())
                    .stream().map(FinanceController::accountToMap).toList();
            return ResponseEntity.ok(ApiResponse.success(list, "Đã đồng bộ sổ cái"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB][Finance] sync ledger", e);
            return ResponseEntity.ok(ApiResponse.error(500, "Đồng bộ thất bại."));
        }
    }

    @PostMapping("/expense")
    public ResponseEntity<ApiResponse<Map<String, Object>>> expense(@RequestBody Map<String, String> body) {
        try {
            FinanceTransaction tx = service.expense(
                    body.get("sourceCode"), body.get("amount"),
                    body.get("beneficiary"), body.get("beneficiaryCode"),
                    body.get("note"), resolveUsername());
            return ResponseEntity.ok(ApiResponse.success(txToMap(tx), "Đã lưu phiếu chi"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB][Finance] expense", e);
            return ResponseEntity.ok(ApiResponse.error(500, "Chi thất bại."));
        }
    }

    // ── helpers ────────────────────────────────────────

    private static Map<String, Object> accountToMap(FinanceAccount a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", a.getId());
        m.put("code", a.getCode());
        m.put("name", a.getName());
        m.put("balance", a.getBalance());
        m.put("isVirtual", Boolean.TRUE.equals(a.getIsVirtual()));
        m.put("syncedAt", a.getSyncedAt());
        m.put("createdAt", a.getCreatedAt());
        m.put("updatedAt", a.getUpdatedAt());
        return m;
    }

    private static Map<String, Object> txToMap(FinanceTransaction t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", t.getId());
        m.put("accountId", t.getAccountId());
        m.put("kind", t.getKind());
        m.put("amount", t.getAmount());
        m.put("beneficiary", t.getBeneficiary());
        m.put("note", t.getNote());
        m.put("bookingId", t.getBookingId());
        m.put("ticketId", t.getTicketId());
        m.put("counterAccountId", t.getCounterAccountId());
        m.put("counterTxId", t.getCounterTxId());
        m.put("createdAt", t.getCreatedAt());
        m.put("createdBy", t.getCreatedBy());
        return m;
    }

    private static String resolveUsername() {
        try {
            var auth = SecurityContextHolder.getContext().getAuthentication();
            return auth != null ? auth.getName() : null;
        } catch (Exception e) {
            return null;
        }
    }
}
