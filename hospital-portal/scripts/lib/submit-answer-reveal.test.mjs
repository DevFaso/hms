// QA R117-D-02: a save that comes back with clinical alerts shows them in the dialog that stays
// open. In a long form they landed outside the visible part, and focus went past them to Close: the
// prescriber saw a success message and no alert. Every list of clinical alert cards that answers a
// submit sits in a block carrying appRevealOnShow (shared/a11y/reveal-on-show.directive.ts), which
// scrolls it into view and focuses it.
//
// A list that is not the answer to a submit is named below with the reason.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

import { tags, VOID_ELEMENTS } from './html-tags.mjs';
import { templatesIn } from './inline-templates.mjs';

const appDir = join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'src', 'app');

const NOT_AN_ANSWER = {
  'nurse-station/nurse-station.html promptAdvisories()':
    'the cards the dialog opens with, at its top; the dialog itself takes focus',
  'patients/bpa-panel/bpa-panel.component.html cards()':
    'a panel of the patient page, filled when the page loads',
  'pharmacy/dispensing.html selectedPrescription!.allergyAlerts!':
    'shown when a prescription is picked, above the fields still to fill',
  'pharmacy/dispensing.html action.rx.allergyAlerts!':
    'the cards the dialog opens with; the dialog itself takes focus',
  'prescriptions/prescriptions.html review.cards':
    'the recorded dose review, read on the page and not after a submit',
  'shared/allergy-acknowledgement/allergy-hold-dialog.component.ts refusal().cards':
    'its own dialog, opened by the refusal: focus is already in it',
  'shared/allergy-acknowledgement/allergy-review-dialog.component.ts c.cards':
    'loaded when its own dialog opens',
};

/** The card lists of a template: the cards expression and whether a block around it is revealed. */
export function cardLists(html) {
  const open = [];
  const found = [];
  for (const tag of tags(html)) {
    if (tag.type === 'close') {
      const at = open.map((t) => t.name).lastIndexOf(tag.name);
      if (at >= 0) open.length = at;
      continue;
    }
    if (tag.name === 'app-cds-card-list') {
      found.push({
        cards: tag.attrs.get('[cards]') ?? '',
        line: tag.line,
        revealed: [...open, tag].some(
          (t) => t.attrs.has('appRevealOnShow') || t.attrs.has('[appRevealOnShow]'),
        ),
      });
    }
    if (!tag.selfClosing && !VOID_ELEMENTS.has(tag.name)) open.push(tag);
  }
  return found;
}

test('QA R117-D-02: clinical alerts that answer a submit are brought into view', () => {
  const hidden = [];
  const seen = new Set();
  for (const { file, text, lineOffset } of templatesIn(appDir)) {
    const rel = file.replaceAll('\\', '/').split('/src/app/').pop();
    for (const list of cardLists(text)) {
      const key = `${rel} ${list.cards}`;
      seen.add(key);
      if (!list.revealed && !(key in NOT_AN_ANSWER)) {
        hidden.push(`${rel}:${list.line + (lineOffset ?? 0)} ${list.cards}`);
      }
      assert.ok(!(list.revealed && key in NOT_AN_ANSWER), `${key} is revealed: drop its exception`);
    }
  }
  assert.ok(seen.size >= 10, `only ${seen.size} card lists seen: the scan is blind`);
  assert.deepEqual(hidden, [], 'put appRevealOnShow on the block that shows these alerts');
  const stale = Object.keys(NOT_AN_ANSWER).filter((key) => !seen.has(key));
  assert.deepEqual(stale, [], 'exceptions that no longer exist');
});

test('guards: the scan sees the shapes it stops', () => {
  const bare = '<div class="x"><br><app-cds-card-list [cards]="a()" /></div>';
  assert.equal(cardLists(bare)[0].revealed, false);
  const beside = '<div appRevealOnShow></div><div><app-cds-card-list [cards]="a()" /></div>';
  assert.equal(cardLists(beside)[0].revealed, false);
  for (const attr of ['appRevealOnShow', '[appRevealOnShow]="a()"']) {
    const block = `<div ${attr}><h4>t</h4><app-cds-card-list [cards]="a()" /></div>`;
    assert.equal(cardLists(block)[0].revealed, true);
  }
});
