import { TestBed } from '@angular/core/testing';
import { HttpClient } from '@angular/common/http';
import { of } from 'rxjs';
import { TranslateTestingModule } from '../testing/translate-testing.module';
import { expectEmptySubmitRefusal } from '../testing/form-refusal-behaviour';
import { VisitFormsComponent } from './visit-forms';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';

describe('Visit questionnaires', () => {
  it('requires a title and questions and publishes only the nonempty lines', () => {
    const http = jasmine.createSpyObj('HttpClient', ['get', 'post']);
    http.get.and.returnValue(of([]));
    http.post.and.returnValue(of({ id: '1', title: 'Example' }));
    TestBed.configureTestingModule({
      imports: [TranslateTestingModule.forRoot(), VisitFormsComponent],
      providers: [
        { provide: HttpClient, useValue: http },
        { provide: ConfirmService, useValue: {} },
      ],
    });
    const fixture = TestBed.createComponent(VisitFormsComponent);
    fixture.componentRef.setInput('hospital', 'selected');
    fixture.detectChanges();
    expectEmptySubmitRefusal(fixture, {
      button: '[data-testid="publish-visit-form"]',
      sent: http.post,
    });
    fixture.componentInstance.title = 'Example';
    fixture.componentInstance.prompts = ' First \n\n Second ';
    fixture.componentInstance.publish();
    expect(http.post).toHaveBeenCalledWith('/hospitals/selected/visit-questionnaires', {
      title: 'Example',
      questions: ['First', 'Second'],
    });
    expect(fixture.componentInstance.forms()?.length).toBe(1);
  });
});
