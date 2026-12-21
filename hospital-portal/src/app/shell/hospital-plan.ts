export interface HospitalPlan {
  name: string | null;
  modules: string[];
  retained: string[];
  used: number;
  allowed: number;
  endsAt: string | null;
}

export function hasPlanOverage(plan: HospitalPlan): boolean {
  return !!plan.name && (plan.used > plan.allowed || plan.retained.length > 0);
}
