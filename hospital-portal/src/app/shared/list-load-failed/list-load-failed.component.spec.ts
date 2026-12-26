import { TestBed } from '@angular/core/testing';

import { ListLoadFailedComponent } from './list-load-failed.component';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('ListLoadFailedComponent', () => {
  function create(stale: boolean) {
    TestBed.configureTestingModule({
      imports: [ListLoadFailedComponent, TranslateTestingModule.forRoot()],
    });
    const fixture = TestBed.createComponent(ListLoadFailedComponent);
    fixture.componentRef.setInput('stale', stale);
    fixture.detectChanges();
    return fixture;
  }

  it('says the list could not be loaded, as an alert, and retries on demand', () => {
    const fixture = create(false);
    const el: HTMLElement = fixture.nativeElement;
    let retried = 0;
    fixture.componentInstance.retry.subscribe(() => retried++);

    expect(el.querySelector('[role="alert"]')?.textContent).toContain('COMMON.LIST_LOAD_FAILED');
    el.querySelector('button')?.click();
    expect(retried).toBe(1);
  });

  it('says rows left on screen may be out of date', () => {
    const el: HTMLElement = create(true).nativeElement;
    expect(el.querySelector('.notice.compact')?.textContent).toContain('COMMON.LIST_STALE');
  });

  it('a page can word the stale notice itself; with nothing on screen it stays the failure', () => {
    const fixture = create(true);
    const el: HTMLElement = fixture.nativeElement;
    fixture.componentRef.setInput('staleKey', 'PRESCRIPTIONS.SEARCH_READ_FAILED');
    fixture.detectChanges();
    expect(el.textContent).toContain('PRESCRIPTIONS.SEARCH_READ_FAILED');
    expect(el.textContent).not.toContain('COMMON.LIST_STALE');

    fixture.componentRef.setInput('stale', false);
    fixture.detectChanges();
    expect(el.textContent).toContain('COMMON.LIST_LOAD_FAILED');
  });

  it('keeps the retry button, and the focus on it, while the retry is on its way', () => {
    const fixture = create(false);
    const el: HTMLElement = fixture.nativeElement;
    document.body.appendChild(el);
    let retried = 0;
    fixture.componentInstance.retry.subscribe(() => retried++);
    const button = el.querySelector('button')!;
    button.focus();
    button.click();
    fixture.componentRef.setInput('retrying', true);
    fixture.detectChanges();

    expect(el.querySelector('button')).toBe(button);
    expect(document.activeElement).toBe(button);
    expect(button.getAttribute('aria-disabled')).toBe('true');
    expect(button.disabled).toBeFalse();
    expect(button.textContent).toContain('COMMON.LOADING');
    // A second press while it is working asks for nothing.
    button.click();
    expect(retried).toBe(1);

    fixture.componentRef.setInput('retrying', false);
    fixture.detectChanges();
    expect(button.getAttribute('aria-disabled')).toBeNull();
    expect(button.textContent).toContain('COMMON.RETRY');
    el.remove();
  });
});
