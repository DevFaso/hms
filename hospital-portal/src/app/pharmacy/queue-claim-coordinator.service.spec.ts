import { TestBed } from '@angular/core/testing';
import { SessionEndService } from '../core/session-end.service';
import { QueueClaimCoordinatorService, QueueClaimPage } from './queue-claim-coordinator.service';

describe('QueueClaimCoordinatorService (S1750-12)', () => {
  let coordinator: QueueClaimCoordinatorService;
  const page = (row: string): QueueClaimPage => ({ acceptQueueClaim: (id) => id === row });

  beforeEach(() => {
    coordinator = TestBed.inject(QueueClaimCoordinatorService);
  });

  it('offers a claim to the page on screen, which takes only its own row', () => {
    expect(coordinator.offer('rx-a')).toBeFalse();
    coordinator.pageOpened(page('rx-a'));
    expect(coordinator.offer('rx-a')).toBeTrue();
    expect(coordinator.offer('rx-b')).toBeFalse();
  });

  it('a page left after the next one opened does not remove that one', () => {
    const first = page('rx-a');
    const second = page('rx-b');
    coordinator.pageOpened(first);
    coordinator.pageOpened(second);

    coordinator.pageLeft(first);
    expect(coordinator.offer('rx-b')).toBeTrue();

    coordinator.pageLeft(second);
    expect(coordinator.offer('rx-b')).toBeFalse();
  });

  it('lets the page go when the identity ends', () => {
    coordinator.pageOpened(page('rx-a'));
    TestBed.inject(SessionEndService).changeIdentity();
    expect(coordinator.offer('rx-a')).toBeFalse();
  });
});
