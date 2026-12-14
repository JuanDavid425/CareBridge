import { createBrowserRouter, Navigate } from 'react-router';
import { RequireArea } from './auth/RequireArea';
import { navigation, type NavItem } from './navigation';
import { Landing } from './pages/Landing';
import { CaseCreatePage } from './pages/cases/CaseCreatePage';
import { CaseDetailPage } from './pages/cases/CaseDetailPage';
import { CaseListPage } from './pages/cases/CaseListPage';
import { DocumentPage } from './pages/documents/DocumentPage';
import { NotFound } from './pages/NotFound';
import { PatientTasksPage } from './pages/portal/PatientTasksPage';
import { TaskReportPage } from './pages/reports/TaskReportPage';
import { ReviewQueuePage } from './pages/review/ReviewQueuePage';
import { RoleMatrixPage } from './pages/RoleMatrixPage';
import { SectionPage } from './pages/SectionPage';
import { SignIn } from './pages/SignIn';

function find(items: NavItem[], path: string): NavItem {
  const item = items.find((i) => i.path === path);
  if (!item) throw new Error(`Missing navigation entry for ${path}`);
  return item;
}

const staff = (path: string) => find(navigation.staff, path);
const patient = (path: string) => find(navigation.patient, path);
const admin = (path: string) => find(navigation.admin, path);

export const router = createBrowserRouter([
  { path: '/', element: <Landing /> },
  { path: '/sign-in', element: <SignIn /> },
  {
    path: '/staff',
    element: <RequireArea area="staff" />,
    children: [
      { index: true, element: <Navigate to="cases" replace /> },
      { path: 'cases', element: <CaseListPage item={staff('/staff/cases')} /> },
      { path: 'cases/new', element: <CaseCreatePage /> },
      { path: 'cases/:caseId', element: <CaseDetailPage /> },
      { path: 'cases/:caseId/documents/:documentId', element: <DocumentPage /> },
      { path: 'review', element: <ReviewQueuePage item={staff('/staff/review')} /> },
      { path: 'reports', element: <TaskReportPage item={staff('/staff/reports')} /> },
      {
        path: 'plans',
        element: <SectionPage item={staff('/staff/plans')} emptyText="No care plans yet." />,
      },
    ],
  },
  {
    path: '/patient',
    element: <RequireArea area="patient" />,
    children: [
      { index: true, element: <Navigate to="tasks" replace /> },
      { path: 'tasks', element: <PatientTasksPage item={patient('/patient/tasks')} /> },
    ],
  },
  {
    path: '/admin',
    element: <RequireArea area="admin" />,
    children: [
      { index: true, element: <Navigate to="roles" replace /> },
      { path: 'roles', element: <RoleMatrixPage item={admin('/admin/roles')} /> },
    ],
  },
  { path: '*', element: <NotFound /> },
]);
