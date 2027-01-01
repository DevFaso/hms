import { TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { RoleContextService } from '../../core/role-context.service';
import { DEFAULT_HOSPITAL_TIME_ZONE, displayTimeZone } from '../hospital-clock';
import { TimeZoneNoteComponent, utcOffsetLabel } from './time-zone-note.component';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('TimeZoneNoteComponent', () => {
  let hospitalId: string | null;

  function render(): string {
    const fixture = TestBed.createComponent(TimeZoneNoteComponent);
    fixture.detectChanges();
    return (fixture.nativeElement as HTMLElement).textContent?.trim() ?? '';
  }

  beforeEach(() => {
    hospitalId = null;
    TestBed.configureTestingModule({
      imports: [TimeZoneNoteComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: RoleContextService,
          useValue: { effectiveHospitalIdForRequest: () => hospitalId },
        },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      TIME_ZONE_NOTE: { PLATFORM: 'Plateforme ({{zone}})', HOSPITAL: 'Établissement ({{zone}})' },
    });
    translate.use('fr');
  });

  afterEach(() => displayTimeZone.set(DEFAULT_HOSPITAL_TIME_ZONE));

  it('names the platform zone and its offset when no hospital is selected', () => {
    expect(render()).toBe(`Plateforme (${DEFAULT_HOSPITAL_TIME_ZONE}, UTC+0)`);
  });

  it('names the hospital zone when a hospital is selected', () => {
    hospitalId = 'h1';
    displayTimeZone.set('Asia/Kolkata');
    expect(render()).toBe('Établissement (Asia/Kolkata, UTC+5:30)');
  });

  it('computes the offset at the instant given, daylight saving included', () => {
    expect(utcOffsetLabel('America/New_York', new Date('2026-01-15T12:00:00Z'))).toBe('UTC-5');
    expect(utcOffsetLabel('America/New_York', new Date('2026-07-15T12:00:00Z'))).toBe('UTC-4');
    expect(utcOffsetLabel('Not/AZone')).toBe('');
  });
});
