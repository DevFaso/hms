import { Pipe, PipeTransform, inject } from '@angular/core';
import { TranslateService } from '@ngx-translate/core';

const REFERENCE_PROVIDERS: Readonly<Record<string, string>> = {
  'InventoryBridge Stub': 'PLATFORM.REFERENCE_PROVIDER.INVENTORY',
  'RevenueCycle Stub': 'PLATFORM.REFERENCE_PROVIDER.BILLING',
  'FHIR Reference Sandbox': 'PLATFORM.REFERENCE_PROVIDER.EHR',
  'Stub EHR Sandbox': 'PLATFORM.REFERENCE_PROVIDER.EHR',
};

/** Older provisioned reference providers keep their stored identifier; display the simulation label. */
@Pipe({ name: 'referenceProvider', standalone: true, pure: false })
export class ReferenceProviderPipe implements PipeTransform {
  private readonly translate = inject(TranslateService);

  transform(value: string | null | undefined): string {
    const key = value ? REFERENCE_PROVIDERS[value] : null;
    return key ? this.translate.instant(key) : value || '—';
  }
}
