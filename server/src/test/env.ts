import { vi } from 'vitest';
import { resetAuth } from '@/lib/auth';
import { resetEnv } from '@/lib/env';

export const TEST_API_KEY = 'test-key-0123456789abcdef0123456789';

/** Stub a complete server environment, with `overrides` on top. */
export function stubServerEnv(overrides: Record<string, string> = {}) {
  const values: Record<string, string> = {
    DATABASE_URL: 'postgres://u:p@localhost:5432/db',
    S3_BUCKET: 'bucket',
    S3_ACCESS_KEY_ID: 'id',
    S3_SECRET_ACCESS_KEY: 'secret',
    AUTH_MODE: 'api-key',
    SYNC_API_KEY: TEST_API_KEY,
    AUTHZ_PROXY_URL: '',
    DEVICE_SIGN_IN_CLIENT_ID: '',
    DEVICE_SIGN_IN_PROXY_URL: '',
    DEVICE_KEY_ROLES: '',
    LLM_UPSTREAM_URL: '',
    LLM_UPSTREAM_KEY: '',
    LLM_MODEL: '',
    LLM_LOW_REASONING: '',
    ASR_UPSTREAM_URL: '',
    ASR_UPSTREAM_KEY: '',
    ASR_MODEL: '',
    DECISION_UPSTREAM_URL: '',
    DECISION_UPSTREAM_KEY: '',
    DECISION_MODEL: '',
    DECISION_FOR_TALKING_POINTS: '',
    EMBEDDING_UPSTREAM_URL: '',
    EMBEDDING_UPSTREAM_KEY: '',
    EMBEDDING_MODEL: '',
    EMBEDDING_MODEL_ID: '',
    DEFAULT_USER_SERVICES: '',
    ...overrides,
  };
  for (const [name, value] of Object.entries(values)) vi.stubEnv(name, value);
  resetEnv();
  resetAuth();
}
