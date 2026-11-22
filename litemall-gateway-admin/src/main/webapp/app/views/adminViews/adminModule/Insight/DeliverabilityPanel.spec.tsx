import { beforeEach, describe, expect, it, jest } from '@jest/globals';
import type { Mock } from 'jest-mock';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import * as React from 'react';
import { MemoryRouter } from 'react-router-dom';

// RTK hooks mocked at the module seam (SeoTitleList.spec precedent). Under
// test: the page never shows a zero it did not receive, the status tabs drive
// the query, and "Propose for retirement" is a dry run first — the write only
// follows an explicit confirmation and reports the server's own numbers.
jest.mock('app/shared/reducers/private/services/insightApi', () => ({
  useGetDeliverabilityQuery: jest.fn(),
  useProposeUndeliverableMutation: jest.fn(),
}));

import * as api from 'app/shared/reducers/private/services/insightApi';
import DeliverabilityPanel from './DeliverabilityPanel';

type AnyMock = Mock<any>;
const useReport = api.useGetDeliverabilityQuery as unknown as AnyMock;
const usePropose = api.useProposeUndeliverableMutation as unknown as AnyMock;

const report = (over: Partial<api.IDeliverabilityReport> = {}): api.IDeliverabilityReport => ({
  markets: ['SE', 'DE', 'DK', 'FR'],
  supplierLanes: { DE: ['DE'], ES: ['DE', 'DK', 'FR'] },
  lanesMeasuredOn: '2026-11-15',
  basis: 'Inferred from product type and stock countries.',
  totals: { onSale: 600, classified: 450, coveragePct: 75, deliverable: 300, restricted: 20, undeliverable: 120, removed: 10, unknown: 150 },
  blockedByOrigin: [
    { origin: 'US', count: 90 },
    { origin: 'GB', count: 30 },
  ],
  list: [
    {
      goodsId: 10068414,
      name: 'Large Dog Kennel',
      retailPrice: 74.59,
      productType: 'SUPPLIER_SHIPPED_PRODUCT',
      warehouseCountries: ['GB'],
      packingWeightG: 5500,
      enrichedTime: '2026-11-20 03:31',
      status: 'undeliverable',
      deliverableTo: [],
      notDeliverableTo: ['SE', 'DE', 'DK', 'FR'],
      reason: 'Supplier-shipped from GB: none reaches a country we sell to.',
      remedy: 'Take it off sale.',
    },
  ],
  total: 150,
  page: 1,
  limit: 50,
  pages: 3,
  ...over,
});

const result = (over: Partial<api.IProposeUndeliverableResult> = {}): api.IProposeUndeliverableResult => ({
  dryRun: true,
  statuses: ['removed', 'undeliverable'],
  matched: 130,
  proposed: 128,
  alreadyDecided: 2,
  byStatus: { undeliverable: 118, removed: 10 },
  ...over,
});

const renderPanel = () =>
  render(
    <MemoryRouter>
      <DeliverabilityPanel />
    </MemoryRouter>,
  );

describe('DeliverabilityPanel', () => {
  let propose: AnyMock;

  beforeEach(() => {
    jest.clearAllMocks();
    propose = jest.fn();
    usePropose.mockReturnValue([propose, { isLoading: false }]);
    useReport.mockReturnValue({ data: report(), isLoading: false, isFetching: false, isError: false });
  });

  it('shows the totals beside how much of the catalogue was looked at', () => {
    renderPanel();
    expect(screen.getByText('75% of on sale')).toBeTruthy();
    expect(screen.getByText('120')).toBeTruthy();
    expect(screen.getByText('150')).toBeTruthy();
    expect(screen.getByText(/US 90 · GB 30/)).toBeTruthy();
    expect(screen.getByText('Large Dog Kennel')).toBeTruthy();
    expect(screen.getByText('5.5 kg')).toBeTruthy();
    expect(screen.getByText('SE, DE, DK, FR')).toBeTruthy();
    expect(screen.getByText('Take it off sale.')).toBeTruthy();
  });

  it('says there is no coverage rather than 0% when nothing is on sale', () => {
    useReport.mockReturnValue({
      data: report({ totals: { onSale: 0, classified: 0, coveragePct: null, deliverable: 0, restricted: 0, undeliverable: 0, removed: 0, unknown: 0 }, list: [], total: 0, pages: 0, blockedByOrigin: [] }),
      isLoading: false,
      isFetching: false,
      isError: false,
    });
    renderPanel();
    expect(screen.getByText('no coverage yet')).toBeTruthy();
    expect(screen.queryByText(/% of on sale/)).toBeNull();
  });

  it('a failed load shows the error and no totals at all', () => {
    useReport.mockReturnValue({ data: undefined, isLoading: false, isFetching: false, isError: true, error: { status: 502 } });
    renderPanel();
    expect(screen.getByText('Failed to load the deliverability report (502).')).toBeTruthy();
    expect(screen.queryByText('On sale')).toBeNull();
    expect((screen.getByText('Propose for retirement…') as HTMLButtonElement).disabled).toBe(true);
  });

  it('the default tab asks for every problem status and a tab asks for its own', () => {
    renderPanel();
    expect(useReport).toHaveBeenLastCalledWith({ status: undefined, page: 1, limit: 50 });
    fireEvent.click(screen.getByText('Some countries only', { selector: 'button' }));
    expect(useReport).toHaveBeenLastCalledWith({ status: 'restricted', page: 1, limit: 50 });
  });

  it('proposing is a dry run first, and the write follows only the confirmation', async () => {
    propose.mockResolvedValueOnce({ data: { errno: 0, data: result() } });
    propose.mockResolvedValueOnce({ data: { errno: 0, data: result({ dryRun: false }) } });
    renderPanel();

    fireEvent.click(screen.getByText('Propose for retirement…'));
    await waitFor(() => expect(screen.getByText('128 products')).toBeTruthy());
    expect(propose).toHaveBeenCalledTimes(1);
    expect(propose).toHaveBeenLastCalledWith({ dryRun: true });
    expect(screen.getByText(/2 skipped because an administrator already decided/)).toBeTruthy();

    fireEvent.click(screen.getByText('File 128 proposals'));
    await waitFor(() => expect(screen.getByText(/128 proposals filed/)).toBeTruthy());
    expect(propose).toHaveBeenLastCalledWith({ dryRun: false });
    expect(screen.getByText('Review and approve them under Retirement')).toBeTruthy();
  });

  it('cancelling the preview writes nothing', async () => {
    propose.mockResolvedValueOnce({ data: { errno: 0, data: result() } });
    renderPanel();
    fireEvent.click(screen.getByText('Propose for retirement…'));
    await waitFor(() => expect(screen.getByText('Cancel')).toBeTruthy());
    fireEvent.click(screen.getByText('Cancel'));
    expect(screen.queryByText('File 128 proposals')).toBeNull();
    expect(propose).toHaveBeenCalledTimes(1);
  });

  it("shows the server's refusal verbatim", async () => {
    propose.mockResolvedValueOnce({ data: { errno: 402, errmsg: "status 'deliverable' cannot be proposed for retirement" } });
    renderPanel();
    fireEvent.click(screen.getByText('Propose for retirement…'));
    await waitFor(() => expect(screen.getByText("status 'deliverable' cannot be proposed for retirement")).toBeTruthy());
    expect(screen.queryByText(/would be proposed/)).toBeNull();
  });
});
