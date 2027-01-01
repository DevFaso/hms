import { VisitFormsComponent } from './visit-forms';
import { Component, computed, inject, signal, ChangeDetectionStrategy } from '@angular/core';

import { Router, RouterLink } from '@angular/router';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { storedLang, switchLanguage } from '../shared/i18n/app-locale';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { RoleContextService } from '../core/role-context.service';

interface SettingsCard {
  icon: string;
  titleKey: string;
  descKey: string;
  route?: string;
  queryParams?: Record<string, string>;
  actionKey: string;
}

const SUPPORTED_LANGS = [
  { code: 'fr', labelKey: 'SETTINGS_HUB.LANG_FR' },
  { code: 'en', labelKey: 'SETTINGS_HUB.LANG_EN' },
  { code: 'es', labelKey: 'SETTINGS_HUB.LANG_ES' },
] as const;

/**
 * Settings hub — replaces the previous /settings → /profile redirect.
 *
 * The Profile page owns "who am I" (personal info, security tab, activity).
 * This page owns "how the app behaves for me" — preferences and shortcuts to
 * the existing settings sub-pages so a user has one obvious entry point
 * rather than two header links that quietly lead to the same screen.
 */
@Component({
  selector: 'app-settings',
  standalone: true,
  imports: [RouterLink, TranslatePipe, VisitFormsComponent],
  templateUrl: './settings.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
  styleUrl: './settings.scss',
})
export class SettingsComponent {
  private readonly translate = inject(TranslateService);
  private readonly confirmService = inject(ConfirmService);
  private readonly router = inject(Router);
  readonly roles = inject(RoleContextService);

  readonly languages = SUPPORTED_LANGS;
  currentLang = signal<string>(storedLang());

  cards = computed<SettingsCard[]>(() => [
    {
      icon: 'manage_accounts',
      titleKey: 'SETTINGS_HUB.ACCOUNT_TITLE',
      descKey: 'SETTINGS_HUB.ACCOUNT_DESC',
      route: '/profile',
      queryParams: { tab: 'edit' },
      actionKey: 'SETTINGS_HUB.OPEN_PROFILE',
    },
    {
      icon: 'lock',
      titleKey: 'SETTINGS_HUB.SECURITY_TITLE',
      descKey: 'SETTINGS_HUB.SECURITY_DESC',
      route: '/profile',
      queryParams: { tab: 'security' },
      actionKey: 'SETTINGS_HUB.OPEN_SECURITY',
    },
    ...(this.roles.hasAnyActiveRoleExactly(['ROLE_PATIENT'])
      ? [
          {
            icon: 'notifications_active',
            titleKey: 'SETTINGS_HUB.NOTIFICATIONS_TITLE',
            descKey: 'SETTINGS_HUB.NOTIFICATIONS_DESC',
            route: '/notification-settings',
            actionKey: 'SETTINGS_HUB.OPEN_NOTIFICATIONS',
          },
        ]
      : []),
    {
      icon: 'history',
      titleKey: 'SETTINGS_HUB.ACTIVITY_TITLE',
      descKey: 'SETTINGS_HUB.ACTIVITY_DESC',
      route: '/profile',
      queryParams: { tab: 'activity' },
      actionKey: 'SETTINGS_HUB.OPEN_ACTIVITY',
    },
    {
      icon: 'shield',
      titleKey: 'SETTINGS_HUB.PRIVACY_TITLE',
      descKey: 'SETTINGS_HUB.PRIVACY_DESC',
      route: '/privacy-policy',
      actionKey: 'SETTINGS_HUB.OPEN_PRIVACY',
    },
    // V317: the hospital's PACS connection, for the admins who manage it.
    ...(this.roles.hasRole('ROLE_HOSPITAL_ADMIN') || this.roles.hasRole('ROLE_SUPER_ADMIN')
      ? [
          {
            icon: 'radiology',
            titleKey: 'IMAGING_PACS.SETTINGS.CARD_TITLE',
            descKey: 'IMAGING_PACS.SETTINGS.CARD_DESC',
            route: '/imaging-pacs-settings',
            actionKey: 'IMAGING_PACS.SETTINGS.CARD_ACTION',
          },
        ]
      : []),
  ]);

  async switchLang(lang: string): Promise<void> {
    if (await switchLanguage(lang, this.translate, this.confirmService)) {
      this.currentLang.set(storedLang());
    }
  }
}
