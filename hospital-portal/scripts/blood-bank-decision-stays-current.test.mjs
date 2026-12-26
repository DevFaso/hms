import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';

/**
 * QA r117: the blood-bank panel went on showing « Compatible », with « Délivrer » and « Poser l'unité » active,
 * after the patient's group was corrected; the server refused both, in a toast gone in six seconds.
 *
 * The class: a screen that shows a decision computed before the data it stands on changed. On the blood-bank
 * screen (1) a refusal from the server is never a toast alone: it goes through `refused()`, which keeps it on
 * the screen and reads the open request again; (2) a crossmatch the server invalidated is never printed as
 * compatible, and nothing is offered on it unless an emergency release let the bag out since the mark (the
 * server says so); (3) the verdict is read from the server, never recomputed here.
 */
const read = (path) =>
  readFileSync(fileURLToPath(new URL(`../src/app/transfusion/${path}`, import.meta.url)), 'utf8');
const component = read('transfusion.ts');
const template = read('transfusion.html');

test('a refusal on the blood-bank screen is never shown by a toast alone', () => {
  const toastOnly = component.match(/toast\s*\.error\(\s*refusalReason\(/g) ?? [];
  assert.deepEqual(
    toastOnly,
    [],
    'use this.refused(err, fallbackKey): it stays on screen and re-reads',
  );
});

test('refused() keeps the reason on screen and reads the open request again', () => {
  const body = component.slice(component.indexOf('private refused('));
  const method = body.slice(0, body.indexOf('\n  }'));
  assert.match(method, /this\.refusal\.set\(message\)/);
  assert.match(method, /this\.refreshSelected\(\)/);
});

test('the reason is rendered where the user is: the page, the request panel and the bedside dialog', () => {
  assert.match(template, /<ng-template #refusalBox>[\s\S]*?role="alert"[\s\S]*?<\/ng-template>/);
  const outlets = template.match(/\[ngTemplateOutlet\]="refusalBox"/g) ?? [];
  assert.ok(outlets.length >= 3, `expected the refusal in 3 places, found ${outlets.length}`);
});

test('an invalidated crossmatch is never printed as compatible', () => {
  // The green verdict of a result on file (the crossmatch form's own « Compatible » option is not one).
  const verdicts = [...template.matchAll(/class="xm-ok"/g)];
  assert.ok(verdicts.length > 0);
  for (const verdict of verdicts) {
    const before = template.slice(Math.max(0, verdict.index - 900), verdict.index);
    assert.match(
      before,
      /@if \(xm\.invalidatedAt\)/,
      'read xm.invalidatedAt before printing « Compatible »',
    );
  }
});

test('nothing is offered on a bag whose invalidated crossmatch still blocks it', () => {
  // « Délivrer » and « Poser l'unité » sit in the branch a standing crossmatch opens, never beside the mark.
  const guard = template.indexOf('@if (crossmatchBlocks(u.id)) {');
  assert.ok(guard > 0, 'the actions of a bag are behind crossmatchBlocks(u.id)');
  const otherwise = template.indexOf('} @else {', guard);
  for (const action of ['(click)="issueUnit(u)"', '(click)="openHang(u)"']) {
    const sites = template.split(action).length - 1;
    assert.equal(sites, 1, `${action}: one site`);
    assert.ok(template.indexOf(action) > otherwise, `${action} must be in the @else of the mark`);
    const marked = template.slice(guard, otherwise);
    assert.ok(!marked.includes(action), `${action} is offered on an invalidated crossmatch`);
  }
});

test("a bag released since the mark keeps its bedside start, on the server's word", () => {
  // The server allows the start of a bag an emergency release let out after the mark: the screen must not
  // hide « Poser l'unité » then, and it reads that fact from the crossmatch, it does not derive it.
  const body = component.slice(component.indexOf('crossmatchBlocks(unitId: string)'));
  const method = body.slice(0, body.indexOf('\n  }'));
  assert.match(method, /invalidatedAt/);
  assert.match(method, /!crossmatch\.releasedSinceInvalidation/);
  assert.doesNotMatch(component, /emergencyReleases[\s\S]{0,200}invalidatedAt/);
});

test('the verdict comes from the server: no ABO rule on this screen', () => {
  assert.doesNotMatch(component, /isCompatible\s*\(|aboCompatible|canReceiveFrom/);
});
