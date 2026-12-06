package org.linlinjava.litemall.order.infrastructure.services.acl.facades;

import org.linlinjava.litemall.order.application.util.exception.cj.LitemallCjDisabledException;
import org.linlinjava.litemall.order.application.util.exception.cj.LitemallCjOrderException;
import org.linlinjava.litemall.order.application.util.exception.cj.LitemallCjRetryableException;
import org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjBalance;
import org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjLogisticsOption;
import org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjLogisticsQuote;
import org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjOrderPlacement;
import org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjOrderResult;
import org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjOrderSnapshot;
import org.linlinjava.litemall.order.infrastructure.services.cj.CjTokenService;
import org.linlinjava.litemall.order.infrastructure.services.feignclients.cj.CjOrderFeignClient;
import org.linlinjava.litemall.order.infrastructure.services.feignclients.cj.dto.CjBalanceResponse;
import org.linlinjava.litemall.order.infrastructure.services.feignclients.cj.dto.CjCreateOrderRequest;
import org.linlinjava.litemall.order.infrastructure.services.feignclients.cj.dto.CjCreateOrderResponse;
import org.linlinjava.litemall.order.infrastructure.services.feignclients.cj.dto.CjFreightCalculateRequest;
import org.linlinjava.litemall.order.infrastructure.services.feignclients.cj.dto.CjFreightCalculateResponse;
import org.linlinjava.litemall.order.infrastructure.services.feignclients.cj.dto.CjOrderDetailResponse;
import org.linlinjava.litemall.order.infrastructure.services.feignclients.cj.dto.CjOrderIdRequest;
import org.linlinjava.litemall.order.infrastructure.services.feignclients.cj.dto.CjOrderProduct;
import org.linlinjava.litemall.order.infrastructure.services.feignclients.cj.dto.CjSimpleResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * {@link CjDropshipOrderFacade} implementation: authenticates via {@link CjTokenService}, maps a
 * {@link CjOrderPlacement} to the CJ {@code createOrderV2} request (payType=3 create-only draft,
 * sandbox flag config-driven), calls {@link CjOrderFeignClient}, and classifies every placement
 * failure for the retained-placement machinery (Wave 8):
 * <ul>
 *   <li>CJ disabled (no credentials) → {@link LitemallCjDisabledException}, rethrown untouched;</li>
 *   <li>transport / auth / circuit-open / CJ rate-limit → {@link LitemallCjRetryableException}
 *       (the placement sweep retries indefinitely — the paid order is never stranded);</li>
 *   <li>a CJ business rejection ({@code result=false}) → the base
 *       {@link LitemallCjOrderException}, which the placement path treats as TERMINAL.</li>
 * </ul>
 * Lifecycle operations (confirm / payBalance / detail / delete / balance) are best-effort per
 * the facade contract. Mirrors {@code LitemallGoodsFacadeImpl.call(...)}.
 */
@Component
public class CjDropshipOrderFacadeImpl implements CjDropshipOrderFacade {

    private static final Logger log = LoggerFactory.getLogger(CjDropshipOrderFacadeImpl.class);

    /** createOrderV2 payType: create-only draft — never move CJ money inside the pay transaction. */
    private static final int PAY_TYPE_CREATE_ONLY = 3;

    private final CjOrderFeignClient cjOrderFeignClient;
    private final CjTokenService cjTokenService;
    /** CJ ship-from warehouse country. CJ createOrder rejects a missing one (code 1600300). */
    private final String fromCountryCode;
    /** CJ logistics line. CJ createOrder also requires this (code 1600300 "logisticName must be not empty"). */
    private final String logisticName;
    /** When true, createOrderV2 carries isSandbox=1 so CJ simulates payment (no real charges). */
    private final boolean sandbox;
    /**
     * IOSS declaration for EU destinations (createOrderV2 rejects EU orders without one,
     * error 100104/7001). 0 (default) = OMIT the field. Found live 2026-11-10: omitting it
     * does NOT inherit the account's dashboard IOSS Option — CJ still answers 7001 for an
     * EU order. An EU deployment must send an explicit value: 3 = CJ's IOSS service
     * (prod), 2 = own IOSS (requires ioss-number). See the ADR.
     */
    private final int iossType;
    /** Merchant IOSS number, sent when non-blank (required with {@code ioss-type: 2}). */
    private final String iossNumber;
    /** Store contact used when the ordering customer has no email on file (CJ error 3001). */
    private final String customerEmailFallback;
    /** Store-amount → declared-amount policy (shopAmount / unitPrice; kill switch + currency). */
    private final CjDeclaredAmountConverter declaredAmounts;

    public CjDropshipOrderFacadeImpl(CjOrderFeignClient cjOrderFeignClient, CjTokenService cjTokenService,
                                     CjDeclaredAmountConverter declaredAmounts,
                                     @org.springframework.beans.factory.annotation.Value("${spring.cjdropship.api.from-country-code:CN}") String fromCountryCode,
                                     @org.springframework.beans.factory.annotation.Value("${spring.cjdropship.api.logistic-name:CJPacket Ordinary}") String logisticName,
                                     @org.springframework.beans.factory.annotation.Value("${spring.cjdropship.api.sandbox:false}") boolean sandbox,
                                     @org.springframework.beans.factory.annotation.Value("${spring.cjdropship.api.ioss-type:0}") int iossType,
                                     @org.springframework.beans.factory.annotation.Value("${spring.cjdropship.api.ioss-number:}") String iossNumber,
                                     @org.springframework.beans.factory.annotation.Value("${spring.cjdropship.api.customer-email-fallback:orders@litemall.dev}") String customerEmailFallback) {
        this.cjOrderFeignClient = cjOrderFeignClient;
        this.cjTokenService = cjTokenService;
        this.declaredAmounts = declaredAmounts;
        this.fromCountryCode = fromCountryCode;
        this.logisticName = logisticName;
        this.sandbox = sandbox;
        this.iossType = iossType;
        this.iossNumber = iossNumber;
        this.customerEmailFallback = customerEmailFallback;
    }

    @Override
    public CjOrderResult placeOrder(CjOrderPlacement placement) {
        if (placement == null || placement.getLines() == null || placement.getLines().isEmpty()) {
            throw new LitemallCjOrderException("no CJ lines to place");
        }

        CjCreateOrderResponse response;
        String placedLogistic = logisticName;
        try {
            String token = cjTokenService.getValidToken();
            List<CjOrderProduct> products = toProducts(placement);
            // createOrder only accepts a logisticName that freightCalculate offers for this
            // product/destination combination (else code 1605001) — resolve it live, falling
            // back to the configured default only when the freight call itself fails. The
            // customer's checkout pick (V52) leads the selection while CJ still offers it.
            // Ship-from country: the one the origin selector chose for this order (multi-origin),
            // else the configured default — the pre-existing behaviour.
            String origin = originOf(placement);
            List<CjLogisticsOption> options =
                    fetchLogisticsOptions(token, origin, placement.getCountryCode(), products).options();
            CjLogisticsOption option = chooseLogistics(options, placement.getPreferredLogisticName());
            String logistic = option != null ? option.getLogisticName() : logisticName;
            CjCreateOrderRequest request = toRequest(placement, products, logistic, origin);
            if (!fromCountryCode.equalsIgnoreCase(origin)) {
                log.info("CJ placement {}: shipping from {} (default origin {}), courier '{}'",
                        placement.getOrderNumber(), origin, fromCountryCode, logistic);
            }
            logDeclaredAmount(placement, request);
            response = cjOrderFeignClient.createOrderV2(token, request);
            placedLogistic = logistic;
        } catch (LitemallCjDisabledException e) {
            // No credentials — no call was made; the placement sweep retains the order.
            throw e;
        } catch (RuntimeException e) {
            // Transport/auth errors AND HTTP-level failures (the FeignErrorDecoder turns an error
            // body into an exception, erasing the HTTP status — so everything surfacing here is
            // classified RETRYABLE, the safe direction). Unwrap to the root cause so the real CJ
            // message (e.g. "fromCountryCode must not be empty") reaches the caller instead of a
            // generic label.
            Throwable root = e;
            while (root.getCause() != null && root.getCause() != root) {
                root = root.getCause();
            }
            String detail = root.getMessage() != null ? root.getMessage() : "transport/auth failure";
            log.error("CJ create-order failed for orderNumber={}: {}", placement.getOrderNumber(), detail, e);
            throw new LitemallCjRetryableException(detail, e);
        }

        // Decide acceptance from CJ's own result/code flag — NOT from data being present.
        // CJ returns result=true,message="Success" on acceptance but is inconsistent about the
        // shape of data (object vs a bare orderId string vs empty); gating success on data!=null
        // wrongly rejected genuinely-placed orders ("rejected ... : Success").
        boolean accepted = response != null && (response.isResult() || response.getCode() == 200);
        if (!accepted) {
            String message = response == null ? "null response" : response.getMessage();
            log.error("CJ create-order rejected for orderNumber={}: {}", placement.getOrderNumber(), message);
            if (message != null && isRateLimitMessage(message)) {
                throw new LitemallCjRetryableException(message);
            }
            // A CJ business rejection (bad vid, bad address, IOSS…) — retrying cannot fix it.
            throw new LitemallCjOrderException(message);
        }

        CjCreateOrderResponse.Data data = response.getData();
        if (data == null) {
            // CJ accepted the order (result=true) but returned data in a shape we could not bind.
            // The order likely EXISTS at CJ — but recording a placement without a cj_order_id
            // produces a stuck order no lifecycle/cancel/tracking guard can touch. Classify
            // retryable instead: the placement sweep reconciles by our merchant orderNumber
            // (getOrderDetail accepts it) and adopts the CJ-side order without re-creating it.
            log.warn("CJ create-order accepted orderNumber={} but returned no parseable data object; "
                    + "deferring to reconcile-by-orderNumber next sweep", placement.getOrderNumber());
            throw new LitemallCjRetryableException("CJ accepted orderNumber=" + placement.getOrderNumber()
                    + " but returned no parseable data; will reconcile by orderNumber");
        }
        return new CjOrderResult(data.getOrderId(), data.getOrderNum(), data.getOrderStatus(), placedLogistic);
    }

    /** CJ rate-limit / quota answers are transient — the sweep retries them. */
    private static boolean isRateLimitMessage(String message) {
        String m = message.toLowerCase(java.util.Locale.ROOT);
        return m.contains("too many request") || m.contains("frequent") || m.contains("quota")
                || m.contains("rate limit") || m.contains("try again later");
    }

    private List<CjOrderProduct> toProducts(CjOrderPlacement p) {
        return p.getLines().stream()
                .map(l -> new CjOrderProduct(l.getVid(), l.getQuantity(),
                        declaredAmounts.toCjAmount(l.getUnitPrice()),
                        // the reconciliation id rides the same kill switch: off = pre-change wire shape
                        declaredAmounts.isEnabled() && l.getLineId() != null ? String.valueOf(l.getLineId()) : null))
                .collect(Collectors.toList());
    }

    /**
     * ONE audit line per placement stating what we declared to CJ — the figure to compare
     * against the CJ dashboard's store order amount and {@code iossTaxes} on the first
     * real order. Silent when the kill switch is off or the order carries no amount.
     */
    private void logDeclaredAmount(CjOrderPlacement p, CjCreateOrderRequest request) {
        if (request.getShopAmount() == null) {
            if (p.getDeclaredAmount() != null) {
                log.info("CJ placement {}: store amount NOT declared (declare-store-amount=false); CJ declares its own",
                        p.getOrderNumber());
            }
            return;
        }
        long priced = request.getProducts().stream().filter(x -> x.getUnitPrice() != null).count();
        log.info("CJ placement {}: declared shopAmount {} {} (store {} {}, fx-usd-eur {}, mode {}, {}/{} lines priced)",
                p.getOrderNumber(), request.getShopAmount(), declaredAmounts.declaredCurrencyLabel(),
                p.getDeclaredAmount(), declaredAmounts.storeCurrencyLabel(), declaredAmounts.getFxUsdEur(),
                declaredAmounts.getMode(), priced, request.getProducts().size());
    }

    @Override
    public List<CjLogisticsOption> quoteLogisticsOptions(String endCountryCode, List<CjOrderPlacement.Line> lines) {
        return quoteLogisticsFrom(fromCountryCode, endCountryCode, lines).options();
    }

    @Override
    public CjLogisticsQuote quoteLogisticsFrom(String startCountryCode, String endCountryCode,
                                               List<CjOrderPlacement.Line> lines) {
        if (endCountryCode == null || endCountryCode.isBlank() || lines == null || lines.isEmpty()) {
            return CjLogisticsQuote.unknown();
        }
        String origin = org.springframework.util.StringUtils.hasText(startCountryCode)
                ? startCountryCode.trim().toUpperCase(java.util.Locale.ROOT) : fromCountryCode;
        try {
            String token = cjTokenService.getValidToken();
            List<CjOrderProduct> products = lines.stream()
                    .map(l -> new CjOrderProduct(l.getVid(), l.getQuantity()))
                    .collect(Collectors.toList());
            return fetchLogisticsOptions(token, origin, endCountryCode, products);
        } catch (RuntimeException e) {
            log.warn("CJ logistics quote failed for {}->{}: {}", origin, endCountryCode, e.getMessage());
            return CjLogisticsQuote.unknown();
        }
    }

    @Override
    public String defaultOriginCountryCode() {
        return fromCountryCode;
    }

    private String originOf(CjOrderPlacement placement) {
        return org.springframework.util.StringUtils.hasText(placement.getOriginCountryCode())
                ? placement.getOriginCountryCode().trim().toUpperCase(java.util.Locale.ROOT) : fromCountryCode;
    }

    /**
     * Selection rule shared by checkout preview and placement: the customer's pick when CJ
     * still offers it, else the configured default line, else the cheapest offered line.
     */
    @Override
    public CjLogisticsOption chooseLogistics(List<CjLogisticsOption> options, String preferredName) {
        if (options == null || options.isEmpty()) {
            return null;
        }
        if (preferredName != null && !preferredName.isBlank()) {
            for (CjLogisticsOption option : options) {
                if (preferredName.trim().equalsIgnoreCase(option.getLogisticName())) {
                    return option;
                }
            }
            log.info("customer-preferred CJ logistics '{}' not offered for this shipment; falling back", preferredName);
        }
        for (CjLogisticsOption option : options) {
            if (logisticName.equalsIgnoreCase(option.getLogisticName())) {
                return option;
            }
        }
        return options.stream()
                .filter(o -> o.getLogisticName() != null && !o.getLogisticName().isBlank())
                .min(java.util.Comparator.comparing(
                        o -> o.getLogisticPrice() == null
                                ? new java.math.BigDecimal(Long.MAX_VALUE) : o.getLogisticPrice()))
                .orElse(null);
    }

    /**
     * All logistics lines CJ freightCalculate offers for this shipment (names present,
     * CJ's order kept). Any freight-call failure (outage, breaker open) yields an empty
     * list — placement falls back to the configured default name and lets createOrder
     * be the arbiter.
     */
    private CjLogisticsQuote fetchLogisticsOptions(String token, String origin, String endCountryCode,
                                                   List<CjOrderProduct> products) {
        try {
            CjFreightCalculateResponse freight = cjOrderFeignClient.freightCalculate(token,
                    CjFreightCalculateRequest.builder()
                            .startCountryCode(origin)
                            .endCountryCode(endCountryCode)
                            .products(products)
                            .build());
            // "Answered" = CJ's own success flag. An accepted call with no rows is the fact
            // "no courier on this lane"; a refused or failed call says nothing about the lane.
            boolean answered = freight != null && (freight.isResult() || freight.getCode() == 200);
            List<CjFreightCalculateResponse.Option> options =
                    answered && freight.getData() != null ? freight.getData() : List.of();
            if (options.isEmpty()) {
                log.warn("CJ freightCalculate offered no logistics for {}->{} ({}); using configured default '{}'",
                        origin, endCountryCode,
                        freight == null ? "null response" : freight.getMessage(), logisticName);
            }
            return new CjLogisticsQuote(answered, options.stream()
                    .filter(o -> o.getLogisticName() != null && !o.getLogisticName().isBlank())
                    .map(CjDropshipOrderFacadeImpl::toOption)
                    .collect(Collectors.toList()));
        } catch (RuntimeException e) {
            log.warn("CJ freightCalculate failed for {}->{}; using configured default '{}': {}",
                    origin, endCountryCode, logisticName, e.getMessage());
        } finally {
            // CJ's API is rate-limited (~1 QPS account-wide); pace the follow-up call
            // (createOrder, or the next quote) so the freight call doesn't earn it a 429.
            try {
                Thread.sleep(1100);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        }
        return CjLogisticsQuote.unknown();
    }

    private static CjLogisticsOption toOption(CjFreightCalculateResponse.Option o) {
        return new CjLogisticsOption(o.getLogisticName(), o.getLogisticPrice(), o.getLogisticAging());
    }

    /**
     * The address sent to CJ: the customer's own, or the store fallback when the account
     * has none (createOrderV2 rejects a missing email, 3001). The fallback is logged —
     * CJ's notices for that order then reach the store, not the customer.
     */
    private String customerEmailFor(CjOrderPlacement p) {
        if (org.springframework.util.StringUtils.hasText(p.getEmail())) {
            return p.getEmail().trim();
        }
        log.warn("CJ placement {}: no customer email — sending the store fallback address {}",
                p.getOrderNumber(), customerEmailFallback);
        return customerEmailFallback;
    }

    private CjCreateOrderRequest toRequest(CjOrderPlacement p, List<CjOrderProduct> products, String logistic,
                                           String origin) {
        return CjCreateOrderRequest.builder()
                .orderNumber(p.getOrderNumber())
                .fromCountryCode(origin)
                .logisticName(logistic)
                .shippingCustomerName(p.getCustomerName())
                .shippingPhone(p.getPhone())
                .shippingCountryCode(p.getCountryCode())
                .shippingCountry(p.getCountry())
                .shippingProvince(p.getProvince())
                .shippingCity(p.getCity())
                .shippingAddress(p.getAddress())
                .shippingZip(p.getZip())
                .remark(p.getRemark())
                .payType(PAY_TYPE_CREATE_ONLY)
                .isSandbox(sandbox ? 1 : null)
                .iossType(iossType > 0 ? iossType : null)
                .iossNumber(org.springframework.util.StringUtils.hasText(iossNumber) ? iossNumber.trim() : null)
                .email(customerEmailFor(p))
                // Store order amount for CJ's customs/IOSS declaration (null ⇒ omitted).
                .shopAmount(declaredAmounts.toCjAmount(p.getDeclaredAmount()))
                .products(products)
                .build();
    }

    @Override
    public boolean confirmOrder(String cjOrderId) {
        return confirmOrderOutcome(cjOrderId).ok();
    }

    @Override
    public org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjCallOutcome confirmOrderOutcome(String cjOrderId) {
        return simpleCall("confirmOrder", cjOrderId,
                token -> cjOrderFeignClient.confirmOrder(token, new CjOrderIdRequest(cjOrderId)));
    }

    @Override
    public boolean payBalance(String cjOrderId) {
        return payBalanceOutcome(cjOrderId).ok();
    }

    @Override
    public org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjCallOutcome payBalanceOutcome(String cjOrderId) {
        return simpleCall("payBalance", cjOrderId,
                token -> cjOrderFeignClient.payBalance(token, new CjOrderIdRequest(cjOrderId)));
    }

    @Override
    public boolean deleteOrder(String cjOrderId) {
        return simpleCall("deleteOrder", cjOrderId,
                token -> cjOrderFeignClient.deleteOrder(token, cjOrderId)).ok();
    }

    @Override
    public Optional<CjOrderSnapshot> fetchOrderDetail(String cjOrderId) {
        if (cjOrderId == null || cjOrderId.isBlank()) {
            return Optional.empty();
        }
        try {
            String token = cjTokenService.getValidToken();
            CjOrderDetailResponse response = cjOrderFeignClient.getOrderDetail(token, cjOrderId);
            boolean accepted = response != null && (response.isResult() || response.getCode() == 200);
            if (!accepted || response.getData() == null) {
                log.warn("CJ getOrderDetail gave no usable answer for {}: {}", cjOrderId,
                        response == null ? "null response" : response.getMessage());
                return Optional.empty();
            }
            CjOrderDetailResponse.Data d = response.getData();
            return Optional.of(new CjOrderSnapshot(d.getOrderId(), d.getOrderStatus(), d.getSubStatus(),
                    d.getTrackNumber(), d.getTrackingProvider(), d.getLogisticName()));
        } catch (RuntimeException e) {
            log.warn("CJ getOrderDetail failed for {}: {}", cjOrderId, e.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public Optional<CjBalance> getBalance() {
        try {
            String token = cjTokenService.getValidToken();
            CjBalanceResponse response = cjOrderFeignClient.getBalance(token);
            boolean accepted = response != null && (response.isResult() || response.getCode() == 200);
            if (!accepted || response.getData() == null) {
                log.warn("CJ getBalance gave no usable answer: {}",
                        response == null ? "null response" : response.getMessage());
                return Optional.empty();
            }
            CjBalanceResponse.Data d = response.getData();
            return Optional.of(new CjBalance(d.getAmount(), d.getNoWithdrawalAmount(), d.getFreezeAmount()));
        } catch (RuntimeException e) {
            log.warn("CJ getBalance failed: {}", e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * Shared shape of the best-effort lifecycle mutations (confirm / payBalance / delete):
     * acceptance decided from {@code result}/{@code code} exactly like placement; any failure
     * logs and returns {@code false} so the caller (post-commit hook or poller) retries later.
     */
    private org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjCallOutcome simpleCall(
            String operation, String cjOrderId,
            java.util.function.Function<String, CjSimpleResponse> call) {
        if (cjOrderId == null || cjOrderId.isBlank()) {
            return org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjCallOutcome.rejected("no CJ order id");
        }
        try {
            String token = cjTokenService.getValidToken();
            CjSimpleResponse response = call.apply(token);
            boolean accepted = response != null && (response.isResult() || response.getCode() == 200);
            if (!accepted) {
                String reason = response == null ? "null response"
                        : (response.getCode() + ": " + response.getMessage());
                log.warn("CJ {} rejected for {}: {}", operation, cjOrderId, reason);
                return org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjCallOutcome.rejected(reason);
            }
            return org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjCallOutcome.accepted();
        } catch (RuntimeException e) {
            log.warn("CJ {} failed for {}: {}", operation, cjOrderId, e.getMessage());
            return org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjCallOutcome.rejected(e.getMessage());
        }
    }
}
