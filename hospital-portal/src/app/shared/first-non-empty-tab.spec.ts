import { firstNonEmptyTab } from './first-non-empty-tab';

describe('firstNonEmptyTab', () => {
  const keys = ['a', 'b', 'c'] as const;

  it('opens the first tab that has rows', () => {
    const counts = { a: 0, b: 0, c: 4 };
    expect(firstNonEmptyTab(keys, (key) => counts[key])).toBe('c');
  });

  it('keeps the first tab when it has rows', () => {
    const counts = { a: 1, b: 9, c: 4 };
    expect(firstNonEmptyTab(keys, (key) => counts[key])).toBe('a');
  });

  it('keeps the first tab when every tab is empty', () => {
    expect(firstNonEmptyTab(keys, () => 0)).toBe('a');
  });
});
