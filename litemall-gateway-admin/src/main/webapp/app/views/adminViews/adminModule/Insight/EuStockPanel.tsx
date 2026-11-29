import { euStockLabel, useGetEuStockQuery } from 'app/shared/reducers/private/services/insightApi';
import { Pagination, Tag } from 'app/views/adminViews/adminModule/_shared/crudUi';
import { fmtDateTime, fmtInt, fmtMoney } from 'app/views/adminViews/adminModule/Insight/insightFormat';
import * as React from 'react';
import { Link } from 'react-router-dom';

// EU stock (/srv/private/admin/insight/eu-stock): the products ON SALE whose
// last stock check found units in an EU warehouse, most units first. This is
// where the flag lives since the storefront card chip was removed (2026-11-29).
// Each figure is a measurement with a date, not live stock, and the totals keep
// "not checked yet" apart from "checked, none" so an unchecked catalogue never
// reads as an empty one.

const LIMIT = 50;

const Tile: React.FC<{ label: string; value: string; note?: string }> = ({ label, value, note }) => (
  <div className='border rounded p-2 me-2 mb-2' style={{ minWidth: 132 }}>
    <div className='text-muted small'>{label}</div>
    <div className='fs-5 fw-semibold'>{value}</div>
    {note && <div className='text-muted small'>{note}</div>}
  </div>
);

const EuStockPanel: React.FC = () => {
  const [page, setPage] = React.useState(1);
  const { data, isLoading, isFetching, isError, error } = useGetEuStockQuery({ page, limit: LIMIT });

  const list = data?.list ?? [];
  const totals = data?.totals;
  const errStatus = (error as { status?: number | string })?.status;
  const unchecked = totals ? totals.onSale - totals.checked : null;
  // A failed or malformed answer shows dashes, never a zero nobody measured.
  const failed = isError || (!isLoading && !data);

  return (
    <div className='app-container'>
      <h5 className='mb-1'>EU stock</h5>
      <p className='text-muted small mb-3'>
        Products on sale with stock in an EU warehouse at their last stock check, most units first. The figures are from the nightly check, not
        live. A product that is not listed is either without EU stock or not checked yet.
      </p>

      {failed && <div className='alert alert-danger'>Failed to load EU stock{errStatus ? ` (${errStatus})` : ''}.</div>}

      <div className='d-flex flex-wrap mb-2'>
        <Tile label='With EU stock' value={fmtInt(totals?.euStocked)} />
        <Tile label='Checked' value={fmtInt(totals?.checked)} note={totals ? `of ${totals.onSale} on sale` : undefined} />
        <Tile label='Not checked yet' value={fmtInt(unchecked)} note='unknown, not "none"' />
        {isFetching && <span className='spinner-border spinner-border-sm text-primary align-self-center' role='status' />}
      </div>

      <table className='el-table'>
        <thead>
          <tr>
            <th>Product</th>
            <th>EU stock</th>
            <th className='text-end'>Units</th>
            <th className='text-end'>Retail</th>
            <th>Last checked</th>
          </tr>
        </thead>
        <tbody>
          {isLoading ? (
            <tr>
              <td colSpan={5} className='text-center p-5'>
                <span className='spinner-border text-primary' role='status' />
              </td>
            </tr>
          ) : list.length === 0 ? (
            <tr>
              <td colSpan={5} className='text-center text-muted py-5'>
                {failed ? 'Nothing to show.' : 'No product on sale has measured EU stock.'}
              </td>
            </tr>
          ) : (
            list.map(r => (
              <tr key={r.goodsId}>
                <td>
                  {r.picUrl && <img src={r.picUrl} alt='' style={{ width: 40, height: 40, objectFit: 'cover', borderRadius: 4 }} className='me-2' />}
                  <Link to={`/admin/goods/${r.goodsId}`}>{r.name || `Goods #${r.goodsId}`}</Link>
                  <span className='text-muted small ms-1'>#{r.goodsId}</span>
                </td>
                <td>
                  <Tag tag='success'>{euStockLabel(r)}</Tag>
                </td>
                <td className='text-end'>{fmtInt(r.euUnits)}</td>
                <td className='text-end'>{fmtMoney(r.retailPrice)}</td>
                <td className='small'>{fmtDateTime(r.checkedAt ?? undefined)}</td>
              </tr>
            ))
          )}
        </tbody>
      </table>

      {data && <Pagination page={data.page} pages={data.pages} total={data.total} rowCount={list.length} limit={data.limit} busy={isFetching} onPage={setPage} />}
    </div>
  );
};

export default EuStockPanel;
