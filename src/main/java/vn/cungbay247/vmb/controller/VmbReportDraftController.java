package vn.cungbay247.vmb.controller;

import vn.cungbay247.common.response.ApiResponse;
import vn.cungbay247.tools.ToolsException;
import vn.cungbay247.vmb.service.VmbReportDraftService;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/tools/vmb")
@RequiredArgsConstructor
@Log4j2
public class VmbReportDraftController {

    private final VmbReportDraftService reportDraftService;

    @PostMapping("/invoices/report-drafts")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> reportDrafts(
            @RequestBody(required = false) Map<String, Object> body) {
        try {
            List<Long> ids = extractIds(body == null ? null : body.get("bookingIds"));
            List<Map<String, Object>> units = reportDraftService.buildReportDrafts(ids);
            return ResponseEntity.ok(ApiResponse.success(units, "OK"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] report-drafts", e);
            return ResponseEntity.ok(ApiResponse.error(500,
                    "Không tạo được hóa đơn nháp: " + e.getMessage()));
        }
    }

    private static List<Long> extractIds(Object raw) {
        List<Long> ids = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Number n) {
                    ids.add(n.longValue());
                } else if (o != null) {
                    try { ids.add(Long.parseLong(o.toString().trim())); }
                    catch (NumberFormatException ignored) { }
                }
            }
        }
        return ids;
    }
}