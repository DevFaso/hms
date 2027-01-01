import { blankFields, focusFirstInvalid, invalidMessageId, refuseFields } from './invalid-fields';

describe('invalid-fields (QA D1072)', () => {
  let root: HTMLElement;

  beforeEach(() => {
    root = document.createElement('form');
    root.innerHTML = `
      <input id="first" />
      <input id="last" aria-describedby="last-hint" />
      <small id="last-hint">hint</small>
      <select id="gender"></select>
    `;
    document.body.appendChild(root);
  });

  afterEach(() => root.remove());

  it('QA r129 B-04: feedback sits after the label around a tick box, never inside it', () => {
    root.innerHTML =
      '<label class="checkbox-inline" for="agree"><input id="agree" type="checkbox"> Replace</label>';
    refuseFields(root, ['agree'], ['agree'], 'Confirm first.');
    const label = root.querySelector('label')!;
    const message = root.querySelector(`#${invalidMessageId('agree')}`)!;
    expect(label.contains(message)).toBeFalse();
    expect(label.nextElementSibling).toBe(message);
  });

  it('review of #1955: in a wrapping row of tick boxes the message takes its own line under its box', () => {
    root.innerHTML =
      '<div id="row" style="display:flex;flex-wrap:wrap;width:600px">' +
      '<label><input id="first" type="checkbox"> First</label>' +
      '<label id="next"><input id="second" type="checkbox"> Second</label></div>';
    refuseFields(root, ['first'], ['first'], 'Required.');
    const message = root.querySelector<HTMLElement>(`#${invalidMessageId('first')}`)!;
    const next = root.querySelector<HTMLElement>('#next')!;
    // Under its own box, and the next box starts below the message, not beside it.
    expect(message.previousElementSibling?.querySelector('#first')).not.toBeNull();
    expect(Math.round(message.getBoundingClientRect().width)).toBe(600);
    expect(next.getBoundingClientRect().top).toBeGreaterThanOrEqual(
      message.getBoundingClientRect().bottom,
    );
  });

  it('review of #1955: a tick box alone in a plain block keeps the message as it was', () => {
    root.innerHTML = '<div><label><input id="only" type="checkbox"> Only</label></div>';
    refuseFields(root, ['only'], ['only'], 'Required.');
    expect(root.querySelector<HTMLElement>(`#${invalidMessageId('only')}`)!.style.flexBasis).toBe(
      '',
    );
  });

  it('keeps feedback outside an icon or password input wrapper while describing its input', () => {
    root.innerHTML =
      '<div class="input-wrapper"><span>icon</span><input id="password"><button type="button">show</button></div>';
    refuseFields(root, ['password'], ['password'], 'Mot de passe obligatoire.');
    const wrapper = root.querySelector('.input-wrapper')!;
    const input = root.querySelector<HTMLInputElement>('#password')!;
    const message = root.querySelector(`#${invalidMessageId('password')}`)!;
    expect(wrapper.nextElementSibling).toBe(message);
    expect(wrapper.contains(message)).toBeFalse();
    expect(message.getAttribute('role')).toBe('alert');
    expect(input.getAttribute('aria-describedby')).toBe(message.id);
    expect(document.activeElement).toBe(input);
  });

  it('marks each refused field, shows a message under it and focuses the first', () => {
    refuseFields(
      root,
      ['last', 'gender'],
      ['first', 'last', 'gender'],
      'Ce champ est obligatoire.',
    );

    const last = root.querySelector<HTMLInputElement>('#last')!;
    expect(last.getAttribute('aria-invalid')).toBe('true');
    expect(last.getAttribute('aria-describedby')).toBe(`last-hint ${invalidMessageId('last')}`);
    const msg = root.querySelector(`#${invalidMessageId('last')}`)!;
    expect(msg.textContent).toBe('Ce champ est obligatoire.');
    expect(msg.getAttribute('role')).toBe('alert');
    expect(last.nextElementSibling).toBe(msg);
    expect(root.querySelector('#gender')!.getAttribute('aria-invalid')).toBe('true');
    expect(root.querySelector('#first')!.hasAttribute('aria-invalid')).toBeFalse();
    expect(document.activeElement).toBe(last);
  });

  it('clears the mark and the message once the field is filled', () => {
    refuseFields(root, ['last'], ['first', 'last'], 'x');
    refuseFields(root, [], ['first', 'last'], 'x');

    const last = root.querySelector('#last')!;
    expect(last.hasAttribute('aria-invalid')).toBeFalse();
    expect(last.getAttribute('aria-describedby')).toBe('last-hint');
    expect(root.querySelector(`#${invalidMessageId('last')}`)).toBeNull();
  });

  it('QA D1913: a refused field loses its mark as soon as it is filled, without a new submit', () => {
    refuseFields(
      root,
      ['last', 'gender'],
      ['first', 'last', 'gender'],
      'Ce champ est obligatoire.',
    );
    const last = root.querySelector<HTMLInputElement>('#last')!;

    last.value = '   ';
    last.dispatchEvent(new Event('input'));
    expect(last.getAttribute('aria-invalid')).withContext('still blank').toBe('true');

    last.value = 'Traoré';
    last.dispatchEvent(new Event('input'));
    expect(last.hasAttribute('aria-invalid')).toBeFalse();
    expect(last.getAttribute('aria-describedby')).toBe('last-hint');
    expect(root.querySelector(`#${invalidMessageId('last')}`)).toBeNull();
    expect(root.querySelector('#gender')!.getAttribute('aria-invalid'))
      .withContext('the other field keeps its mark')
      .toBe('true');

    // A later refusal marks it again, and the mark clears again once filled.
    last.value = '';
    refuseFields(root, ['last'], ['first', 'last', 'gender'], 'Ce champ est obligatoire.');
    expect(last.getAttribute('aria-invalid')).toBe('true');
    last.value = 'Ouédraogo';
    last.dispatchEvent(new Event('change'));
    expect(last.hasAttribute('aria-invalid')).toBeFalse();
  });

  it('a second refusal does not duplicate the message', () => {
    refuseFields(root, ['first'], ['first'], 'a');
    refuseFields(root, ['first'], ['first'], 'b');
    expect(root.querySelectorAll(`#${invalidMessageId('first')}`).length).toBe(1);
    expect(root.querySelector(`#${invalidMessageId('first')}`)!.textContent).toBe('b');
    expect(root.querySelector('#first')!.getAttribute('aria-describedby')).toBe(
      invalidMessageId('first'),
    );
  });

  it('focusFirstInvalid focuses the first id present, in the order given', () => {
    expect(focusFirstInvalid(root, ['missing', 'gender', 'first'])).toBeTrue();
    expect(document.activeElement).toBe(root.querySelector('#gender'));
    expect(focusFirstInvalid(root, [])).toBeFalse();
    expect(focusFirstInvalid(null, ['first'])).toBeFalse();
  });

  it('QA D1302: each refused field carries its own reason, all in one call', () => {
    refuseFields(
      root,
      [
        { id: 'first', message: 'Saisissez un montant.' },
        { id: 'gender', message: 'Saisissez la référence.' },
      ],
      ['first', 'last', 'gender'],
    );
    expect(root.querySelector(`#${invalidMessageId('first')}`)!.textContent).toBe(
      'Saisissez un montant.',
    );
    expect(root.querySelector(`#${invalidMessageId('gender')}`)!.textContent).toBe(
      'Saisissez la référence.',
    );
    expect(root.querySelector('#last')!.hasAttribute('aria-invalid')).toBeFalse();
    expect(document.activeElement).toBe(root.querySelector('#first'));
  });

  it('round 28: a refused id missing from `all` is still marked (it used to be skipped)', () => {
    refuseFields(root, ['gender'], [], 'Obligatoire');
    expect(root.querySelector('#gender')!.getAttribute('aria-invalid')).toBe('true');
  });

  it('blankFields lists the blank required values in order', () => {
    expect(
      blankFields({ a: 'x', b: '  ', c: null, d: undefined, e: 0 }, ['a', 'b', 'c', 'd', 'e']),
    ).toEqual(['b', 'c', 'd']);
  });
});
