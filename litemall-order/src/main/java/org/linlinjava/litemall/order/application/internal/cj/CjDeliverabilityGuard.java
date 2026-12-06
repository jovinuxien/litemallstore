package org.linlinjava.litemall.order.application.internal.cj;

import org.linlinjava.litemall.order.domain.model.agregates.LitemallCartAggregate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Submit-time refusal of a CJ basket that no CJ warehouse can deliver to the address.
 *
 * <p>Without it such a basket is accepted and paid, then refused by CJ at placement — a
 * parked order and a refund. The verdict comes from {@link CjFreightQuoteService#plan}, the
 * same cached answer the checkout preview and the freight charge use, so the customer is
 * refused exactly when the preview said "not deliverable".
 *
 * <p>Refuses ONLY on a positive answer from CJ; an outage, an unknown stock location or an
 * unresolvable line lets the order through as before. Switched by
 * {@code litemall.order.cj.refuse-undeliverable} (default false): off, the would-be refusal
 * is logged and the order goes through — read those lines before switching it on.
 */
@Service
public class CjDeliverabilityGuard {

    private static final Logger log = LoggerFactory.getLogger(CjDeliverabilityGuard.class);

    /** Per-line quotes to name the culprits are only worth it for small baskets. */
    static final int MAX_LINES_NAMED = 4;

    private final CjFreightQuoteService quoteService;
    private final boolean refuse;

    public CjDeliverabilityGuard(CjFreightQuoteService quoteService,
                                 @Value("${litemall.order.cj.refuse-undeliverable:false}") boolean refuse) {
        this.quoteService = quoteService;
        this.refuse = refuse;
        log.info("CJ undeliverable baskets at submit: {}",
                refuse ? "REFUSED" : "ALLOWED (logged only — set litemall.order.cj.refuse-undeliverable to refuse)");
    }

    /** The customer-facing refusal, or empty when the order may proceed. Never throws. */
    public Optional<String> refusalFor(Integer userId, String countryCode, List<LitemallCartAggregate> cart) {
        try {
            if (!StringUtils.hasText(countryCode) || cart == null) {
                return Optional.empty();
            }
            List<LitemallCartAggregate> lines = cart.stream()
                    .filter(l -> l != null && l.getProductId() != null)
                    .toList();
            if (lines.isEmpty()) {
                return Optional.empty();
            }
            CjOriginSelector.OriginPlan plan = quoteService.plan(countryCode, quoteItems(lines));
            if (!plan.undeliverable()) {
                return Optional.empty();
            }
            if (!refuse) {
                log.warn("CJ basket undeliverable for user {} to {} (tried {}{}; refusal off; on would refuse)",
                        userId, countryCode, plan.tried(), plan.split() ? ", no shared warehouse" : "");
                return Optional.empty();
            }
            String message = message(countryCode, lines, plan);
            log.warn("Order submit refused for user {}: CJ basket undeliverable to {} (tried {}{})",
                    userId, countryCode, plan.tried(), plan.split() ? ", no shared warehouse" : "");
            return Optional.of(message);
        } catch (RuntimeException e) {
            log.warn("CJ deliverability check failed for user {}; allowing the order: {}", userId, e.getMessage());
            return Optional.empty();
        }
    }

    private String message(String countryCode, List<LitemallCartAggregate> lines, CjOriginSelector.OriginPlan plan) {
        String country = countryName(countryCode);
        if (lines.size() == 1) {
            return "We can't deliver " + label(lines.get(0)) + " to " + country
                    + " yet. Please remove it or choose another delivery address.";
        }
        List<String> culprits = new ArrayList<>();
        if (lines.size() <= MAX_LINES_NAMED) {
            for (LitemallCartAggregate line : lines) {
                if (quoteService.plan(countryCode, quoteItems(List.of(line))).undeliverable()) {
                    culprits.add(label(line));
                }
            }
        }
        if (!culprits.isEmpty()) {
            return "We can't deliver these items to " + country + " yet: " + String.join(", ", culprits)
                    + ". Please remove them or choose another delivery address.";
        }
        if (plan.split() || lines.size() <= MAX_LINES_NAMED) {
            return "These items ship from different warehouses and can't be sent to " + country
                    + " in one order — please order them separately.";
        }
        return "We can't deliver some of these items to " + country
                + " yet. Please try ordering them separately or choose another delivery address.";
    }

    private static List<CjFreightQuoteService.QuoteItem> quoteItems(List<LitemallCartAggregate> lines) {
        return lines.stream()
                .map(l -> new CjFreightQuoteService.QuoteItem(l.getProductId().getId(), l.getNumber()))
                .toList();
    }

    private static String label(LitemallCartAggregate line) {
        return StringUtils.hasText(line.getGoodsName()) ? line.getGoodsName() : "product " + line.getProductId().getId();
    }

    static String countryName(String code) {
        String upper = code.trim().toUpperCase(Locale.ROOT);
        if (!java.util.Set.of(Locale.getISOCountries()).contains(upper)) {
            return upper;
        }
        String name = new Locale("", upper).getDisplayCountry(Locale.ENGLISH);
        return StringUtils.hasText(name) ? name : upper;
    }
}
