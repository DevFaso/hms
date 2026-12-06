import { Pipe, PipeTransform } from '@angular/core';
import { FrenchPreposition, frenchPhrase } from '../i18n/french-phrase';

@Pipe({ name: 'frenchPhrase', standalone: true })
export class FrenchPhrasePipe implements PipeTransform {
  transform(value: string, preposition: FrenchPreposition = 'de', isPlace = false): string {
    return frenchPhrase(value, preposition, isPlace);
  }
}
