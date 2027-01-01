import { ComponentFixture, TestBed } from '@angular/core/testing';
import { of, throwError } from 'rxjs';
import { ActingCapabilitiesService } from '../../core/acting-capabilities.service';
import { RoleContextService } from '../../core/role-context.service';
import { ToastService } from '../../core/toast.service';
import { PendingNewbornRegistration, ReceptionService } from '../reception.service';
import { NewbornsPanelComponent } from './newborns-panel.component';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

const TWINS: PendingNewbornRegistration = {
  deliveryRecordId: 'd1',
  motherPatientId: 'm1',
  motherName: 'Awa Test',
  birthDateTime: '2026-12-16T03:40:00',
  babiesToRegister: 2,
};

describe('NewbornsPanelComponent', () => {
  let fixture: ComponentFixture<NewbornsPanelComponent>;
  let reception: { registerNewborns: jasmine.Spy };
  let toast: { success: jasmine.Spy; error: jasmine.Spy; info: jasmine.Spy };
  let desk: boolean;

  beforeEach(() => {
    desk = true;
    reception = {
      registerNewborns: jasmine.createSpy('registerNewborns').and.returnValue(
        of([
          { patientId: 'b1', displayName: 'Bébé 1 Test', mrn: 'N1', birthOrder: 1 },
          { patientId: 'b2', displayName: 'Bébé 2 Test', mrn: 'N2', birthOrder: 2 },
        ]),
      ),
    };
    toast = {
      success: jasmine.createSpy('success'),
      error: jasmine.createSpy('error'),
      info: jasmine.createSpy('info'),
    };
    TestBed.configureTestingModule({
      imports: [NewbornsPanelComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: ReceptionService, useValue: reception },
        { provide: ToastService, useValue: toast },
        { provide: ActingCapabilitiesService, useValue: { canWrite: () => desk } },
        { provide: RoleContextService, useValue: { hasAnyActiveRoleExactly: () => desk } },
      ],
    });
  });

  function render(births: PendingNewbornRegistration[]): HTMLElement {
    fixture = TestBed.createComponent(NewbornsPanelComponent);
    fixture.componentRef.setInput('births', births);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  function type(root: HTMLElement, id: string, value: string): void {
    const input = root.querySelector<HTMLInputElement>(`#${id}`)!;
    input.value = value;
    input.dispatchEvent(new Event('input'));
    input.dispatchEvent(new Event('blur'));
  }

  it('QA R109-06: names the newborns in the plural for twins, and the newborn in the singular for one baby', () => {
    const root = render([TWINS, { ...TWINS, deliveryRecordId: 'd2', babiesToRegister: 1 }]);
    const rowButtons = Array.from(
      root.querySelectorAll<HTMLButtonElement>('[data-testid="register-newborn"]'),
    );
    expect(rowButtons.map((b) => b.textContent!.trim())).toEqual([
      'RECEPTION.NEWBORN_REGISTER_OTHER',
      'RECEPTION.NEWBORN_REGISTER_ONE',
    ]);

    rowButtons[0].click();
    fixture.detectChanges();
    const dialog = root.querySelector<HTMLElement>('[role="dialog"]')!;
    const title = root.querySelector<HTMLElement>('#' + dialog.getAttribute('aria-labelledby'))!;
    expect(title.textContent!.trim()).toBe('RECEPTION.NEWBORN_REGISTER_OTHER');
    expect(
      root.querySelector<HTMLButtonElement>('[data-testid="newborn-submit"]')!.textContent!.trim(),
    ).toBe('RECEPTION.NEWBORN_REGISTER_OTHER');

    fixture.componentInstance.close();
    rowButtons[1].click();
    fixture.detectChanges();
    expect(root.querySelector('#nb-dialog-title')!.textContent!.trim()).toBe(
      'RECEPTION.NEWBORN_REGISTER_ONE',
    );
  });

  it('lists a waiting birth, opens an empty contact form, and registers its babies with what the desk typed', async () => {
    const root = render([TWINS]);
    let reread = 0;
    fixture.componentInstance.registered.subscribe(() => reread++);
    expect(root.querySelector('tbody tr')!.textContent).toContain('Awa Test');

    root.querySelector<HTMLButtonElement>('[data-testid="register-newborn"]')!.click();
    fixture.detectChanges();
    await fixture.whenStable();
    const inputs = Array.from(root.querySelectorAll<HTMLInputElement>('.modal-body input'));
    expect(inputs.map((input) => input.value)).toEqual(['', '', '']);

    type(root, 'nb-contact-name', ' Issa Contact ');
    type(root, 'nb-contact-phone', '+22676111111');
    type(root, 'nb-contact-relationship', 'Père');
    root.querySelector<HTMLButtonElement>('[data-testid="newborn-submit"]')!.click();
    fixture.detectChanges();

    const [deliveryId, contact] = reception.registerNewborns.calls.mostRecent().args;
    expect(deliveryId).toBe('d1');
    expect(contact.contactName).toBe('Issa Contact');
    expect(contact.contactPhone.replace(/\s/g, '')).toBe('+22676111111');
    expect(contact.contactRelationship).toBe('Père');
    expect(toast.success).toHaveBeenCalled();
    expect(reread).toBe(1);
    expect(root.querySelector('.modal-panel')).toBeNull();
  });

  it('marks each blank field and sends nothing', () => {
    const root = render([TWINS]);
    fixture.componentInstance.open(TWINS);
    fixture.componentInstance.contactName.set('Issa');
    fixture.detectChanges();
    fixture.componentInstance.submit();
    fixture.detectChanges();

    expect(reception.registerNewborns).not.toHaveBeenCalled();
    expect(toast.error).toHaveBeenCalled();
    expect(root.querySelector('#nb-contact-phone')!.getAttribute('aria-invalid')).toBe('true');
    expect(root.querySelector('#nb-contact-relationship')!.getAttribute('aria-invalid')).toBe(
      'true',
    );
  });

  it('keeps the form open with what was typed when the registration is refused, so it can be sent again', () => {
    const root = render([TWINS]);
    reception.registerNewborns.and.returnValue(throwError(() => new Error('offline')));
    const panel = fixture.componentInstance;
    panel.open(TWINS);
    panel.contactName.set('Issa');
    panel.contactPhone.set('+22676111111');
    panel.contactRelationship.set('Père');
    panel.submit();
    fixture.detectChanges();

    expect(toast.error).toHaveBeenCalled();
    expect(panel.saving()).toBeFalse();
    expect(panel.contactName()).toBe('Issa');
    expect(root.querySelector('.modal-panel')).not.toBeNull();
  });

  it('never says registered when the server registered no baby (the birth changed meanwhile), and rereads the list', () => {
    render([TWINS]);
    let reread = 0;
    fixture.componentInstance.registered.subscribe(() => reread++);
    reception.registerNewborns.and.returnValue(of([]));
    const panel = fixture.componentInstance;
    panel.open(TWINS);
    panel.contactName.set('Issa');
    panel.contactPhone.set('+22676111111');
    panel.contactRelationship.set('Père');
    panel.submit();
    fixture.detectChanges();

    expect(toast.success).not.toHaveBeenCalled();
    expect(toast.info).toHaveBeenCalledWith('RECEPTION.NEWBORNS_NONE_REGISTERED');
    expect(reread).toBe(1);
    expect(panel.birth()).toBeNull();
  });

  it('a reader who does not register patients here sees the births without the action', () => {
    desk = false;
    const root = render([TWINS]);
    expect(root.querySelector('tbody tr')).not.toBeNull();
    expect(root.querySelector('[data-testid="register-newborn"]')).toBeNull();
    fixture.componentInstance.open(TWINS);
    expect(fixture.componentInstance.birth()).toBeNull();
  });

  it('says so when no birth waits', () => {
    expect(render([]).textContent).toContain('RECEPTION.NO_NEWBORNS_TO_REGISTER');
  });
});
