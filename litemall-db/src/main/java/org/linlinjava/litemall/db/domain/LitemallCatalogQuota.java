package org.linlinjava.litemall.db.domain;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * One catalogue segment and its share of the on-sale cap (table {@code litemall_catalog_quota},
 * V66). A segment is a set of category nodes of any level — "men's" spans several top-level
 * trees — with optional excluded nodes and title terms. The list columns are JSON arrays kept as
 * text; parsing lives with the caller. Plain POJO, hand-maintained, no {@code Example} support.
 */
public class LitemallCatalogQuota {

    private Integer id;
    private String segKey;
    private String name;
    private BigDecimal sharePct;
    private BigDecimal margin;
    private String categoryIds;
    private String excludeCategoryIds;
    private String excludeTitleTerms;
    private String keepTitleTerms;
    private Integer sortOrder;
    private Boolean enabled;
    private LocalDateTime addTime;
    private LocalDateTime updateTime;

    public Integer getId() {
        return id;
    }

    public void setId(Integer id) {
        this.id = id;
    }

    public String getSegKey() {
        return segKey;
    }

    public void setSegKey(String segKey) {
        this.segKey = segKey;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public BigDecimal getSharePct() {
        return sharePct;
    }

    public void setSharePct(BigDecimal sharePct) {
        this.sharePct = sharePct;
    }

    public BigDecimal getMargin() {
        return margin;
    }

    public void setMargin(BigDecimal margin) {
        this.margin = margin;
    }

    public String getCategoryIds() {
        return categoryIds;
    }

    public void setCategoryIds(String categoryIds) {
        this.categoryIds = categoryIds;
    }

    public String getExcludeCategoryIds() {
        return excludeCategoryIds;
    }

    public void setExcludeCategoryIds(String excludeCategoryIds) {
        this.excludeCategoryIds = excludeCategoryIds;
    }

    public String getExcludeTitleTerms() {
        return excludeTitleTerms;
    }

    public void setExcludeTitleTerms(String excludeTitleTerms) {
        this.excludeTitleTerms = excludeTitleTerms;
    }

    public String getKeepTitleTerms() {
        return keepTitleTerms;
    }

    public void setKeepTitleTerms(String keepTitleTerms) {
        this.keepTitleTerms = keepTitleTerms;
    }

    public Integer getSortOrder() {
        return sortOrder;
    }

    public void setSortOrder(Integer sortOrder) {
        this.sortOrder = sortOrder;
    }

    public Boolean getEnabled() {
        return enabled;
    }

    public void setEnabled(Boolean enabled) {
        this.enabled = enabled;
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
}
