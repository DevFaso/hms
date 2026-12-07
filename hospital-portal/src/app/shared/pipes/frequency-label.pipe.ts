import { Pipe, PipeTransform, inject } from '@angular/core';
import { TranslateService } from '@ngx-translate/core';
import choices from '../frequency-choice-labels.json';
const choiceKeys = new Map(
  Object.entries(choices).flatMap(([key, values]) =>
    values.map((value) => [value.trim().toLowerCase(), key] as const),
  ),
);
/** Display only exact picker phrases. Never interpret or rewrite a free-text instruction. */
@Pipe({ name: 'frequencyLabel', standalone: true })
export class FrequencyLabelPipe implements PipeTransform {
  private readonly translate = inject(TranslateService);
  transform(value: string | null | undefined): string {
    if (!value) return value ?? '';
    const key = choiceKeys.get(value.trim().toLowerCase());
    return key ? this.translate.instant('PRESCRIPTIONS.FREQUENCY_CHOICES.' + key) : value;
  }
}
