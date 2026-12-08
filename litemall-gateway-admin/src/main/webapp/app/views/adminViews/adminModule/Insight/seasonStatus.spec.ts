import { describe, expect, it } from '@jest/globals';

import { seasonStatusLine } from './seasonFormat';

const KEYS = ['autumn', 'spring', 'summer', 'winter'];

describe('seasonStatusLine', () => {
  it('says nothing when the status could not be read', () => {
    expect(seasonStatusLine(null)).toBeNull();
    expect(seasonStatusLine(undefined)).toBeNull();
    expect(seasonStatusLine({})).toBeNull();
    expect(seasonStatusLine({ reason: 'something-new' })).toBeNull();
  });

  it('names the served page and the seasons still without one', () => {
    const line = seasonStatusLine(
      {
        reason: 'calendar',
        autoSwitch: true,
        calendarSeason: 'winter',
        servedPage: { id: 9, name: 'Winter Deals' },
        pagesBySeason: { winter: [{ id: 9 }], autumn: [{ id: 5 }] },
      },
      KEYS,
    );
    expect(line?.tone).toBe('ok');
    expect(line?.text).toBe(
      'Today is in the winter window; the storefront shows "Winter Deals" (#9). No active page yet for: spring, summer.',
    );
  });

  it('adds no missing note when every season has a page', () => {
    const line = seasonStatusLine(
      { reason: 'calendar', calendarSeason: 'winter', servedPage: { id: 9 }, pagesBySeason: { winter: [{ id: 9 }] } },
      ['winter'],
    );
    expect(line?.text).toBe('Today is in the winter window; the storefront shows "page 9" (#9).');
  });

  it('warns when the current season has no page', () => {
    const line = seasonStatusLine({ reason: 'no_page_for_season', calendarSeason: 'winter', servedPage: null }, KEYS);
    expect(line?.tone).toBe('warn');
    expect(line?.text).toContain('no active season page has its product rail set to winter');
    expect(line?.text).toContain('shows no season');
  });

  it('warns when no window contains today', () => {
    expect(seasonStatusLine({ reason: 'no_season_today' })?.tone).toBe('warn');
  });

  it('with the switch off, names the page shown and what the calendar says', () => {
    const line = seasonStatusLine({ reason: 'switch_off', calendarSeason: 'winter', servedPage: { id: 5, name: 'Autumns Deal' } });
    expect(line?.tone).toBe('info');
    expect(line?.text).toBe(
      'Automatic season switch is off: the storefront shows the last activated season page, "Autumns Deal" (#5). By the calendar today is winter.',
    );
  });

  it('with the switch off and no page, says no season', () => {
    expect(seasonStatusLine({ reason: 'switch_off', servedPage: null })?.text).toBe(
      'Automatic season switch is off: the storefront shows no season (no active season page).',
    );
  });
});
