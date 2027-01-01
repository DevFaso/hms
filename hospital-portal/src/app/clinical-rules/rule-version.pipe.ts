import { formatDate } from '@angular/common';
import { LOCALE_ID, Pipe, PipeTransform, inject } from '@angular/core';
import { TranslateService } from '@ngx-translate/core';

import { frenchFirst } from '../shared/i18n/app-locale';

/** Display projection only: the original version still identifies every sign-off request. */
@Pipe({ name: 'ruleVersion', standalone: true })
export class RuleVersionPipe implements PipeTransform {
  private readonly locale = inject(LOCALE_ID);
  private readonly translate = inject(TranslateService);

  transform(value: string | null | undefined): string {
    if (!value) return '';
    const match = /^(\d{4}-\d{2}-\d{2})(?:\.(\d+))?(-provisional)?$/.exec(value);
    if (!match) return value;
    const date = new Date(`${match[1]}T12:00:00Z`);
    if (
      !Number.isFinite(date.getTime()) ||
      date.getUTCFullYear() !== Number(match[1].slice(0, 4)) ||
      date.getUTCMonth() + 1 !== Number(match[1].slice(5, 7)) ||
      date.getUTCDate() !== Number(match[1].slice(8, 10))
    )
      return value;
    const label = frenchFirst(formatDate(match[1], 'mediumDate', this.locale), this.locale);
    return (
      label +
      (match[2]
        ? this.translate.instant('CLINICAL_RULES.VERSION_REVISION', { revision: match[2] })
        : '') +
      (match[3] ? this.translate.instant('CLINICAL_RULES.VERSION_PROVISIONAL') : '')
    );
  }
}
