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
 * Reviews of #1809. What a late answer must never do is act on ANOTHER record; for the same record
 * a save ends as it always did. The source is held to each part of that:
 *  1. the REQUEST owns the busy flag: `beginSave(busy, form, reread)` takes it, the answer releases it,
 *     and nothing else does (no `.set(` on it anywhere, and no helper call that frees the buttons of a
 *     form dismissed: Escape, reopen, Save posted the partograph entry twice);
 *  2. the RECORD decides what is shown and owns the reads. Every save names what is read again when
 *     its body did not run (`reread`; `null`, with a comment that says why, when it changes nothing
 *     shown). A function that empties what a read fills (a list whose patient was cleared, a thread
 *     closed) drops the read still on its way (`late.dropRead(kind)`), starts another itself, or
 *     changes the record: the answer for a patient cleared since filled the table again;
 *  3. the FORM a save is sent from, one per form (`readonly <form>Scope = this.late.form(target,
 *     content)`), or `null` for a button of a row or a card. Fourth review: a save whose body was
 *     skipped once its dialog had been dismissed left the dialog, opened again on the same row, with
 *     the values from before the save and its Save enabled. The body now runs for the same record
 *     whatever was done with the dialog, and the helper only needs to know what the form is open on:
 *      - `target` reads it from the state of the component (the flag that shows the form, the row
 *        it edits), so that nothing has to be said when a form closes;
 *      - whatever raises one of those signals says the form opened, once its fields are filled
 *        (`this.<form>Scope.opened()`, after the last assignment): what is typed after that is the
 *        user's, and is not discarded by a save sent before it;
 *      - a form that edits a row refuses to be sent while it is stale: every save sent from it asks
 *        first (`this.late.refuses(this.<form>Scope)`), which says why. Its button is not disabled
 *        for it (silent-disabled-submit.test.mjs: a disabled button hides why);
 *      - the success of a save sent from a form closes that form, as it always did, or is listed
 *        below with the reason it does not (KEEPS_ITS_FORM_OPEN);
 *      - a patient picked in a template (`(selectedChange)`) changes what a form is open on (the
 *        patient is part of its target), the record, or what is read.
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

/** The arguments of the call whose parenthesis opens at `open`, each trimmed. */
function callArguments(text, open) {
  const parts = [];
  let depth = 0;
  let from = open + 1;
  for (let i = open; i < text.length; i++) {
    const after = skipQuiet(text, i);
    if (after !== i) {
      i = after - 1;
      continue;
    }
    const c = text[i];
    if (c === '(' || c === '{' || c === '[') depth++;
    else if (c === ')' || c === '}' || c === ']') {
      if (--depth === 0) {
        parts.push(text.slice(from, i));
        break;
      }
    } else if (c === ',' && depth === 1) {
      parts.push(text.slice(from, i));
      from = i + 1;
    }
  }
  return parts.map((part) => part.replace(/^(?:\s|\/\/[^\n]*\n)+/, '').trim()).filter(Boolean);
}

/** The class members of a source: `{ name, body }`. */
function membersOf(text) {
  return [
    ...new Set(
      [...text.matchAll(/\n {2}(?:private |protected |readonly |async )*(\w+)\([^\n]*\{\n/g)].map(
        (member) => member[1],
      ),
    ),
  ].map((name) => ({ name, body: memberBody(text, name) ?? '' }));
}

/** Whether `member` reaches a call that matches `call`, itself or through a function it calls. */
function reaches(text, member, call, seen = new Set()) {
  if (seen.has(member)) return false;
  seen.add(member);
  const body = memberBody(text, member);
  if (!body) return false;
  if (call.test(body)) return true;
  return [...body.matchAll(/this\.(\w+)\(/g)].some((next) => reaches(text, next[1], call, seen));
}

/** The forms of a component: `readonly <form>Scope = this.late.form(target, content)`. */
function formScopes(text) {
  const declared = /\n {2}(?:private )?readonly (\w+Scope) = this\.late\.form\(/g;
  const found = [];
  let m;
  while ((m = declared.exec(text))) {
    const [target, content] = callArguments(text, m.index + m[0].length - 1);
    found.push({
      name: m[1],
      target: target ?? '',
      content: content ?? null,
      // The state the target is read from: the flag that shows the form, the row it is open on.
      signals: [...(target ?? '').matchAll(/this\.(\w+)\(\)/g)].map((read) => read[1]),
      // A form that only ever creates: `shown ? NEW_TARGET… : null`.
      createsOnly:
        /^\(\)\s*=>\s*\(?[^?]*\?\s*(?:NEW_TARGET|`\$\{NEW_TARGET\}[^`]*`)\s*:\s*null\s*\)?$/.test(
          target ?? '',
        ),
    });
  }
  return found;
}

/**
 * The successes that do not close the form they were sent from, each with its reason. Every other
 * save sent from a form ends, for the same record, by closing that form as it always did.
 */
const KEEPS_ITS_FORM_OPEN = new Map([
  [
    'maternity.ts sendMessage',
    'the message box of a referral detail stays open for the next message; it is emptied of the text that was sent',
  ],
]);

function formProblems(name, template, text) {
  const out = [];
  const component = name.replace(/\.html$/, '.ts');
  const members = membersOf(text);
  const subs = subscriptions(text);
  const listed = new Set();
  for (const scope of formScopes(text)) {
    if (scope.signals.length === 0) {
      out.push(
        `${component}: the form ${scope.name} does not say what it is open on from the state of the component`,
      );
      continue;
    }
    if (scope.content) {
      for (const { name: member, body } of members) {
        const raised = scope.signals.find((signal) =>
          new RegExp(String.raw`this\.${signal}\.set\((?!(?:false|null)\))`).test(body),
        );
        if (!raised) continue;
        const said = body.lastIndexOf(`this.${scope.name}.opened()`);
        if (said < 0) {
          out.push(
            `${component} (${member}): raises ${raised}, which shows the form of ${scope.name}, and does not say it opened (this.${scope.name}.opened())`,
          );
        } else if (/\n\s*this\.\w+(?:\.\w+)* = /.test(body.slice(said))) {
          out.push(
            `${component} (${member}): says the form of ${scope.name} opened before its fields are filled`,
          );
        }
      }
    }
    const closes = new RegExp(
      String.raw`this\.(?:${scope.signals.join('|')})\.set\((?:false|null)\)`,
    );
    for (const sub of subs) {
      if (sub.kind !== 'save' || !sub.callbacks.next) continue;
      const body = members.find((m) => m.name === sub.member)?.body ?? '';
      const begun = /late\.beginSave\(/.exec(body);
      const given = begun ? callArguments(body, begun.index + begun[0].length - 1) : [];
      if (given[1] !== `this.${scope.name}`) continue;
      // A form that edits a row is not sent while stale: its submit asks, before it begins the save.
      if (
        scope.content &&
        !scope.createsOnly &&
        !body.slice(0, begun.index).includes(`this.late.refuses(this.${scope.name})`)
      ) {
        out.push(
          `${component}:${sub.line} (${sub.member}): the form of ${scope.name} edits a row and its save does not refuse it while stale (this.late.refuses(this.${scope.name}))`,
        );
      }
      const next = sub.callbacks.next;
      const settled = callArguments(next, next.indexOf(`${sub.handle}(`) + sub.handle.length);
      const success = settled[1] ?? '';
      const closed =
        closes.test(success) ||
        [...success.matchAll(/this\.(\w+)\(/g)].some((call) => reaches(text, call[1], closes));
      const key = `${component} ${sub.member}`;
      if (KEEPS_ITS_FORM_OPEN.has(key)) listed.add(key);
      if (!closed && !KEEPS_ITS_FORM_OPEN.has(key)) {
        out.push(
          `${component}:${sub.line} (${sub.member}): the success of a save sent from ${scope.name} does not close its form as it always did, and is not listed with a reason`,
        );
      }
      if (closed && KEEPS_ITS_FORM_OPEN.has(key)) {
        out.push(`${component} (${sub.member}): listed as keeping its form open, and closes it`);
      }
    }
  }
  for (const key of KEEPS_ITS_FORM_OPEN.keys()) {
    if (key.startsWith(`${component} `) && !listed.has(key)) {
      out.push(`${key}: listed as keeping its form open, and no such save is sent from a form`);
    }
  }
  return out;
}

function saveProblems(name, text) {
  const out = [];
  const scopes = new Set(formScopes(text).map((scope) => scope.name));
  const begun = /late\.beginSave\(/g;
  let m;
  while ((m = begun.exec(text))) {
    const line = text.slice(0, m.index).split('\n').length;
    const given = callArguments(text, m.index + m[0].length - 1);
    if (given.length !== 3) {
      out.push(
        `${name}:${line}: a save does not name its busy flag, its form and what is read again (beginSave(busy, form, reread))`,
      );
      continue;
    }
    // A save that names nothing to read again says why, in the comment above it.
    if (given[2] === 'null') {
      const above = text.slice(0, text.lastIndexOf('\n', m.index)).split('\n').pop() ?? '';
      if (!/^\s*\/\//.test(above)) {
        out.push(
          `${name}:${line}: a save reads nothing again after it (reread null) and no comment above it says why`,
        );
      }
    }
    const scope = /^this\.(\w+)$/.exec(given[1])?.[1];
    if (given[1] !== 'null' && !(scope && scopes.has(scope))) {
      out.push(`${name}:${line}: the form of a save is not a form of the component (${given[1]})`);
    }
  }
  // 1. Nothing but the answer of a request (or a change of record) frees the buttons, and a form
  // says nothing when it closes: what it is open on is read from the component.
  const freed = /\b(?:late|\w+Scope)\.(draft\w*|changed|release\w*|free\w*)\(/g;
  while ((m = freed.exec(text))) {
    const line = text.slice(0, m.index).split('\n').length;
    out.push(
      `${name}:${line}: ${m[1]}() is not a call of the helper (a request, the record, what a form is open on)`,
    );
  }
  return out;
}

/** The signals the callbacks of a read set: a list, its loading mark. */
function filledByReads(text) {
  const fed = new Set();
  for (const { body } of membersOf(text)) {
    const reads = /late\.begin(?:Shared)?Read\(/.test(body) || /: StillCurrent\b/.test(body);
    const at = body.indexOf('.subscribe(');
    if (!reads || at < 0) continue;
    for (const set of body.slice(at).matchAll(/this\.(\w+)\.set\(/g)) fed.add(set[1]);
  }
  return fed;
}

/**
 * 2. What a read fills is emptied, outside the read's own callbacks, only by a function that drops the
 * read still on its way, starts another itself, or changes the record.
 */
function resetProblems(name, text) {
  const out = [];
  const members = membersOf(text);
  const fed = filledByReads(text);
  for (const { name: member, body } of members) {
    const at = body.indexOf('.subscribe(');
    const own = at < 0 ? body : body.slice(0, at);
    const emptied = [...own.matchAll(/this\.(\w+)\.set\((?:\[\]|null|undefined)\)/g)]
      .map((set) => set[1])
      .filter((signal) => fed.has(signal));
    if (emptied.length === 0) continue;
    const settled =
      /late\.begin(?:Shared)?Read\(/.test(body) ||
      reaches(text, member, /late\.(?:dropRead|recordChanged)\(/);
    if (!settled) {
      out.push(
        `${name} (${member}): empties ${[...new Set(emptied)].join(', ')}, which a read fills, and leaves the read on its way`,
      );
    }
  }
  return out;
}

/**
 * 2, second review of #1809: the rows on screen are those of what is selected NOW. A read that fails
 * only said so and stopped its loading mark: patient A's referrals, and their pages, stayed in the
 * table under patient B, whose read had failed. For every signal the success of a read fills and its
 * failure leaves as it was:
 *  - a list (a shared read): every function that changes WHOSE rows they are (it sets a signal the
 *    read builds its request from: a patient, a mode, a filter, a worklist; a page number is the same
 *    rows' and is set aside) empties it before the request;
 *  - a record (a read of the open patient): the function that changes the record empties it.
 */
function staleRowProblems(name, text) {
  const out = [];
  const members = membersOf(text);
  const bodyOf = (member) => members.find((m) => m.name === member)?.body ?? '';
  const own = (body) => {
    const at = body.indexOf('.subscribe(');
    return at < 0 ? body : body.slice(0, at);
  };
  const setsIn = (code) => [...code.matchAll(/this\.(\w+)\.set\(/g)].map((m) => m[1]);
  // What a callback sets, itself or in a function of the component it hands its answer to.
  const setsOf = (code) =>
    new Set([
      ...setsIn(code),
      ...[...code.matchAll(/this\.(\w+)\(/g)].flatMap((call) => setsIn(bodyOf(call[1]))),
    ]);
  // A mark (loading, failed) is only ever set to true or false: it is not rows.
  const isMark = (signal) =>
    [...text.matchAll(new RegExp(String.raw`this\.${signal}\.set\(([^)]*)\)`, 'g'))].every((m) =>
      /^(?:true|false)$/.test(m[1].trim()),
    );
  // Set anew whatever the branch taken: a statement of the function itself, beside its change of
  // record when it makes one and never inside a narrower `if`, or of a function it calls there.
  const empties = (member, signal, seen = new Set()) => {
    if (seen.has(member)) return false;
    seen.add(member);
    const body = bodyOf(member);
    const indent = /\n( +)this\.late\.recordChanged\(\);/.exec(body)?.[1] ?? '    ';
    if (new RegExp(String.raw`\n${indent}this\.${signal}\.set\(`).test(body)) return true;
    return [...body.matchAll(new RegExp(String.raw`\n${indent}this\.(\w+)\(`, 'g'))].some((call) =>
      empties(call[1], signal, seen),
    );
  };
  const changesRecord = members.filter(({ body }) => /this\.late\.recordChanged\(\)/.test(body));
  const callersOf = (member) =>
    members.filter(
      ({ name: caller, body }) => caller !== member && body.includes(`this.${member}(`),
    );

  for (const sub of subscriptions(text)) {
    const { next, error } = sub.callbacks;
    if (sub.kind !== 'read' || !next || !error) continue;
    // QA r117: rows emptied under a condition are not emptied, with one form recognised: the view
    // key (`if (view !== this.rowsView) this.rows.set([])`), where the rows of another choice go and
    // those of the same one stay as stale. Any other one-line `if (…) this.x.set(…)` is set aside.
    const failed = setsOf(
      error.replace(/\bif \(([^\n]*)\) this\.\w+\.set\([^\n]*\);/g, (statement, condition) =>
        /^\w+ !== this\.\w+$/.test(condition.trim()) ? statement : '',
      ),
    );
    const left = [...setsOf(next)].filter((signal) => !failed.has(signal) && !isMark(signal));
    if (left.length === 0) continue;
    const before = own(bodyOf(sub.member));
    const ofRecord = /late\.beginRead\(/.test(before) || /: StillCurrent\b/.test(before);
    for (const signal of left) {
      if (ofRecord) {
        for (const change of changesRecord) {
          const callers = callersOf(change.name);
          const emptied =
            empties(change.name, signal) ||
            (callers.length > 0 && callers.every((caller) => empties(caller.name, signal)));
          if (!emptied) {
            out.push(
              `${name} (${change.name}): changes the record and leaves ${signal}, which a failed read of ${sub.member} does not empty`,
            );
          }
        }
        continue;
      }
      const mine = setsOf(bodyOf(sub.member));
      const selection = [...before.matchAll(/this\.(\w+)\(\)/g)]
        .map((m) => m[1])
        .filter((chosen) => !mine.has(chosen) && !/page/i.test(chosen));
      for (const { name: member, body } of members) {
        // Before anything was read there is nothing to empty.
        if (member === sub.member || member === 'ngOnInit') continue;
        const chosen = selection.filter((s) => own(body).includes(`this.${s}.set(`));
        if (chosen.length > 0 && !empties(member, signal)) {
          out.push(
            `${name} (${member}): changes ${[...new Set(chosen)].join(', ')} and leaves ${signal}, which a failed read of ${sub.member} does not empty`,
          );
        }
      }
    }
  }
  return [...new Set(out)];
}

/**
 * Third review of #1809: what a read fills, patched from the answer of a save while a read of it was
 * still on its way: the read, asked before the save, put it back as it was (a message sent was gone
 * from its thread). A save that patches what a read fills also asks for that read again.
 */
function savedButShownUnsavedProblems(name, text) {
  const out = [];
  const members = membersOf(text);
  const bodyOf = (member) => members.find((m) => m.name === member)?.body ?? '';
  const subs = subscriptions(text);
  // What each read fills, itself or through a function it hands its answer to.
  const readers = new Map();
  for (const sub of subs) {
    if (sub.kind !== 'read' || !sub.callbacks.next) continue;
    const code = [
      sub.callbacks.next,
      ...[...sub.callbacks.next.matchAll(/this\.(\w+)\(/g)].map((call) => bodyOf(call[1])),
    ].join('\n');
    for (const set of code.matchAll(/this\.(\w+)\.set\(/g)) {
      if (!readers.has(set[1])) readers.set(set[1], new Set());
      readers.get(set[1]).add(sub.member);
    }
  }
  for (const sub of subs) {
    if (sub.kind !== 'save' || !sub.callbacks.next) continue;
    const where = `${name}:${sub.line} (${sub.member})`;
    const next = sub.callbacks.next;
    const called = [...next.matchAll(/this\.(\w+)\(/g)].map((call) => call[1]);
    const code = [next, ...called.map((callee) => bodyOf(callee))].join('\n');
    for (const patch of code.matchAll(/this\.(\w+)\.(?:set|update)\(/g)) {
      const filledBy = readers.get(patch[1]);
      if (!filledBy) continue;
      const asksAgain = [...code.matchAll(/this\.(\w+)\(/g)].some((call) =>
        [...filledBy].some(
          (reader) =>
            call[1] === reader || reaches(text, call[1], new RegExp(String.raw`this\.${reader}\(`)),
        ),
      );
      if (!asksAgain) {
        out.push(
          `${where}: patches ${patch[1]}, which a read fills, and does not ask for that read again if it is on its way`,
        );
      }
    }
  }
  return [...new Set(out)];
}

/** 3. A patient picked in a template changes what a form is open on, the record, or what is read. */
function pickerProblems(name, template, text) {
  const out = [];
  const targets = formScopes(text).map((scope) => scope.target);
  for (const picked of template.matchAll(/\(selectedChange\)="\s*(\w+)\(\$event\)\s*"/g)) {
    // The patient of a form is part of what the form is open on.
    const retargets = [
      ...(memberBody(text, picked[1]) ?? '').matchAll(/this\.(\w+)\.patientId = /g),
    ].some((set) => targets.some((target) => target.includes(`this.${set[1]}.patientId`)));
    const settled =
      retargets ||
      reaches(text, picked[1], /late\.(?:recordChanged|dropRead|begin(?:Shared)?Read)\(/);
    if (!settled) {
      const line = template.slice(0, picked.index).split('\n').length;
      out.push(
        `${name}:${line}: ${picked[1]}() picks another patient and changes neither what a form is open on, the record nor a read`,
      );
    }
  }
  return out;
}

const allProblems = (changed = new Map()) => [
  ...[...sources].flatMap(([name, text]) => {
    const now = changed.get(name) ?? text;
    return [
      ...problems(name, now),
      ...saveProblems(name, now),
      ...resetProblems(name, now),
      ...staleRowProblems(name, now),
      ...savedButShownUnsavedProblems(name, now),
    ];
  }),
  ...[...templates].flatMap(([name, template]) => {
    const component = name.replace(/\.html$/, '.ts');
    const now = changed.get(name) ?? template;
    const source = changed.get(component) ?? sources.get(component) ?? '';
    return [...formProblems(name, now, source), ...pickerProblems(name, now, source)];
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
      'const settle = this.late.beginSave(this.cancelBusy, this.cancelScope, () =>\n      this.reloadAfterChange(),\n    );',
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

test('maternity tabs: the scan holds every form to what it is open on, and its save to closing it', () => {
  // What the form is open on is read from the component, not asserted.
  const fixed = mutated('labor-tab.ts', (text) =>
    text.replace('() => (this.startFormOpen() ? NEW_TARGET : null)', '() => NEW_TARGET'),
  );
  assert.match(
    allProblems(fixed).join('\n'),
    /labor-tab\.ts: the form startScope does not say what it is open on from the state of the component/,
  );

  // The opening, said by nothing: what is typed after it could not be told from what it was filled with.
  const silentOpen = mutated('labor-tab.ts', (text) =>
    text.replace(
      '    this.entryFormOpen.set(true);\n    this.entryScope.opened();',
      '    this.entryFormOpen.set(true);',
    ),
  );
  assert.match(
    allProblems(silentOpen).join('\n'),
    /labor-tab\.ts \(openEntryForm\): raises entryFormOpen, which shows the form of entryScope, and does not say it opened/,
  );

  // Said before the fields are filled: the fill itself would read as typing.
  const early = mutated('prenatal-tab.ts', (text) =>
    text
      .replace(
        '    this.showRescheduleModal.set(true);\n    this.rescheduleScope.opened();\n',
        '    this.showRescheduleModal.set(true);\n',
      )
      .replace(
        "    this.rescheduleTarget.set(appointment);\n    this.rescheduleDate = '';",
        "    this.rescheduleTarget.set(appointment);\n    this.rescheduleScope.opened();\n    this.rescheduleDate = '';",
      ),
  );
  assert.match(
    allProblems(early).join('\n'),
    /prenatal-tab\.ts \(openReschedule\): says the form of rescheduleScope opened before its fields are filled/,
  );

  // Fourth review of #1809: a form that edits a row, sent although stale.
  const staleSubmit = mutated('ultrasound-tab.ts', (text) =>
    text.replace('    if (this.late.refuses(this.orderScope)) return;\n', ''),
  );
  assert.match(
    allProblems(staleSubmit).join('\n'),
    /ultrasound-tab\.ts:\d+ \(submitOrder\): the form of orderScope edits a row and its save does not refuse it while stale/,
  );
  // Asked after the save has begun is not asked.
  const staleLate = mutated('maternity.ts', (text) =>
    text.replace(
      /(\n {4}if \(this\.late\.refuses\(this\.historyScope\)\) return;)([\s\S]*?)(\n {4}const settle = this\.late\.beginSave\(this\.historySaving[\s\S]*?\);)/,
      '$2$3$1',
    ),
  );
  assert.match(
    allProblems(staleLate).join('\n'),
    /maternity\.ts:\d+ \(submitHistory\): the form of historyScope edits a row and its save does not refuse it while stale/,
  );

  // The success that no longer closes its dialog: opened again on the same row it would keep the
  // values from before the save.
  const leftOpen = mutated('birth-plan-tab.ts', (text) =>
    text.replace(
      '          this.closePlanModal();\n          this.reloadAfterChange();',
      '          this.reloadAfterChange();',
    ),
  );
  assert.match(
    allProblems(leftOpen).join('\n'),
    /birth-plan-tab\.ts:\d+ \(submitPlan\): the success of a save sent from planScope does not close its form as it always did, and is not listed with a reason/,
  );
});

test('maternity tabs: the scan refuses a save that does not say what is read again after it', () => {
  const unsaid = mutated('prenatal-tab.ts', (text) =>
    text.replace(
      'this.late.beginSave(this.reminderBusy, this.reminderScope, null)',
      'this.late.beginSave(this.reminderBusy, this.reminderScope)',
    ),
  );
  assert.match(
    allProblems(unsaid).join('\n'),
    /prenatal-tab\.ts:\d+: a save does not name its busy flag, its form and what is read again/,
  );
});

test('maternity tabs: the scan holds the request, the record and the form of a save apart', () => {
  // 1. The request: no call of the helper frees the buttons of a form dismissed.
  const freed = mutated('labor-tab.ts', (text) =>
    text.replace(
      '  closeEntryForm(): void {\n    this.entryFormOpen.set(false);',
      '  closeEntryForm(): void {\n    this.entryScope.changed();\n    this.entryFormOpen.set(false);',
    ),
  );
  assert.match(
    allProblems(freed).join('\n'),
    /labor-tab\.ts:\d+: changed\(\) is not a call of the helper/,
  );

  // 3. The form: a save sent from a form names that form, declared by the component.
  const unnamed = mutated('maternity.ts', (text) =>
    text.replace(
      'this.late.beginSave(this.messageSending, this.messageScope,',
      'this.late.beginSave(this.messageSending, this.viewedReferral,',
    ),
  );
  assert.match(
    allProblems(unnamed).join('\n'),
    /maternity\.ts:\d+: the form of a save is not a form of the component \(this\.viewedReferral\)/,
  );

  // A patient picked inside a create dialog, whom the form is not open on.
  const picked = mutated('ultrasound-tab.ts', (text) =>
    text.replace("`${NEW_TARGET}:${this.orderForm.patientId ?? ''}`", 'NEW_TARGET'),
  );
  assert.match(
    allProblems(picked).join('\n'),
    /ultrasound-tab\.html:\d+: onOrderPatientPicked\(\) picks another patient and changes neither what a form is open on/,
  );

  // 2. The record: a list emptied while its read is on its way.
  const emptied = mutated('maternity.ts', (text) =>
    text.replace("    this.late.dropRead('referrals');\n", ''),
  );
  assert.match(
    allProblems(emptied).join('\n'),
    /maternity\.ts \(clearReferrals\): empties referrals, which a read fills, and leaves the read on its way/,
  );
});

test('maternity tabs: the scan refuses rows left on screen under another choice when its read fails', () => {
  // Second review of #1809: patient A's referrals under patient B, whose read failed.
  const underNext = mutated('maternity.ts', (text) =>
    text.replace(
      '    this.clearReferrals();\n    if (p) this.loadReferrals();',
      '    if (p) this.loadReferrals();\n    else this.clearReferrals();',
    ),
  );
  const found = allProblems(underNext).join('\n');
  assert.match(
    found,
    /maternity\.ts \(onReferralPatientPicked\): changes referralPatient and leaves referrals, which a failed read of loadReferrals does not empty/,
  );
  assert.match(
    found,
    /\(onReferralPatientPicked\): changes referralPatient and leaves referralTotalPages/,
  );

  // Emptied in one branch only is not emptied.
  const oneBranch = mutated('birth-plan-tab.ts', (text) =>
    text.replace(
      '    this.forgetRows();\n    this.load(false);',
      '    if (filter === "all") this.forgetRows();\n    this.load(false);',
    ),
  );
  assert.match(
    allProblems(oneBranch).join('\n'),
    /birth-plan-tab\.ts \(setFilter\): changes filter and leaves plans/,
  );

  // The rows a callback hands to another function of the component are seen too (the board).
  const board = mutated('maternity.ts', (text) =>
    text.replace(
      '    this.forgetBoardRows();\n    this.loadBoard(false);',
      '    this.loadBoard(false);',
    ),
  );
  // QA r117: a failed read of the board now empties the rows of another worklist or page itself
  // (they are shown only as stale rows of the same view), so what this mutation leaves behind is
  // the page count and the total of the earlier choice.
  const boardProblems = allProblems(board).join('\n');
  assert.match(
    boardProblems,
    /maternity\.ts \(setWorklist\): changes worklist and leaves boardTotalPages, which a failed read of loadBoard does not empty/,
  );
  assert.match(
    boardProblems,
    /maternity\.ts \(setWorklist\): changes worklist and leaves boardTotal, which a failed read of loadBoard does not empty/,
  );

  // QA r117: rows emptied in the error callback under any condition but the view key are not emptied.
  const conditional = mutated('maternity.ts', (text) =>
    text
      .replace(
        '    this.forgetBoardRows();\n    this.loadBoard(false);',
        '    this.loadBoard(false);',
      )
      .replace(
        'if (view !== this.boardRowsView) this.histories.set([]);',
        'if (this.boardPage() > 0) this.histories.set([]);',
      ),
  );
  assert.match(
    allProblems(conditional).join('\n'),
    /maternity\.ts \(setWorklist\): changes worklist and leaves histories, which a failed read of loadBoard does not empty/,
  );

  // A record: the card moved to another patient keeps the first one's stay if its read fails.
  const record = mutated('maternity-stay.component.ts', (text) =>
    text.replace('      this.beds.set([]);\n', ''),
  );
  assert.match(
    allProblems(record).join('\n'),
    /maternity-stay\.component\.ts \(ngOnChanges\): changes the record and leaves beds/,
  );
});

test('maternity tabs: the scan refuses a save that succeeded and leaves the screen as if it had not', () => {
  // A message joined to its thread while the thread is still being read.
  const patched = mutated('maternity.ts', (text) =>
    text.replace(
      '          if (this.messagesLoading()) this.loadMessages(referral.id);\n          else\n',
      '',
    ),
  );
  assert.match(
    allProblems(patched).join('\n'),
    /maternity\.ts:\d+ \(sendMessage\): patches messages, which a read fills, and does not ask for that read again/,
  );

  // The same through a function the save hands its answer to (a row of the board).
  const row = mutated('maternity.ts', (text) =>
    text.replace('    if (this.historiesLoading()) this.loadBoard(false);\n', ''),
  );
  assert.match(
    allProblems(row).join('\n'),
    /maternity\.ts:\d+ \(markReviewed\): patches histories, which a read fills/,
  );

  // Nothing to read again, and nothing says why.
  const unexplained = mutated('prenatal-tab.ts', (text) =>
    text.replace('    // A reminder changes nothing this tab shows.\n', '\n'),
  );
  assert.match(
    allProblems(unexplained).join('\n'),
    /prenatal-tab\.ts:\d+: a save reads nothing again after it \(reread null\) and no comment above it says why/,
  );
});
