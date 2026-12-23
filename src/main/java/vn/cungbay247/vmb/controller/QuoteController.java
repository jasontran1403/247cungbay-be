package vn.cungbay247.vmb.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import vn.cungbay247.common.response.ApiResponse;
import vn.cungbay247.tools.ToolsException;
import vn.cungbay247.vmb.dto.QuoteDtos.QuoteRequest;
import vn.cungbay247.vmb.service.QuoteService;
import vn.cungbay247.vmb.service.QuoteService.QuoteResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Báo giá vé máy bay → xuất PDF.
 *
 * Endpoint multipart:
 *   POST /api/tools/vmb/quotes/pdf
 *     - payload : JSON {@link QuoteRequest}
 *     - images  : nhiều file ảnh mặt vé (theo thứ tự; booking tham chiếu qua imageIndex)
 *
 * Trả về application/pdf + Content-Disposition kèm tên file đã tính sẵn.
 *
 * Nằm dưới /api/tools/** nên tự động được ToolsAuthFilter bảo vệ (cần Bearer).
 */
@RestController
@RequestMapping("/api/tools/vmb")
@RequiredArgsConstructor
@Log4j2
public class QuoteController {

    private final QuoteService quoteService;
    private final ObjectMapper objectMapper;

    @PostMapping(value = "/quotes/pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    public ResponseEntity<?> quotePdf(
            @RequestParam("payload") String payloadJson,
            @RequestParam(value = "images", required = false) MultipartFile[] images) {
        try {
            QuoteRequest req = objectMapper.readValue(payloadJson, QuoteRequest.class);

            List<byte[]> imageBytes = new ArrayList<>();
            if (images != null) {
                for (MultipartFile f : images) {
                    imageBytes.add(f == null || f.isEmpty() ? null : f.getBytes());
                }
            }

            QuoteResult result = quoteService.generate(req, imageBytes);

            ContentDisposition cd = ContentDisposition.attachment()
                    .filename(result.filename(), StandardCharsets.UTF_8)
                    .build();

            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_PDF)
                    .header(HttpHeaders.CONTENT_DISPOSITION, cd.toString())
                    .body(result.bytes());

        } catch (ToolsException e) {
            log.warn("[VMB] báo giá: {}", e.getDetail());
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] báo giá lỗi", e);
            return ResponseEntity.ok(ApiResponse.error(500,
                    "Không tạo được báo giá: " + e.getMessage()));
        }
    }
}
