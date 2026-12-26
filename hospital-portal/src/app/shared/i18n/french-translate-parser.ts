import { Injectable } from '@angular/core';
import {
  InterpolationParameters,
  TranslateDefaultParser,
  type InterpolationContext,
} from '@ngx-translate/core';
import { storedLang } from './app-locale';
import { FrenchPreposition } from './french-phrase';
import { FrenchPhrasePipe } from '../pipes/french-phrase.pipe';

// Translation parameters explicitly named for a place can contract an article.
const PLACE_PARAMETERS = new Set([
  'hospital',
  'hospitalName',
  'ward',
  'wardName',
  'service',
  'serviceName',
  'centre',
  'centreName',
  'facility',
  'facilityName',
  'pharmacy',
  'pharmacyName',
  'department',
  'departmentName',
]);

@Injectable()
export class FrenchTranslateParser extends TranslateDefaultParser {
  private readonly phrases = new FrenchPhrasePipe();

  protected override interpolateString(
    expr: string,
    params?: InterpolationParameters,
    context?: InterpolationContext,
  ): string {
    if (storedLang() !== 'fr' || !params) return super.interpolateString(expr, params, context);
    // One replacement pass: a patient's name containing {{...}} is never interpreted again.
    const pattern =
      /(?<![\p{L}\p{N}_])(auprès de|de|à)\s+\{\{\s?([^{}\s]*)\s?\}\}|\{\{\s?([^{}\s]*)\s?\}\}/giu;
    return expr.replace(
      pattern,
      (original, preposition: string | undefined, phraseKey: string, key: string) => {
        const replacement = this.getInterpolationReplacement(
          params,
          preposition ? phraseKey : key,
          context,
        );
        if (replacement === undefined) return original;
        return preposition
          ? this.phrases.transform(
              replacement,
              preposition as FrenchPreposition,
              PLACE_PARAMETERS.has(phraseKey),
            )
          : replacement;
      },
    );
  }
}
