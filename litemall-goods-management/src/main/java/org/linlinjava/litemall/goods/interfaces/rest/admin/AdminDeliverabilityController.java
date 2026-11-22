package org.linlinjava.litemall.goods.interfaces.rest.admin;

import java.util.List;
import org.linlinjava.litemall.core.util.ResponseUtil;
import org.linlinjava.litemall.goods.application.deliverability.DeliverabilityService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin read of which on-sale products CJ can deliver to the countries we sell to, and the
 * hand-off into the retirement pipeline. Same {@code /srv/private/admin/insight} routing and
 * role gate as the rest of the insight surface.
 */
@RestController
@RequestMapping("/srv/private/admin/insight/deliverability")
public class AdminDeliverabilityController {

    private final DeliverabilityService deliverabilityService;

    public AdminDeliverabilityController(DeliverabilityService deliverabilityService) {
        this.deliverabilityService = deliverabilityService;
    }

    /**
     * Totals over the whole on-sale catalogue plus one page of products.
     * {@code status} = deliverable | restricted | undeliverable | removed | unknown; omitted =
     * every problem status (undeliverable, removed, restricted).
     */
    @GetMapping
    public Object report(@RequestParam(required = false) String status,
                         @RequestParam(required = false) Integer page,
                         @RequestParam(required = false) Integer limit) {
        try {
            return ResponseUtil.ok(deliverabilityService.report(status, page, limit));
        } catch (IllegalArgumentException ex) {
            return ResponseUtil.fail(402, ex.getMessage());
        }
    }

    /**
     * File retirement proposals for goods that cannot be delivered. {@code dryRun} defaults to
     * TRUE: counts only, nothing written. Proposals take effect only after approval in the
     * retirement list.
     */
    @PostMapping("/propose-retire")
    public Object proposeRetire(@RequestBody(required = false) ProposeRequest request) {
        ProposeRequest r = request == null ? new ProposeRequest() : request;
        try {
            return ResponseUtil.ok(deliverabilityService.proposeRetire(
                    r.statuses, r.goodsIds, !Boolean.FALSE.equals(r.dryRun)));
        } catch (IllegalArgumentException ex) {
            return ResponseUtil.fail(402, ex.getMessage());
        }
    }

    public static class ProposeRequest {
        public List<String> statuses;
        public List<Integer> goodsIds;
        public Boolean dryRun;
    }
}
