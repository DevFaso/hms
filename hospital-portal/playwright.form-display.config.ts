import { defineConfig } from '@playwright/test';
import base from './playwright.production.config';

export default defineConfig({
  ...base,
  testMatch: [
    'form-display.spec.ts',
    'leave-actions-layout.spec.ts',
    'user-row-actions-layout.spec.ts',
  ],
});
