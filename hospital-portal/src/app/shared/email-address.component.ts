import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';

/** Keep the complete identifier and prefer natural separator boundaries when a line wraps. */
@Component({
  selector: 'app-email-address',
  standalone: true,
  template: '@for (part of parts(); track $index) {<ng-container>{{ part }}</ng-container><wbr />}',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class EmailAddressComponent {
  readonly value = input<string | null | undefined>('');
  readonly parts = computed(() => (this.value() ?? '').split(/(?<=[@._-])/u));
}
