import {
  ChangeDetectorRef,
  Directive,
  EmbeddedViewRef,
  TemplateRef,
  ViewContainerRef,
  effect,
  inject,
  input,
} from '@angular/core';
import { MinorActionNoteComponent } from './minor-action-note.component';
import { MinorReadOnlyService } from './minor-read-only.service';

/**
 * QA D6403: a write action of the patient portal (book, upload, ask, write a message, pay, request...). On a
 * read-only minor's account (13-14, or under 13) the action is not offered: it is removed, and with
 * `*appPortalWrite="'note'"` replaced by the explanation « À votre âge, cette action doit être faite par votre
 * parent ou à l’accueil. ». Everyone else sees it unchanged. The server refuses the same writes.
 */
@Directive({ selector: '[appPortalWrite]', standalone: true })
export class PortalWriteDirective {
  private readonly template = inject(TemplateRef<unknown>);
  private readonly container = inject(ViewContainerRef);
  private readonly minor = inject(MinorReadOnlyService);
  private readonly cdr = inject(ChangeDetectorRef);

  /** `'note'` puts the explanation in the action's place; empty removes the action alone. */
  readonly mode = input<'' | 'note' | undefined>('', { alias: 'appPortalWrite' });

  private shown: 'action' | 'note' | 'none' | null = null;
  private view: EmbeddedViewRef<unknown> | null = null;

  constructor() {
    this.minor.ensureLoaded();
    effect(() => {
      const next = this.minor.readOnly() ? (this.mode() === 'note' ? 'note' : 'none') : 'action';
      if (next === this.shown) {
        return;
      }
      this.shown = next;
      this.container.clear();
      this.view = null;
      if (next === 'action') {
        this.view = this.container.createEmbeddedView(this.template);
      } else if (next === 'note') {
        this.container.createComponent(MinorActionNoteComponent);
      }
      this.cdr.markForCheck();
    });
  }
}
