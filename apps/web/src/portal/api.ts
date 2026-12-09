import { apiFetch } from '../api/client';
import type { PortalTasks } from './types';

/** The signed-in portal account's linked cases with their latest published tasks. */
export function getMyTasks(): Promise<PortalTasks> {
  return apiFetch<PortalTasks>('/api/v1/patient-portal/me/tasks');
}
