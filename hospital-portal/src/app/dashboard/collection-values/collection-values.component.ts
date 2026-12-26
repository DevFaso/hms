import { ChangeDetectionStrategy, Component, input } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import type { PaymentTrendPoint } from '../../services/dashboard.service';
import { CfaPipe } from '../../shared/pipes/cfa.pipe';
import { DayMonthPipe } from '../../shared/pipes/day-month.pipe';

@Component({
  selector: 'app-collection-values',
  standalone: true,
  imports: [TranslatePipe, CfaPipe, DayMonthPipe],
  templateUrl: './collection-values.component.html',
  styleUrl: './collection-values.component.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class CollectionValuesComponent {
  readonly points = input.required<readonly PaymentTrendPoint[]>();
}
