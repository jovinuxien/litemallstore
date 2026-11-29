import { ITracking, useGetTrackingQuery } from 'app/shared/reducers/private/services/adminOrderCjApi';
import { Tag } from 'app/views/adminViews/adminModule/_shared/crudUi';
import * as React from 'react';

const UNAVAILABLE: ITracking = { available: false, shipped: false, events: [] };

// Logistics / tracking card, rendered for CJ orders AND any order the DTO
// marks as shipped (shipSn present). Contract:
// litemall-order/docs/handoff-gateway-admin-cj-tracking.md (+ addendum 2026-11-28).
//
// Degrades in layers: endpoint erroring → fall back to the order's own
// shipChannel/shipSn if shipped, else a muted note; live but not shipped →
// clean empty state; a Wave-4 `note` ("tracking provider disabled" /
// "tracking temporarily unavailable") → muted info line, never an error;
// shipped → carrier + tracking number + local carrier + events.
//
// Carrier: `carrierLabel` is what the customer is told ("CityMail", or
// "International tracked shipping"). The raw `carrier` of a CJ order is CJ's
// internal channel ("equick_Standard") — an admin still needs it when talking
// to CJ, so it stays visible as a muted "CJ channel" line, never as the carrier.
// Every new field is optional: an older order service renders as before.
const TrackingPanel: React.FC<{ orderId: string; shipChannel?: string; shipSn?: string }> = ({ orderId, shipChannel, shipSn }) => {
  const { data, isLoading, isError } = useGetTrackingQuery(orderId);
  const tracking = isError ? UNAVAILABLE : data;

  // Note text arrives machine-ish ("tracking provider disabled") — sentence-case it.
  const noteText = tracking?.note ? tracking.note.charAt(0).toUpperCase() + tracking.note.slice(1) : undefined;

  const shownCarrier = tracking?.carrierLabel ?? tracking?.carrier;
  const rawChannel = tracking?.carrierLabel && tracking.carrier && tracking.carrier !== tracking.carrierLabel ? tracking.carrier : undefined;
  const hasLocalCarrier = Boolean(
    tracking && (tracking.lastMileCarrier || tracking.lastTrackNumber || tracking.lastMileCarrierPhone || tracking.lastMileCarrierEmail),
  );
  const route = tracking?.origin && tracking.destination ? `${tracking.origin} → ${tracking.destination}` : undefined;

  return (
    <div className='box-card mt-3'>
      <h6>Logistics / Tracking</h6>
      {isLoading ? (
        <span className='spinner-border spinner-border-sm text-primary' role='status' />
      ) : !tracking || !tracking.available ? (
        shipSn ? (
          <div className='small'>
            {shipChannel && (
              <span className='me-3'>
                Carrier: <strong>{shipChannel}</strong>
              </span>
            )}
            <span className='me-3'>
              Tracking #: <strong>{shipSn}</strong>
            </span>
            <div className='text-muted mt-1'>Live tracking is temporarily unavailable.</div>
          </div>
        ) : (
          <div className='text-muted small'>Tracking is temporarily unavailable.</div>
        )
      ) : !tracking.shipped && tracking.events.length === 0 && !tracking.trackNumber ? (
        <>
          {noteText && <div className='text-muted small mb-1'>{noteText}</div>}
          <div className='text-muted'>Not shipped yet — no tracking events.</div>
        </>
      ) : (
        <>
          <div className='small mb-2'>
            {shownCarrier && (
              <span className='me-3'>
                Carrier: <strong>{shownCarrier}</strong>
              </span>
            )}
            {tracking.trackNumber && (
              <span className='me-3'>
                Tracking #: <strong>{tracking.trackNumber}</strong>
              </span>
            )}
            {tracking.status && (
              <span className='me-2'>
                <Tag tag='info'>{tracking.status}</Tag>
              </span>
            )}
            {tracking.cjOrderStatus && <Tag tag='primary'>{tracking.cjOrderStatus}</Tag>}
            {tracking.trackingUrl && (
              <a className='ms-3' href={tracking.trackingUrl} target='_blank' rel='noopener noreferrer'>
                Track parcel
              </a>
            )}
          </div>
          {(rawChannel || route || tracking.deliveryDay) && (
            <div className='text-muted small mb-2' data-testid='tracking-meta'>
              {rawChannel && <span className='me-3'>CJ channel: {rawChannel}</span>}
              {route && <span className='me-3'>Route: {route}</span>}
              {tracking.deliveryDay && <span className='me-3'>CJ estimate: {tracking.deliveryDay} days</span>}
            </div>
          )}
          {hasLocalCarrier && (
            <div className='small mb-2' data-testid='tracking-local-carrier'>
              <span className='me-3'>
                Local carrier: <strong>{tracking.lastMileCarrier ?? '—'}</strong>
              </span>
              <span className='me-3'>
                Local tracking #:{' '}
                {tracking.lastTrackNumber ? <strong>{tracking.lastTrackNumber}</strong> : <span className='text-muted'>not reported yet</span>}
              </span>
              {tracking.lastMileCarrierPhone && <span className='me-3'>Phone: {tracking.lastMileCarrierPhone}</span>}
              {tracking.lastMileCarrierEmail && (
                <span className='me-3'>
                  Email: <a href={`mailto:${tracking.lastMileCarrierEmail}`}>{tracking.lastMileCarrierEmail}</a>
                </span>
              )}
            </div>
          )}
          {noteText && <div className='text-muted small mb-2'>{noteText}</div>}
          {tracking.events.length === 0 ? (
            !noteText && <div className='text-muted small'>No tracking events reported yet.</div>
          ) : (
            <table className='el-table'>
              <thead>
                <tr>
                  <th>Time</th>
                  <th>Status</th>
                  <th>Detail</th>
                  <th>Location</th>
                </tr>
              </thead>
              <tbody>
                {tracking.events.map((ev, i) => (
                  <tr key={i}>
                    <td className='text-muted small'>{ev.time ?? '—'}</td>
                    <td>{ev.status ?? '—'}</td>
                    <td>{ev.description ?? '—'}</td>
                    <td className='text-muted small'>{ev.location ?? '—'}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </>
      )}
    </div>
  );
};

export default TrackingPanel;
