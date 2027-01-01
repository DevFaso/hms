import { inject, Injectable } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { NotificationDeliveryStatus } from '../shared/delivery-warnings';

export interface LoginPreferences {
  loginByEmail: boolean;
  loginByPhone: boolean;
  emailUnavailableReason: 'MISSING' | 'SHARED' | 'UNVERIFIED' | 'STAFF' | null;
  phoneUnavailableReason: 'MISSING' | 'SHARED' | 'UNVERIFIED' | 'STAFF' | null;
}

@Injectable({ providedIn: 'root' })
export class LoginPreferencesService {
  private readonly http = inject(HttpClient);
  read() {
    return this.http.get<LoginPreferences>('/auth/me/login-preferences');
  }
  save(loginByEmail: boolean, loginByPhone: boolean) {
    return this.http.put<LoginPreferences>('/auth/me/login-preferences', {
      loginByEmail,
      loginByPhone,
    });
  }
  requestEmail(currentPassword: string) {
    // 200 does not mean the mail left: the answer says what became of the code (delivery).
    return this.http.post<{ delivery?: NotificationDeliveryStatus[] | null }>(
      '/auth/me/change-email/verify-current',
      { currentPassword },
    );
  }
  confirmEmail(code: string) {
    return this.http.post('/auth/me/change-email/verify-current/confirm', { code });
  }
  requestPhone() {
    return this.http.post<{ challengeId: string; deliveryMessage?: string | null }>(
      '/auth/me/login-preferences/verify-phone',
      {},
    );
  }
  confirmPhone(challengeId: string, code: string) {
    return this.http.post<void>('/auth/me/login-preferences/verify-phone/confirm', {
      challengeId,
      code,
    });
  }
}
