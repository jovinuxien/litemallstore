import {
  DeliverabilityStatus,
  IProposeUndeliverableResult,
  useGetDeliverabilityQuery,
  useProposeUndeliverableMutation,
} from 'app/shared/reducers/private/services/insightApi';
import { ElTag, errnoMessage, Pagination, Spinner, Tag } from 'app/views/adminViews/adminModule/_shared/crudUi';
import { fmtDateTime, fmtInt, fmtMoney } from 'app/views/adminViews/adminModule/Insight/insightFormat';
import * as React from 'react';
import { Link } from 'react-router-dom';

// Deliverability (/srv/private/admin/insight/deliverability): which products ON
// SALE CJ can deliver to the countries we sell to, known before any order. The
// server infers it from the product type and stock countries the enrichment
// rotation captures — no courier quote per product — so every figure sits
// beside how much of the catalogue has been looked at, and "not yet known" is
// a bucket of its own. This page takes nothing off sale: "Propose for
// retirement" files proposals an administrator then approves under Retirement.

type TabKey = 'problems' | DeliverabilityStatus;

const TABS: { value: TabKey; label: string }[] = [
  { value: 'problems', label: 'All problems' },
  { value: 'undeliverable', label: 'Cannot be delivered' },
  { value: 'restricted', label: 'Some countries only' },
  { value: 'removed', label: 'Removed at CJ' },
  { value: 'deliverable', label: 'Deliverable' },
  { value: 'unknown', label: 'Not yet known' },
];

const STATUS_TAG: Record<DeliverabilityStatus, { tag: ElTag; label: string }> = {
  deliverable: { tag: 'success', label: 'Deliverable' },
  restricted: { tag: 'warning', label: 'Some countries' },
  undeliverable: { tag: 'danger', label: 'Cannot be delivered' },
  removed: { tag: 'danger', label: 'Removed at CJ' },
  unknown: { tag: 'info', label: 'Not yet known' },
};

const LIMIT = 50;

const fmtWeight = (g?: number | null): string => (g == null ? '—' : g >= 1000 ? `${(g / 1000).toFixed(1)} kg` : `${g} g`);

const countries = (list: string[]) => (list.length ? list.join(', ') : '—');

const Tile: React.FC<{ label: string; value: string; note?: string; tone?: string }> = ({ label, value, note, tone }) => (
  <div className='border rounded p-2 me-2 mb-2' style={{ minWidth: 132 }}>
    <div className='text-muted small'>{label}</div>
    <div className={`fs-5 fw-semibold${tone ? ` ${tone}` : ''}`}>{value}</div>
    {note && <div className='text-muted small'>{note}</div>}
  </div>
);

const DeliverabilityPanel: React.FC = () => {
  const [tab, setTab] = React.useState<TabKey>('problems');
  const [page, setPage] = React.useState(1);
  const { data, isLoading, isFetching, isError, error } = useGetDeliverabilityQuery({
    status: tab === 'problems' ? undefined : tab,
    page,
    limit: LIMIT,
  });
  const [propose, { isLoading: proposing }] = useProposeUndeliverableMutation();

  const [preview, setPreview] = React.useState<IProposeUndeliverableResult | null>(null);
  const [filed, setFiled] = React.useState<IProposeUndeliverableResult | null>(null);
  const [actionError, setActionError] = React.useState<string | null>(null);

  const errStatus = (error as { status?: number | string })?.status;
  const totals = data?.totals;
  const list = data?.list ?? [];

  const switchTab = (next: TabKey) => {
    setTab(next);
    setPage(1);
  };

  const run = async (dryRun: boolean) => {
    setActionError(null);
    const res = await propose({ dryRun });
    if ('error' in res && res.error) {
      const httpStatus = (res.error as { status?: number | string })?.status;
      setActionError(`Request failed${httpStatus ? ` (${httpStatus})` : ''}.`);
      return;
    }
    const msg = errnoMessage(res.data);
    if (msg) {
      setActionError(msg);
      return;
    }
    const result = res.data?.data;
    if (!result) {
      setActionError('The server returned no result.');
      return;
    }
    if (dryRun) {
      setPreview(result);
      setFiled(null);
    } else {
      setPreview(null);
      setFiled(result);
    }
  };

  const lanes = Object.entries(data?.supplierLanes ?? {})
    .map(([origin, dests]) => `${origin} → ${dests.join(', ')}`)
    .join('; ');

  return (
    <div className='app-container'>
      <div className='filter-container'>
        <h4 className='mb-0 filter-item'>Deliverability</h4>
        <button className='btn btn-outline-danger filter-item' disabled={proposing || !totals} onClick={() => run(true)}>
          Propose for retirement…
        </button>
        {(isFetching || proposing) && <Spinner />}
      </div>
      <p className='text-muted small'>
        Products on sale that CJ cannot deliver to the countries we sell to{data?.markets?.length ? ` (${data.markets.join(', ')})` : ''}, known before anyone
        orders them. {data?.basis}
        {lanes && ` Supplier lanes in use: ${lanes}.`}
      </p>

      {isError && <div className='alert alert-danger'>Failed to load the deliverability report{errStatus ? ` (${errStatus})` : ''}.</div>}
      {!isError && !isLoading && !data && <div className='alert alert-warning'>The server returned no report.</div>}
      {actionError && <div className='alert alert-danger'>{actionError}</div>}

      {preview && (
        <div className='alert alert-warning'>
          <strong>
            {preview.proposed} product{preview.proposed === 1 ? '' : 's'}
          </strong>{' '}
          would be proposed for retirement (
          {Object.entries(preview.byStatus)
            .map(([k, v]) => `${v} ${k}`)
            .join(', ') || 'none'}
          )
          {preview.alreadyDecided > 0 && `; ${preview.alreadyDecided} skipped because an administrator already decided on them`}. Nothing goes off sale
          until the proposals are approved under Retirement.
          <div className='mt-2'>
            <button className='btn btn-sm btn-danger me-2' disabled={proposing || preview.proposed === 0} onClick={() => run(false)}>
              File {preview.proposed} proposal{preview.proposed === 1 ? '' : 's'}
            </button>
            <button className='btn btn-sm btn-outline-secondary' disabled={proposing} onClick={() => setPreview(null)}>
              Cancel
            </button>
          </div>
        </div>
      )}
      {filed && (
        <div className='alert alert-success'>
          {filed.proposed} proposal{filed.proposed === 1 ? '' : 's'} filed. <Link to='/admin/goods/retire'>Review and approve them under Retirement</Link> —
          the list there shows 500 at a time.
          <button type='button' className='btn-close float-end' aria-label='Dismiss' onClick={() => setFiled(null)} />
        </div>
      )}

      {totals && (
        <>
          <div className='d-flex flex-wrap'>
            <Tile label='On sale' value={fmtInt(totals.onSale)} />
            <Tile
              label='Looked at'
              value={fmtInt(totals.classified)}
              note={totals.coveragePct == null ? 'no coverage yet' : `${totals.coveragePct}% of on sale`}
            />
            <Tile label='Cannot be delivered' value={fmtInt(totals.undeliverable)} tone={totals.undeliverable ? 'text-danger' : undefined} />
            <Tile label='Some countries only' value={fmtInt(totals.restricted)} />
            <Tile label='Removed at CJ' value={fmtInt(totals.removed)} tone={totals.removed ? 'text-danger' : undefined} />
            <Tile label='Deliverable' value={fmtInt(totals.deliverable)} />
            <Tile label='Not yet known' value={fmtInt(totals.unknown)} note='waiting for enrichment' />
          </div>
          {(data?.blockedByOrigin ?? []).length > 0 && (
            <p className='small mb-2'>
              <span className='text-muted'>Blocked or limited, by stock country: </span>
              {(data?.blockedByOrigin ?? []).map(o => `${o.origin} ${o.count}`).join(' · ')}
            </p>
          )}
        </>
      )}

      <ul className='nav nav-tabs mb-3'>
        {TABS.map(t => (
          <li className='nav-item' key={t.value}>
            <button type='button' className={`nav-link${tab === t.value ? ' active' : ''}`} onClick={() => switchTab(t.value)}>
              {t.label}
            </button>
          </li>
        ))}
      </ul>

      <table className='el-table'>
        <thead>
          <tr>
            <th>Goods</th>
            <th>Status</th>
            <th className='text-end'>Retail</th>
            <th>Stock in</th>
            <th className='text-end'>Weight</th>
            <th>Reaches</th>
            <th>Does not reach</th>
            <th>Why</th>
            <th>What would make it shippable</th>
            <th>Last checked</th>
          </tr>
        </thead>
        <tbody>
          {isLoading ? (
            <tr>
              <td colSpan={10} className='text-center p-5'>
                <span className='spinner-border text-primary' role='status' />
              </td>
            </tr>
          ) : list.length === 0 ? (
            <tr>
              <td colSpan={10} className='text-center text-muted py-5'>
                {isError || !data ? 'Nothing to show.' : 'No products in this group.'}
              </td>
            </tr>
          ) : (
            list.map(r => {
              const s = STATUS_TAG[r.status] ?? STATUS_TAG.unknown;
              return (
                <tr key={r.goodsId}>
                  <td>
                    {r.picUrl && <img src={r.picUrl} alt='' style={{ width: 40, height: 40, objectFit: 'cover', borderRadius: 4 }} className='me-2' />}
                    <Link to={`/admin/goods/${r.goodsId}/insight`}>{r.name || `Goods #${r.goodsId}`}</Link>
                    <span className='text-muted small ms-1'>#{r.goodsId}</span>
                  </td>
                  <td>
                    <Tag tag={s.tag}>{s.label}</Tag>
                  </td>
                  <td className='text-end'>{fmtMoney(r.retailPrice)}</td>
                  <td>{countries(r.warehouseCountries)}</td>
                  <td className='text-end'>{fmtWeight(r.packingWeightG)}</td>
                  <td>{countries(r.deliverableTo)}</td>
                  <td>{countries(r.notDeliverableTo)}</td>
                  <td className='small'>{r.reason || '—'}</td>
                  <td className='small text-muted'>{r.remedy || '—'}</td>
                  <td className='small'>{fmtDateTime(r.enrichedTime ?? undefined)}</td>
                </tr>
              );
            })
          )}
        </tbody>
      </table>

      {data && <Pagination page={data.page} pages={data.pages} total={data.total} rowCount={list.length} limit={data.limit} busy={isFetching} onPage={setPage} />}
    </div>
  );
};

export default DeliverabilityPanel;
