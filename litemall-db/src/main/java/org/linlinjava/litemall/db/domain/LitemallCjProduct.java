package org.linlinjava.litemall.db.domain;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * CJ Dropshipping product snapshot row (table {@code litemall_cj_product}).
 *
 * <p>The {@link #pid} is the RAW CJ product id (a UUID), not the {@code cj_<pid>} OCS document id —
 * so it can be used directly to fetch CJ product detail and to reference the product when placing a
 * CJ order. The list/JSON-typed columns ({@code category_names}, {@code category_ids},
 * {@code variants_json}, {@code attributes_json}) are persisted as JSON text and parsed by the
 * goods-management layer; this is a plain POJO with no MyBatis Generator {@code Example} support.
 */
public class LitemallCjProduct {

    private String pid;
    private String source;
    private String title;
    private BigDecimal price;
    // Raw CJ wholesale price in USD (range lower bound) — the cost basis behind price.
    // NULL on rows not yet re-synced since V45; consumers must render margin as null then.
    private BigDecimal sellPrice;
    private BigDecimal discountPrice;
    private String description;
    private String imageUrl;
    private String brand;
    private String categoryNames;
    private String categoryIds;
    private String variantsJson;
    private String attributesJson;
    private String imagesJson;
    private String detailHtml;
    private LocalDateTime enrichedTime;
    private LocalDateTime addTime;
    private LocalDateTime updateTime;
    private Boolean deleted;
    // Ranking signals (V31), captured during detail enrichment and copied onto the promoted
    // litemall_goods row. listedNum + createTime ride the detail response (free); reviewCount +
    // rating come from a paced CJ productComments call folded into the same enrichment loop.
    private Integer listedNum;
    private Integer reviewCount;
    private BigDecimal rating;
    private LocalDateTime cjCreateTime;
    private LocalDateTime reviewsSyncedTime;
    // Supplier attribution (V60), captured during detail enrichment. supplier_name is the RAW
    // CJ legal-entity name — never rendered publicly until an admin curates the brand row.
    private String supplierId;
    private String supplierName;

    // Wave 26 Phase 1b (V61): EU warehouse capture, taken from the per-country inventory breakdown
    // enrichment already fetches and used to discard. ⚠ NULL means NEVER PROBED, which is NOT the
    // same as 0 ("probed, no EU stock") — every report over these must show its probed denominator,
    // or an unprobed catalogue reads as a catalogue with no EU stock.
    private Integer euStockNum;
    /** Distinct warehouse country codes seen at the last probe, comma-separated (e.g. "CN,DE"). */
    private String warehouseCountries;

    /**
     * Wave 26 (V62): consecutive times CJ explicitly reported NO DETAIL for this pid — CJ's own
     * answer about this product, not an inference from a sampled sweep. Reset to 0 by any
     * successful detail fetch; delisting acts at >= 2 so a transient upstream miss cannot delete
     * a live product.
     */
    private Integer delistedStrikes;

    /**
     * V65: CJ's productType at the last enrichment. A {@code SUPPLIER_SHIPPED_PRODUCT} leaves from
     * the supplier's own warehouse on that warehouse's domestic lanes only, so together with
     * {@link #warehouseCountries} it decides where the product can be delivered. NULL = not
     * captured yet — never read it as "ordinary".
     */
    private String productType;
    /** V65: CJ packing weight in grams (upper bound of a range). NULL = not captured, NOT zero. */
    private Integer packingWeightG;

    public String getPid() {
        return pid;
    }

    public void setPid(String pid) {
        this.pid = pid;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public BigDecimal getPrice() {
        return price;
    }

    public void setPrice(BigDecimal price) {
        this.price = price;
    }

    public BigDecimal getSellPrice() {
        return sellPrice;
    }

    public void setSellPrice(BigDecimal sellPrice) {
        this.sellPrice = sellPrice;
    }

    public BigDecimal getDiscountPrice() {
        return discountPrice;
    }

    public void setDiscountPrice(BigDecimal discountPrice) {
        this.discountPrice = discountPrice;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getImageUrl() {
        return imageUrl;
    }

    public void setImageUrl(String imageUrl) {
        this.imageUrl = imageUrl;
    }

    public String getBrand() {
        return brand;
    }

    public void setBrand(String brand) {
        this.brand = brand;
    }

    public String getCategoryNames() {
        return categoryNames;
    }

    public void setCategoryNames(String categoryNames) {
        this.categoryNames = categoryNames;
    }

    public String getCategoryIds() {
        return categoryIds;
    }

    public void setCategoryIds(String categoryIds) {
        this.categoryIds = categoryIds;
    }

    public String getVariantsJson() {
        return variantsJson;
    }

    public void setVariantsJson(String variantsJson) {
        this.variantsJson = variantsJson;
    }

    public String getAttributesJson() {
        return attributesJson;
    }

    public void setAttributesJson(String attributesJson) {
        this.attributesJson = attributesJson;
    }

    public String getImagesJson() {
        return imagesJson;
    }

    public void setImagesJson(String imagesJson) {
        this.imagesJson = imagesJson;
    }

    public String getDetailHtml() {
        return detailHtml;
    }

    public void setDetailHtml(String detailHtml) {
        this.detailHtml = detailHtml;
    }

    public LocalDateTime getEnrichedTime() {
        return enrichedTime;
    }

    public void setEnrichedTime(LocalDateTime enrichedTime) {
        this.enrichedTime = enrichedTime;
    }

    public LocalDateTime getAddTime() {
        return addTime;
    }

    public void setAddTime(LocalDateTime addTime) {
        this.addTime = addTime;
    }

    public LocalDateTime getUpdateTime() {
        return updateTime;
    }

    public void setUpdateTime(LocalDateTime updateTime) {
        this.updateTime = updateTime;
    }

    public Boolean getDeleted() {
        return deleted;
    }

    public void setDeleted(Boolean deleted) {
        this.deleted = deleted;
    }

    public Integer getListedNum() {
        return listedNum;
    }

    public void setListedNum(Integer listedNum) {
        this.listedNum = listedNum;
    }

    public Integer getReviewCount() {
        return reviewCount;
    }

    public void setReviewCount(Integer reviewCount) {
        this.reviewCount = reviewCount;
    }

    public BigDecimal getRating() {
        return rating;
    }

    public void setRating(BigDecimal rating) {
        this.rating = rating;
    }

    public LocalDateTime getCjCreateTime() {
        return cjCreateTime;
    }

    public void setCjCreateTime(LocalDateTime cjCreateTime) {
        this.cjCreateTime = cjCreateTime;
    }

    public LocalDateTime getReviewsSyncedTime() {
        return reviewsSyncedTime;
    }

    public void setReviewsSyncedTime(LocalDateTime reviewsSyncedTime) {
        this.reviewsSyncedTime = reviewsSyncedTime;
    }

    public String getSupplierId() {
        return supplierId;
    }

    public void setSupplierId(String supplierId) {
        this.supplierId = supplierId;
    }

    public String getSupplierName() {
        return supplierName;
    }

    public void setSupplierName(String supplierName) {
        this.supplierName = supplierName;
    }

    public Integer getEuStockNum() {
        return euStockNum;
    }

    public void setEuStockNum(Integer euStockNum) {
        this.euStockNum = euStockNum;
    }

    public String getWarehouseCountries() {
        return warehouseCountries;
    }

    public void setWarehouseCountries(String warehouseCountries) {
        this.warehouseCountries = warehouseCountries;
    }

    public Integer getDelistedStrikes() {
        return delistedStrikes;
    }

    public void setDelistedStrikes(Integer delistedStrikes) {
        this.delistedStrikes = delistedStrikes;
    }

    public String getProductType() {
        return productType;
    }

    public void setProductType(String productType) {
        this.productType = productType;
    }

    public Integer getPackingWeightG() {
        return packingWeightG;
    }

    public void setPackingWeightG(Integer packingWeightG) {
        this.packingWeightG = packingWeightG;
    }
}
