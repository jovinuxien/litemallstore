jest.mock('app/shared/config/siteConfig', () => ({ loadSiteConfig: jest.fn().mockResolvedValue({ i18nLanguages: ['en'] }) }));

import { __resetLocale, applyEnabledLanguages, setLocale } from 'app/i18n/locale';

import { __applyCurrencyAnswer, __resetCurrency, __setCurrency } from './currency';
import { chargedNote, CURRENCY, displayBoundToEur, displayStep, displayUnit, money, moneyCharged, moneyParts, moneyShort, toDisplayAmount } from './money';

// ICU writes the group/currency spacer as U+00A0 or U+202F depending on version;
// the assertion cares about the SHAPE, not which whitespace codepoint.
const plain = (s: string) => s.replace(/\s/g, ' ');

beforeEach(async () => {
  await __resetLocale();
  __resetCurrency();
});

describe('money (Wave-24 EUR formatter)', () => {
  it('formats 2dp with the € symbol', () => {
    expect(money(12.3)).toBe('€12.30');
    expect(money(0)).toBe('€0.00');
    expect(money('7.5')).toBe('€7.50');
  });

  it('groups thousands', () => {
    expect(money(1234.56)).toBe('€1,234.56');
    expect(money(9876543.2)).toBe('€9,876,543.20');
  });

  it('is safe on null/undefined/NaN', () => {
    expect(money(null)).toBe('€0.00');
    expect(money(undefined)).toBe('€0.00');
    expect(money(Number.NaN)).toBe('€0.00');
    expect(money('not-a-number')).toBe('€0.00');
  });

  it('splits int/cents for the superscript card price', () => {
    expect(moneyParts(129.99)).toEqual({ before: '€', int: '129', cents: '99', after: '' });
    expect(moneyParts(5)).toEqual({ before: '€', int: '5', cents: '00', after: '' });
    expect(moneyParts(null)).toEqual({ before: '€', int: '0', cents: '00', after: '' });
  });

  it('writes whole amounts without decimals for coupon-style figures', () => {
    expect(moneyShort(5)).toBe('€5');
    expect(moneyShort(50)).toBe('€50');
    expect(moneyShort(7.5)).toBe('€7.50');
  });

  it('with the feature off, charged and displayed are the same and there is no note', () => {
    expect(moneyCharged(12.3)).toBe(money(12.3));
    expect(chargedNote(12.3)).toBeNull();
    expect(toDisplayAmount(12.345)).toBe(12.345);
  });
});

/**
 * i18n foundation: one currency, written the way each language writes it. This is
 * presentation, NOT conversion — the euro amount is what is charged (see money.ts).
 */
describe('money follows the active language', () => {
  it('is still EUR in every language', () => {
    expect(CURRENCY).toBe('EUR');
  });

  it('writes Swedish and Danish with a decimal comma and the € after the amount', async () => {
    await applyEnabledLanguages(['sv', 'da']);
    await setLocale('sv');
    expect(plain(money(1234.56))).toBe('1 234,56 €');
    expect(plain(money(12.3))).toBe('12,30 €');

    await setLocale('da');
    expect(plain(money(1234.56))).toBe('1.234,56 €');
    expect(plain(money(0))).toBe('0,00 €');
  });

  it('returns to the English shape after switching back', async () => {
    await applyEnabledLanguages(['sv']);
    await setLocale('sv');
    await setLocale('en');
    expect(money(1234.56)).toBe('€1,234.56');
  });

  it('keeps the card split locale-stable — it feeds a layout, not prose', async () => {
    await applyEnabledLanguages(['da']);
    await setLocale('da');
    expect(moneyParts(129.99)).toEqual({ before: '€', int: '129', cents: '99', after: '' });
  });
});

/**
 * Display currency (docs/spec-display-currency.md): prices are WRITTEN in the visitor's
 * currency at the ECB rate and rounded to a shop price; what is CHARGED stays euros.
 */
describe('display currency', () => {
  const ANSWER = {
    country: 'SE',
    suggested: 'SEK',
    enabled: ['EUR', 'SEK', 'DKK', 'NOK', 'GBP'],
    rates: { SEK: 11.0125, DKK: 7.4641, NOK: 11.718, GBP: 0.8785 },
    asOf: '2026-11-13',
  };

  describe('displayBoundToEur (price filter typed in the display currency)', () => {
    it('is the identity in euros', () => {
      expect(displayBoundToEur(12.5, 'min')).toBe(12.5);
      expect(displayBoundToEur(12.5, 'max')).toBe(12.5);
      expect(displayUnit()).toBe('€');
      expect(displayStep()).toBe(0.01);
    });

    it('kronor: the bounds are the first and last cent whose price READS as the typed figure', () => {
      __applyCurrencyAnswer(ANSWER); // SEK 11.0125
      expect(displayUnit()).toBe('kr');
      expect(displayStep()).toBe(1);
      const lo = displayBoundToEur(100, 'min');
      const hi = displayBoundToEur(300, 'max');
      expect(lo).toBe(9.04); // 99.5 / 11.0125 = 9.0352…
      expect(hi).toBe(27.28); // 300.5 / 11.0125 = 27.2871…
      // Inside the bounds every price reads 100…300 kr; one cent outside it does not.
      expect(toDisplayAmount(lo)).toBe(100);
      expect(toDisplayAmount(lo - 0.01)).toBe(99);
      expect(toDisplayAmount(hi)).toBe(300);
      expect(toDisplayAmount(hi + 0.01)).toBe(301);
    });

    it('round-trips every whole krona and every penny back to the typed figure', () => {
      __applyCurrencyAnswer(ANSWER);
      for (const cur of ['SEK', 'DKK', 'NOK'] as const) {
        __setCurrency(cur);
        for (let v = 1; v <= 2000; v += 7) {
          expect(toDisplayAmount(displayBoundToEur(v, 'min'))).toBe(v);
          expect(toDisplayAmount(displayBoundToEur(v, 'max'))).toBe(v);
        }
      }
      __setCurrency('GBP');
      expect(displayUnit()).toBe('£');
      for (let p = 50; p <= 30000; p += 37) {
        const v = p / 100;
        expect(toDisplayAmount(displayBoundToEur(v, 'min'))).toBe(v);
        expect(toDisplayAmount(displayBoundToEur(v, 'max'))).toBe(v);
      }
    });

    it('never goes negative and passes junk through untouched', () => {
      __applyCurrencyAnswer(ANSWER);
      expect(displayBoundToEur(0, 'min')).toBe(0);
      expect(displayBoundToEur(0, 'max')).toBeGreaterThanOrEqual(0);
      expect(Number.isNaN(displayBoundToEur(NaN, 'min'))).toBe(true);
    });
  });

  it('writes kronor as whole "<n> kr", converted at the rate', () => {
    __applyCurrencyAnswer(ANSWER);
    expect(toDisplayAmount(12.34)).toBe(136); // 135.89…
    expect(plain(money(12.34))).toBe('136 kr');
    expect(plain(money(1234.56))).toBe('13,596 kr');
    expect(moneyParts(12.34)).toEqual({ before: '', int: '136', cents: '', after: 'kr' });
    expect(plain(moneyShort(5))).toBe('55 kr');
  });

  it('rounds each krona currency to whole units at its own rate', () => {
    __applyCurrencyAnswer(ANSWER);
    __setCurrency('DKK');
    expect(plain(money(12.34))).toBe('92 kr'); // 92.107
    __setCurrency('NOK');
    expect(plain(money(12.34))).toBe('145 kr'); // 144.60
  });

  it('writes pounds with two decimals', () => {
    __applyCurrencyAnswer(ANSWER);
    __setCurrency('GBP');
    expect(money(12.34)).toBe('£10.84'); // 10.84069
    expect(money(1234.56)).toBe('£1,084.56');
    expect(moneyParts(12.34)).toEqual({ before: '£', int: '10', cents: '84', after: '' });
    expect(moneyShort(100)).toBe('£87.85');
    expect(moneyShort(200)).toBe('£175.70');
  });

  it('uses the active language for separators, whatever the currency', async () => {
    __applyCurrencyAnswer(ANSWER);
    await applyEnabledLanguages(['sv', 'da']);
    await setLocale('sv');
    expect(plain(money(1234.56))).toBe('13 596 kr');
    __setCurrency('GBP');
    expect(plain(money(1234.56))).toBe('£1 084,56');
    await setLocale('da');
    __setCurrency('DKK');
    expect(plain(money(1234.56))).toBe('9.215 kr');
  });

  it('never rounds a real price or discount down to nothing', () => {
    __applyCurrencyAnswer(ANSWER);
    expect(plain(money(0.03))).toBe('1 kr'); // 0.33 kr
    expect(plain(money(0))).toBe('0 kr');
    expect(toDisplayAmount(-0.03)).toBe(-1);
  });

  it('keeps the charged amount in euros, to the cent, and offers it as the note', async () => {
    __applyCurrencyAnswer(ANSWER);
    expect(moneyCharged(12.34)).toBe('€12.34');
    expect(chargedNote(12.34)).toBe('€12.34');
    expect(CURRENCY).toBe('EUR');
    await applyEnabledLanguages(['sv']);
    await setLocale('sv');
    expect(plain(moneyCharged(1234.56))).toBe('1 234,56 €');
  });

  it('is euros again, with no note, once the visitor picks EUR', () => {
    __applyCurrencyAnswer(ANSWER);
    __setCurrency('EUR');
    expect(money(12.34)).toBe('€12.34');
    expect(chargedNote(12.34)).toBeNull();
  });
});
