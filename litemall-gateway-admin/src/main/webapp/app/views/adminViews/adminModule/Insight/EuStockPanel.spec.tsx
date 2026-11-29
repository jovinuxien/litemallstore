import { beforeEach, describe, expect, it, jest } from '@jest/globals';
import type { Mock } from 'jest-mock';
import { fireEvent, render, screen } from '@testing-library/react';
import * as React from 'react';
import { MemoryRouter } from 'react-router-dom';

// RTK hook mocked at the module seam (DeliverabilityPanel.spec precedent); the
// pure helpers stay real. Under test: the page lists what the server measured,
// keeps "not checked" apart from "none", and never shows a zero it did not get.
jest.mock('app/shared/reducers/private/services/insightApi', () => {
  const actual = jest.requireActual('app/shared/reducers/private/services/insightApi') as Record<string, unknown>;
  return { ...actual, useGetEuStockQuery: jest.fn() };
});

import * as api from 'app/shared/reducers/private/services/insightApi';
import EuStockPanel from './EuStockPanel';

const useEuStock = api.useGetEuStockQuery as unknown as Mock<any>;

const report = (over: Partial<api.IEuStockReport> = {}): api.IEuStockReport => ({
  totals: { onSale: 600, checked: 450, euStocked: 2 },
  list: [
    { goodsId: 10068414, name: 'Garden Shears', retailPrice: 24.9, euUnits: 230, euCountries: ['DE'], checkedAt: '2026-11-28 03:31' },
    { goodsId: 10068415, name: 'Rain Barrel', retailPrice: 74.59, euUnits: 20, euCountries: [], checkedAt: null },
  ],
  total: 120,
  page: 1,
  limit: 50,
  pages: 3,
  ...over,
});

const mount = () =>
  render(
    <MemoryRouter>
      <EuStockPanel />
    </MemoryRouter>,
  );

describe('EuStockPanel', () => {
  beforeEach(() => {
    useEuStock.mockReset();
  });

  it('lists the measured products with country, units and the check date', () => {
    useEuStock.mockReturnValue({ data: report(), isLoading: false, isFetching: false, isError: false });
    mount();
    expect(screen.getByText('Garden Shears')).toBeTruthy();
    expect(screen.getByText('EU stock · DE · 230')).toBeTruthy();
    expect(screen.getByText('2026-11-28 03:31')).toBeTruthy();
    // No country in the reading: the label says so by omission, never a guessed one.
    expect(screen.getByText('EU stock · 20')).toBeTruthy();
    expect(screen.getByText('Garden Shears').getAttribute('href')).toBe('/admin/goods/10068414');
  });

  it('keeps "not checked yet" apart from "with EU stock"', () => {
    useEuStock.mockReturnValue({ data: report(), isLoading: false, isFetching: false, isError: false });
    mount();
    expect(screen.getByText('450')).toBeTruthy();
    expect(screen.getByText('of 600 on sale')).toBeTruthy();
    expect(screen.getByText('150')).toBeTruthy();
  });

  it('asks for the next page', () => {
    // A full page (rows == limit) is what enables Next.
    useEuStock.mockReturnValue({ data: report({ limit: 2 }), isLoading: false, isFetching: false, isError: false });
    mount();
    fireEvent.click(screen.getByText('Next ›'));
    expect(useEuStock.mock.calls.at(-1)?.[0]).toEqual({ page: 2, limit: 50 });
  });

  it('says so when nothing on sale has EU stock', () => {
    useEuStock.mockReturnValue({
      data: report({ list: [], total: 0, pages: 0, totals: { onSale: 600, checked: 450, euStocked: 0 } }),
      isLoading: false,
      isFetching: false,
      isError: false,
    });
    mount();
    expect(screen.getByText('No product on sale has measured EU stock.')).toBeTruthy();
  });

  it('shows dashes, not zeros, when the request fails', () => {
    useEuStock.mockReturnValue({ data: undefined, isLoading: false, isFetching: false, isError: true, error: { status: 502 } });
    mount();
    expect(screen.getByText('Failed to load EU stock (502).')).toBeTruthy();
    expect(screen.queryByText('0')).toBeNull();
    expect(screen.getAllByText('—').length).toBe(3);
  });
});

describe('EU stock flag helpers', () => {
  it('drops rows that are not a positive reading', () => {
    const flags = api.toEuStockFlags([
      { goodsId: 1, euUnits: 5, euCountries: ['DE'] },
      { goodsId: 2, euUnits: 0, euCountries: ['DE'] },
      { goodsId: 3 },
      { goodsId: 4, euUnits: 7 },
      null,
    ]);
    expect(flags.map(f => f.goodsId)).toEqual([1, 4]);
    expect(flags[1].euCountries).toEqual([]);
    expect(api.toEuStockFlags(undefined)).toEqual([]);
  });
});
