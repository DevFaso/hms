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
  1600: 1219,
  1680: 1299,
  1760: 1379,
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

/**
 * Sets the width of the text of `doc`.
 *
 * « The page font » is Inter, which the portal loads from the network and a spec does not: a
 * spec's text is in the fallback font of the machine it runs on (narrower than Inter on
 * Windows, wider on Linux). Since QA r117 a word is never cut to make a list fit
 * (`desktop-fit.absorb`), so whether a list fits follows the width of its words: the page-font
 * pass spaces the glyphs so that a sample of the lists' own words is as wide as it is in Inter
 * ({@link PAGE_FONT_SAMPLE_WIDTH}), on every machine. « A wider font » is a fifth of an em per
 * glyph on top of the machine's font, as before.
 */
export function useFont(doc: Document, font: Font): void {
  const style = doc.createElement('style');
  if (font === 'the page font') {
    const spacing = (PAGE_FONT_SAMPLE_WIDTH - fontSampleWidth(doc)) / (FONT_SAMPLE.length * 16);
    style.textContent = `* { letter-spacing: ${Math.round(spacing * 10000) / 10000}em !important; }`;
  } else {
    style.textContent = '* { letter-spacing: 0.2em !important; }';
  }
  doc.head.appendChild(style);
}

function overlap(a: DOMRect, b: DOMRect): boolean {
  return a.left < b.right - 0.5 && b.left < a.right - 0.5 && a.top < b.bottom && b.top < a.bottom;
}

/** The rows of `table` that are measured cell by cell: those with no merged cell. */
function plainRows(table: HTMLTableElement): HTMLTableCellElement[][] {
  return Array.from(table.rows)
    .map((row) => Array.from(row.cells))
    .filter((cells) => cells.length >= 2 && !cells.some((c) => c.colSpan > 1));
}

const cellName = (cell: Element): string => (cell.textContent ?? '').trim().slice(0, 30);

/**
 * What a list that scrolls sideways is excused: the table is wider than its box, and so a cell is
 * under the pinned last column until the reader scrolls. Empty when the list fits.
 */
export function listOverflowProblems(scroller: HTMLElement): string[] {
  const table = scroller.querySelector('table')!;
  const problems: string[] = [];
  const width = Math.round(table.getBoundingClientRect().width);
  if (width > scroller.clientWidth + 1) {
    problems.push(`the table is ${width} px wide in a box of ${scroller.clientWidth} px`);
  }
  for (const cells of plainRows(table)) {
    const last = cells.at(-1)!.getBoundingClientRect();
    for (const cell of cells.slice(0, -1)) {
      if (overlap(cell.getBoundingClientRect(), last)) {
        problems.push(`« ${cellName(cell)} » is under the last column`);
      }
    }
  }
  return problems;
}

/**
 * What no list is excused, whether it fits or scrolls sideways (review of #1824: the specs asked
 * nothing of a list at a width where it scrolls, so a word or a button out of its cell passed
 * there, 1024 px included): what a cell holds stays inside it, and every button of a row is
 * inside the row's last cell. Empty when every cell holds its own.
 */
export function cellContainmentProblems(scroller: HTMLElement): string[] {
  const table = scroller.querySelector('table')!;
  const problems: string[] = [];
  for (const cells of plainRows(table)) {
    const last = cells.at(-1)!.getBoundingClientRect();
    // What a cell holds stays inside it (a word that cannot break would run under the next cell).
    for (const cell of cells) {
      if (cell.scrollWidth > cell.clientWidth + 1) {
        problems.push(`« ${cellName(cell)} » runs out of its cell`);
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

/** What is wrong with the list in `scroller` (a box holding one table); empty when all of it is on screen. */
export function listLayoutProblems(scroller: HTMLElement): string[] {
  return [...listOverflowProblems(scroller), ...cellContainmentProblems(scroller)];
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

const FONT_SAMPLE = 'Paracétamol Amoxicilline Partiellement payée Établissement 0123456789';
/** The width of {@link FONT_SAMPLE} at 16 px in Inter, the page's font (measured in the app). */
const PAGE_FONT_SAMPLE_WIDTH = 552.7;

/** The width of {@link FONT_SAMPLE} at 16 px in the font the specs run in, in `doc`. */
function fontSampleWidth(doc: Document): number {
  const probe = doc.createElement('span');
  probe.textContent = FONT_SAMPLE;
  probe.style.cssText =
    'position:absolute;visibility:hidden;white-space:nowrap;font-size:16px;letter-spacing:0';
  doc.body.appendChild(probe);
  const width = probe.getBoundingClientRect().width;
  probe.remove();
  return width;
}

/**
 * QA r117 (dev, 1440 px): « Paracétamo / l 500 mg ». The words under `root` that are cut over
 * two lines, each as `« start | rest »`. A word is a run of text between spaces (ordinary or
 * no-break) and zero-width break opportunities; a line may end after a hyphen or a slash, so
 * the pieces on each side of those are looked at one by one. Asked of the rendered text
 * itself (one rectangle per line a piece takes), whatever the font. Text hidden by a line
 * clamp or `display: none` has no rectangle and is not looked at.
 */
export function splitWords(root: Element): string[] {
  const doc = root.ownerDocument;
  const walker = doc.createTreeWalker(root, NodeFilter.SHOW_TEXT);
  const split: string[] = [];
  for (let node = walker.nextNode(); node; node = walker.nextNode()) {
    // An icon is a ligature name, not text; a reference is one token that may take two lines
    // (`desktop-fit.absorb-token`: the cell says so with `data-token`).
    if (node.parentElement?.closest('.material-symbols-outlined, [data-token]')) continue;
    const text = node.textContent ?? '';
    // A piece ends at a space, a zero-width break, or just after « - » or « / ».
    for (const match of text.matchAll(/[^\s\u00a0\u200b/-]+[/-]*|[/-]+/g)) {
      const range = doc.createRange();
      range.setStart(node, match.index);
      range.setEnd(node, match.index + match[0].length);
      const tops = Array.from(range.getClientRects())
        .filter((rect) => rect.width > 0)
        .map((rect) => Math.round(rect.top));
      if (new Set(tops).size > 1) split.push(`« ${match[0]} » in « ${text.trim().slice(0, 40)} »`);
    }
  }
  return split;
}

/**
 * A number and its unit that are on two lines (« 500 » / « mg »), in the text under `root`.
 * The unit follows its number after a no-break space (shared/pipes/medicine-wrap.pipe.ts).
 */
export function partedUnits(root: Element): string[] {
  const doc = root.ownerDocument;
  const walker = doc.createTreeWalker(root, NodeFilter.SHOW_TEXT);
  const parted: string[] = [];
  for (let node = walker.nextNode(); node; node = walker.nextNode()) {
    const text = node.textContent ?? '';
    for (const match of text.matchAll(/\d[\d\u00a0]*\u00a0[^\s\u200b/]+/g)) {
      const range = doc.createRange();
      range.setStart(node, match.index);
      range.setEnd(node, match.index + match[0].length);
      const tops = Array.from(range.getClientRects())
        .filter((rect) => rect.width > 0)
        .map((rect) => Math.round(rect.top));
      if (new Set(tops).size > 1) parted.push(match[0]);
    }
  }
  return parted;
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
