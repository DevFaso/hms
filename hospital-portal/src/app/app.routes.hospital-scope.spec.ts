import { Routes } from '@angular/router';
import { routes } from './app.routes';

/**
 * QA D5001 (r82): a super-admin with no hospital selected opened these pages and they only
 * failed (403/400 on every read, or the generic « Accès refusé »): their API reads one pinned
 * hospital. Flagged `requiresHospitalScope`, the shell shows the hospital directory and the scope
 * chip instead, and builds the page once a hospital is chosen.
 */
const ONE_HOSPITAL_PAGES = [
  '/billing/bordereaux',
  '/billing/bordereaux/:id',
  '/billing/reglements-assureurs',
  '/billing/creances-assureurs',
  '/billing/parts-assureurs',
  '/billing/caisses',
  '/pharmacy/stock-count',
  '/pharmacy/consumption',
  '/pharmacy/checkout',
];

function flatten(entries: Routes, prefix = ''): Map<string, Record<string, unknown>> {
  const out = new Map<string, Record<string, unknown>>();
  for (const route of entries) {
    const path = `${prefix}/${route.path ?? ''}`.replace(/\/+/g, '/');
    out.set(path, (route.data ?? {}) as Record<string, unknown>);
    if (route.children) {
      for (const [child, data] of flatten(route.children, path)) out.set(child, data);
    }
  }
  return out;
}

describe('one-hospital pages a super-admin may open (QA D5001)', () => {
  const table = flatten(routes);

  for (const path of ONE_HOSPITAL_PAGES) {
    it(`${path} waits for a hospital before it is built`, () => {
      const data = table.get(path);
      expect(data).withContext(`${path} must exist`).toBeDefined();
      expect((data?.['roles'] as string[] | undefined) ?? []).toContain('ROLE_SUPER_ADMIN');
      expect(data?.['requiresHospitalScope']).toBeTrue();
    });
  }
});

/**
 * Money and staff lists follow the hospital the super-admin selected: the route is flagged so the
 * shell shows the scope chip above the list and honours `?hospitalId=`. Their API also answers the
 * all-hospitals view, so that view stays available (`supportsGlobalHospitalView`).
 */
const SELECTED_HOSPITAL_LISTS = [
  '/billing',
  '/billing/tarifs',
  '/billing/organismes',
  '/staff',
  '/pharmacy/claims',
];

describe('lists that follow the selected hospital', () => {
  const table = flatten(routes);

  for (const path of SELECTED_HOSPITAL_LISTS) {
    it(`${path} shows the scope chip and keeps the all-hospitals view`, () => {
      const data = table.get(path);
      expect(data).withContext(`${path} must exist`).toBeDefined();
      expect(data?.['requiresHospitalScope']).toBeTrue();
      expect(data?.['supportsGlobalHospitalView']).toBeTrue();
    });
  }
});
