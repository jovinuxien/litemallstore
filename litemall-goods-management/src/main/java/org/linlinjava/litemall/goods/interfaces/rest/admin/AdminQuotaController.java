package org.linlinjava.litemall.goods.interfaces.rest.admin;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import org.linlinjava.litemall.core.util.ResponseUtil;
import org.linlinjava.litemall.goods.application.quota.CatalogQuotaService;
import org.linlinjava.litemall.goods.application.quota.QuotaPerformanceService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Category quota model admin surface ({@code /srv/private/admin/insight/quota/**} — the same
 * machine token + ROLE_ADMIN path and gateway-admin {@code /srv/**} catch-all as the rest of
 * insight; no security or gateway change).
 *
 * <p>Reads are over local tables only. Fill and trim are DRY RUNS unless the body says
 * {@code "dryRun": false}. Refusals are errno 402 with the reason in the message.
 */
@RestController
@RequestMapping("/srv/private/admin/insight/quota")
public class AdminQuotaController {

    public static class FillRequest {
        public Integer limit;
        public Boolean borrow;
        public Boolean dryRun;
    }

    public static class TrimRequest {
        public Integer keep;
        public LocalDate executeOn;
        public Boolean dryRun;
    }

    public static class RevertRequest {
        public String batchId;
    }

    private final CatalogQuotaService quotaService;
    private final QuotaPerformanceService performanceService;

    public AdminQuotaController(CatalogQuotaService quotaService, QuotaPerformanceService performanceService) {
        this.quotaService = quotaService;
        this.performanceService = performanceService;
    }

    /**
     * Views, add-to-cart, units, revenue and gross profit per segment and per week or month.
     * Dates are {@code yyyy-MM-dd}, both inclusive; default = the last 12 periods up to today.
     */
    @GetMapping("/performance")
    public Object performance(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String bucket) {
        return toResponse(performanceService.performance(from, to, bucket, LocalDate.now()));
    }

    /** Cap, totals and every segment against its target. */
    @GetMapping
    public Object status() {
        return ResponseUtil.ok(quotaService.status());
    }

    /** Edit one segment; only the fields present change. */
    @PutMapping("/{key}")
    public Object update(@PathVariable String key,
                         @RequestBody(required = false) CatalogQuotaService.SegmentPatch patch) {
        return toResponse(quotaService.update(key, patch));
    }

    /** Put the best off-sale goods of a segment on sale. Dry run unless {@code dryRun:false}. */
    @PostMapping("/{key}/fill")
    public Object fill(@PathVariable String key, @RequestBody(required = false) FillRequest request) {
        FillRequest r = request == null ? new FillRequest() : request;
        return toResponse(quotaService.fill(key, r.limit, Boolean.TRUE.equals(r.borrow),
                !Boolean.FALSE.equals(r.dryRun)));
    }

    /**
     * Stage the worst on-sale goods of a segment (or {@code unassigned}) for off-sale so that
     * {@code keep} remain. Dry run unless {@code dryRun:false}.
     */
    @PostMapping("/{key}/trim")
    public Object trim(@PathVariable String key, @RequestBody(required = false) TrimRequest request) {
        TrimRequest r = request == null ? new TrimRequest() : request;
        return toResponse(quotaService.trim(key, r.keep, r.executeOn, !Boolean.FALSE.equals(r.dryRun)));
    }

    /** Recent fill batches, newest first. */
    @GetMapping("/fills")
    public Object fills() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("list", quotaService.fillBatches());
        return ResponseUtil.ok(data);
    }

    /** Take the goods of one fill batch off sale again. */
    @PostMapping("/fills/revert")
    public Object revert(@RequestBody RevertRequest request) {
        return toResponse(quotaService.revertFill(request == null ? null : request.batchId));
    }

    /** Rebuild the search index from the database (for a change that landed mid-reindex). */
    @PostMapping("/reindex")
    public Object reindex() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("reindex", quotaService.reindexNow());
        return ResponseUtil.ok(data);
    }

    private static Object toResponse(CatalogQuotaService.Result result) {
        if (result.error() != null) {
            return ResponseUtil.fail(result.errno(), result.error());
        }
        return ResponseUtil.ok(result.data());
    }
}
