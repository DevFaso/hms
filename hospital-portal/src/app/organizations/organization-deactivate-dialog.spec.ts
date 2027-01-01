import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { of } from 'rxjs';

import { OrganizationListComponent } from './organization-list';
import { OrganizationResponse, OrganizationService } from '../services/organization.service';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { roleContextStub } from '../testing/role-context.stub';
import en from '../../assets/i18n/en.json';
import es from '../../assets/i18n/es.json';
import fr from '../../assets/i18n/fr.json';
import { TranslateTestingModule } from '../testing/translate-testing.module';

type Bundle = Record<string, unknown>;

function lookup(bundle: Bundle, key: string): string {
  const value = key
    .split('.')
    .reduce<unknown>((node, part) => (node as Bundle | undefined)?.[part], bundle);
  return typeof value === 'string' ? value : '';
}

/** A promise that the record and its data are erased for good. */
const PERMANENT_DELETION =
  /d[ée]finitiv|irr[ée]versible|permanent|cannot be undone|no se puede deshacer/i;

/**
 * QA r82 D4705 (class): a super-admin confirmation for an action that keeps
 * the record (a deactivation, a soft delete, an ended plan) must not promise
 * an irreversible, permanent deletion. The organisation dialog said « Toutes
 * les données associées seront définitivement supprimées » while the call only
 * deactivates, or is refused with a pointer to the lifecycle page.
 */
const KEEPS_THE_RECORD: readonly string[] = [
  'ORGANIZATIONS.DELETE',
  'ORGANIZATIONS.DELETE_CONFIRM',
  'ORGANIZATIONS.DELETE_WARNING',
  'ORGANIZATIONS.DELETED',
  'ORGANIZATIONS.DEACTIVATE',
  'USERS.DELETE_WARNING',
  'USERS.DELETE_WARNING_NO_RESTORE',
  'SUBSCRIPTIONS.DEACTIVATE_CONFIRM',
  'SUBSCRIPTIONS.DEACTIVATE_CONFIRM_BODY',
  'PLATFORM_SETUP.PLANS.END_CONFIRM',
  'ASSIGN_ADMIN.DEACTIVATE_CONFIRM',
];

describe('Super-admin confirmations that keep the record (QA r82 D4705)', () => {
  for (const [language, bundle] of [
    ['fr', fr],
    ['en', en],
    ['es', es],
  ] as const) {
    for (const key of KEEPS_THE_RECORD) {
      it(`${language} ${key} is present and promises no permanent deletion`, () => {
        const text = lookup(bundle as Bundle, key);
        expect(text).withContext(`${language} ${key}`).not.toBe('');
        // "Rien n’est supprimé" / "Nothing is deleted" say the opposite: drop them first.
        const claims = text.replace(
          /rien n'est supprimé|nothing is deleted|no se elimina nada/gi,
          '',
        );
        expect(claims).withContext(`${language} ${key}: ${text}`).not.toMatch(PERMANENT_DELETION);
      });
    }
  }
});

describe('OrganizationListComponent — the deactivate dialog says what happens (QA r82 D4705)', () => {
  const org = { id: 'o-1', name: 'R82PLAT', code: 'R82PLAT', type: 'HOSPITAL', active: true };

  beforeEach(async () => {
    const orgSpy = jasmine.createSpyObj<OrganizationService>('OrganizationService', [
      'list',
      'getTypes',
      'delete',
    ]);
    orgSpy.list.and.returnValue(
      of({ content: [], totalElements: 0, totalPages: 0, size: 20, number: 0 }),
    );
    orgSpy.getTypes.and.returnValue(of([]));
    await TestBed.configureTestingModule({
      imports: [OrganizationListComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        { provide: OrganizationService, useValue: orgSpy },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', ['error', 'success']),
        },
        {
          provide: RoleContextService,
          useValue: roleContextStub({ superAdmin: true, hospitalId: null, roles: [] }),
        },
      ],
    }).compileComponents();
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    translate.use('fr');
  });

  it('offers « Désactiver », keeps the data and links to the lifecycle page', () => {
    const fixture = TestBed.createComponent(OrganizationListComponent);
    fixture.detectChanges();
    fixture.componentInstance.confirmDelete(org as unknown as OrganizationResponse);
    fixture.detectChanges();

    const dialog = (fixture.nativeElement as HTMLElement).querySelector('dialog') as HTMLElement;
    const text = dialog.textContent ?? '';
    expect(text).toContain('Rien n’est supprimé');
    expect(text).not.toMatch(/définitivement|irréversible/);
    expect(dialog.querySelector('.btn-danger')?.textContent?.trim()).toBe('Désactiver');
    const link = dialog.querySelector<HTMLAnchorElement>(
      '[data-test="organization-lifecycle-link"]',
    );
    expect(link?.getAttribute('href')).toBe('/organizations/o-1');
    fixture.destroy();
  });
});
