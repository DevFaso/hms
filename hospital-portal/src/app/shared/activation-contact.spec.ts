import { activationContactBody } from './activation-contact';
describe('activation contact body', () => {
  it('keeps the whole email address or phone, trimmed, in one named body field', () => {
    expect(activationContactBody(' demo@example.test ')).toEqual({ email: 'demo@example.test' });
    expect(activationContactBody(' +22670000000 ')).toEqual({ phone: '+22670000000' });
  });
});
