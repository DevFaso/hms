#!/usr/bin/env node
/**
 * Server-action-flag gate (QA R107-07).
 *
 * « Renvoyer l'activation », « Nouveau code » and the other assignment row
 * buttons were shown from the row's own flags (active, verified, own row) and
 * answered 404 on rows the caller may read but not change. A row action on an
 * administration screen is now shown only when the server says it takes it:
 * the assignment and staff rows carry `availableActions` (computed by the
 * endpoints' own rules, UserRoleHospitalAssignmentServiceImpl#availableActions),
 * the user directory rows `manageable` / `impersonationEligible` and
 * server-filtered reactivation options.
 *
 * For each screen below, every row action trigger in the template
 * (`(click)="handler(row…)"`, or a link built in an `@if` header) must be
 *   - registered with the server check it needs, and that check must appear in
 *     one of its enclosing `@if` / `@else if` conditions; or
 *   - listed as exempt, with the reason it needs none.
 * A new button on these rows that is neither fails the build. The server half
 * of the guard is AssignmentAvailableActionsAgreementTest (the flag agrees
 * with the endpoint).
 *
 * QA R108-01: the desk's « Compte portail » card on the patient page offered
 * « Afficher le code d'activation » and « Renvoyer l'activation » whatever the
 * endpoints would answer. Its template is inline in the component (`inline`)
 * and its actions take no row (`rowVar: null`: the triggers are `show()` /
 * `resend()`); the server half is PatientActivationAvailableActionsAgreementTest.
 *
 * Usage: node scripts/check-server-action-flags.mjs
 */
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const PORTAL_DIR = resolve(fileURLToPath(new URL('.', import.meta.url)), '..');

/** The administration screens whose row actions the server decides, and how each is checked. */
export const ADMIN_ROW_ACTION_SCREENS = [
  {
    template: 'src/app/admin-assignments/admin-assignments.html',
    component: 'src/app/admin-assignments/admin-assignments.ts',
    rowVar: 'row',
    // The template's check reads the server's list, never the row's own flags.
    componentMust: ['readonly can = serverAllows', "serverAllows(row, 'REACTIVATE')"],
    triggers: {
      'openEdit(row)': "can(row, 'EDIT')",
      'openRegen(row)': "can(row, 'REGENERATE_CODE')",
      'resendNotification(row)': "can(row, 'RESEND_ACTIVATION')",
      'deactivate(row)': "can(row, 'DEACTIVATE')",
      'openReactivate(row)': "can(row, 'REACTIVATE')",
      'delete(row)': "can(row, 'DELETE')",
      'showActivationCode(row)': "can(row, 'REVEAL_CODE')",
    },
    exempt: {
      'openDetail(row)':
        'opens the read-only detail of a row the list already shows (GET /{id}, the list scope)',
    },
  },
  {
    // QA R108-01: the patient page's activation card (one record, no row variable).
    template: 'src/app/patients/portal-activation/patient-portal-activation.component.ts',
    component: 'src/app/patients/portal-activation/patient-portal-activation.component.ts',
    inline: true,
    rowVar: null,
    // The state comes from the server's activation state, never from the SMS status alone.
    componentMust: ['readonly can = serverAllows', 'getPortalActivationState('],
    triggers: {
      'show()': "can(state(), 'REVEAL_CODE')",
      'resend()': "can(state(), 'RESEND_ACTIVATION')",
    },
    exempt: {},
  },
  {
    template: 'src/app/staff/staff-list.html',
    component: 'src/app/staff/staff-list.ts',
    rowVar: 'member',
    componentMust: ['readonly can = serverAllows'],
    triggers: {
      'confirmDelete(member)': "can(member, 'DEACTIVATE')",
      'reactivationHref(member)': "can(member, 'REACTIVATE')",
      'activationCodeHref(member)': "can(member, 'REGENERATE_CODE')",
    },
    exempt: {
      'openEdit(member)':
        'PUT /staff/{id} reads the same hospital scope the list is built from (StaffServiceImpl.assertStaffAccessible); its refusals depend on the values typed',
    },
  },
  {
    template: 'src/app/users/user-list.html',
    component: 'src/app/users/user-list.ts',
    rowVar: 'user',
    // QA D914: `manageable` is the server's answer for edit, delete, restore and the 2FA reset;
    // `impersonationEligible` for the support session.
    componentMust: ['user.manageable !== false', 'user.impersonationEligible !== true'],
    triggers: {
      'openEdit(user)': 'isManageable(user)',
      'confirmDelete(user)': 'isManageable(user)',
      'restoreUser(user)': 'isManageable(user)',
      'openMfaReset(user)': 'isManageable(user)',
      'openImpersonate(user)': 'canImpersonate(user)',
    },
    exempt: {
      'reactivationHref(user)':
        'the server lists only assignments the caller may switch on or re-invite (UserServiceImpl.recoverableAssignments)',
      'reactivationOptions(user)': 'the same server-filtered options as reactivationHref(user)',
    },
  },
];

const CONTROL =
  /@(if|else\s+if|else|for|switch|case|default|defer|empty|placeholder|loading|error)\b/y;

/**
 * The enclosing control-flow conditions at each offset of an Angular template:
 * returns a function offset -> conditions[] (innermost last). Braces inside a
 * tag or an interpolation are not blocks.
 */
export function blockConditions(html) {
  const events = []; // [offset, 'push', cond] | [offset, 'pop']
  let i = 0;
  let inTag = false;
  let quote = null;
  while (i < html.length) {
    const ch = html[i];
    if (inTag) {
      if (quote) {
        if (ch === quote) quote = null;
      } else if (ch === '"' || ch === "'") {
        quote = ch;
      } else if (ch === '>') {
        inTag = false;
      }
      i++;
      continue;
    }
    if (html.startsWith('<!--', i)) {
      const end = html.indexOf('-->', i);
      i = end < 0 ? html.length : end + 3;
      continue;
    }
    if (ch === '<' && /[A-Za-z/]/.test(html[i + 1] ?? '')) {
      inTag = true;
      i++;
      continue;
    }
    if (html.startsWith('{{', i)) {
      const end = html.indexOf('}}', i);
      i = end < 0 ? html.length : end + 2;
      continue;
    }
    if (ch === '@') {
      CONTROL.lastIndex = i;
      const m = CONTROL.exec(html);
      if (m) {
        let j = i + m[0].length;
        while (/\s/.test(html[j] ?? '')) j++;
        let cond = '';
        if (html[j] === '(') {
          let depth = 0;
          let q = null;
          const start = j;
          for (; j < html.length; j++) {
            const c = html[j];
            if (q) {
              if (c === q) q = null;
              continue;
            }
            if (c === '"' || c === "'") q = c;
            else if (c === '(') depth++;
            else if (c === ')' && --depth === 0) break;
          }
          cond = html.slice(start + 1, j);
          j++;
        }
        while (/\s/.test(html[j] ?? '')) j++;
        if (html[j] === '{') {
          const kind = m[1].replace(/\s+/, ' ');
          events.push([i, 'push', kind === 'else' ? '' : cond, j]);
          i = j + 1;
          continue;
        }
      }
    }
    if (ch === '}') events.push([i, 'pop']);
    i++;
  }
  return (offset) => {
    const stack = [];
    for (const [at, kind, cond, bodyStart] of events) {
      if (at > offset) {
        break;
      }
      if (kind === 'push') {
        // An offset inside the header itself sees its own condition.
        stack.push(cond);
        if (offset < bodyStart) return [...stack];
      } else {
        stack.pop();
      }
    }
    return stack;
  };
}

/** Findings for one screen: an unregistered row action, or a registered one shown without its server check. */
export function screenFindings(screen, html, componentText) {
  const findings = [];
  const conditionsAt = blockConditions(html);
  const rowVar = screen.rowVar;
  // A screen of one record (rowVar null) checks its no-argument handlers: `show()`.
  const call = rowVar
    ? new RegExp(`\\b([A-Za-z_]\\w*)\\(\\s*${rowVar}\\s*[,)]`, 'g')
    : /\b([A-Za-z_]\w*)\(\s*\)/g;
  const keyOf = (name) => (rowVar ? `${name}(${rowVar})` : `${name}()`);
  const seen = new Set();
  // Every (click) handler that takes the row.
  const clicks = new RegExp(`\\(click\\)="([^"]*)"`, 'g');
  for (const m of html.matchAll(clicks)) {
    for (const c of m[1].matchAll(call)) {
      checkTrigger(keyOf(c[1]), m.index + '(click)="'.length + c.index);
    }
  }
  // A registered trigger also counts where it is used outside a click (a link built in an @if header).
  for (const key of Object.keys(screen.triggers)) {
    let at = html.indexOf(key);
    while (at >= 0) {
      if (!seen.has(`${key}@${at}`)) checkTrigger(key, at);
      at = html.indexOf(key, at + 1);
    }
  }
  for (const must of screen.componentMust ?? []) {
    if (!componentText.includes(must)) {
      findings.push(`${screen.component}: the server check reads \`${must}\`, which is gone`);
    }
  }
  return findings;

  function checkTrigger(key, offset) {
    seen.add(`${key}@${offset}`);
    if (screen.exempt?.[key]) return;
    const required = screen.triggers[key];
    const line = html.slice(0, offset).split('\n').length;
    if (!required) {
      findings.push(
        `${screen.template}:${line}: row action ${key} is not registered: show it only when the server says the action is possible, and register it in ADMIN_ROW_ACTION_SCREENS`,
      );
      return;
    }
    const conditions = conditionsAt(offset);
    if (!conditions.some((cond) => cond.includes(required))) {
      findings.push(
        `${screen.template}:${line}: row action ${key} is rendered without its server check \`${required}\``,
      );
    }
  }
}

export function serverActionFlagFindings(
  screens = ADMIN_ROW_ACTION_SCREENS,
  read = readPortalFile,
) {
  return screens.flatMap((screen) => {
    const component = read(screen.component);
    const template = screen.inline ? inlineTemplate(component) : read(screen.template);
    if (template === null) {
      return [`${screen.component}: no inline \`template:\` found to check`];
    }
    return screenFindings(screen, template, component);
  });
}

/** The inline template of a component (`template: \`…\``), or null. */
export function inlineTemplate(componentText) {
  const start = componentText.indexOf('template: `');
  if (start < 0) return null;
  const from = start + 'template: `'.length;
  const end = componentText.indexOf('`', from);
  return end < 0 ? null : componentText.slice(from, end);
}

function readPortalFile(rel) {
  return readFileSync(resolve(PORTAL_DIR, rel), 'utf8');
}

/** The gate as check-guards.mjs runs it: prints every finding, returns whether it passed. */
export function checkServerActionFlags() {
  const findings = serverActionFlagFindings();
  if (findings.length === 0) {
    console.log(
      '✓ server action flags: every admin row action and patient activation button waits for the server (QA R107-07, R108-01)',
    );
    return true;
  }
  console.error('✗ server action flags (QA R107-07):');
  for (const f of findings) console.error(`  ${f}`);
  return false;
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  process.exit(checkServerActionFlags() ? 0 : 1);
}
