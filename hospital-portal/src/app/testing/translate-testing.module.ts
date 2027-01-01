import { ModuleWithProviders, NgModule } from '@angular/core';
import { TranslatePipe, provideTranslateService } from '@ngx-translate/core';

/**
 * Test-only. ngx-translate 18 removed `TranslateModule`: this gives specs the
 * `translate` pipe, and with `forRoot()` a service with no loader and no
 * language, so that a key answers itself.
 */
@NgModule({ imports: [TranslatePipe], exports: [TranslatePipe] })
export class TranslateTestingModule {
  static forRoot(): ModuleWithProviders<TranslateTestingModule> {
    return { ngModule: TranslateTestingModule, providers: provideTranslateService() };
  }
}
