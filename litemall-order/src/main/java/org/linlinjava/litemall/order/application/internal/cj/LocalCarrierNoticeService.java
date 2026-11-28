package org.linlinjava.litemall.order.application.internal.cj;

import org.linlinjava.litemall.order.domain.events.LitemallDomainEventPublisher;
import org.linlinjava.litemall.order.domain.events.order.LitemallOrderLocalCarrierAssignedEvent;
import org.linlinjava.litemall.order.domain.model.agregates.LitemallOrderAggregate;
import org.linlinjava.litemall.order.domain.model.repositories.LitemallOrderStatusHistoryRepository;
import org.linlinjava.litemall.order.domain.model.valueobjects.enums.LitemallOrderStatus;
import org.linlinjava.litemall.order.domain.model.valueobjects.order.LitemallOrderStatusChange;
import org.linlinjava.litemall.order.infrastructure.services.acl.facades.cj.CjTrackingSnapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Tells the customer ONCE which local carrier delivers a CJ parcel (2026-11-22). CJ does
 * not know the last-mile carrier when the order ships, so the shipped mail cannot name it;
 * it appears in CJ tracking later. Until now only the order page showed it, and only to a
 * customer who went looking.
 *
 * <p>State lives on the order timeline, no schema: the {@link #CHANGE_TYPE} hop is the
 * "already told" marker. The hop and the event commit together, so the AFTER_COMMIT mail
 * listener fires exactly when the marker exists.
 *
 * <p>CJ can name the carrier BEFORE it has the carrier's own tracking number. The mail is
 * sent once, so sending it then would leave the customer without the number for good. In
 * that case a {@link #SEEN_CHANGE_TYPE} hop records the first sighting and the mail waits:
 * it goes out as soon as the number appears, or without it once
 * {@code litemall.order.cj.local-carrier-number-wait-hours} have passed since the sighting
 * (0 = never wait, the pre-2026-11-28 behaviour).
 */
@Service
public class LocalCarrierNoticeService {

    private static final Logger log = LoggerFactory.getLogger(LocalCarrierNoticeService.class);

    public static final String CHANGE_TYPE = "local_carrier";
    /** Carrier named, its tracking number not yet: first sighting, no mail sent. */
    public static final String SEEN_CHANGE_TYPE = "local_carrier_seen";

    private final LitemallOrderStatusHistoryRepository statusHistoryRepository;
    private final LitemallDomainEventPublisher domainEventPublisher;
    private final long numberWaitHours;

    public LocalCarrierNoticeService(LitemallOrderStatusHistoryRepository statusHistoryRepository,
                                     LitemallDomainEventPublisher domainEventPublisher,
                                     @Value("${litemall.order.cj.local-carrier-number-wait-hours:48}")
                                     long numberWaitHours) {
        this.statusHistoryRepository = statusHistoryRepository;
        this.domainEventPublisher = domainEventPublisher;
        this.numberWaitHours = Math.max(0, numberWaitHours);
    }

    /** Cheap local read, asked BEFORE spending a CJ call on the order. */
    @Transactional(readOnly = true)
    public boolean alreadyTold(LitemallOrderAggregate order) {
        return statusHistoryRepository.findByOrderId(order.getOrderId()).stream()
                .anyMatch(hop -> CHANGE_TYPE.equals(hop.getChangeType()));
    }

    /**
     * Records the hop and raises the event when the snapshot names a local carrier and the
     * order was not told before. Returns whether a notice was raised.
     */
    @Transactional
    public boolean tellIfAssigned(LitemallOrderAggregate order, CjTrackingSnapshot tracking) {
        if (tracking == null || !StringUtils.hasText(tracking.getLastMileCarrier())) {
            return false;
        }
        List<LitemallOrderStatusChange> hops = statusHistoryRepository.findByOrderId(order.getOrderId());
        if (hops.stream().anyMatch(hop -> CHANGE_TYPE.equals(hop.getChangeType()))) {
            return false;
        }
        String carrier = tracking.getLastMileCarrier().trim();
        String localNumber = trim(tracking.getLastTrackNumber());
        LitemallOrderStatus status = order.getOrderStatus();
        if (localNumber.isEmpty() && numberWaitHours > 0) {
            LocalDateTime now = LocalDateTime.now();
            LocalDateTime seen = hops.stream()
                    .filter(hop -> SEEN_CHANGE_TYPE.equals(hop.getChangeType()))
                    .map(LitemallOrderStatusChange::getChangeTime)
                    .filter(java.util.Objects::nonNull)
                    .min(LocalDateTime::compareTo).orElse(null);
            if (seen == null) {
                statusHistoryRepository.record(new LitemallOrderStatusChange(order.getOrderId(), status, status,
                        SEEN_CHANGE_TYPE, "Local carrier assigned: " + carrier + " — local tracking number to follow",
                        "system", now));
                log.info("Order {} (sn {}): local carrier {} named without a tracking number — "
                                + "holding the customer mail up to {} h",
                        order.getOrderId().getId(), order.getOrderSn(), carrier, numberWaitHours);
                return false;
            }
            if (now.isBefore(seen.plusHours(numberWaitHours))) {
                return false;
            }
            log.warn("Order {} (sn {}): no local tracking number from {} after {} h — "
                            + "sending the local-carrier mail without it",
                    order.getOrderId().getId(), order.getOrderSn(), carrier, numberWaitHours);
        }
        String message = "Local carrier assigned: " + carrier
                + (localNumber.isEmpty() ? "" : " — local tracking number " + localNumber);
        statusHistoryRepository.record(new LitemallOrderStatusChange(
                order.getOrderId(), status, status, CHANGE_TYPE, message, "system", LocalDateTime.now()));
        domainEventPublisher.publish(new LitemallOrderLocalCarrierAssignedEvent(order.getOrderId(), carrier,
                localNumber, trim(tracking.getLastMileCarrierPhone()), trim(tracking.getLastMileCarrierEmail())));
        log.info("Order {} (sn {}): local carrier {} assigned — customer notified",
                order.getOrderId().getId(), order.getOrderSn(), carrier);
        return true;
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }
}
