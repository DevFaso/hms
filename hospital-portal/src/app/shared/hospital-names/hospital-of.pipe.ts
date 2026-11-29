import { Pipe, PipeTransform, inject } from '@angular/core';
import { TranslateService } from '@ngx-translate/core';
import { GlobalViewHospitalNamesService } from './global-view-hospital-names.service';

/**
 * QA r82 D5152: the hospital a catalogue or stock row belongs to, named in the super-admin's global
 * view (where rows of every hospital are listed together) and '' anywhere else. Impure: the names
 * arrive after the first render, and the scope can change.
 *
 * `{{ store.hospitalId | hospitalOf }}`; `{{ def.hospitalId | hospitalOf: 'KEY' }}` names a row with no
 * hospital (shared by the platform) with that key's text.
 */
@Pipe({ name: 'hospitalOf', standalone: true, pure: false })
export class HospitalOfPipe implements PipeTransform {
  private readonly names = inject(GlobalViewHospitalNamesService);
  private readonly translate = inject(TranslateService);

  transform(hospitalId: string | null | undefined, platformKey?: string): string {
    if (!hospitalId) {
      return platformKey && this.names.active() ? this.translate.instant(platformKey) : '';
    }
    return this.names.nameOf(
      hospitalId,
      this.translate.instant('PHARMACY.CATALOG_SCOPE.HOSPITAL_UNNAMED'),
    );
  }
}
