package org.linlinjava.litemall.goods.infrastructure.configuration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.linlinjava.litemall.goods.domain.deliverability.DeliverabilityPolicy;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * {@code litemall.cj.deliverability.*} — the markets we sell to and the supplier lanes measured by
 * the freight probe. Plain strings so each is one env variable (recreate only, no rebuild).
 */
@Component
@ConfigurationProperties(prefix = "litemall.cj.deliverability")
public class DeliverabilityProperties {

    /** Countries we sell to, comma-separated ISO-2. */
    private String markets = "SE,DE,DK,FR";
    /** CJ product types that ship from the supplier's own warehouse, comma-separated. */
    private String supplierShippedTypes = "SUPPLIER_SHIPPED_PRODUCT";
    /**
     * Measured supplier lanes: {@code ORIGIN=DEST,DEST;ORIGIN=DEST}. A stock country missing here
     * reaches nowhere. Default = the 2026-11-15 probe (German stock → Germany; Spanish stock →
     * DE, DK, FR; US, GB and CA stock → none of our markets).
     */
    private String supplierLanes = "DE=DE;ES=DE,DK,FR";
    /** When the lanes above were measured — shown beside every figure derived from them. */
    private String lanesMeasuredOn = "2026-11-15";

    public DeliverabilityPolicy policy() {
        return new DeliverabilityPolicy(marketList(), new LinkedHashSet<>(csv(supplierShippedTypes)), laneMap());
    }

    public List<String> marketList() {
        return csv(markets);
    }

    public Map<String, Set<String>> laneMap() {
        Map<String, Set<String>> out = new LinkedHashMap<>();
        if (supplierLanes == null) {
            return out;
        }
        for (String entry : supplierLanes.split(";")) {
            int eq = entry.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String origin = entry.substring(0, eq).trim().toUpperCase(Locale.ROOT);
            if (!origin.isEmpty()) {
                out.computeIfAbsent(origin, k -> new LinkedHashSet<>()).addAll(csv(entry.substring(eq + 1)));
            }
        }
        return out;
    }

    private static List<String> csv(String value) {
        List<String> out = new ArrayList<>();
        if (value == null) {
            return out;
        }
        for (String part : value.split(",")) {
            String v = part.trim().toUpperCase(Locale.ROOT);
            if (!v.isEmpty() && !out.contains(v)) {
                out.add(v);
            }
        }
        return out;
    }

    public String getMarkets() {
        return markets;
    }

    public void setMarkets(String markets) {
        this.markets = markets;
    }

    public String getSupplierShippedTypes() {
        return supplierShippedTypes;
    }

    public void setSupplierShippedTypes(String supplierShippedTypes) {
        this.supplierShippedTypes = supplierShippedTypes;
    }

    public String getSupplierLanes() {
        return supplierLanes;
    }

    public void setSupplierLanes(String supplierLanes) {
        this.supplierLanes = supplierLanes;
    }

    public String getLanesMeasuredOn() {
        return lanesMeasuredOn;
    }

    public void setLanesMeasuredOn(String lanesMeasuredOn) {
        this.lanesMeasuredOn = lanesMeasuredOn;
    }
}
