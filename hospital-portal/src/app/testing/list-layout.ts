/**
 * QA r117 (RT-G defect 5, RT-H Low 5): a list whose pinned « Actions » column covers « Statut ».
 * What the layout specs of the lists measure, in a screen of a given width
 * (testing/screen-frame.ts): the table fits its box, no cell is under the last column, and every
 * button of a row is inside its own cell.
 */
import { openScreen } from './screen-frame';

/**
 * The room a list gets beside the sidebar, by screen width: 899 px at 1280 (measured in the
 * report) and the same margins above it; ~714 px at 1024 (the r64 figure, styles.scss).
 */
export const PAGE_WIDTH: Readonly<Record<number, number>> = {
  1024: 714,
  1280: 899,
  1366: 985,
  1440: 1059,
  1536: 1155,
  1920: 1539,
};

/** Moves the rendered `host` into a screen `screen` px wide, its page as wide as that screen leaves; returns the document. */
export async function showInScreen(host: HTMLElement, screen: number): Promise<Document> {
  const doc = await openScreen(screen);
  // The page's language, as the app sets it (a long header hyphenates in it).
  doc.documentElement.lang = 'fr';
  host.style.display = 'block';
  host.style.width = `${PAGE_WIDTH[screen]}px`;
  doc.body.appendChild(host);
  // The glyph font is not loaded in a test: its ligature name would be measured as text.
  host.querySelectorAll<HTMLElement>('.material-symbols-outlined').forEach((icon) => {
    if (doc.defaultView!.getComputedStyle(icon).display === 'none') return;
    icon.style.display = 'inline-block';
    icon.style.width = '1em';
    icon.style.height = '1em';
    icon.style.overflow = 'hidden';
  });
  return doc;
}

/**
 * CI caught what a Windows run did not (#1808, twice): the Linux fallback fonts are wider, and a
 * list that fitted by a few pixels here did not fit there. A reader's fonts differ too. Each
 * layout case is run a second time with every glyph a fifth of an em further apart: text about
 * 40 % wider, well past any font the portal meets, so that a fit which depends on the width of
 * the text fails wherever the specs run. (A tenth of an em was not enough: Linux failed by
 * 19 px a case that passed here.)
 */
export const FONTS = ['the page font', 'a wider font'] as const;
export type Font = (typeof FONTS)[number];

/** Widens the text of `doc` for the « wider font » pass; nothing for the page font. */
export function useFont(doc: Document, font: Font): void {
  if (font === 'the page font') return;
  const style = doc.createElement('style');
  style.textContent = '* { letter-spacing: 0.2em !important; }';
  doc.head.appendChild(style);
}

function overlap(a: DOMRect, b: DOMRect): boolean {
  return a.left < b.right - 0.5 && b.left < a.right - 0.5 && a.top < b.bottom && b.top < a.bottom;
}

/** What is wrong with the list in `scroller` (a box holding one table); empty when all of it is on screen. */
export function listLayoutProblems(scroller: HTMLElement): string[] {
  const table = scroller.querySelector('table')!;
  const problems: string[] = [];
  const width = Math.round(table.getBoundingClientRect().width);
  if (width > scroller.clientWidth + 1) {
    problems.push(`the table is ${width} px wide in a box of ${scroller.clientWidth} px`);
  }
  for (const row of Array.from(table.rows)) {
    const cells = Array.from(row.cells);
    if (cells.length < 2 || cells.some((c) => c.colSpan > 1)) continue;
    const last = cells.at(-1)!.getBoundingClientRect();
    for (const cell of cells.slice(0, -1)) {
      if (overlap(cell.getBoundingClientRect(), last)) {
        problems.push(
          `« ${(cell.textContent ?? '').trim().slice(0, 30)} » is under the last column`,
        );
      }
    }
    // What a cell holds stays inside it (a word that cannot break would run under the next cell).
    for (const cell of cells) {
      if (cell.scrollWidth > cell.clientWidth + 1) {
        problems.push(`« ${(cell.textContent ?? '').trim().slice(0, 30)} » runs out of its cell`);
      }
    }
    // Review of #1808: a button that runs out of its own cell covers the cell beside it, although
    // the two cells do not overlap.
    for (const button of Array.from(cells.at(-1)!.querySelectorAll<HTMLElement>('button, a'))) {
      const box = button.getBoundingClientRect();
      if (box.width === 0) continue;
      if (box.left < last.left - 1 || box.right > last.right + 1) {
        const name = button.getAttribute('aria-label') ?? button.textContent?.trim() ?? '';
        problems.push(`the button « ${name.slice(0, 30)} » runs out of its cell`);
      }
    }
  }
  return problems;
}

/**
 * The pieces of text directly in `cell` that are broken over more than one line (an amount's
 * figure cut inside the number). A layout spec asks this, never « how many lines »: a count of
 * lines holds for one font only (CI of #1808: Linux fonts are wider than Windows').
 */
export function brokenPieces(cell: Element): string[] {
  const doc = cell.ownerDocument;
  return Array.from(cell.childNodes)
    .filter((node) => node.nodeType === Node.TEXT_NODE && (node.textContent ?? '').trim() !== '')
    .filter((node) => {
      const range = doc.createRange();
      range.selectNodeContents(node);
      const tops = Array.from(range.getClientRects())
        .filter((rect) => rect.width > 0)
        .map((rect) => Math.round(rect.top));
      return new Set(tops).size > 1;
    })
    .map((node) => (node.textContent ?? '').trim());
}

/**
 * The least width the table in `scroller` can take (every column at its floor), in pixels. Under
 * the box's width, the list fits; the difference is the room to spare, and with pixel floors
 * (`desktop-fit.absorb`) it is the same in every font.
 */
export function leastWidth(scroller: HTMLElement): number {
  const table = scroller.querySelector<HTMLElement>('table')!;
  const before = table.style.cssText;
  table.style.width = '0';
  table.style.minWidth = '0';
  const width = Math.ceil(table.getBoundingClientRect().width);
  table.style.cssText = before;
  return width;
}
