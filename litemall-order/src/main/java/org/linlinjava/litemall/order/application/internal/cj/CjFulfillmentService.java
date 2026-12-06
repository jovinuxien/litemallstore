package org.linlinjava.litemall.order.application.internal.cj;

import org.linlinjava.litemall.order.application.util.exception.cj.LitemallCjOrderException;
import org.linlinjava.litemall.order.domain.model.agregates.LitemallAddressAggregate;
import org.linlinjava.litemall.order.domain.model.agregates.LitemallOrderAggregate;
import org.linlinjava.litemall.order.domain.model.agregates.LitemallOrderGoodsAggregate;
import org.linlinjava.litemall.order.domain.model.repositories.LitemallAddressRepository;
import org.linlinjava.litemall.order.domain.model.repositories.LitemallOrderRepository;
import org.linlinjava.litemall.order.domain.model.repositories.LitemallOrderStatusHistoryRepository;
import org.linlinjava.litemall.order.domain.model.valueobjects.enums.LitemallOrderStatus;
import org.linlinjava.litemall.order.domain.model.valueobjects.order.LitemallOrderStatusChange;
import org.linlinjava.litemall.order.infrastructure.services.acl.facades.CjDropshipOrderFacade;
import org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjOrderPlacement;
import org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjOrderResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Pay-first CJ fulfillment: once a {@code source='cj'} order is PAID, replay it to CJ
 * {@code createOrder} through the {@link CjDropshipOrderFacade} ACL and record the CJ
 * identifiers on the order row. Since Wave 8 this runs OUTSIDE the payment transaction —
 * {@link CjPlacementService} calls it after the pay commit (fast path) and from the durable
 * placement sweep (retry path). Payment settles regardless of CJ: a retryable failure keeps
 * the order in the placement queue, a terminal CJ rejection parks it for ops
 * ({@code PLACEMENT_REJECTED}) with the money untouched. {@code order_sn} is the merchant
 * orderNumber CJ dedupes on, and the sweep's reconcile-by-orderNumber pre-check adopts any
 * CJ order that was accepted but never recorded locally.
 *
 * <p>The structured shipping address (province/city/zip as separate CJ fields) is
 * re-resolved from the address book via the {@code address_id} captured at submit — the
 * flattened {@code litemall_order.address} string cannot be split back apart. The address
 * book carries no country, so the destination country is the {@code countryCode} the
 * customer picked at checkout (persisted on the order), falling back to
 * {@code spring.cjdropship.api.ship-to-country-code} for callers that never sent one.
 */
@Service
public class CjFulfillmentService {

    private static final Logger log = LoggerFactory.getLogger(CjFulfillmentService.class);

    /** CJ statuses in which {@code deleteOrder} is still worth attempting (money not yet moved). */
    private static final Set<String> CJ_DELETABLE_STATUSES = Set.of("CREATED", "IN_CART", "UNPAID");

    private final CjDropshipOrderFacade cjOrderFacade;
    private final CjOrderLineResolver lineResolver;
    private final LitemallAddressRepository addressRepository;
    private final LitemallOrderRepository orderRepository;
    private final LitemallOrderStatusHistoryRepository statusHistoryRepository;
    private final org.linlinjava.litemall.db.dao.LitemallUserMapper userMapper;
    private final CjOpsNotifier opsNotifier;
    /** Deployment-market fallback destination country when the order carries none. */
    private final String defaultShipToCountryCode;
    /**
     * Chooses the ship-from warehouse country at placement (multi-origin). Field-injected and
     * optional: absent or switched off ⇒ the facade's default origin, as before.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private CjOriginSelector originSelector;

    void setOriginSelector(CjOriginSelector originSelector) {
        this.originSelector = originSelector;
    }

    public CjFulfillmentService(CjDropshipOrderFacade cjOrderFacade,
                                CjOrderLineResolver lineResolver,
                                LitemallAddressRepository addressRepository,
                                LitemallOrderRepository orderRepository,
                                LitemallOrderStatusHistoryRepository statusHistoryRepository,
                                org.linlinjava.litemall.db.dao.LitemallUserMapper userMapper,
                                CjOpsNotifier opsNotifier,
                                @Value("${spring.cjdropship.api.ship-to-country-code:}") String defaultShipToCountryCode) {
        this.cjOrderFacade = cjOrderFacade;
        this.lineResolver = lineResolver;
        this.addressRepository = addressRepository;
        this.orderRepository = orderRepository;
        this.statusHistoryRepository = statusHistoryRepository;
        this.userMapper = userMapper;
        this.opsNotifier = opsNotifier;
        this.defaultShipToCountryCode = defaultShipToCountryCode;
    }

    /**
     * Place the paid order at CJ and persist {@code cj_order_id}/{@code cj_order_num}.
     * Throws {@link LitemallCjOrderException} on any terminal gap (no lines, unresolvable
     * address, missing destination country, CJ business rejection) and its retryable
     * subtypes for transient failures — {@link CjPlacementService} classifies and either
     * retries or parks the order. Money is never affected by this call (Wave 8).
     */
    public CjOrderResult placeForPaidOrder(LitemallOrderAggregate order,
                                           List<LitemallOrderGoodsAggregate> orderGoods) {
        if (orderGoods == null || orderGoods.isEmpty()) {
            throw new LitemallCjOrderException(
                    "CJ order " + order.getOrderSn() + " has no order-goods lines to place");
        }
        LitemallAddressAggregate address = resolveAddress(order);
        String countryCode = StringUtils.hasText(order.getCountryCode())
                ? order.getCountryCode() : defaultShipToCountryCode;
        if (!StringUtils.hasText(countryCode)) {
            throw new LitemallCjOrderException(
                    "no destination country for CJ order " + order.getOrderSn()
                            + ": send countryCode at submit or set spring.cjdropship.api.ship-to-country-code");
        }

        List<CjOrderPlacement.Line> lines = orderGoods.stream()
                .map(g -> CjOrderPlacement.Line.builder()
                        .vid(lineResolver.resolveVid(g.getProductId().getId()))
                        .quantity(g.getNumber())
                        // Store-side price facts for CJ's customs/IOSS declaration: the
                        // unit price the line was SOLD at (group-buy lines already carry
                        // the combination price) and our line id for reconciliation.
                        .unitPrice(g.getPrice() == null ? null : g.getPrice().getAmount())
                        .lineId(g.getOrderGoodsId())
                        .build())
                .collect(Collectors.toList());

        String origin = chooseOrigin(order, countryCode, lines);

        CjOrderPlacement placement = CjOrderPlacement.builder()
                .orderNumber(order.getOrderSn()) // CJ-side idempotency key
                .originCountryCode(origin)
                .customerName(order.getConsignee())
                .phone(order.getMobile())
                .email(customerEmailOf(order))
                .countryCode(countryCode)
                // CJ createOrder validates shippingCountry (the NAME) as non-empty on top
                // of the code (error 1600300); we persist only the ISO code, so derive it.
                .country(countryNameFor(countryCode))
                .province(address.getProvince())
                .city(address.getCity())
                .address(joinNonBlank(address.getCounty(), address.getAddressDetail()))
                .zip(address.getPostalCode())
                .remark("")
                // Delivery-option chooser (V52): the checkout pick rides along; the facade
                // honors it only while CJ still offers that line for this shipment.
                .preferredLogisticName(order.getCjLogisticName())
                // Store order amount CJ declares to customs/IOSS (dashboard "Store Order
                // Amount"); null ⇒ omitted and CJ falls back to its own cost amount.
                .declaredAmount(declaredAmountOf(order))
                .lines(lines)
                .build();

        CjOrderResult result = cjOrderFacade.placeOrder(placement);
        // createOrderV2 (payType=3) leaves the CJ order a CREATED draft; the post-commit
        // hook / status-sync poller drive confirm + payBalance from this initial status.
        String initialCjStatus = StringUtils.hasText(result.getCjOrderStatus())
                ? result.getCjOrderStatus() : "CREATED";
        orderRepository.recordCjPlacement(order.getOrderId(), result.getCjOrderId(), result.getCjOrderNum(),
                result.getLogisticName(), initialCjStatus);
        log.info("CJ fulfillment placed for order {} (sn {}): cjOrderId={}, cjOrderNum={}, logistic={}",
                order.getOrderId().getId(), order.getOrderSn(),
                result.getCjOrderId(), result.getCjOrderNum(), result.getLogisticName());
        if (origin != null) {
            try {
                recordCjHop(order, "Placed at CJ from warehouse country " + origin
                        + (StringUtils.hasText(result.getLogisticName()) ? " via " + result.getLogisticName() : ""));
            } catch (RuntimeException e) {
                log.warn("could not record the CJ origin hop for order {}: {}", order.getOrderSn(), e.getMessage());
            }
        }
        return result;
    }

    /**
     * Multi-origin: the warehouse country this order ships from, chosen from LIVE stock at
     * placement time (an approval can come days after checkout) and preferring an origin that
     * still offers the customer's courier. Null ⇒ the facade's default origin: switch off,
     * selector absent, or no deliverable origin found — in that last case CJ stays the
     * arbiter and its refusal parks the order with CJ's own reason, as before.
     */
    private String chooseOrigin(LitemallOrderAggregate order, String countryCode, List<CjOrderPlacement.Line> lines) {
        if (originSelector == null || !originSelector.isMultiOriginEnabled()) {
            return null;
        }
        try {
            CjOriginSelector.OriginPlan plan = originSelector.plan(countryCode, lines, order.getCjLogisticName());
            if (plan.deliverable()) {
                log.info("CJ origin for order {} to {}: {} (tried {})",
                        order.getOrderSn(), countryCode, plan.origin(), plan.tried());
                return plan.origin();
            }
            log.warn("CJ origin for order {} to {}: {} after trying {} — placing from the default origin, CJ decides",
                    order.getOrderSn(), countryCode, plan.verdict(), plan.tried());
        } catch (RuntimeException e) {
            log.warn("CJ origin selection failed for order {}; placing from the default origin: {}",
                    order.getOrderSn(), e.getMessage());
        }
        return null;
    }

    /**
     * Best-effort CJ-side cleanup when a local order stops before CJ fulfilment (cancel,
     * refund approved): delete the CJ order while CJ still allows it (CREATED / IN_CART;
     * UNPAID is attempted too per the Wave-3 contract — CJ refuses it harmlessly). No-op
     * for non-CJ orders and orders never placed at CJ (cancel-before-pay: pay-first means
     * there is nothing at CJ yet). Never throws — a refusal or outage is logged and the
     * order flagged for manual attention in the CJ dashboard.
     *
     * <p>Decision D5 (2026-09-20): when the CJ order CANNOT be stopped here — CJ already
     * paid it from the balance, or CJ refused the delete — no CJ dispute is opened
     * automatically (a dispute is a product-problem claim, not "we refunded our customer").
     * Instead ops get ONE mail: the store has just returned the customer's money while CJ
     * is still fulfilling goods it paid for, and the only other record is a timeline hop
     * the approving admin never sees. The outbox row is inserted in the caller's
     * transaction, so a rolled-back refund/cancel takes its alert with it.
     */
    public void cancelAtCjIfDeletable(LitemallOrderAggregate order, String context) {
        if (order == null || !order.isCjFulfilled() || !StringUtils.hasText(order.getCjOrderId())) {
            return;
        }
        String cjStatus = order.getCjOrderStatus();
        if (cjStatus != null && !CJ_DELETABLE_STATUSES.contains(cjStatus)) {
            log.info("CJ order {} (local {}) not deletable at CJ (status {}); skipping delete on {}",
                    order.getCjOrderId(), order.getOrderId().getId(), cjStatus, context);
            // Honest timeline (Wave 8): a cancel/refund of a placed order must never imply
            // the CJ-side shipment stopped when it didn't.
            recordCjHop(order, "CJ order " + order.getCjOrderId() + " was NOT cancelled at CJ ("
                    + context + "): CJ status " + cjStatus
                    + " no longer allows deletion — CJ-side fulfilment continues; use the dispute "
                    + "flow or the CJ dashboard");
            notifyOpsCjOrderStillLive(order, context, "CJ status " + cjStatus
                    + " no longer allows deletion (CJ has already been paid from the balance)");
            return;
        }
        if (cjOrderFacade.deleteOrder(order.getCjOrderId())) {
            orderRepository.updateCjOrderStatus(order.getOrderId(), "CANCELLED");
            recordCjHop(order,
                    "CJ order " + order.getCjOrderId() + " deleted at CJ (" + context + ")");
            log.info("CJ order {} (local {}) deleted at CJ on {}",
                    order.getCjOrderId(), order.getOrderId().getId(), context);
        } else {
            log.warn("CJ order {} (local {}) could NOT be deleted at CJ on {} — check the CJ dashboard",
                    order.getCjOrderId(), order.getOrderId().getId(), context);
            recordCjHop(order, "CJ order " + order.getCjOrderId() + " could NOT be deleted at CJ ("
                    + context + ") — CJ-side state unchanged; check the CJ dashboard");
            notifyOpsCjOrderStillLive(order, context,
                    "CJ refused the delete (or was unreachable) — CJ status " + cjStatus);
        }
    }

    /** The double-loss alert: money went back (or the order stopped) locally, CJ still has a live order. */
    private void notifyOpsCjOrderStillLive(LitemallOrderAggregate order, String context, String why) {
        opsNotifier.notify("CJ order " + order.getCjOrderId() + " still live after " + context
                        + " — order " + order.getOrderSn(),
                "Local order " + order.getOrderId().getId() + " (sn " + order.getOrderSn() + ", "
                        + money(order) + ") was stopped locally (" + context + "), but its CJ order "
                        + order.getCjOrderId() + " could NOT be cancelled at CJ: " + why + "."
                        + "\nLocal order status: " + order.getOrderStatus()
                        + "\n\nNothing more happens automatically. While CJ still allows it, cancel the CJ "
                        + "order in the CJ dashboard so the balance is not spent on goods nobody is waiting for; "
                        + "once CJ has shipped, the goods go to the customer and the store has paid twice "
                        + "(refund + CJ). No CJ dispute is opened for this (decision D5).");
    }

    /** Ops-mail amount. Single-currency store (Wave 24: EUR storewide). */
    private static String money(LitemallOrderAggregate order) {
        return order.getActualPrice() == null || order.getActualPrice().getAmount() == null
                ? "amount unknown" : "\u20ac" + order.getActualPrice().getAmount().toPlainString();
    }

    /** Same-status {@code cj_sync} timeline hop; the local order status never moves here. */
    private void recordCjHop(LitemallOrderAggregate order, String message) {
        LitemallOrderStatus local = order.getOrderStatus();
        statusHistoryRepository.record(new LitemallOrderStatusChange(
                order.getOrderId(), local, local, CjLifecycleService.CHANGE_TYPE_CJ_SYNC,
                message, "system", LocalDateTime.now()));
    }

    /**
     * The store order amount to declare to CJ, in store currency (plan D1): the goods value
     * the customer ACTUALLY paid = {@code actualPrice − freightPrice − taxPrice}. Coupon,
     * group-buy and integral discounts are already inside {@code actualPrice}
     * ({@code LitemallOrderServiceImpl}: actual = goods + freight − coupon + tax − integral),
     * so nothing is subtracted twice; freight and tax are excluded because the €150 IOSS
     * ceiling is on the intrinsic value of the goods. Any missing component ⇒ {@code null}
     * (the field is omitted — CJ declares its own amount); a non-positive result is a
     * data problem, logged and ALSO {@code null} — never clamped to 0, which would be a
     * false declaration. Package-private for the unit test.
     */
    static BigDecimal declaredAmountOf(LitemallOrderAggregate order) {
        if (order.getActualPrice() == null || order.getFreightPrice() == null || order.getTaxPrice() == null) {
            return null;
        }
        BigDecimal goodsValue = order.getActualPrice().getAmount()
                .subtract(order.getFreightPrice().getAmount())
                .subtract(order.getTaxPrice().getAmount())
                .setScale(2, RoundingMode.HALF_UP);
        if (goodsValue.signum() <= 0) {
            log.warn("CJ order {}: actual {} − freight {} − tax {} = {} is not a positive goods value;"
                            + " sending no store amount (CJ declares its own)",
                    order.getOrderSn(), order.getActualPrice(), order.getFreightPrice(),
                    order.getTaxPrice(), goodsValue);
            return null;
        }
        return goodsValue;
    }

    private LitemallAddressAggregate resolveAddress(LitemallOrderAggregate order) {
        LitemallAddressAggregate address = order.getAddressId() != null
                ? addressRepository.findAddress(order.getUserId(), order.getAddressId())
                : addressRepository.findDefaultAddress(order.getUserId());
        if (address == null) {
            throw new LitemallCjOrderException(
                    "shipping address for CJ order " + order.getOrderSn()
                            + " is no longer resolvable (deleted between submit and pay?)");
        }
        return address;
    }

    /**
     * The ordering customer's email from {@code litemall_user}, or null (the facade then
     * substitutes the configured store fallback — createOrderV2 rejects a missing email, 3001).
     * Best-effort: a lookup failure must never block fulfillment of an already-paid order.
     */
    private String customerEmailOf(LitemallOrderAggregate order) {
        try {
            org.linlinjava.litemall.db.domain.LitemallUser user =
                    userMapper.selectByPrimaryKey(order.getUserId().getId());
            return user != null ? user.getEmail() : null;
        } catch (RuntimeException ex) {
            log.warn("CJ placement {}: customer email lookup failed ({}) — the store fallback address will be sent",
                    order.getOrderSn(), ex.toString());
            return null;
        }
    }

    /** English display name for an ISO country code ("SE" -> "Sweden"); falls back to the code. */
    private static String countryNameFor(String isoCode) {
        try {
            String name = new java.util.Locale.Builder().setRegion(isoCode.trim()).build()
                    .getDisplayCountry(java.util.Locale.ENGLISH);
            return name == null || name.isBlank() ? isoCode : name;
        } catch (RuntimeException e) {
            return isoCode;
        }
    }

    private static String joinNonBlank(String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (StringUtils.hasText(part)) {
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append(part.trim());
            }
        }
        return sb.toString();
    }
}
