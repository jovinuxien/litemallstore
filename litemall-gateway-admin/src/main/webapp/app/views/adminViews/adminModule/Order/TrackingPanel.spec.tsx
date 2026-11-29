import { beforeEach, describe, expect, it, jest } from '@jest/globals';
import type { Mock } from 'jest-mock';
import { render, screen } from '@testing-library/react';
import * as React from 'react';

// Admin tracking panel against the order contract
// (litemall-order/docs/handoff-gateway-admin-cj-tracking.md + addendum 2026-11-28).
// The RTK hook is mocked at the module seam; payloads go through the REAL
// toTracking so mapping and render are proven together.
jest.mock('app/shared/reducers/private/services/adminOrderCjApi', () => {
  const actual = jest.requireActual('app/shared/reducers/private/services/adminOrderCjApi') as Record<string, unknown>;
  return { ...actual, useGetTrackingQuery: jest.fn() };
});

import * as cjApi from 'app/shared/reducers/private/services/adminOrderCjApi';
import TrackingPanel from './TrackingPanel';

const useTracking = cjApi.useGetTrackingQuery as unknown as Mock<any>;
const serve = (data: Record<string, unknown>) =>
  useTracking.mockReturnValue({ data: cjApi.toTracking({ errno: 0, errmsg: '成功', data } as never), isLoading: false, isError: false });

const CJ_BASE = {
  shipped: true,
  status: 'In transit',
  carrier: 'equick_Standard',
  trackNumber: 'EQ123456789',
  origin: 'CN',
  destination: 'SE',
  deliveryDay: '7-15',
  lastMileCarrier: null,
  lastTrackNumber: null,
  events: [{ time: '2026-11-20 08:00:00', status: 'In transit', description: 'Departed facility', location: 'HEL' }],
};

describe('toTracking', () => {
  it('maps the 2026-11 additive fields', () => {
    const t = cjApi.toTracking({
      errno: 0,
      data: {
        ...CJ_BASE,
        carrierLabel: 'CityMail',
        lastMileCarrier: 'CityMail',
        lastTrackNumber: 'CM555',
        lastMileCarrierPhone: '+46 8 123',
        lastMileCarrierEmail: 'help@citymail.example',
        trackingUrl: 'https://t.17track.net/en#nums=EQ123456789',
      },
    } as never);
    expect(t.carrier).toBe('equick_Standard');
    expect(t.carrierLabel).toBe('CityMail');
    expect(t.status).toBe('In transit');
    expect(t.origin).toBe('CN');
    expect(t.destination).toBe('SE');
    expect(t.deliveryDay).toBe('7-15');
    expect(t.lastMileCarrier).toBe('CityMail');
    expect(t.lastTrackNumber).toBe('CM555');
    expect(t.lastMileCarrierPhone).toBe('+46 8 123');
    expect(t.lastMileCarrierEmail).toBe('help@citymail.example');
    expect(t.trackingUrl).toBe('https://t.17track.net/en#nums=EQ123456789');
    expect(t.events[0].location).toBe('HEL');
  });

  it('leaves every new field undefined on a pre-2026-11 payload', () => {
    const t = cjApi.toTracking({ errno: 0, data: { shipped: true, carrier: 'DHL', trackNumber: 'X1', events: [] } } as never);
    expect(t.carrier).toBe('DHL');
    expect(t.carrierLabel).toBeUndefined();
    expect(t.lastMileCarrier).toBeUndefined();
    expect(t.trackingUrl).toBeUndefined();
    expect(t.status).toBeUndefined();
  });

  it('drops the NOT_SHIPPED sentinel and nulls', () => {
    const t = cjApi.toTracking({
      errno: 0,
      data: { shipped: false, status: 'NOT_SHIPPED', carrier: null, trackNumber: null, lastMileCarrier: null, events: [] },
    } as never);
    expect(t.available).toBe(true);
    expect(t.shipped).toBe(false);
    expect(t.status).toBeUndefined();
    expect(t.lastMileCarrier).toBeUndefined();
  });

  it('keeps a tracking link only when it is http(s)', () => {
    const of = (trackingUrl: string) => cjApi.toTracking({ errno: 0, data: { ...CJ_BASE, trackingUrl } } as never).trackingUrl;
    expect(of('javascript:alert(1)')).toBeUndefined();
    expect(of('//evil.example/x')).toBeUndefined();
    expect(of('http://example.com/t')).toBe('http://example.com/t');
  });

  it('a non-zero errno is unavailable, not an empty shipment', () => {
    expect(cjApi.toTracking({ errno: 402, errmsg: 'bad' } as never).available).toBe(false);
  });
});

describe('TrackingPanel', () => {
  beforeEach(() => useTracking.mockReset());

  it('CJ order, no local carrier yet: shows the label as carrier and the raw channel as a muted line', () => {
    serve({ ...CJ_BASE, carrierLabel: 'International tracked shipping', trackingUrl: 'https://t.17track.net/en#nums=EQ123456789' });
    render(<TrackingPanel orderId='11' />);
    expect(screen.getByText('International tracked shipping').tagName).toBe('STRONG');
    const meta = screen.getByTestId('tracking-meta');
    expect(meta.textContent).toContain('CJ channel: equick_Standard');
    expect(meta.textContent).toContain('Route: CN → SE');
    expect(meta.textContent).toContain('CJ estimate: 7-15 days');
    expect(screen.queryByTestId('tracking-local-carrier')).toBeNull();
    const link = screen.getByText('Track parcel') as HTMLAnchorElement;
    expect(link.getAttribute('href')).toBe('https://t.17track.net/en#nums=EQ123456789');
    expect(link.getAttribute('rel')).toBe('noopener noreferrer');
    expect(screen.getByText('HEL')).toBeTruthy();
  });

  it('CJ order with a named local carrier: local row with number, phone and email', () => {
    serve({
      ...CJ_BASE,
      carrierLabel: 'CityMail',
      lastMileCarrier: 'CityMail',
      lastTrackNumber: 'CM555',
      lastMileCarrierPhone: '+46 8 123',
      lastMileCarrierEmail: 'help@citymail.example',
    });
    render(<TrackingPanel orderId='11' />);
    const local = screen.getByTestId('tracking-local-carrier');
    expect(local.textContent).toContain('Local carrier: CityMail');
    expect(local.textContent).toContain('Local tracking #: CM555');
    expect(local.textContent).toContain('Phone: +46 8 123');
    expect(screen.getByText('help@citymail.example').getAttribute('href')).toBe('mailto:help@citymail.example');
    expect(screen.getByTestId('tracking-meta').textContent).toContain('CJ channel: equick_Standard');
  });

  it('local carrier named before its number: says the number is not reported yet', () => {
    serve({ ...CJ_BASE, carrierLabel: 'CityMail', lastMileCarrier: 'CityMail' });
    render(<TrackingPanel orderId='11' />);
    expect(screen.getByTestId('tracking-local-carrier').textContent).toContain('Local tracking #: not reported yet');
  });

  it('pre-2026-11 payload renders the raw carrier exactly as before', () => {
    serve({ shipped: true, carrier: 'DHL', trackNumber: 'X1', events: [] });
    render(<TrackingPanel orderId='5' />);
    expect(screen.getByText('DHL').tagName).toBe('STRONG');
    expect(screen.queryByTestId('tracking-meta')).toBeNull();
    expect(screen.queryByTestId('tracking-local-carrier')).toBeNull();
    expect(screen.queryByText('Track parcel')).toBeNull();
    expect(screen.getByText('No tracking events reported yet.')).toBeTruthy();
  });

  it('local order: label equal to carrier shows no CJ channel line', () => {
    serve({ shipped: true, carrier: 'PostNord', carrierLabel: 'PostNord', trackNumber: 'PN1', events: [] });
    render(<TrackingPanel orderId='5' />);
    expect(screen.getByText('PostNord')).toBeTruthy();
    expect(screen.queryByTestId('tracking-meta')).toBeNull();
  });

  it('not shipped: clean empty state, no status tag', () => {
    serve({ shipped: false, status: 'NOT_SHIPPED', carrier: null, trackNumber: null, events: [] });
    render(<TrackingPanel orderId='5' />);
    expect(screen.getByText('Not shipped yet — no tracking events.')).toBeTruthy();
    expect(screen.queryByText('NOT_SHIPPED')).toBeNull();
  });

  it('endpoint failing: falls back to the order row, else a muted note', () => {
    useTracking.mockReturnValue({ data: undefined, isLoading: false, isError: true });
    const { unmount } = render(<TrackingPanel orderId='5' shipChannel='equick_Standard' shipSn='EQ1' />);
    expect(screen.getByText('EQ1')).toBeTruthy();
    expect(screen.getByText('Live tracking is temporarily unavailable.')).toBeTruthy();
    unmount();
    render(<TrackingPanel orderId='5' />);
    expect(screen.getByText('Tracking is temporarily unavailable.')).toBeTruthy();
  });
});
