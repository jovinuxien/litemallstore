import React, { useState } from 'react';
import { RangeInput, useRange } from 'react-instantsearch';

import { isConverted } from 'app/shared/util/currency';
import { displayBoundToEur, displayStep, toDisplayAmount } from 'app/shared/util/money';

/**
 * Price filter in the VISITOR'S currency.
 *
 * The search index is priced in euros. While prices on screen are euros this is the
 * stock InstantSearch <RangeInput>, untouched. With a converted display (kronor,
 * pounds — shared/util/currency.ts) the stock widget would take euro figures beside
 * krona prices, so this renders the same markup but:
 *   - shows the available range and the applied bounds in the display currency;
 *   - converts what is typed back to EURO bounds before refining (`displayBoundToEur`:
 *     a product whose price READS as the typed bound is always kept).
 * The refinement itself — and so the `?price=min:max` URL — stays in euros: a shared
 * link filters the same products for everyone.
 */

/** Interval facets that hold a price (the rest — weight, … — are plain numbers). */
const MONEY_RANGE_FIELDS = new Set(['price', 'variant_price', 'discount_price']);
export const isMoneyRangeField = (field: string): boolean => MONEY_RANGE_FIELDS.has(field);

interface Translations {
  separatorElementText: string;
  submitButtonText: string;
}

interface Props {
  attribute: string;
  translations: Translations;
}

const isFiniteNumber = (v: unknown): v is number => typeof v === 'number' && Number.isFinite(v);

/** Applied euro bound → the string shown in the box ('' while that side is open). */
export const boundToInput = (eur: number | undefined, rangeEdge: number | undefined): string =>
  isFiniteNumber(eur) && eur !== rangeEdge ? String(toDisplayAmount(eur)) : '';

/**
 * Typed display-currency values → the euro pair to refine with. Each side is clamped
 * into the available euro range: InstantSearch silently refuses a bound outside it,
 * which would make "Go" do nothing. An empty or unreadable box leaves its side open.
 */
export const typedToEurRange = (
  from: string,
  to: string,
  range: { min: number | undefined; max: number | undefined }
): [number | undefined, number | undefined] => {
  const clamp = (n: number): number => {
    let c = n;
    if (isFiniteNumber(range.min)) c = Math.max(c, range.min);
    if (isFiniteNumber(range.max)) c = Math.min(c, range.max);
    return c;
  };
  const parse = (raw: string, side: 'min' | 'max'): number | undefined => {
    const n = raw.trim() === '' ? NaN : Number(raw.replace(',', '.'));
    return Number.isFinite(n) && n >= 0 ? clamp(displayBoundToEur(n, side)) : undefined;
  };
  return [parse(from, 'min'), parse(to, 'max')];
};

/**
 * The range connector re-rounds what it is given — FLOOR for the lower bound, CEIL for
 * the upper — on `value * 100` in binary floating point, where 9.04 * 100 is
 * 903.9999999999999: the lower bound would leave as 9.03 and let a "99 kr" product
 * into a "from 100 kr" search (seen in the headless run). A nudge far below a cent,
 * inward, lands each bound on the cent that was meant.
 */
const CONNECTOR_NUDGE = 1e-7;
export const forConnector = ([lo, hi]: [number | undefined, number | undefined]): [number | undefined, number | undefined] => [
  lo === undefined ? undefined : lo + CONNECTOR_NUDGE,
  hi === undefined ? undefined : Math.max(0, hi - CONNECTOR_NUDGE),
];

const ConvertedRangeInput: React.FC<Props> = ({ attribute, translations }) => {
  // Cent precision: the connector's default (0) would round the converted euro bounds
  // to whole euros — a dozen kronor either way.
  const { range, start, canRefine, refine } = useRange({ attribute, precision: 2 });
  const applied = { from: boundToInput(start[0], range.min), to: boundToInput(start[1], range.max) };

  // Same controlled-with-resync pattern as the stock widget: the boxes follow the
  // applied refinement (cleared from the chips, restored from the URL) but keep
  // what is being typed in between.
  const [prevApplied, setPrevApplied] = useState(applied);
  const [typed, setTyped] = useState(applied);
  if (applied.from !== prevApplied.from || applied.to !== prevApplied.to) {
    setTyped(applied);
    setPrevApplied(applied);
  }

  const step = displayStep();
  const placeholder = (eur: number | undefined) => (isFiniteNumber(eur) ? String(toDisplayAmount(eur)) : undefined);

  return (
    <div className={`ais-RangeInput${canRefine ? '' : ' ais-RangeInput--noRefinement'}`}>
      <form
        className="ais-RangeInput-form"
        onSubmit={e => {
          e.preventDefault();
          refine(forConnector(typedToEurRange(typed.from, typed.to, range)));
        }}
      >
        <label className="ais-RangeInput-label">
          <input
            className="ais-RangeInput-input ais-RangeInput-input--min"
            type="number"
            min={0}
            step={step}
            value={typed.from}
            placeholder={placeholder(range.min)}
            disabled={!canRefine}
            onChange={e => setTyped({ from: e.currentTarget.value, to: typed.to })}
          />
        </label>
        <span className="ais-RangeInput-separator">{translations.separatorElementText}</span>
        <label className="ais-RangeInput-label">
          <input
            className="ais-RangeInput-input ais-RangeInput-input--max"
            type="number"
            min={0}
            step={step}
            value={typed.to}
            placeholder={placeholder(range.max)}
            disabled={!canRefine}
            onChange={e => setTyped({ from: typed.from, to: e.currentTarget.value })}
          />
        </label>
        <button className="ais-RangeInput-submit" type="submit">
          {translations.submitButtonText}
        </button>
      </form>
    </div>
  );
};

const PriceRangeInput: React.FC<Props> = props =>
  // A currency switch re-keys the route tree (App.tsx), so this choice is fixed for
  // the lifetime of the mounted widget.
  isConverted() ? <ConvertedRangeInput {...props} /> : <RangeInput attribute={props.attribute} translations={props.translations} />;

export default PriceRangeInput;
