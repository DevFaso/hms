import { TestBed, fakeAsync, flush } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';

import { PrintLabelService, printFileName } from './print-label.service';

/**
 * A browser that blocks the print tab (Safari, once the PDF has arrived)
 * saves the PDF instead (shared/download-file.ts openBlob). A prescription
 * was saved as "etiquette.pdf": the saved name says what is printed.
 */
describe('PrintLabelService: a blocked print tab saves the PDF under its own name', () => {
  let service: PrintLabelService;
  let saved: string[];

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    service = TestBed.inject(PrintLabelService);
    saved = [];
    spyOn(URL, 'createObjectURL').and.returnValue('blob:cdx');
    spyOn(URL, 'revokeObjectURL');
    spyOn(HTMLAnchorElement.prototype, 'click').and.callFake(function (this: HTMLAnchorElement) {
      saved.push(this.download);
    });
    spyOn(window, 'open').and.returnValue(null);
  });

  it('a prescription is saved as an ordonnance, never as a label', fakeAsync(() => {
    service.openForPrint(new Blob(['%PDF']), printFileName('ordonnance', 'rx-1a2b3c4d-9999'));
    expect(saved).toEqual(['ordonnance-rx1a2b3c.pdf']);
    flush();
  }));

  it('each kind names what it is, with the start of its id and no other text', () => {
    expect(printFileName('bracelet', '0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0')).toBe(
      'bracelet-0f1e2d3c.pdf',
    );
    expect(printFileName('etiquette-prelevement', 'sp-42')).toBe('etiquette-prelevement-sp42.pdf');
    expect(printFileName('etiquette-lot', 'lot-9')).toBe('etiquette-lot-lot9.pdf');
    expect(printFileName('ordonnance', '')).toBe('ordonnance.pdf');
  });

  it('a call that names nothing saves a neutral name, never "etiquette.pdf"', fakeAsync(() => {
    service.openForPrint(new Blob(['%PDF']));
    expect(saved).toEqual(['document.pdf']);
    flush();
  }));
});
