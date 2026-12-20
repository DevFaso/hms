export interface HospitalPlan {
  name: string | null;
  modules: string[];
  retained: string[];
  used: number;
  allowed: number;
  endsAt: string | null;
}

const routes: Record<string, RegExp> = {
  lab: /^\/lab(?:-|\/|$)/,
  pharmacy: /^\/(?:pharmacy|pharmacies|ward-stock)(?:\/|$)/,
  microbiology: /^\/microbiology(?:\/|$)/,
  imaging: /^\/imaging(?:\/|$)/,
  billing: /^\/billing(?:\/|$)/,
  'patient-portal': /^\/my-/,
};

export function planAllowsRoute(route: string, allowed: readonly string[] | null): boolean {
  if (!allowed) return true;
  return Object.entries(routes).every(
    ([key, match]) => !match.test(route) || allowed.includes(key),
  );
}
