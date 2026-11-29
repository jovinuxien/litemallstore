import React from 'react';
import { render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { Provider } from 'react-redux';

import store from 'app/config/store';
import { IGood } from 'app/shared/model/product/product.model';

import ProductCard from './ProductCard';

/**
 * `eu_flag` on the results grid.
 *
 * The search hit still carries the flag, but since 2026-11-29 (user decision) a
 * card never shows it: where the stock sits is an admin-side fact (Goods list in
 * the admin site). The product page and the checkout keep their own origin lines.
 */
const card = (product: Partial<IGood> & Record<string, unknown>): void => {
  render(
    <Provider store={store}>
      <MemoryRouter>
        <ProductCard product={product as IGood} />
      </MemoryRouter>
    </Provider>
  );
};

const BASE = { id: 1, name: 'Garden shears', picUrl: '/x.jpg', retailPrice: 19.9, counterPrice: 19.9 };

describe('EU stock on a product card', () => {
  it.each([{ eu_flag: 1 }, { eu_flag: '1' }, { euFlag: 1 }, { eu_flag: 0 }, {}])('renders no EU stock chip for %j', flags => {
    card({ ...BASE, ...flags });
    expect(screen.queryByText('EU stock')).toBeNull();
    expect(document.querySelector('.lm-card__eustock')).toBeNull();
  });

  it('leaves the offer chips alone', () => {
    card({ ...BASE, eu_flag: 1, hot: true, coupon_flag: 1 });
    expect(screen.getByText('Limited time deal')).toBeTruthy();
    expect(screen.getByText('Coupon')).toBeTruthy();
  });
});
