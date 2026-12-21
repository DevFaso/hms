import { fakeAsync, flush, tick } from '@angular/core/testing';

import { openBlob, saveBlob } from './download-file';

/**
 * Firefox and Safari read a saved blob after `click()` returns, and Safari
 * blocks a tab opened once a document has arrived from the server. These pin
 * the two shared helpers every download goes through
 * (scripts/lib/blob-download.test.mjs).
 */
describe('download-file: saving and opening a blob in every browser', () => {
  let clicked: { href: string; download: string; inDocument: boolean }[];

  beforeEach(() => {
    clicked = [];
    spyOn(URL, 'createObjectURL').and.returnValue('blob:cdx');
    spyOn(URL, 'revokeObjectURL');
    spyOn(HTMLAnchorElement.prototype, 'click').and.callFake(function (this: HTMLAnchorElement) {
      clicked.push({ href: this.href, download: this.download, inDocument: this.isConnected });
    });
  });

  it('clicks a link that is in the document and releases the URL only on a later task', fakeAsync(() => {
    saveBlob(new Blob(['%PDF']), 'reçu: 12.pdf');
    expect(clicked).toEqual([{ href: 'blob:cdx', download: 'reçu_ 12.pdf', inDocument: true }]);
    expect(document.querySelector('a[href="blob:cdx"]')).toBeNull();
    expect(URL.revokeObjectURL).not.toHaveBeenCalled();
    tick();
    expect(URL.revokeObjectURL).toHaveBeenCalledOnceWith('blob:cdx');
  }));

  it('saves nothing when the browser blocks the tab (a patient document is never written unasked)', fakeAsync(() => {
    spyOn(window, 'open').and.returnValue(null);
    expect(openBlob(new Blob(['%PDF']))).toBeFalse();
    expect(window.open).toHaveBeenCalledWith('blob:cdx', '_blank');
    expect(clicked).toEqual([]);
    expect(URL.revokeObjectURL).toHaveBeenCalledOnceWith('blob:cdx');
    flush();
  }));

  it('opens the document in a tab cut from the portal, and keeps it readable for a minute', fakeAsync(() => {
    const tab = { opener: window } as unknown as Window;
    spyOn(window, 'open').and.returnValue(tab);
    expect(openBlob(new Blob(['%PDF']))).toBeTrue();
    expect(tab.opener).toBeNull();
    expect(clicked).toEqual([]);
    tick(59_000);
    expect(URL.revokeObjectURL).not.toHaveBeenCalled();
    tick(1_000);
    expect(URL.revokeObjectURL).toHaveBeenCalledOnceWith('blob:cdx');
  }));
});
