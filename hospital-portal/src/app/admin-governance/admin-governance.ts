import { ChangeDetectionStrategy, Component, signal } from '@angular/core';

import { TranslatePipe } from '@ngx-translate/core';
import { UsersTabComponent } from './users-tab';
import { CredentialsTabComponent } from './credentials-tab';

type TabKey = 'users' | 'credentials';

/** Governance console (SUPER_ADMIN only): user governance and credential health. */
@Component({
  selector: 'app-admin-governance',
  standalone: true,
  imports: [TranslatePipe, UsersTabComponent, CredentialsTabComponent],
  templateUrl: './admin-governance.html',
  styleUrl: './admin-governance.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class AdminGovernanceComponent {
  activeTab = signal<TabKey>('users');

  readonly tabs: { key: TabKey; icon: string; labelKey: string }[] = [
    { key: 'users', icon: 'group_add', labelKey: 'ADMIN_GOV.TAB_USERS' },
    { key: 'credentials', icon: 'passkey', labelKey: 'ADMIN_GOV.TAB_CREDENTIALS' },
  ];

  setTab(tab: TabKey): void {
    this.activeTab.set(tab);
  }
}
