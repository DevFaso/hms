import { HttpClient } from '@angular/common/http';
import { FormsModule } from '@angular/forms';
import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import {
  Component,
  input,
  OnInit,
  DestroyRef,
  inject,
  signal,
  ChangeDetectionStrategy,
  ElementRef,
} from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { refusedFieldReasons } from '../shared/refusal-reason';
import { refuseFields } from '../shared/forms/invalid-fields';
interface PublishedForm {
  id: string;
  title: string;
}

@Component({
  selector: 'app-visit-forms',
  standalone: true,
  imports: [TranslatePipe, FormsModule, SubmitGuardDirective],
  templateUrl: './visit-forms.html',
  styleUrl: './settings.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class VisitFormsComponent implements OnInit {
  private readonly host = inject(ElementRef<HTMLElement>);
  readonly hospital = input.required<string>();
  private readonly http = inject(HttpClient);
  private readonly destroy = inject(DestroyRef);
  private readonly confirm = inject(ConfirmService);
  readonly busy = signal(false);
  readonly failed = signal(false);
  readonly forms = signal<PublishedForm[] | null>(null);
  title = '';
  prompts = '';
  private get url() {
    return '/hospitals/' + this.hospital() + '/visit-questionnaires';
  }
  get questions() {
    return this.prompts
      .split('\n')
      .map((value) => value.trim())
      .filter(Boolean);
  }
  get valid() {
    const questions = this.questions;
    return (
      !!this.title.trim() &&
      questions.length > 0 &&
      questions.length <= 30 &&
      questions.every((value) => value.length <= 500)
    );
  }
  ngOnInit() {
    this.load();
  }
  private fail() {
    this.failed.set(true);
    this.busy.set(false);
  }
  load() {
    this.failed.set(false);
    this.busy.set(true);
    this.http
      .get<PublishedForm[]>(this.url)
      .pipe(takeUntilDestroyed(this.destroy))
      .subscribe({
        next: (forms) => {
          this.forms.set(forms);
          this.busy.set(false);
        },
        error: () => this.fail(),
      });
  }
  publish() {
    if (!this.valid || this.busy() || !this.forms()) return;
    this.busy.set(true);
    this.failed.set(false);
    this.http
      .post<PublishedForm>(this.url, { title: this.title.trim(), questions: this.questions })
      .pipe(takeUntilDestroyed(this.destroy))
      .subscribe({
        next: (form) => {
          this.forms.update((forms) => [...(forms ?? []), form]);
          this.title = '';
          this.prompts = '';
          this.busy.set(false);
        },
        error: (error: unknown) => {
          this.fail();
          const fields = refusedFieldReasons(error, {
            title: 'visit-title',
            questions: 'visit-questions',
          });
          refuseFields(
            this.host.nativeElement,
            fields.map(([id, message]) => ({ id, message })),
            ['visit-title', 'visit-questions'],
          );
        },
      });
  }
  async retire(form: PublishedForm) {
    if (
      this.busy() ||
      !(await this.confirm.ask({
        titleKey: 'SETTINGS_HUB.RETIRE_CONFIRM',
        message: form.title,
        confirmKey: 'SETTINGS_HUB.RETIRE_FORM',
      })) ||
      this.destroy.destroyed ||
      this.busy()
    )
      return;
    this.busy.set(true);
    this.failed.set(false);
    this.http
      .patch<void>(this.url + '/' + form.id + '/retire', {})
      .pipe(takeUntilDestroyed(this.destroy))
      .subscribe({
        next: () => {
          this.forms.update((forms) => (forms ?? []).filter((row) => row.id !== form.id));
          this.busy.set(false);
        },
        error: () => this.fail(),
      });
  }
}
