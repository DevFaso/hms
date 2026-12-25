import { Assignment } from '../services/profile.service';
import { actingAssignment } from './acting-assignment';

describe('actingAssignment (review of #1837)', () => {
  const a: Assignment = {
    id: 'at-a',
    hospitalId: 'A',
    roleCode: 'ROLE_LAB_SCIENTIST',
    active: true,
  };
  const b: Assignment = {
    id: 'at-b',
    hospitalId: 'B',
    roleCode: 'ROLE_LAB_SCIENTIST',
    active: true,
  };

  it('is the acting hospital’s, whatever the order of the list', () => {
    expect(actingAssignment([a, b], 'B', 'ROLE_LAB_SCIENTIST')?.id).toBe('at-b');
    expect(actingAssignment([b, a], 'A', 'ROLE_LAB_SCIENTIST')?.id).toBe('at-a');
  });

  it('is never another hospital’s: none here means none', () => {
    expect(actingAssignment([a], 'B', 'ROLE_LAB_SCIENTIST')).toBeNull();
  });

  it('skips an ended assignment at the acting hospital', () => {
    expect(actingAssignment([{ ...b, active: false }, a], 'B', null)).toBeNull();
  });

  it('prefers the session’s role among several held at the hospital, bare or prefixed', () => {
    const nurse: Assignment = { id: 'nurse-b', hospitalId: 'B', roleCode: 'NURSE', active: true };
    expect(actingAssignment([nurse, b], 'B', 'ROLE_LAB_SCIENTIST')?.id).toBe('at-b');
    expect(actingAssignment([b, nurse], 'B', 'ROLE_NURSE')?.id).toBe('nurse-b');
    expect(actingAssignment([nurse], 'B', 'ROLE_LAB_SCIENTIST')?.id).toBe('nurse-b');
  });

  it('falls back to a global assignment, and with no hospital in scope to the role’s', () => {
    const global: Assignment = { id: 'global', roleCode: 'ROLE_SUPER_ADMIN', active: true };
    expect(actingAssignment([a, global], 'B', 'ROLE_SUPER_ADMIN')?.id).toBe('global');
    expect(actingAssignment([a, global], null, 'ROLE_SUPER_ADMIN')?.id).toBe('global');
    expect(actingAssignment(null, 'B', null)).toBeNull();
  });
});
