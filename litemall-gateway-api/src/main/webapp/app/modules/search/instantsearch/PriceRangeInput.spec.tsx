import React from 'react';
import { fireEvent, render } from '@testing-library/react';
import { jest } from '@jest/globals';

/**
 * The price filter must take the currency the shopper is READING. The index is
 * priced in euros, so with a converted display the widget shows the range in
 * kronor/pounds and hands InstantSearch EURO bounds. While prices are euros it is
 * the stock widget, untouched.
 */
jest.mock('app/shared/config/siteConfig', () => ({ loadSiteConfig: jest.fn(() => Promise.resolve({ i18nLanguages: ['en'] })) }));

const mockRefine = jest.fn();
const mockUseRange = jest.fn();
const mockStock = jest.fn((_props: unknown) => <div data-testid="stock-range" />);
jest.mock('react-instantsearch', () => ({
  useRange: (p: unknown) => mockUseRange(p),
  RangeInput: (p: unknown) => mockStock(p),
}));

import { __applyCurrencyAnswer, __resetCurrency, __setCurrency } from 'app/shared/util/currency';

import PriceRangeInput, { boundToInput, forConnector, isMoneyRangeField, typedToEurRange } from './PriceRangeInput';

// What the range connector does to a refine() argument at precision 2 (connectRange `toPrecision`).
const connector = ([lo, hi]: [number | undefined, number | undefined]) => [
  lo === undefined ? undefined : Math.floor(lo * 100) / 100,
  hi === undefined ? undefined : Math.ceil(hi * 100) / 100,
];
const refined = () => connector(mockRefine.mock.calls[0][0] as [number | undefined, number | undefined]);

const ANSWER = {
  country: 'SE',
  suggested: 'SEK',
  enabled: ['EUR', 'SEK', 'DKK', 'NOK', 'GBP'],
  rates: { SEK: 11.0125, DKK: 7.4641, NOK: 11.718, GBP: 0.8785 },
  asOf: '2026-11-13',
};
const TR = { separatorElementText: 'to', submitButtonText: 'Go' };

const range = (start: [number, number] = [-Infinity, Infinity]) => ({
  range: { min: 5.12, max: 249.9 },
  start,
  canRefine: true,
  refine: mockRefine,
});

const inputs = (c: HTMLElement) => ({
  min: c.querySelector('.ais-RangeInput-input--min') as HTMLInputElement,
  max: c.querySelector('.ais-RangeInput-input--max') as HTMLInputElement,
  form: c.querySelector('form') as HTMLFormElement,
});

beforeEach(() => {
  __resetCurrency();
  mockRefine.mockReset();
  mockUseRange.mockReset();
  mockStock.mockClear();
  mockUseRange.mockReturnValue(range());
});

describe('isMoneyRangeField', () => {
  it('knows which interval facets hold a price', () => {
    expect(isMoneyRangeField('price')).toBe(true);
    expect(isMoneyRangeField('variant_price')).toBe(true);
    expect(isMoneyRangeField('weight')).toBe(false);
    expect(isMoneyRangeField('toString')).toBe(false);
  });
});

describe('PriceRangeInput in euros', () => {
  it('is the stock widget with the same props, and never asks for a second range', () => {
    const { getByTestId, container } = render(<PriceRangeInput attribute="price" translations={TR} />);
    expect(getByTestId('stock-range')).toBeTruthy();
    expect(mockStock).toHaveBeenCalledWith({ attribute: 'price', translations: TR });
    expect(mockUseRange).not.toHaveBeenCalled();
    expect(container.querySelector('form')).toBeNull();
  });
});

describe('PriceRangeInput with a converted display', () => {
  beforeEach(() => __applyCurrencyAnswer(ANSWER)); // SEK 11.0125

  it('shows the available range in kronor and asks the connector for cent precision', () => {
    const { container } = render(<PriceRangeInput attribute="price" translations={TR} />);
    const { min, max } = inputs(container);
    expect(mockStock).not.toHaveBeenCalled();
    expect(mockUseRange).toHaveBeenCalledWith({ attribute: 'price', precision: 2 });
    expect(min.placeholder).toBe('56'); // 5.12 € = 56.38 kr
    expect(max.placeholder).toBe('2752'); // 249.90 € = 2752.02 kr
    expect(min.value).toBe('');
    expect(max.value).toBe('');
    expect(min.step).toBe('1');
  });

  it('refines with EURO bounds for what was typed in kronor', () => {
    const { container } = render(<PriceRangeInput attribute="price" translations={TR} />);
    const { min, max, form } = inputs(container);
    fireEvent.change(min, { target: { value: '100' } });
    fireEvent.change(max, { target: { value: '300' } });
    fireEvent.submit(form);
    expect(mockRefine).toHaveBeenCalledTimes(1);
    expect(refined()).toEqual([9.04, 27.28]);
  });

  it('leaves an empty side open', () => {
    const { container } = render(<PriceRangeInput attribute="price" translations={TR} />);
    const { max, form } = inputs(container);
    fireEvent.change(max, { target: { value: '300' } });
    fireEvent.submit(form);
    expect(refined()).toEqual([undefined, 27.28]);
  });

  it('shows an applied euro refinement (URL, chips) back in kronor', () => {
    mockUseRange.mockReturnValue(range([9.04, 27.28]));
    const { container } = render(<PriceRangeInput attribute="price" translations={TR} />);
    const { min, max } = inputs(container);
    expect(min.value).toBe('100');
    expect(max.value).toBe('300');
  });

  it('follows the refinement when it is cleared elsewhere', () => {
    mockUseRange.mockReturnValue(range([9.04, 27.28]));
    const { container, rerender } = render(<PriceRangeInput attribute="price" translations={TR} />);
    mockUseRange.mockReturnValue(range());
    rerender(<PriceRangeInput attribute="price" translations={TR} />);
    expect(inputs(container).min.value).toBe('');
    expect(inputs(container).max.value).toBe('');
  });

  it('pounds keep pennies', () => {
    __setCurrency('GBP');
    const { container } = render(<PriceRangeInput attribute="price" translations={TR} />);
    const { min, max, form } = inputs(container);
    expect(min.step).toBe('0.01');
    expect(min.placeholder).toBe('4.5'); // 5.12 € = £4.50
    fireEvent.change(min, { target: { value: '10' } });
    fireEvent.change(max, { target: { value: '20.50' } });
    fireEvent.submit(form);
    const [lo, hi] = refined();
    expect(lo).toBe(11.38); // 9.995 / 0.8785 = 11.377…
    expect(hi).toBe(23.34); // 20.505 / 0.8785 = 23.3409…
  });

  it('disables the boxes when there is nothing to refine', () => {
    mockUseRange.mockReturnValue({ ...range(), canRefine: false });
    const { container } = render(<PriceRangeInput attribute="price" translations={TR} />);
    expect(inputs(container).min.disabled).toBe(true);
    expect(container.querySelector('.ais-RangeInput--noRefinement')).toBeTruthy();
  });
});

describe('typedToEurRange / boundToInput', () => {
  beforeEach(() => __applyCurrencyAnswer(ANSWER));
  const R = { min: 5.12, max: 249.9 };

  it('clamps into the available range so the refine is never silently refused', () => {
    expect(typedToEurRange('10', '99999', R)).toEqual([5.12, 249.9]);
  });

  it('ignores junk and negatives, accepts a decimal comma', () => {
    expect(typedToEurRange('abc', '-5', R)).toEqual([undefined, undefined]);
    expect(typedToEurRange('100,0', '', R)).toEqual([9.04, undefined]);
  });

  it('works without a known range', () => {
    expect(typedToEurRange('100', '300', { min: undefined, max: undefined })).toEqual([9.04, 27.28]);
  });

  it('an unset bound, or one sitting on the range edge, shows as empty', () => {
    expect(boundToInput(-Infinity, 5.12)).toBe('');
    expect(boundToInput(Infinity, 249.9)).toBe('');
    expect(boundToInput(5.12, 5.12)).toBe('');
    expect(boundToInput(9.04, 5.12)).toBe('100');
  });
});

describe('forConnector', () => {
  it('survives the connector\'s own floor/ceil for every cent (9.04 * 100 is 903.99… in binary)', () => {
    expect(connector([9.04, 27.28])).toEqual([9.03, 27.28]); // the defect, unguarded
    for (let c = 0; c <= 30000; c++) {
      const v = c / 100;
      expect(connector(forConnector([v, v]))).toEqual([v, v]);
    }
    expect(forConnector([undefined, undefined])).toEqual([undefined, undefined]);
  });
});
