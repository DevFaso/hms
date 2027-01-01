import { Subject, defer, of } from 'rxjs';
import { DocumentContextService } from '../core/document-context.service';
import { TestBed, fakeAsync, flush } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { TranslateService } from '@ngx-translate/core';

import { PrintLabelService, printFileName } from './print-label.service';
import { BlockedPdfService } from '../shared/blocked-pdf/blocked-pdf.service';
import { BlockedPdfOfferComponent } from '../shared/blocked-pdf/blocked-pdf-offer.component';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * A browser that blocks the print tab (Safari, once the PDF has arrived) used
 * to save the PDF to the downloads unasked: on a shared workstation the
 * patient's document stayed on disk. Now the reader is offered the save, and
 * it is named for what it is ("ordonnance-…", never "etiquette.pdf").
 */
describe('PrintLabelService: a blocked print tab offers the save and writes nothing unasked', () => {
  let service: PrintLabelService;
  let saved: string[];

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [BlockedPdfOfferComponent, TranslateTestingModule.forRoot()],
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    service = TestBed.inject(PrintLabelService);
    saved = [];
    spyOn(URL, 'createObjectURL').and.returnValue('blob:cdx');
    spyOn(URL, 'revokeObjectURL');
    spyOn(HTMLAnchorElement.prototype, 'click').and.callFake(function (this: HTMLAnchorElement) {
      saved.push(this.download);
    });
  });

  it('a blocked tab alone makes no download; "Télécharger le PDF" saves it as an ordonnance', fakeAsync(() => {
    spyOn(window, 'open').and.returnValue(null);
    const fixture = TestBed.createComponent(BlockedPdfOfferComponent);
    service
      .printPdf(of(new Blob(['%PDF'])), printFileName('ordonnance', 'rx-1a2b3c4d-9999'))
      .subscribe();
    fixture.detectChanges();
    flush();
    expect(saved).toEqual([]);
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelector('[data-testid="blocked-pdf-offer"]')?.getAttribute('role')).toBe(
      'alert',
    );

    el.querySelector<HTMLButtonElement>('[data-testid="blocked-pdf-download"]')!.click();
    fixture.detectChanges();
    expect(saved).toEqual(['ordonnance-rx-1a2b3c4d-9999.pdf']);
    expect(el.querySelector('[data-testid="blocked-pdf-offer"]')).toBeNull();
    flush();
  }));

  it('dismissed, nothing is saved and the offer goes', fakeAsync(() => {
    spyOn(window, 'open').and.returnValue(null);
    const fixture = TestBed.createComponent(BlockedPdfOfferComponent);
    service.printPdf(of(new Blob(['%PDF'])), printFileName('bracelet', 'p-1')).subscribe();
    fixture.detectChanges();
    (fixture.nativeElement as HTMLElement)
      .querySelector<HTMLButtonElement>('[data-testid="blocked-pdf-dismiss"]')!
      .click();
    fixture.detectChanges();
    flush();
    expect(saved).toEqual([]);
    expect(TestBed.inject(BlockedPdfService).blocked()).toBeNull();
  }));

  it('a tab that opens offers nothing', fakeAsync(() => {
    spyOn(window, 'open').and.returnValue({ opener: window } as unknown as Window);
    service.printPdf(of(new Blob(['%PDF'])), printFileName('ordonnance', 'rx-1')).subscribe();
    expect(TestBed.inject(BlockedPdfService).blocked()).toBeNull();
    expect(saved).toEqual([]);
    flush();
  }));

  it('each kind names what it is, with its whole identifier and no other text', () => {
    expect(printFileName('bracelet', '0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0')).toBe(
      'bracelet-0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0.pdf',
    );
    expect(printFileName('etiquette-prelevement', 'sp-42')).toBe('etiquette-prelevement-sp-42.pdf');
    expect(printFileName('etiquette-lot', 'lot 9/A')).toBe('etiquette-lot-lot9A.pdf');
    expect(printFileName('ordonnance', '')).toBe('ordonnance.pdf');
  });

  it('review of #1743: two specimens whose ids start alike are saved under two names', () => {
    // Fictional ids sharing their first eight characters.
    const a = printFileName('etiquette-prelevement', '3f2a9c1b-0000-4000-8000-00000000000a');
    const b = printFileName('etiquette-prelevement', '3f2a9c1b-0000-4000-8000-00000000000b');
    expect(a).not.toBe(b);
    expect(printFileName('etiquette-prelevement', 'specimen-a1')).not.toBe(
      printFileName('etiquette-prelevement', 'specimen-a2'),
    );
  });

  it('review of #1745: a copy reserved for order A is never read once the reader moved to order B', fakeAsync(() => {
    spyOn(window, 'open').and.returnValue(null);
    let asked = 0;
    const copyOfA = defer(() => {
      asked++;
      return of(new Blob(['%PDF']));
    });
    // The click on « Imprimer pour le patient » for order A: the ticket is reserved, the decision
    // is still being recorded.
    const ticket = service.reserve();

    // The reader picks order B before the decision answers.
    TestBed.inject(DocumentContextService).subjectChanged();

    // A's decision answers: its copy would be read now.
    service.printPdf(copyOfA, printFileName('ordonnance', 'rx-a'), ticket).subscribe();
    flush();

    expect(asked).toBe(0);
    expect(window.open).not.toHaveBeenCalled();
    expect(TestBed.inject(BlockedPdfService).blocked()).toBeNull();
  }));

  it('review of #1745: a change of subject spends a reserved ticket', fakeAsync(() => {
    const ticket = service.reserve();
    const pdf = TestBed.inject(BlockedPdfService);
    expect(pdf.isCurrent(ticket.value)).toBeTrue();
    TestBed.inject(DocumentContextService).subjectChanged();
    expect(pdf.isCurrent(ticket.value)).toBeFalse();
    flush();
  }));

  it('review of #1729: the offer names the label it saves; asking for the next lets it go', fakeAsync(() => {
    spyOn(window, 'open').and.returnValue(null);
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', { BLOCKED_PDF: { DOCUMENT: 'Document : {{ name }}' } });
    translate.use('fr');
    const fixture = TestBed.createComponent(BlockedPdfOfferComponent);
    service
      .printPdf(of(new Blob(['%PDF'])), printFileName('etiquette-prelevement', 'sp-a'))
      .subscribe();
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelector('[data-testid="blocked-pdf-name"]')?.textContent).toContain(
      'etiquette-prelevement-sp-a.pdf',
    );

    // Specimen B's label is asked for and still on its way.
    service
      .printPdf(new Subject<Blob>(), printFileName('etiquette-prelevement', 'sp-b'))
      .subscribe();
    fixture.detectChanges();

    expect(el.querySelector('[data-testid="blocked-pdf-offer"]')).toBeNull();
    expect(saved).toEqual([]);
    flush();
  }));
});
