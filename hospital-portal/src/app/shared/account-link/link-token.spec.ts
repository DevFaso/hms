import { convertToParamMap } from '@angular/router';

import { linkToken } from './link-token';

describe('linkToken: the token of an account link', () => {
  it('is read from the URL fragment', () => {
    expect(linkToken({ fragment: 'token=abc-123_x', queryParamMap: convertToParamMap({}) })).toBe(
      'abc-123_x',
    );
  });

  it('prefers the fragment over an older query string', () => {
    expect(
      linkToken({ fragment: 'token=new', queryParamMap: convertToParamMap({ token: 'old' }) }),
    ).toBe('new');
  });

  it('still reads a link sent before, with the token in the query', () => {
    expect(linkToken({ fragment: null, queryParamMap: convertToParamMap({ token: 'old' }) })).toBe(
      'old',
    );
  });

  it('D-SMS-5: drops the punctuation a phone took into a texted link, never a token character', () => {
    const read = (fragment: string) =>
      linkToken({ fragment, queryParamMap: convertToParamMap({}) });
    expect(read('token=Ab3dE9.')).toBe('Ab3dE9');
    expect(read('token=Ab3dE9). ')).toBe('Ab3dE9');
    expect(read('token=Ab3dE9%C2%BB')).toBe('Ab3dE9');
    // An older token may end with `-` or `_`: those stay.
    expect(read('token=abc-123_')).toBe('abc-123_');
    expect(read('token=abc-123-.')).toBe('abc-123-');
    expect(linkToken({ fragment: null, queryParamMap: convertToParamMap({ token: 'old,' }) })).toBe(
      'old',
    );
    expect(read('token=...')).toBe('');
  });

  it('is empty when the link carries none', () => {
    expect(linkToken({ fragment: 'other=1', queryParamMap: convertToParamMap({}) })).toBe('');
    expect(linkToken({ queryParamMap: convertToParamMap({}) })).toBe('');
  });
});
