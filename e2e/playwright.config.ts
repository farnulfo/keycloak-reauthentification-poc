import { defineConfig } from '@playwright/test';

export default defineConfig({
  fullyParallel: true,
  workers: 4,
  timeout: 55_000,
  use: { browserName: 'chromium', baseURL: 'http://localhost:4200' },
});
