import { createApi, fetchBaseQuery } from '@reduxjs/toolkit/query/react';

import { getAdminToken } from 'app/shared/reducers/admin-auth';
import { fromServerDateTime } from 'app/shared/util/server-datetime';

// Wave 12: RTK Query client for the CJ inventory-insight admin surface,
// served by goods-management under '/srv/private/admin/insight' (the
// gateway's '/srv/**' catch-all — no route change). Coded to the Wave-12
// CONTRACT, not to the goods-management branch: money fields are plain
// decimals in the litemall {errno,errmsg,data} envelope, and every margin
// field is `null` (never 0) while the goods' CJ cost has not been captured
// yet — the views render those as an explicit "—".

export type InsightSortKey = 'add_time' | 'retail_price' | 'margin_pct' | 'stock' | 'sales';

export interface ICategoryInsight {
  categoryId: number;
  name: string;
  onSaleCount: number;
  newArrivals7d: number;
  stockUnits: number;
  lowStockCount: number;
  unavailableCount: number;
  avgMarginPct: number | null;
  potentialProfit: number | null;
}

// Goods summary + insight extras for one row of /insight/goods/list.
export interface IInsightGoodsRow {
  id: number;
  name?: string;
  picUrl?: string;
  retailPrice?: number;
  cost: number | null;
  marginAmount: number | null;
  marginPct: number | null;
  stockTotal?: number;
  cjAvailable?: boolean;
  arrivalDate?: string;
  salesQty?: number;
  dealStatus?: string;
}

export interface InsightGoodsListParams {
  categoryId: number | string;
  sort: InsightSortKey;
  order: 'asc' | 'desc';
  page: number;
  limit: number;
}

export interface InsightGoodsListResponse {
  total: number;
  pages: number;
  limit: number;
  page: number;
  list: IInsightGoodsRow[];
}

export interface IInsightVariant {
  productId: number;
  cjVid?: string;
  specifications?: string[];
  price?: number;
  cost: number | null;
  stock?: number;
  available?: boolean;
}

export interface IInsightSeriesPoint {
  day: string;
  retailPrice?: number;
  cost?: number | null;
  marginPct?: number | null;
  stockTotal?: number;
  available?: boolean | number;
  views?: number;
  salesQty?: number;
}

export interface IInsightTotals {
  views?: number;
  salesQty?: number;
  revenue?: number;
  collects?: number;
  comments?: number;
}

export interface IInsightRecommendation {
  suggestedRetail?: number;
  marginPct?: number | null;
  advertisable?: boolean;
  reasons?: string[];
}

// Existing/proposed deals attached to the goods; the contract leaves the row
// shape open ("deals:[...]"), so keep it defensive.
export interface IInsightDeal {
  id?: number;
  dealPrice?: number;
  suggestedDealPrice?: number;
  startTime?: string;
  stopTime?: string;
  status?: string;
  tier?: string;
  [key: string]: unknown;
}

export interface IInsightGoodsDetail {
  goods: {
    id?: number;
    name?: string;
    picUrl?: string;
    retailPrice?: number;
    cost?: number | null;
    isOnSale?: boolean;
    [key: string]: unknown;
  };
  variants: IInsightVariant[];
  series: IInsightSeriesPoint[];
  totals: IInsightTotals;
  deals: IInsightDeal[];
  recommendation?: IInsightRecommendation;
}

export interface IDealCandidate {
  goodsId: number;
  name?: string;
  picUrl?: string;
  day?: string;
  tier?: string;
  score?: number;
  cost: number | null;
  retailPrice?: number;
  suggestedDealPrice?: number;
  stockTotal?: number;
  rating?: number;
  status?: string;
  reasons?: string[];
  // Wave 14: the daily tick auto-approves top candidates; the contract leaves
  // the exact actor field open, so keep the row open for detection.
  [key: string]: unknown;
}

// Wave 14: a candidate counts as auto-approved only on a POSITIVE signal —
// either an explicit `auto` flag, or an actor-ish field that is present but
// empty/'auto'/'system' ("approved without a manual actor"). Rows without any
// such key render no badge: never claim "auto" on a guess.
export const isAutoApprovedCandidate = (c: IDealCandidate): boolean => {
  if ((c.status || '').toLowerCase() !== 'approved') return false;
  if (c.auto === true) return true;
  for (const key of ['approvedBy', 'actor', 'decidedBy']) {
    if (key in c) {
      const v = c[key];
      if (v == null || v === '') return true;
      return typeof v === 'string' && ['auto', 'system'].includes(v.toLowerCase());
    }
  }
  return false;
};

// ---- Wave 14: inventory governance (retirement, arrivals, margin tuning) ----

export type RetireStatus = 'proposed' | 'approved' | 'dismissed' | 'executed';

export interface IRetireCandidate {
  goodsId: number;
  name?: string;
  picUrl?: string;
  categoryId?: number;
  cost: number | null;
  retailPrice?: number;
  marginPct?: number | null;
  stockTotal?: number;
  unavailableDays?: number;
  views?: number;
  salesQty?: number;
  score?: number;
  reasons?: string[];
  status?: string;
  executeOn?: string;
}

export interface ApproveRetireCommand {
  goodsIds: number[];
  /** 'YYYY-MM-DD'; the backend defaults to the next scheduled day when absent. */
  executeOn?: string;
}

export interface IArrivalsCategory {
  categoryId: number;
  name?: string;
  arrivals?: number;
  avgMarginPct?: number | null;
  avgRetailPrice?: number | null;
  dealScore?: number | null;
}

export interface IArrivalsInsight {
  since?: string;
  runs?: number;
  categories: IArrivalsCategory[];
}

export interface IMarginSimulation {
  currentMargin?: number;
  simulatedMargin?: number;
  goodsCount?: number;
  avgPriceNow?: number | null;
  avgPriceAt?: number | null;
  potentialProfitNow?: number | null;
  potentialProfitAt?: number | null;
}

export interface IMarginOverride {
  categoryId: number;
  margin?: number;
  name?: string;
  updateTime?: string;
  [key: string]: unknown;
}

export interface ApproveDealCommand {
  goodsId: number;
  dealPrice: number;
  startTime: string;
  stopTime: string;
  stock: number;
}

// ---- Wave 19: promo candidates (coupon/groupon suggestions) ----------------

export type PromoKind = 'coupon' | 'groupon';

// The nightly scorer's concrete proposal, PRE-VALIDATED against the Wave-18
// margin guard server-side. Coupon and groupon suggestions share the field
// space (all optional) — the row's `kind` says which half is populated.
export interface IPromoSuggestion {
  // coupon
  scopeType?: 'category' | 'goods';
  categoryId?: number;
  goodsIds?: number[];
  discountType?: number; // 0 flat, 1 percent
  discount?: number;
  discountCap?: number | null;
  minAmount?: number;
  maxDiscount?: number;
  // groupon
  combinationPrice?: number;
  originalPrice?: number;
  requiredMembers?: number;
  limitPerUser?: number;
  windowDays?: number;
}

export interface IPromoCandidate {
  id?: number;
  goodsId: number;
  name?: string;
  picUrl?: string;
  /** Resolved to the L1 ROOT by the backend. */
  categoryId?: number;
  kind?: PromoKind;
  day?: string;
  tier?: string;
  score?: number;
  cost: number | null;
  retailPrice?: number;
  marginPct?: number | null;
  stockTotal?: number;
  rating?: number;
  reviewCount?: number;
  suggestion?: IPromoSuggestion | null;
  reasons?: string[];
  status?: string;
  /** Created coupon/combination id once the row was consumed. */
  refId?: number | null;
}

export interface PromoCandidateListResponse {
  /** The served day ('YYYY-MM-DD') — the latest scored day when none was asked for. */
  day?: string | null;
  list: IPromoCandidate[];
}

export interface PromoDecisionCommand {
  goodsId: number;
  kind: PromoKind;
  day?: string;
  /** consume only: the created coupon/combination id. */
  refId?: number;
}

interface ApiEnvelope<T> {
  errno: number;
  errmsg: string;
  data?: T;
}

// ---- Wave 22: search demand analytics --------------------------------------
// GET /insight/search-stats?days=7|30 over the V57 litemall_search_stat_daily
// rollup (nightly; joins search history + the consent-ramped behavioral log).
// Aggregate-only by design — no per-visitor drill-down in admin.

export interface ISearchQueryStat {
  keyword?: string;
  searches?: number;
  zeroResults?: number;
  clicks?: number;
  /** Server-computed CTR percentage; null when there were no searches. */
  ctrPct?: number | null;
}

export interface ISearchStatsTotals {
  searches?: number;
  zeroResults?: number;
  clicks?: number;
}

export interface ISearchStats {
  topQueries: ISearchQueryStat[];
  zeroResultQueries: ISearchQueryStat[];
  totals: ISearchStatsTotals;
}

// Defensive defaults so the panel can always render tables/cards.
export const toSearchStats = (d?: Partial<ISearchStats> | null): ISearchStats => ({
  topQueries: d?.topQueries ?? [],
  zeroResultQueries: d?.zeroResultQueries ?? [],
  totals: d?.totals ?? {},
});

// ---- served-shape normalisation --------------------------------------------
// The goods-management insight surface (verified against master 68ebcbb38)
// deviates from the raw contract sketch in serialization only: list rows key
// the goods as `goodsId`, and the module's core Jackson setup serializes
// LocalDate/LocalDateTime as numeric arrays ([y,m,d,...]) and the candidate
// `day` as epoch millis. Normalise here so views keep plain string/number
// rendering.

type Raw = Record<string, unknown>;

// day: LocalDate array | epoch millis | ISO string → 'YYYY-MM-DD'
const toDay = (v: unknown): string | undefined => {
  if (typeof v === 'number') return new Date(v).toISOString().slice(0, 10);
  return fromServerDateTime(v)?.slice(0, 10);
};

const toGoodsRow = (r: Raw): IInsightGoodsRow =>
  ({
    ...r,
    id: (r.id ?? r.goodsId) as number,
    arrivalDate: fromServerDateTime(r.arrivalDate),
  }) as IInsightGoodsRow;

const toSeriesPoint = (r: Raw): IInsightSeriesPoint => ({ ...r, day: toDay(r.day) ?? '' }) as IInsightSeriesPoint;

const toDeal = (r: Raw): IInsightDeal =>
  ({
    ...r,
    startTime: fromServerDateTime(r.startTime),
    stopTime: fromServerDateTime(r.stopTime),
  }) as IInsightDeal;

const toCandidate = (r: Raw): IDealCandidate => ({ ...r, day: toDay(r.day) }) as IDealCandidate;

// Row `day` is a DATE column (array/millis serialization hazard); `suggestion`
// and `reasons` arrive already parsed to JSON values by the backend.
const toPromoCandidate = (r: Raw): IPromoCandidate => ({ ...r, day: toDay(r.day) }) as IPromoCandidate;

// executeOn is a DATE column — same array/millis serialization hazard as day.
const toRetireCandidate = (r: Raw): IRetireCandidate => ({ ...r, executeOn: toDay(r.executeOn) }) as IRetireCandidate;

// The contract says only "GET /margin-overrides → list" — accept both a bare
// array and a {list} wrapper.
const toOverrides = (d: unknown): IMarginOverride[] => {
  const rows = Array.isArray(d) ? d : ((d as { list?: unknown[] })?.list ?? []);
  return rows.map(r => ({ ...(r as Raw), updateTime: fromServerDateTime((r as Raw).updateTime) }) as IMarginOverride);
};

const toDetail = (d?: IInsightGoodsDetail): IInsightGoodsDetail | undefined =>
  d && {
    ...d,
    variants: d.variants ?? [],
    series: (d.series ?? []).map(p => toSeriesPoint(p as unknown as Raw)),
    totals: d.totals ?? {},
    deals: (d.deals ?? []).map(x => toDeal(x as unknown as Raw)),
  };

// ---- Deliverability (goods-management /insight/deliverability) --------------
// Which on-sale products CJ can deliver to the countries we sell to, inferred
// from the product type and stock countries enrichment captures. `unknown` is
// its own bucket: a product not yet looked at is never counted either way.
export type DeliverabilityStatus = 'deliverable' | 'restricted' | 'undeliverable' | 'removed' | 'unknown';

export interface IDeliverabilityRow {
  goodsId: number;
  name?: string;
  picUrl?: string;
  retailPrice?: number | null;
  productType?: string | null;
  warehouseCountries: string[];
  packingWeightG?: number | null;
  enrichedTime?: string | null;
  status: DeliverabilityStatus;
  deliverableTo: string[];
  notDeliverableTo: string[];
  reason?: string;
  remedy?: string | null;
}

export interface IDeliverabilityReport {
  markets: string[];
  supplierLanes: Record<string, string[]>;
  lanesMeasuredOn?: string;
  basis?: string;
  totals: {
    onSale: number;
    classified: number;
    /** null when nothing is on sale — never 0 as a stand-in. */
    coveragePct: number | null;
    deliverable: number;
    restricted: number;
    undeliverable: number;
    removed: number;
    unknown: number;
  };
  blockedByOrigin: { origin: string; count: number }[];
  list: IDeliverabilityRow[];
  total: number;
  page: number;
  limit: number;
  pages: number;
}

export interface ProposeUndeliverableCommand {
  statuses?: DeliverabilityStatus[];
  goodsIds?: number[];
  /** The server treats anything but an explicit false as a dry run. */
  dryRun: boolean;
}

export interface IProposeUndeliverableResult {
  dryRun: boolean;
  statuses: string[];
  matched: number;
  proposed: number;
  alreadyDecided: number;
  byStatus: Record<string, number>;
}

const toDeliverabilityRow = (r: Raw): IDeliverabilityRow =>
  ({
    ...r,
    warehouseCountries: Array.isArray(r.warehouseCountries) ? r.warehouseCountries : [],
    deliverableTo: Array.isArray(r.deliverableTo) ? r.deliverableTo : [],
    notDeliverableTo: Array.isArray(r.notDeliverableTo) ? r.notDeliverableTo : [],
  }) as IDeliverabilityRow;

// ---- EU stock (goods-management /insight/eu-stock) ---------------------------
// Which products hold stock in an EU warehouse at their last stock check. The
// storefront card chip was removed 2026-11-29; the flag is read here instead.
// A reading is a measurement with a date, not live stock, and a product
// without one is "not known to have EU stock", never "has none".
export interface IEuStockFlag {
  goodsId: number;
  euUnits: number;
  euCountries: string[];
}

export interface IEuStockRow extends IEuStockFlag {
  name?: string;
  picUrl?: string;
  retailPrice?: number | null;
  checkedAt?: string | null;
}

export interface IEuStockReport {
  totals: { onSale: number; checked: number; euStocked: number };
  list: IEuStockRow[];
  total: number;
  page: number;
  limit: number;
  pages: number;
}

/** Rows without a positive unit count are dropped: the flag is only ever a positive. */
export const toEuStockFlags = <T extends IEuStockFlag = IEuStockFlag>(rows: unknown): T[] => {
  const out: T[] = [];
  for (const row of Array.isArray(rows) ? rows : []) {
    const r = (row ?? {}) as Raw;
    if (typeof r.goodsId !== 'number' || typeof r.euUnits !== 'number' || r.euUnits <= 0) continue;
    const euCountries = Array.isArray(r.euCountries) ? r.euCountries.filter((c): c is string => typeof c === 'string') : [];
    out.push({ ...r, euCountries } as unknown as T);
  }
  return out;
};

/** "EU stock · DE · 230" — the one wording both the goods list and the EU stock page use. */
export const euStockLabel = (flag: IEuStockFlag): string =>
  ['EU stock', flag.euCountries.join(', '), String(flag.euUnits)].filter(part => part.length > 0).join(' · ');

// ---- Seasonal candidacy (goods-management /insight/season-*) ----------------
// Publishing is automatic, so there is no approve: an admin vetoes a product
// for a season (dismiss) or undoes that (restore), and tunes the rules.
// `terms`, `categoryIds` and `weights` travel as RAW JSON strings and the
// server validates nothing — seasonFormat.ts is the only gate.

export interface ISeasonRule {
  seasonKey: string;
  name?: string | null;
  windowStartMd?: string | null;
  windowEndMd?: string | null;
  terms?: string | null;
  categoryIds?: string | null;
  priceMin?: number | null;
  priceMax?: number | null;
  weights?: string | null;
  enabled?: boolean | null;
}

export interface ISeasonCandidate {
  goodsId: number;
  seasonKey: string;
  day?: string;
  tier?: string | null;
  score?: number | null;
  status?: string | null;
  reasons?: unknown;
  name?: string | null;
  picUrl?: string | null;
  retailPrice?: number | null;
  cost?: number | null;
  marginPct?: number | null;
}

export interface SeasonCandidateListResponse {
  seasonKey?: string;
  day?: string;
  list: ISeasonCandidate[];
}

export interface SeasonDecisionCommand {
  goodsId: number;
  season: string;
  day?: string;
}

/** One page in the season status: id + admin-given name. */
export interface ISeasonStatusPage {
  id: number;
  name?: string;
}

/**
 * GET /season-status: which season page the storefront is served, and why.
 * reason = switch_off | calendar | no_season_today | no_page_for_season.
 */
export interface ISeasonStatus {
  today?: string;
  zone?: string;
  autoSwitch?: boolean;
  calendarSeason?: string | null;
  servedPage?: ISeasonStatusPage | null;
  reason?: string;
  pagesBySeason?: Record<string, ISeasonStatusPage[]>;
  pagesWithoutSeason?: ISeasonStatusPage[];
}

export interface SeasonRulePatchCommand {
  key: string;
  patch: Record<string, unknown>;
}

export interface ISeasonRunResult {
  seasonKey: string;
  scanned?: number | null;
  scored?: number | null;
  published?: number | null;
  droppedByCap?: number | null;
  rejections?: Record<string, number> | null;
  discovery?: { discardedRelaxed?: number | null; discardedOffTitle?: number | null; discardedExcluded?: number | null } | null;
  tierCuts?: { hot?: number | null; featured?: number | null } | null;
}

export const insightApi = createApi({
  reducerPath: 'insightApi',
  baseQuery: fetchBaseQuery({
    baseUrl: '/srv/private/admin/insight',
    prepareHeaders: headers => {
      const token = getAdminToken();
      if (token) {
        headers.set('Authorization', `Bearer ${token}`);
      }
      return headers;
    },
  }),
  tagTypes: ['Categories', 'InsightGoods', 'Candidates', 'RetireCandidates', 'MarginOverrides', 'PromoCandidates', 'SearchStats', 'SeasonRules', 'SeasonCandidates', 'Deliverability', 'EuStock'],
  endpoints: builder => ({
    // Sorted potentialProfit desc by the server; L1 roots with on-sale goods only.
    getInsightCategories: builder.query<{ list: ICategoryInsight[] }, void>({
      query: () => ({ url: '/categories' }),
      transformResponse: (r: ApiEnvelope<{ list: ICategoryInsight[] }>) => r?.data ?? { list: [] },
      providesTags: ['Categories'],
    }),
    getInsightGoodsList: builder.query<InsightGoodsListResponse, InsightGoodsListParams>({
      query: ({ categoryId, sort, order, page, limit }) => ({
        url: '/goods/list',
        params: { categoryId, sort, order, page, limit },
      }),
      transformResponse: (r: ApiEnvelope<InsightGoodsListResponse>) => {
        const d = r?.data ?? { total: 0, pages: 0, limit: 0, page: 1, list: [] };
        return { ...d, list: (d.list ?? []).map(row => toGoodsRow(row as unknown as Raw)) };
      },
      providesTags: ['InsightGoods'],
    }),
    getInsightGoodsDetail: builder.query<IInsightGoodsDetail | undefined, number | string>({
      query: id => ({ url: `/goods/${id}` }),
      transformResponse: (r: ApiEnvelope<IInsightGoodsDetail>) => toDetail(r?.data),
      providesTags: (result, err, id) => [{ type: 'InsightGoods', id }],
    }),
    getDealCandidates: builder.query<{ list: IDealCandidate[] }, { day?: string }>({
      query: ({ day }) => ({ url: '/deal-candidates', params: day ? { day } : undefined }),
      transformResponse: (r: ApiEnvelope<{ list: IDealCandidate[] }>) => ({
        list: (r?.data?.list ?? []).map(c => toCandidate(c as unknown as Raw)),
      }),
      providesTags: ['Candidates'],
    }),
    // Creates the flash deal through the CJ-unparked path; the backend
    // refuses a deal price below cost — the dialog pre-validates the same.
    approveDealCandidate: builder.mutation<ApiEnvelope<unknown>, ApproveDealCommand>({
      query: ({ goodsId, ...body }) => ({ url: `/deal-candidates/${goodsId}/approve`, method: 'POST', body }),
      invalidatesTags: (result, err, { goodsId }) => ['Candidates', { type: 'InsightGoods', id: goodsId }],
    }),
    dismissDealCandidate: builder.mutation<ApiEnvelope<unknown>, { goodsId: number }>({
      query: ({ goodsId }) => ({ url: `/deal-candidates/${goodsId}/dismiss`, method: 'POST' }),
      invalidatesTags: (result, err, { goodsId }) => ['Candidates', { type: 'InsightGoods', id: goodsId }],
    }),
    // ---- Wave 19: promo candidates ----------------------------------------
    // `day` defaults server-side to the latest scored day for the kind.
    getPromoCandidates: builder.query<PromoCandidateListResponse, { kind: PromoKind; day?: string; status?: string }>({
      query: ({ kind, day, status }) => ({
        url: '/promo-candidates',
        params: { kind, ...(day ? { day } : {}), ...(status ? { status } : {}) },
      }),
      transformResponse: (r: ApiEnvelope<PromoCandidateListResponse>) => ({
        day: typeof r?.data?.day === 'string' ? r.data.day : toDay(r?.data?.day),
        list: (r?.data?.list ?? []).map(c => toPromoCandidate(c as unknown as Raw)),
      }),
      providesTags: ['PromoCandidates'],
    }),
    // Dismiss/consume CAS from `proposed` (errno 653 on a lost race); consume
    // is fired by the coupon/groupon forms AFTER a successful create and is
    // FAIL-SOFT there — a failed consume never blocks or rolls back the create.
    dismissPromoCandidate: builder.mutation<ApiEnvelope<unknown>, PromoDecisionCommand>({
      query: ({ goodsId, kind, day }) => ({
        url: `/promo-candidates/${goodsId}/dismiss`,
        method: 'POST',
        body: { kind, ...(day ? { day } : {}) },
      }),
      invalidatesTags: ['PromoCandidates'],
    }),
    consumePromoCandidate: builder.mutation<ApiEnvelope<unknown>, PromoDecisionCommand>({
      query: ({ goodsId, kind, day, refId }) => ({
        url: `/promo-candidates/${goodsId}/consume`,
        method: 'POST',
        body: { kind, ...(day ? { day } : {}), ...(refId != null ? { refId } : {}) },
      }),
      invalidatesTags: ['PromoCandidates'],
    }),
    // Manual trigger of the nightly scoring (admin re-run / dev acceptance).
    runPromoCandidates: builder.mutation<ApiEnvelope<unknown>, { day?: string }>({
      query: ({ day }) => ({ url: '/promo-candidates/run', method: 'POST', params: day ? { day } : undefined }),
      invalidatesTags: ['PromoCandidates'],
    }),
    // ---- Wave 14: retirement pipeline -------------------------------------
    getRetireCandidates: builder.query<{ list: IRetireCandidate[] }, { status: RetireStatus }>({
      query: ({ status }) => ({ url: '/retire-candidates', params: { status } }),
      transformResponse: (r: ApiEnvelope<{ list: IRetireCandidate[] }>) => ({
        list: (r?.data?.list ?? []).map(c => toRetireCandidate(c as unknown as Raw)),
      }),
      providesTags: ['RetireCandidates'],
    }),
    // Approve/dismiss CAS from `proposed` (errno 653 on a lost race); the tag
    // invalidation refetches either way, so a stale row disappears on 653 too.
    approveRetireCandidates: builder.mutation<ApiEnvelope<unknown>, ApproveRetireCommand>({
      query: body => ({ url: '/retire-candidates/approve', method: 'POST', body }),
      invalidatesTags: ['RetireCandidates'],
    }),
    dismissRetireCandidate: builder.mutation<ApiEnvelope<unknown>, { goodsId: number }>({
      query: ({ goodsId }) => ({ url: `/retire-candidates/${goodsId}/dismiss`, method: 'POST' }),
      invalidatesTags: ['RetireCandidates'],
    }),
    // ---- Deliverability ---------------------------------------------------
    // Omitted status = every problem status (undeliverable, removed, restricted).
    getDeliverability: builder.query<IDeliverabilityReport | undefined, { status?: DeliverabilityStatus; page: number; limit: number }>({
      query: ({ status, page, limit }) => ({ url: '/deliverability', params: { ...(status ? { status } : {}), page, limit } }),
      transformResponse: (r: ApiEnvelope<IDeliverabilityReport>) =>
        r?.data && {
          ...r.data,
          blockedByOrigin: r.data.blockedByOrigin ?? [],
          list: (r.data.list ?? []).map(x => toDeliverabilityRow(x as unknown as Raw)),
        },
      providesTags: ['Deliverability'],
    }),
    // Files PROPOSALS in the retirement pipeline; nothing goes off sale until
    // they are approved there. A dry run writes nothing and invalidates nothing.
    proposeUndeliverable: builder.mutation<ApiEnvelope<IProposeUndeliverableResult>, ProposeUndeliverableCommand>({
      query: body => ({ url: '/deliverability/propose-retire', method: 'POST', body }),
      invalidatesTags: (_res, _err, arg) => (arg.dryRun ? [] : ['Deliverability', 'RetireCandidates']),
    }),
    // ---- EU stock ------------------------------------------------------------
    // On-sale products with a measured EU-warehouse reading, most units first.
    getEuStock: builder.query<IEuStockReport | undefined, { page: number; limit: number }>({
      query: ({ page, limit }) => ({ url: '/eu-stock', params: { page, limit } }),
      transformResponse: (r: ApiEnvelope<IEuStockReport>) =>
        r?.data?.totals ? { ...r.data, list: toEuStockFlags<IEuStockRow>(r.data.list) } : undefined,
      providesTags: ['EuStock'],
    }),
    // The flag for one page of goods ids (at most 100); goods without a reading are absent.
    getEuStockByGoods: builder.query<IEuStockFlag[], number[]>({
      query: ids => ({ url: '/eu-stock/by-goods', params: { ids: ids.join(',') } }),
      transformResponse: (r: ApiEnvelope<{ list?: unknown }>) => {
        // An errno envelope must read as a failure, never as "no product has EU stock".
        if (!r || r.errno !== 0) throw new Error(r?.errmsg || 'EU stock lookup failed');
        return toEuStockFlags(r.data?.list);
      },
      providesTags: ['EuStock'],
    }),
    // ---- Wave 14: arrivals windows ----------------------------------------
    getArrivals: builder.query<IArrivalsInsight, { runs: 1 | 2 }>({
      query: ({ runs }) => ({ url: '/arrivals', params: { runs } }),
      transformResponse: (r: ApiEnvelope<IArrivalsInsight>) => {
        const d = r?.data ?? { categories: [] };
        return { ...d, since: fromServerDateTime(d.since), categories: d.categories ?? [] };
      },
    }),
    // ---- Wave 14: per-category margin tuning ------------------------------
    // Pure read — no price mutation; costed goods only.
    simulateCategoryMargin: builder.query<IMarginSimulation | undefined, { categoryId: number; margin: number }>({
      query: ({ categoryId, margin }) => ({ url: `/categories/${categoryId}/simulate`, params: { margin } }),
      transformResponse: (r: ApiEnvelope<IMarginSimulation>) => r?.data,
    }),
    getMarginOverrides: builder.query<IMarginOverride[], void>({
      query: () => ({ url: '/margin-overrides' }),
      transformResponse: (r: ApiEnvelope<unknown>) => toOverrides(r?.data),
      providesTags: ['MarginOverrides'],
    }),
    putCategoryMargin: builder.mutation<ApiEnvelope<unknown>, { categoryId: number; margin: number }>({
      query: ({ categoryId, margin }) => ({ url: `/categories/${categoryId}/margin`, method: 'PUT', body: { margin } }),
      invalidatesTags: ['MarginOverrides'],
    }),
    deleteCategoryMargin: builder.mutation<ApiEnvelope<unknown>, { categoryId: number }>({
      query: ({ categoryId }) => ({ url: `/categories/${categoryId}/margin`, method: 'DELETE' }),
      invalidatesTags: ['MarginOverrides'],
    }),
    // ---- Wave 22: search demand analytics ----------------------------------
    getSearchStats: builder.query<ISearchStats, { days: 7 | 30 }>({
      query: ({ days }) => ({ url: '/search-stats', params: { days } }),
      transformResponse: (r: ApiEnvelope<ISearchStats>) => toSearchStats(r?.data),
      providesTags: ['SearchStats'],
    }),
    // Recompute the hot-keyword set from real demand (additive — curated
    // admin keywords are PRESERVED). Returns a summary in the envelope data.
    refreshSearchTrending: builder.mutation<ApiEnvelope<unknown>, void>({
      query: () => ({ url: '/search-stats/trending/refresh', method: 'POST' }),
    }),
    // Manual re-run of the nightly rollup (dev/admin) — refreshes the stats.
    runSearchStatsRollup: builder.mutation<ApiEnvelope<unknown>, void>({
      query: () => ({ url: '/search-stats/rollup/run', method: 'POST' }),
      invalidatesTags: ['SearchStats'],
    }),
    // ---- Seasonal candidacy ------------------------------------------------
    getSeasonRules: builder.query<ISeasonRule[], void>({
      query: () => '/season-rules',
      transformResponse: (r: ApiEnvelope<{ list?: ISeasonRule[] }>) => r?.data?.list ?? [],
      providesTags: ['SeasonRules'],
    }),
    getSeasonStatus: builder.query<ISeasonStatus | null, void>({
      query: () => '/season-status',
      transformResponse: (r: ApiEnvelope<ISeasonStatus>) => (r?.errno === 0 && r.data ? r.data : null),
      // Rule edits move windows, so the status follows the same tag.
      providesTags: ['SeasonRules'],
    }),
    updateSeasonRule: builder.mutation<ApiEnvelope<unknown>, SeasonRulePatchCommand>({
      query: ({ key, patch }) => ({ url: `/season-rules/${encodeURIComponent(key)}`, method: 'PUT', body: patch }),
      invalidatesTags: ['SeasonRules'],
    }),
    getSeasonCandidates: builder.query<SeasonCandidateListResponse, { season: string; day?: string; status?: string }>({
      query: ({ season, day, status }) => ({
        url: '/season-candidates',
        params: { season, ...(day ? { day } : {}), ...(status ? { status } : {}) },
      }),
      transformResponse: (r: ApiEnvelope<SeasonCandidateListResponse>) => ({
        seasonKey: r?.data?.seasonKey,
        day: typeof r?.data?.day === 'string' ? r.data.day : toDay(r?.data?.day),
        list: r?.data?.list ?? [],
      }),
      providesTags: ['SeasonCandidates'],
    }),
    dismissSeasonCandidate: builder.mutation<ApiEnvelope<unknown>, SeasonDecisionCommand>({
      query: ({ goodsId, ...body }) => ({ url: `/season-candidates/${goodsId}/dismiss`, method: 'POST', body }),
      invalidatesTags: ['SeasonCandidates'],
    }),
    restoreSeasonCandidate: builder.mutation<ApiEnvelope<unknown>, SeasonDecisionCommand>({
      query: ({ goodsId, ...body }) => ({ url: `/season-candidates/${goodsId}/restore`, method: 'POST', body }),
      invalidatesTags: ['SeasonCandidates'],
    }),
    // Scores EVERY season now (our own search index only — no CJ calls).
    runSeasonCandidates: builder.mutation<ApiEnvelope<{ seasons?: ISeasonRunResult[] }>, void>({
      query: () => ({ url: '/season-candidates/run', method: 'POST' }),
      invalidatesTags: ['SeasonCandidates'],
    }),
  }),
});

export const {
  useGetInsightCategoriesQuery,
  useGetInsightGoodsListQuery,
  useGetInsightGoodsDetailQuery,
  useGetDealCandidatesQuery,
  useApproveDealCandidateMutation,
  useDismissDealCandidateMutation,
  useGetPromoCandidatesQuery,
  useDismissPromoCandidateMutation,
  useConsumePromoCandidateMutation,
  useRunPromoCandidatesMutation,
  useGetRetireCandidatesQuery,
  useApproveRetireCandidatesMutation,
  useDismissRetireCandidateMutation,
  useGetArrivalsQuery,
  useSimulateCategoryMarginQuery,
  useGetMarginOverridesQuery,
  usePutCategoryMarginMutation,
  useDeleteCategoryMarginMutation,
  useGetSearchStatsQuery,
  useRefreshSearchTrendingMutation,
  useRunSearchStatsRollupMutation,
  useGetSeasonRulesQuery,
  useGetSeasonStatusQuery,
  useUpdateSeasonRuleMutation,
  useGetSeasonCandidatesQuery,
  useDismissSeasonCandidateMutation,
  useRestoreSeasonCandidateMutation,
  useRunSeasonCandidatesMutation,
  useGetDeliverabilityQuery,
  useGetEuStockQuery,
  useGetEuStockByGoodsQuery,
  useProposeUndeliverableMutation,
} = insightApi;
