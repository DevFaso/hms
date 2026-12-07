import { ChangeDetectionStrategy, Component } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
/** One domain label for pharmacy workspaces; no authority or workflow behavior. */
@Component({
  selector: 'app-pharmacy-eyebrow',
  standalone: true,
  imports: [TranslatePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<p class="workspace-eyebrow">
    <span class="material-symbols-outlined" aria-hidden="true">local_pharmacy</span
    ><span>{{ 'PHARMACY_DASH.WORKSPACE' | translate }}</span>
  </p>`,
  styles: `
    :host {
      display: block;
    }
    .workspace-eyebrow {
      display: flex;
      align-items: center;
      gap: 6px;
      margin: 0 0 8px;
      color: #096b60;
      font-size: 11px;
      font-weight: 750;
      letter-spacing: 1.5px;
      text-transform: uppercase;
    }
    .material-symbols-outlined {
      font-size: 16px;
      flex: none;
    }
  `,
})
export class PharmacyEyebrowComponent {}
