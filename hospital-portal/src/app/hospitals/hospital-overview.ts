import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute } from '@angular/router';
import { TranslateModule } from '@ngx-translate/core';
import {
  Observable,
  Subject,
  catchError,
  combineLatest,
  map,
  of,
  startWith,
  switchMap,
} from 'rxjs';
import { HospitalResponse, HospitalService } from '../services/hospital.service';
import { PageHeaderComponent } from '../shared/page-header/page-header.component';
import { PhonePipe } from '../shared/pipes/phone.pipe';

interface OverviewState {
  status: 'loading' | 'loaded' | 'error';
  hospital: HospitalResponse | null;
}
const loading: OverviewState = { status: 'loading', hospital: null };

@Component({
  selector: 'app-hospital-overview',
  standalone: true,
  imports: [TranslateModule, PageHeaderComponent, PhonePipe],
  templateUrl: './hospital-overview.html',
  styleUrl: './hospital-overview.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class HospitalOverviewComponent {
  private readonly route = inject(ActivatedRoute);
  private readonly hospitals = inject(HospitalService);
  private readonly reload = new Subject<void>();
  readonly state = toSignal(
    combineLatest([this.route.paramMap, this.reload.pipe(startWith(undefined))]).pipe(
      switchMap(([params]) => this.read(params.get('id'))),
    ),
    { initialValue: loading },
  );

  retry(): void {
    this.reload.next();
  }

  private read(id: string | null): Observable<OverviewState> {
    if (!id) return of({ status: 'error', hospital: null });
    // The existing GET enforces hospital scope. Clear the old response before
    // a reused route loads another ID, including when that request is refused.
    return this.hospitals.getById(id).pipe(
      map((hospital): OverviewState => ({ status: 'loaded', hospital })),
      catchError(() => of<OverviewState>({ status: 'error', hospital: null })),
      startWith(loading),
    );
  }
}
