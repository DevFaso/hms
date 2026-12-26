/**
 * MVP-6: Subscription plan + organization-subscription DTOs.
 */
export interface SubscriptionPlan {
  id: string;
  name: string;
  tierCode: string;
  description: string | null;
  monthlyPriceCents: number;
  currency: string;
  includedSeats: number;
  featureKeys: string;
  active: boolean;
  /** QA D4071: how many organizations hold this plan as their active subscription. */
  activeOrganizationCount?: number;
  createdAt: string | null;
  updatedAt: string | null;
}

export interface SubscriptionPlanRequest {
  name: string;
  tierCode: string;
  description?: string;
  monthlyPriceCents: number;
  currency?: string;
  includedSeats: number;
  featureKeys?: string;
  active?: boolean;
}

export interface OrganizationSubscription {
  id: string;
  organizationId: string;
  organizationName: string | null;
  planId: string;
  planName: string | null;
  planTierCode: string | null;
  seatLimit: number;
  billingPeriod: string;
  status: string;
  startedAt: string;
  endsAt: string | null;
}

export interface OrganizationSubscriptionRequest {
  planId: string;
  seatLimit: number;
  billingPeriod?: 'MONTHLY' | 'QUARTERLY' | 'ANNUAL';
}

/** R115-P4b-M1: a module a hospital used although the plan does not include it. */
export interface OutOfPlanModuleUse {
  module: string;
  uses: number;
  lastUsedAt: string | null;
}

export interface HospitalPlanUse {
  hospitalId: string;
  hospitalName: string;
  outOfPlan: OutOfPlanModuleUse[];
}

/** R115-P4b-M1: an organisation's current subscription beside what it really uses. */
export interface OrganizationPlanUse {
  organizationId: string;
  organizationName: string;
  organizationCode: string | null;
  planName: string;
  used: number;
  allowed: number;
  endsAt: string | null;
  hospitals: HospitalPlanUse[];
}
