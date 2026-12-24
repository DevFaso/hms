import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';

/**
 * Review of #1802, for every maternity tab: an answer that comes late (after another patient, order or
 * plan was opened, after the same one was opened again, after another list was chosen, after the tab was
 * left) must never touch what the clinician sees or types now. On the labour tab a late save emptied
 * nothing of the first patient's draft (so her observations could be sent for the next), named her
 * alerts and newborns under the next, and painted her refusal on the next one's form; a late lookup from
 * the ward list switched the screen back and emptied what had been typed since.
 *
 * QA R117 RT-G: « Admettre en maternité », then another patient within a few tens of milliseconds, and
 * the admission was not saved: the request ended with the card (`takeUntilDestroyed`). A write is never
 * cut short by what the user opens next: it completes, and its late answer is said.
 *
 * The rule is held by the source of every file of the maternity folder, with no call set aside:
 * every `.subscribe(` is one of
 *  - a SAVE: `const settle = this.late.beginSave(this.<busy flag>, …)` in the same method, and BOTH of
 *    its callbacks are `settle(outcome, () => …)` (`'saved'`, or a choice with `'action-needed'`, on
 *    success; `'failed'` on error). The body runs only while the record and the form the save was sent
 *    from are still the ones open and the tab still on screen;
 *  - a READ: `const <name> = this.late.beginRead(…)` or `beginSharedRead(…)` in the same method, or a
 *    `<name>: StillCurrent` handed to the method by the read it follows from, and BOTH callbacks ask
 *    `<name>()` before they touch anything of the component. Asking « is this patient on screen? » is
 *    not enough: it let through a read from the first opening of a patient opened again (A → B → A).
 * And a busy flag handed to `beginSave` is set nowhere else: the helper holds and releases it. No request
 * is ended with the component (`takeUntil…`), and a file that saves unsubscribes from nothing.
 *
 * Review of #1809:
 *  - a save belongs to the FORM it was sent from, so every way a form opens or closes says so
 *    (`late.draftChanged()`, or `recordChanged()`). The partograph entry form was closed by the template
 *    itself (`entryFormOpen.set(false)`) and opened without a word: an entry saved after Escape closed
 *    and emptied the entry typed since. A closing handler of a template (Escape, `(dismissed)`,
 *    `(cancelled)`, a click on the backdrop) is one call of a function of the component and writes no
 *    state itself; that function says the form changed; and whatever else writes the flag such a
 *    function lowers (the opening, the save that ended in place, a reset) says it too;
 *  - every save names what is read again when its own callbacks did not see to the screen
 *    (`beginSave(busy, reread)`, `null` when it changes nothing shown).
 */
const folder = join(fileURLToPath(new URL('.', import.meta.url)), '..', 'src', 'app', 'maternity');
const tabs = readdirSync(folder)
  // Every source file but the helper itself (it subscribes to nothing; its comments name the call).
  .filter(
    (name) => name.endsWith('.ts') && !name.endsWith('.spec.ts') && name !== 'late-answers.ts',
  )
  .sort();
const sources = new Map(
  tabs.map((name) => [name, readFileSync(join(folder, name), 'utf8').replace(/\r\n/g, '\n')]),
);

/** The index after a string, a template or a comment that starts at `i`, or `i` when none does. */
function skipQuiet(text, i) {
  const two = text.slice(i, i + 2);
  if (two === '//') {
    const end = text.indexOf('\n', i);
    return end < 0 ? text.length : end;
  }
  if (two === '/*') return text.indexOf('*/', i) + 2;
  const quote = text[i];
  if (quote !== "'" && quote !== '"' && quote !== '`') return i;
  for (let j = i + 1; j < text.length; j++) {
    if (text[j] === '\\') j++;
    else if (text[j] === quote) return j + 1;
  }
  throw new Error('unterminated string');
}

/**
 * The argument of the `.subscribe(` whose parenthesis opens at `open`: the text up to its closing
 * parenthesis, and the `next:` and `error:` callbacks of its object literal (their own text only, a
 * subscribe nested inside one stays inside it).
 */
function subscribeArgument(text, open) {
  const starts = [];
  let depth = 0;
  let end = -1;
  // The last character that is code: not a space, not part of a comment.
  let previous = '';
  for (let i = open; i < text.length; i++) {
    const after = skipQuiet(text, i);
    if (after !== i) {
      if (text[i] !== '/') previous = text[i];
      i = after - 1;
      continue;
    }
    const c = text[i];
    const before = previous;
    if (!/\s/.test(c)) previous = c;
    if (c === '(' || c === '{' || c === '[') depth++;
    else if (c === ')' || c === '}' || c === ']') {
      if (--depth === 0) {
        end = i + 1;
        break;
      }
    } else if (depth === 2) {
      const property = /^(next|error):/.exec(text.slice(i, i + 6));
      if (property && (before === '{' || before === ',')) {
        starts.push({ name: property[1], at: i });
      }
    }
  }
  if (end < 0) throw new Error('unbalanced parentheses');
  const callbacks = {};
  starts.forEach((start, n) => {
    callbacks[start.name] = text.slice(start.at, n + 1 < starts.length ? starts[n + 1].at : end);
  });
  return {
    text: text.slice(open, end),
    objectForm: /^\(\s*\{/.test(text.slice(open, end)),
    callbacks,
  };
}

/** Where the class member that encloses `index` starts (two-space member indentation), and its name. */
function enclosingMember(text, index) {
  const members = [
    ...text.slice(0, index).matchAll(/\n {2}(?:private |protected |readonly |async )*(\w+)\(/g),
  ];
  const last = members[members.length - 1];
  return last ? { name: last[1], start: last.index } : { name: null, start: 0 };
}

/** Every `.subscribe(` of a tab, with the helper call it goes through. */
function subscriptions(text) {
  const found = [];
  const call = /\.subscribe\(/g;
  let m;
  while ((m = call.exec(text))) {
    const member = enclosingMember(text, m.index);
    const before = text.slice(member.start, m.index);
    const begun = [
      ...before.matchAll(/const (\w+) = (?:this\.)?late\.begin(Save|Read|SharedRead)\(/g),
    ].pop();
    const handed = /\(\s*(\w+): StillCurrent\b/.exec(before);
    found.push({
      line: text.slice(0, m.index).split('\n').length,
      member: member.name,
      handle: begun ? begun[1] : handed ? handed[1] : null,
      kind: begun ? (begun[2] === 'Save' ? 'save' : 'read') : handed ? 'read' : null,
      ...subscribeArgument(text, m.index + '.subscribe'.length),
    });
  }
  return found;
}

function problems(name, text) {
  const out = [];
  for (const sub of subscriptions(text)) {
    const where = `${name}:${sub.line} (${sub.member})`;
    if (!sub.kind) {
      out.push(`${where}: a subscribe goes through neither beginSave nor beginRead`);
      continue;
    }
    const { next, error } = sub.callbacks;
    if (!sub.objectForm || !next || !error) {
      out.push(`${where}: a subscribe does not give both a next and an error callback`);
      continue;
    }
    if (sub.kind === 'read') {
      for (const [which, callback] of [
        ['success', next],
        ['error', error],
      ]) {
        const touches = callback.indexOf('this.');
        const asks = callback.indexOf(`${sub.handle}()`);
        if (touches >= 0 && (asks < 0 || asks > touches)) {
          out.push(`${where}: the ${which} callback of a read does not ask ${sub.handle}() first`);
        }
      }
      continue;
    }
    const settle = sub.handle;
    const success = new RegExp(
      String.raw`^next:\s*\([^)]*\)\s*=>\s*(?://[^\n]*\n\s*)*${settle}\(([\s\S]*?),\s*\(\)\s*=>`,
    ).exec(next);
    if (!success || !success[1].includes("'saved'") || success[1].includes("'failed'")) {
      out.push(`${where}: the success callback of a save is not ${settle}('saved', …)`);
    }
    if (!new RegExp(String.raw`^error:\s*\([^)]*\)\s*=>\s*${settle}\(\s*'failed',`).test(error)) {
      out.push(`${where}: the error callback of a save is not ${settle}('failed', …)`);
    }
  }
  const flags = new Set(
    [...text.matchAll(/this\.late\.beginSave\(\s*this\.(\w+)[,)]/g)].map((match) => match[1]),
  );
  for (const flag of flags) {
    const set = new RegExp(String.raw`this\.${flag}\.(?:set|update)\(`, 'g');
    let m;
    while ((m = set.exec(text))) {
      const line = text.slice(0, m.index).split('\n').length;
      out.push(`${name}:${line}: the busy flag ${flag} is set outside the helper that holds it`);
    }
  }
  if (
    subscriptions(text).length > 0 &&
    !/\blate = (?:injectLateAnswers|new LateAnswers)\(/.test(text)
  ) {
    out.push(`${name}: the file does not take its late answers from the shared helper`);
  }
  // A request is never ended with the component: its late answer is dropped by the helper, and a write
  // completes whatever is opened next.
  let cut;
  const cuts = /\btakeUntil\w*\(/g;
  while ((cut = cuts.exec(text))) {
    const line = text.slice(0, cut.index).split('\n').length;
    out.push(`${name}:${line}: a request is ended with the component (${cut[0]}…)`);
  }
  if (flags.size > 0 || /late\.beginSave\(/.test(text)) {
    const dropped = /\.unsubscribe\(/g;
    while ((cut = dropped.exec(text))) {
      const line = text.slice(0, cut.index).split('\n').length;
      out.push(`${name}:${line}: a file that saves unsubscribes from a request`);
    }
  }
  return out;
}

/** The templates of the folder, each with the component it belongs to. */
const templates = new Map(
  readdirSync(folder)
    .filter((name) => name.endsWith('.html'))
    .sort()
    .map((name) => [name, readFileSync(join(folder, name), 'utf8').replace(/\r\n/g, '\n')]),
);

/** The text of the class member `member`, from its signature to the brace that closes it. */
function memberBody(text, member) {
  const start = new RegExp(
    String.raw`\n {2}(?:private |protected |readonly |async )*${member}\([^\n]*\{\n`,
  ).exec(text);
  if (!start) return null;
  const end = text.indexOf('\n  }\n', start.index + 1);
  return text.slice(start.index, end < 0 ? text.length : end);
}

/** Whether `member` says the form changed, itself or through a function of the component it calls. */
function saysFormChanged(text, member, seen = new Set()) {
  if (seen.has(member)) return false;
  seen.add(member);
  const body = memberBody(text, member);
  if (!body) return false;
  if (/this\.late\.(?:draftChanged|recordChanged)\(\)/.test(body)) return true;
  return [...body.matchAll(/this\.(\w+)\(/g)].some((call) => saysFormChanged(text, call[1], seen));
}

/** The handlers of a template that close a form: Escape, a dismissal, a click on the backdrop. */
function closingHandlers(template) {
  const found = [];
  const add = (index, event, expression) =>
    found.push({ line: template.slice(0, index).split('\n').length, event, expression });
  const closing = /\((keydown\.escape|keyup\.escape|dismissed|cancelled)\)="([^"]*)"/g;
  let m;
  while ((m = closing.exec(template))) add(m.index, m[1], m[2]);
  const backdrop = /<\w+\b[^<]*?class="[^"]*\bmodal-backdrop\b[^"]*"[^<]*?>/g;
  while ((m = backdrop.exec(template))) {
    const click = /\(click\)="([^"]*)"/.exec(m[0]);
    if (click) add(m.index, 'click on the backdrop', click[1]);
  }
  // A click that lowers a flag in the template is a form closed without its function.
  const lowered = /\(click\)="([^"]*\.set\((?:false|null)\)[^"]*)"/g;
  while ((m = lowered.exec(template))) add(m.index, 'click', m[1]);
  return found;
}

function formProblems(name, template, text) {
  const out = [];
  const closers = new Set();
  for (const handler of closingHandlers(template)) {
    const call = /^\s*(\w+)\(\)\s*(?:;\s*\$event\.stopPropagation\(\)\s*)?$/.exec(
      handler.expression,
    );
    if (!call) {
      out.push(
        `${name}:${handler.line}: a form is closed by the template itself (${handler.event}): ${handler.expression.trim()}`,
      );
      continue;
    }
    closers.add(call[1]);
    if (!saysFormChanged(text, call[1])) {
      out.push(
        `${name}:${handler.line}: ${call[1]}() closes a form (${handler.event}) without late.draftChanged()`,
      );
    }
  }
  // The flags those functions lower are what shows a form: whatever else writes one opens, closes or
  // resets a form too.
  const flags = new Set(
    [...closers].flatMap((closer) =>
      [...(memberBody(text, closer) ?? '').matchAll(/this\.(\w+)\.set\((?:false|null)\)/g)].map(
        (set) => set[1],
      ),
    ),
  );
  const members = [
    ...text.matchAll(/\n {2}(?:private |protected |readonly |async )*(\w+)\([^\n]*\{\n/g),
  ].map((member) => member[1]);
  for (const member of new Set(members)) {
    const body = memberBody(text, member) ?? '';
    for (const flag of flags) {
      if (body.includes(`this.${flag}.set(`) && !saysFormChanged(text, member)) {
        out.push(
          `${name.replace(/\.html$/, '.ts')} (${member}): writes ${flag}, which shows a form, without late.draftChanged()`,
        );
      }
    }
  }
  return out;
}

function saveProblems(name, text) {
  const out = [];
  const begun = /late\.beginSave\(/g;
  let m;
  while ((m = begun.exec(text))) {
    // One argument only: nothing says what is read again when the save's callbacks did not run.
    let depth = 0;
    let commas = 0;
    for (let i = m.index + m[0].length - 1; i < text.length; i++) {
      const after = skipQuiet(text, i);
      if (after !== i) {
        i = after - 1;
        continue;
      }
      const c = text[i];
      if (c === '(' || c === '{' || c === '[') depth++;
      else if (c === ')' || c === '}' || c === ']') {
        if (--depth === 0) break;
      } else if (c === ',' && depth === 1) commas++;
    }
    if (commas === 0) {
      const line = text.slice(0, m.index).split('\n').length;
      out.push(
        `${name}:${line}: a save does not say what is read again after it (beginSave(busy, reread))`,
      );
    }
  }
  return out;
}

const allProblems = (changed = new Map()) => [
  ...[...sources].flatMap(([name, text]) => {
    const now = changed.get(name) ?? text;
    return [...problems(name, now), ...saveProblems(name, now)];
  }),
  ...[...templates].flatMap(([name, template]) => {
    const component = name.replace(/\.html$/, '.ts');
    return formProblems(
      name,
      changed.get(name) ?? template,
      changed.get(component) ?? sources.get(component) ?? '',
    );
  }),
];

/** One tab's source after `change`, which must change it. */
function mutated(name, change) {
  const text = sources.get(name) ?? templates.get(name);
  const next = change(text);
  assert.notEqual(next, text, `the mutation of ${name} changed nothing`);
  return new Map([[name, next]]);
}

test('maternity tabs: every save settles through the helper, every read asks whether it is still wanted', () => {
  assert.deepEqual(allProblems(), []);
});

test('maternity tabs: the scan sees every save and read of the maternity folder', () => {
  const seen = Object.fromEntries(
    [...sources]
      .filter(([, text]) => /\bsubscribe\(/.test(text))
      .map(([name, text]) => {
        const subs = subscriptions(text);
        return [
          name,
          {
            saves: subs.filter((s) => s.kind === 'save').length,
            reads: subs.filter((s) => s.kind === 'read').length,
            all: (text.match(/\bsubscribe\(/g) ?? []).length,
          },
        ];
      }),
  );
  // Pinned: a call the scan stopped seeing, or a new one, changes these numbers.
  assert.deepEqual(seen, {
    'birth-plan-tab.ts': { saves: 3, reads: 1, all: 4 },
    'labor-tab.ts': { saves: 5, reads: 8, all: 13 },
    'maternity-stay.component.ts': { saves: 2, reads: 3, all: 5 },
    'maternity.ts': { saves: 7, reads: 7, all: 14 },
    'postpartum-tab.ts': { saves: 4, reads: 8, all: 12 },
    'prenatal-tab.ts': { saves: 2, reads: 2, all: 4 },
    'ultrasound-tab.ts': { saves: 5, reads: 2, all: 7 },
    'worklist-counts.ts': { saves: 0, reads: 1, all: 1 },
  });
});

test('maternity tabs: the scan refuses a save that skips the helper', () => {
  const direct = mutated('labor-tab.ts', (text) =>
    text.replace(
      /next: \(\) =>\s*settle\('saved', \(\) => \{/,
      "next: () =>\n runNow('saved', () => { this.saving.set(false);",
    ),
  );
  const found = allProblems(direct).join('\n');
  assert.match(found, /\(submitStart\): the success callback of a save is not settle\('saved'/);
  assert.match(found, /the busy flag saving is set outside the helper/);

  const bareError = mutated('birth-plan-tab.ts', (text) =>
    text.replace(/error: \(err: unknown\) =>\s*settle\('failed', \(\) => \{/, 'error: () => {{'),
  );
  assert.match(
    allProblems(bareError).join('\n'),
    /birth-plan-tab\.ts:\d+ \(submitPlan\): the error callback of a save is not settle\('failed'/,
  );

  const notBegun = mutated('ultrasound-tab.ts', (text) =>
    text.replace(
      'const settle = this.late.beginSave(this.cancelBusy, () => this.reloadAfterChange());',
      'const settle = (_: string, body: () => void) => body();',
    ),
  );
  assert.match(
    allProblems(notBegun).join('\n'),
    /ultrasound-tab\.ts:\d+ \(submitCancel\): a subscribe goes through neither/,
  );
});

test('maternity tabs: the scan refuses a read that does not ask whether it is still wanted', () => {
  // The lookup that opens a record from the ward list: it had been set aside as « not a patient read ».
  const lookup = mutated('labor-tab.ts', (text) =>
    text.replace("    const current = this.late.beginRead('open');\n", ''),
  );
  assert.match(
    allProblems(lookup).join('\n'),
    /labor-tab\.ts:\d+ \(openFromWard\): a subscribe goes through neither/,
  );

  // A read that only asks whether the patient is the one shown (the A → B → A hole).
  const shownOnly = mutated('postpartum-tab.ts', (text) =>
    text.replace(
      /(history\([^\n]*\n\s*next: \(list\) => \{\n\s*)if \(!current\(\)\) return;/,
      '$1if (this.patient()?.id !== patientId) return;',
    ),
  );
  assert.match(
    allProblems(shownOnly).join('\n'),
    /postpartum-tab\.ts:\d+ \(loadScreenings\): the success callback of a read does not ask current\(\) first/,
  );

  // The check dropped from the error callback alone.
  const errorUnchecked = mutated('labor-tab.ts', (text) =>
    text.replace(
      /error: \(\) => \{\s*if \(current\(\)\) this\.previousEntries\.set\(\[\]\);\s*\}/,
      'error: () => this.previousEntries.set([])',
    ),
  );
  assert.match(
    allProblems(errorUnchecked).join('\n'),
    /\(loadPreviousEntries\): the error callback of a read does not ask current\(\) first/,
  );

  // A list read with a bare function: nothing says what a failure does, or whether it is still wanted.
  const bare = mutated('birth-plan-tab.ts', (text) =>
    text.replace(
      /source\.subscribe\(\{/,
      'source.subscribe((result) => this.plans.set(result.content)); ({',
    ),
  );
  assert.match(allProblems(bare).join('\n'), /does not give both a next and an error callback/);
});

test('maternity tabs: the scan refuses a write that ends with the component', () => {
  // QA R117 RT-G: the admission cancelled by a change of patient.
  const cancelled = mutated('maternity-stay.component.ts', (text) =>
    text.replace(
      /(admissionType: this\.kind\(\),[\s\S]*?\}\)\n)(\s*)\.subscribe\(/,
      '$1$2.pipe(takeUntilDestroyed(this.destroyRef))\n$2.subscribe(',
    ),
  );
  assert.match(
    allProblems(cancelled).join('\n'),
    /maternity-stay\.component\.ts:\d+: a request is ended with the component \(takeUntilDestroyed\(/,
  );

  const unsubscribed = mutated('maternity.ts', (text) =>
    text.replace(
      'this.referralService.create(form).subscribe({',
      'this.pending?.unsubscribe();\n    this.pending = this.referralService.create(form).subscribe({',
    ),
  );
  assert.match(
    allProblems(unsubscribed).join('\n'),
    /maternity\.ts:\d+: a file that saves unsubscribes from a request/,
  );

  // The page and the stay card had been left out of the scan: a callback of theirs is held too.
  const unchecked = mutated('maternity.ts', (text) =>
    text.replace(
      /(messages\(referralId\)\.subscribe\(\{\n\s*next: \(messages\) => \{\n)\s*if \(!current\(\)\) return;\n/,
      '$1',
    ),
  );
  assert.match(
    allProblems(unchecked).join('\n'),
    /maternity\.ts:\d+ \(loadMessages\): the success callback of a read does not ask current\(\) first/,
  );
});

test('maternity tabs: the scan refuses a form opened or closed without a word to the late answers', () => {
  // Review of #1809: the entry form closed by the template itself.
  const byTemplate = mutated('labor-tab.html', (text) =>
    text.replace(
      '(keydown.escape)="closeEntryForm()"',
      '(keydown.escape)="entryFormOpen.set(false)"',
    ),
  );
  assert.match(
    allProblems(byTemplate).join('\n'),
    /labor-tab\.html:\d+: a form is closed by the template itself \(keydown\.escape\): entryFormOpen\.set\(false\)/,
  );

  const byButton = mutated('labor-tab.html', (text) =>
    text.replace(
      '<button class="btn-secondary" (click)="closeEntryForm()"',
      '<button class="btn-secondary" (click)="entryFormOpen.set(false)"',
    ),
  );
  assert.match(
    allProblems(byButton).join('\n'),
    /labor-tab\.html:\d+: a form is closed by the template itself \(click\)/,
  );

  // The function Escape calls no longer says so.
  const silentClose = mutated('prenatal-tab.ts', (text) =>
    text.replace(
      '  closeReschedule(): void {\n    this.late.draftChanged();\n',
      '  closeReschedule(): void {\n',
    ),
  );
  assert.match(
    allProblems(silentClose).join('\n'),
    /prenatal-tab\.html:\d+: closeReschedule\(\) closes a form \(keydown\.escape\) without late\.draftChanged\(\)/,
  );

  // The opening: the same flag, raised without a word.
  const silentOpen = mutated('labor-tab.ts', (text) =>
    text.replace(
      '    this.late.draftChanged();\n    this.entryFormOpen.set(true);',
      '    this.entryFormOpen.set(true);',
    ),
  );
  assert.match(
    allProblems(silentOpen).join('\n'),
    /labor-tab\.ts \(openEntryForm\): writes entryFormOpen, which shows a form, without late\.draftChanged\(\)/,
  );

  // The save that ended in place and lowers the flag itself.
  const inPlace = mutated('labor-tab.ts', (text) =>
    text.replace(
      '            this.entryForm = {};\n            this.closeEntryForm();',
      '            this.entryForm = {};\n            this.entryFormOpen.set(false);',
    ),
  );
  assert.match(
    allProblems(inPlace).join('\n'),
    /labor-tab\.ts \(submitEntry\): writes entryFormOpen, which shows a form/,
  );
});

test('maternity tabs: the scan refuses a save that does not say what is read again after it', () => {
  const unsaid = mutated('prenatal-tab.ts', (text) =>
    text.replace(
      'this.late.beginSave(this.rescheduleBusy, null)',
      'this.late.beginSave(this.rescheduleBusy)',
    ),
  );
  assert.match(
    allProblems(unsaid).join('\n'),
    /prenatal-tab\.ts:\d+: a save does not say what is read again after it/,
  );
});
