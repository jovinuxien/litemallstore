package org.linlinjava.litemall.goods.application.deliverability;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.linlinjava.litemall.db.dao.LitemallRetireCandidateMapper;
import org.linlinjava.litemall.db.domain.LitemallRetireCandidate;
import org.linlinjava.litemall.db.service.LitemallCjProductService;
import org.linlinjava.litemall.goods.domain.deliverability.Deliverability;
import org.linlinjava.litemall.goods.domain.deliverability.Deliverability.Status;
import org.linlinjava.litemall.goods.domain.deliverability.DeliverabilityPolicy;
import org.linlinjava.litemall.goods.infrastructure.configuration.DeliverabilityProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * "Which products on sale can CJ actually deliver to our customers?" — answered from what the
 * catalogue already holds, before any order exists and with NO CJ call.
 *
 * <p>Reads one row per on-sale CJ good (product type, stock countries, delisting strikes — all
 * captured by the enrichment rotation), classifies each through {@link DeliverabilityPolicy} and
 * serves totals plus a paged list. Coverage grows with the rotation, so every figure ships with
 * its {@code classified} denominator and {@code unknown} is its own bucket: a product we have not
 * looked at is never counted as deliverable and never as undeliverable.
 *
 * <p>The only write is {@link #proposeRetire}: it files PROPOSALS in the existing retirement
 * pipeline. Nothing goes off sale until an administrator approves them there.
 */
@Service
public class DeliverabilityService {

    private static final Logger log = LoggerFactory.getLogger(DeliverabilityService.class);

    /** Opens every reason this service files, so the retirement list shows where a row came from. */
    public static final String REASON_PREFIX = "Cannot be delivered: ";
    private static final long CACHE_MS = 60_000L;
    private static final int MAX_LIMIT = 200;
    /** Statuses that describe a problem; the default list filter and the only proposable ones. */
    private static final List<Status> PROBLEMS = List.of(Status.UNDELIVERABLE, Status.REMOVED, Status.RESTRICTED);
    private static final BigDecimal PROPOSAL_SCORE = new BigDecimal("1000.00");

    private final LitemallCjProductService cjProductStore;
    private final LitemallRetireCandidateMapper retireMapper;
    private final DeliverabilityProperties properties;
    private final ObjectMapper objectMapper;

    private volatile Snapshot cached;

    public DeliverabilityService(LitemallCjProductService cjProductStore,
                                 LitemallRetireCandidateMapper retireMapper,
                                 DeliverabilityProperties properties,
                                 ObjectMapper objectMapper) {
        this.cjProductStore = cjProductStore;
        this.retireMapper = retireMapper;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    /** One classified on-sale good. */
    record Row(int goodsId, String name, String picUrl, BigDecimal retailPrice, String productType,
               List<String> warehouseCountries, Integer packingWeightG, String enrichedTime,
               Deliverability verdict) {
    }

    private record Snapshot(long at, List<Row> rows) {
    }

    /**
     * @param status one of the status keys, or blank for every problem status
     * @throws IllegalArgumentException on an unknown status
     */
    public Map<String, Object> report(String status, Integer page, Integer limit) {
        Set<Status> wanted = parseStatuses(status == null || status.isBlank() ? null : List.of(status), false);
        List<Row> rows = snapshot();

        Map<Status, Integer> counts = new EnumMap<>(Status.class);
        for (Status s : Status.values()) {
            counts.put(s, 0);
        }
        Map<String, int[]> byOrigin = new TreeMap<>();
        List<Row> filtered = new ArrayList<>();
        for (Row row : rows) {
            Status s = row.verdict().status();
            counts.merge(s, 1, Integer::sum);
            if (s == Status.UNDELIVERABLE || s == Status.RESTRICTED) {
                String origin = row.warehouseCountries().isEmpty() ? "none" : String.join("+", row.warehouseCountries());
                byOrigin.computeIfAbsent(origin, k -> new int[1])[0]++;
            }
            if (wanted.contains(s)) {
                filtered.add(row);
            }
        }
        // Worst first, then the dearest: an undeliverable EUR 250 item is the costliest mistake.
        filtered.sort(Comparator.<Row>comparingInt(r -> r.verdict().status().ordinal() == Status.UNDELIVERABLE.ordinal() ? 0
                        : r.verdict().status() == Status.REMOVED ? 1
                        : r.verdict().status() == Status.RESTRICTED ? 2 : 3)
                .thenComparing(r -> r.retailPrice() == null ? BigDecimal.ZERO : r.retailPrice(), Comparator.reverseOrder())
                .thenComparingInt(Row::goodsId));

        int size = limit == null || limit < 1 ? 50 : Math.min(limit, MAX_LIMIT);
        int pageNo = page == null || page < 1 ? 1 : page;
        int from = Math.min((pageNo - 1) * size, filtered.size());
        int to = Math.min(from + size, filtered.size());

        List<Map<String, Object>> list = new ArrayList<>();
        for (Row row : filtered.subList(from, to)) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("goodsId", row.goodsId());
            out.put("name", row.name());
            out.put("picUrl", row.picUrl());
            out.put("retailPrice", row.retailPrice());
            out.put("productType", row.productType());
            out.put("warehouseCountries", row.warehouseCountries());
            out.put("packingWeightG", row.packingWeightG());
            out.put("enrichedTime", row.enrichedTime());
            out.put("status", row.verdict().status().key());
            out.put("deliverableTo", row.verdict().deliverableTo());
            out.put("notDeliverableTo", row.verdict().notDeliverableTo());
            out.put("reason", row.verdict().reason());
            out.put("remedy", row.verdict().remedy());
            list.add(out);
        }

        int onSale = rows.size();
        int unknown = counts.get(Status.UNKNOWN);
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("onSale", onSale);
        totals.put("classified", onSale - unknown);
        // null, not 0: with nothing on sale there is no coverage to state.
        totals.put("coveragePct", onSale == 0 ? null : Math.round((onSale - unknown) * 10000.0 / onSale) / 100.0);
        for (Status s : Status.values()) {
            totals.put(s.key(), counts.get(s));
        }

        List<Map<String, Object>> origins = new ArrayList<>();
        byOrigin.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue()[0], a.getValue()[0]))
                .forEach(e -> {
                    Map<String, Object> o = new LinkedHashMap<>();
                    o.put("origin", e.getKey());
                    o.put("count", e.getValue()[0]);
                    origins.add(o);
                });

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("markets", properties.marketList());
        out.put("supplierLanes", properties.laneMap());
        out.put("lanesMeasuredOn", properties.getLanesMeasuredOn());
        out.put("basis", "Inferred from CJ's product type and stock countries at each product's last"
                + " enrichment, against the supplier lanes measured on " + properties.getLanesMeasuredOn()
                + ". No courier quote is requested per product.");
        out.put("totals", totals);
        out.put("blockedByOrigin", origins);
        out.put("list", list);
        out.put("total", filtered.size());
        out.put("page", pageNo);
        out.put("limit", size);
        out.put("pages", (filtered.size() + size - 1) / size);
        return out;
    }

    /**
     * File retirement PROPOSALS for on-sale goods that cannot be delivered. Nothing goes off sale
     * here: an administrator approves them in the existing retirement list, and the executor flips
     * them (reversible). A goods whose latest candidate row is already approved or dismissed is
     * skipped — an admin's "keep it" must survive a re-run.
     *
     * @param statuses default undeliverable + removed; restricted only when asked for
     * @param goodsIds optional: limit the run to these goods
     * @throws IllegalArgumentException on a status that is not a problem status
     */
    public Map<String, Object> proposeRetire(List<String> statuses, List<Integer> goodsIds, boolean dryRun) {
        Set<Status> wanted = statuses == null || statuses.isEmpty()
                ? Set.of(Status.UNDELIVERABLE, Status.REMOVED) : parseStatuses(statuses, true);
        Set<Integer> only = goodsIds == null || goodsIds.isEmpty() ? null : Set.copyOf(goodsIds);
        LocalDate day = LocalDate.now();

        Map<String, Integer> byStatus = new LinkedHashMap<>();
        int matched = 0;
        int proposed = 0;
        int alreadyDecided = 0;
        for (Row row : loadRows()) { // fresh read: a write must not act on a minute-old picture
            Status s = row.verdict().status();
            if (!wanted.contains(s) || (only != null && !only.contains(row.goodsId()))) {
                continue;
            }
            matched++;
            LitemallRetireCandidate latest = retireMapper.selectLatestByGoods(row.goodsId());
            if (latest != null && (LitemallRetireCandidate.STATUS_APPROVED.equals(latest.getStatus())
                    || LitemallRetireCandidate.STATUS_DISMISSED.equals(latest.getStatus()))) {
                alreadyDecided++;
                continue;
            }
            proposed++;
            byStatus.merge(s.key(), 1, Integer::sum);
            if (dryRun) {
                continue;
            }
            LitemallRetireCandidate candidate = new LitemallRetireCandidate();
            candidate.setGoodsId(row.goodsId());
            candidate.setDay(day);
            candidate.setScore(PROPOSAL_SCORE);
            candidate.setReasons(reasonsJson(row.verdict().reason()));
            candidate.setStatus(LitemallRetireCandidate.STATUS_PROPOSED);
            retireMapper.upsertProposal(candidate);
        }
        if (!dryRun) {
            cached = null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("dryRun", dryRun);
        out.put("statuses", wanted.stream().map(Status::key).sorted().toList());
        out.put("matched", matched);
        out.put("proposed", proposed);
        out.put("alreadyDecided", alreadyDecided);
        out.put("byStatus", byStatus);
        log.info("deliverability proposals ({}): {} on-sale goods matched {}, {} proposed for retirement, "
                + "{} already decided", dryRun ? "dry run" : "applied", matched, out.get("statuses"),
                proposed, alreadyDecided);
        return out;
    }

    private List<Row> snapshot() {
        Snapshot s = cached;
        long now = System.currentTimeMillis();
        if (s == null || now - s.at() > CACHE_MS) {
            s = new Snapshot(now, loadRows());
            cached = s;
        }
        return s.rows();
    }

    private List<Row> loadRows() {
        DeliverabilityPolicy policy = properties.policy();
        List<Row> rows = new ArrayList<>();
        for (Map<String, Object> raw : cjProductStore.onSaleDeliverabilityRows()) {
            Integer goodsId = asInt(raw.get("goodsId"));
            if (goodsId == null) {
                continue;
            }
            String type = str(raw.get("productType"));
            String warehouses = str(raw.get("warehouseCountries"));
            Integer strikes = asInt(raw.get("delistedStrikes"));
            Deliverability verdict = policy.classify(type, warehouses, raw.get("euStockNum") != null,
                    strikes == null ? 0 : strikes);
            rows.add(new Row(goodsId, str(raw.get("name")), str(raw.get("picUrl")),
                    raw.get("retailPrice") instanceof BigDecimal b ? b : null, type,
                    warehouses == null ? List.of() : Arrays.stream(warehouses.split(","))
                            .map(String::trim).filter(v -> !v.isEmpty()).toList(),
                    asInt(raw.get("packingWeightG")),
                    minute(raw.get("enrichedTime")),
                    verdict));
        }
        return rows;
    }

    private Set<Status> parseStatuses(List<String> keys, boolean problemsOnly) {
        if (keys == null) {
            return Set.copyOf(PROBLEMS);
        }
        java.util.EnumSet<Status> out = java.util.EnumSet.noneOf(Status.class);
        for (String key : keys) {
            Status s;
            try {
                s = Status.valueOf(String.valueOf(key).trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("unknown status '" + key + "'");
            }
            if (problemsOnly && !PROBLEMS.contains(s)) {
                throw new IllegalArgumentException("status '" + s.key() + "' cannot be proposed for retirement");
            }
            out.add(s);
        }
        return out;
    }

    private String reasonsJson(String reason) {
        try {
            return objectMapper.writeValueAsString(List.of(REASON_PREFIX + reason));
        } catch (Exception ex) {
            return "[\"" + REASON_PREFIX.trim() + "\"]";
        }
    }

    /**
     * "yyyy-MM-dd HH:mm" whatever the driver hands back (LocalDateTime or Timestamp). A STRING on
     * purpose: this module serialises LocalDateTime as an array.
     */
    private static String minute(Object v) {
        java.time.LocalDateTime t = v instanceof java.time.LocalDateTime l ? l
                : v instanceof java.sql.Timestamp ts ? ts.toLocalDateTime() : null;
        return t == null ? null : t.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static Integer asInt(Object v) {
        return v instanceof Number n ? n.intValue() : null;
    }
}
